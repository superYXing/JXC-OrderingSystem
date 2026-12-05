package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O2 本地支付与超时关单验收（2026-11-03 切片）。
 *
 * 覆盖：付款期限固化一致性（原键重试/改配置）、模拟支付意图与幂等确认、
 * 超时关单只关一次只释放一次、付款与关单并发互斥、越权付款、已关单付款、
 * 闭店时段内付款。只连本地隔离库 127.0.0.1:13306，夹具按 runId 前缀清理。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=true",
        "jxc.pay.expiry-worker=false"
})
public class JxcPayO2IntegrationTest {

    private static final String RUN_ID = "o2" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE = new BigDecimal("10.00");
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 3, 10, 0);

    @Autowired
    private JxcOrderSubmitService submitService;
    @Autowired
    private JxcPayService payService;
    @Autowired
    private org.linlinjava.litemall.core.jxc.JxcOrderCancelService cancelService;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userA;
    private int userB;
    private int addressA;
    private int goodsId;
    private int productId;
    private JxcShopPolicy.Operating savedPolicy;

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        savedPolicy = shopPolicy.operating();
        shopPolicy.save(new JxcShopPolicy.Operating(savedPolicy.openTime(), savedPolicy.closeTime(),
                savedPolicy.paused(), 15));
        userA = createUser("A");
        addressA = createAddressFor(userA);
        userB = createUser("B");
    }

    @AfterEach
    public void cleanUp() {
        // 恢复门店政策，避免影响其他用例与环境
        shopPolicy.save(savedPolicy);
        int[] users = {userA, userB};
        for (int uid : users) {
            if (uid == 0) {
                continue;
            }
            runQuietly("delete from jxc_payment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from litemall_order_goods where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from litemall_order where user_id = ?", uid);
            runQuietly("delete from jxc_order_submit where user_id = ?", uid);
            runQuietly("delete from litemall_cart where user_id = ?", uid);
            runQuietly("delete from litemall_address where user_id = ?", uid);
            runQuietly("delete from litemall_user where id = ?", uid);
        }
        if (goodsId > 0) {
            runQuietly("delete from litemall_goods_product where goods_id = ?", goodsId);
            runQuietly("delete from litemall_goods where id = ?", goodsId);
        }
    }

    private void runQuietly(String sql, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------- 1. 付款期限固化一致性

    @Test
    public void o1_deadlinePersistedAndConsistentAcrossRetryAndConfigChange() {
        payService.setClock(fixedClock(BASE));
        submitService.setClock(fixedClock(BASE));
        shopPolicy.save(new JxcShopPolicy.Operating(savedPolicy.openTime(), savedPolicy.closeTime(),
                savedPolicy.paused(), 5));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);

        Map<String, Object> first = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o1a", cartId)));
        int orderId = ((Number) first.get("orderId")).intValue();

        // 数据库固化值 = 下单时间 + 当时政策 5 分钟
        LocalDateTime stored = jdbcTemplate.queryForObject(
                "select pay_deadline from litemall_order where id = ?", LocalDateTime.class, orderId);
        assertEquals(LocalDateTime.of(2026, 11, 3, 10, 5), stored,
                "截止时间必须按下单当时的政策固化（5 分钟）");
        assertEquals(iso(LocalDateTime.of(2026, 11, 3, 10, 5)), first.get("payExpiresAt"));

        // 原键重试：同一截止时间
        Map<String, Object> retry = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o1a", cartId)));
        assertEquals(first.get("payExpiresAt"), retry.get("payExpiresAt"),
                "原键重试必须返回同一截止时间");

        // 详情读取同一截止时间
        Map<String, Object> detail = asMap(wxOrderService.detail(userA, orderId));
        Map<String, Object> detailData = asMap(detail.get("data"));
        Map<String, Object> orderInfo = asMap(detailData.get("orderInfo"));
        assertEquals(first.get("payExpiresAt"), orderInfo.get("payDeadline"), "详情读取同一截止时间");

        // 改门店配置（5→30 分钟）只影响之后新建的订单
        shopPolicy.save(new JxcShopPolicy.Operating(savedPolicy.openTime(), savedPolicy.closeTime(),
                savedPolicy.paused(), 30));
        int cart2 = addCartFor(userA, 1);
        Map<String, Object> second = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o1b", cart2)));
        int order2 = ((Number) second.get("orderId")).intValue();
        assertEquals(iso(LocalDateTime.of(2026, 11, 3, 10, 30)), second.get("payExpiresAt"), "新订单用新政策 30 分钟");
        LocalDateTime stored1 = jdbcTemplate.queryForObject(
                "select pay_deadline from litemall_order where id = ?", LocalDateTime.class, orderId);
        assertEquals(LocalDateTime.of(2026, 11, 3, 10, 5), stored1,
                "改配置后老订单的截止时间保持不变");
        // 老订单的关单判断仍按自己固化的 10:05：10:04 未到期不关，与新配置无关
        assertEquals(0, payService.closeExpiredOrders(fixedClock(BASE.plusMinutes(4))),
                "改配置不能改变老订单的到期判断");
        assertEquals(101, statusOf(orderId).intValue(), "老订单保持待付款");
    }

    // ------------------------------------------------- 2. 意图与幂等确认

    @Test
    public void o2_intentAmountFromServerSnapshotAndConfirmIdempotent() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 2);

        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o2", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();

        Map<String, Object> intent = ok(payService.createIntent(userA, orderId));
        String paySn = (String) intent.get("paySn");
        assertNotNull(paySn);
        assertEquals(2000, ((Number) intent.get("amountFen")).intValue(),
                "金额必须取服务端快照（购物车缓存价被忽略），20.00 元 = 2000 分");
        assertEquals("WAIT_PAY", intent.get("status"));

        // 重复意图：同一 paySn，不产生新行
        Map<String, Object> intent2 = ok(payService.createIntent(userA, orderId));
        assertEquals(paySn, intent2.get("paySn"), "重复发起返回同一意图");
        Integer waitPayRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where order_id = ?", Integer.class, orderId);
        assertEquals(1, waitPayRows.intValue(), "只允许一个有效意图");

        Integer stockBefore = stockOf(productId);

        Map<String, Object> paid = ok(payService.confirmMock(userA, paySn, "req-" + RUN_ID + "-1"));
        assertEquals("SUCCESS", paid.get("status"));
        assertEquals(2000, ((Number) paid.get("amountFen")).intValue());

        // 重复确认：同一响应，无新变更
        Map<String, Object> paidAgain = ok(payService.confirmMock(userA, paySn, "req-" + RUN_ID + "-2"));
        assertEquals(paid.get("paidAt"), paidAgain.get("paidAt"), "重复确认返回同一 paidAt");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where order_id = ?", Integer.class, orderId).intValue());
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where order_id = ? and status = 'SUCCESS'",
                Integer.class, orderId).intValue());

        // 订单状态与数据库证据
        assertEquals(201, statusOf(orderId).intValue(), "付款确认后订单应为 201 已付款");
        Map<String, Object> cancel = asMap(cancelService.customerCancel(
                userA, orderId, "cancel-" + RUN_ID, "用户取消", true));
        assertTrue(((Number) cancel.get("errno")).intValue() != 0,
                "待付款页的取消不能转成已付款订单的退款申请");
        assertEquals(201, statusOf(orderId).intValue());
        Integer payTimeSet = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where id = ? and pay_time is not null",
                Integer.class, orderId);
        assertEquals(1, payTimeSet.intValue());
        assertEquals(stockBefore, stockOf(productId), "付款不改变库存");
    }

    // ------------------------------------------------- 3. 超时关单只释放一次

    @Test
    public void o3_expiredOrderClosedOnceStockRestoredOnce() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 3);

        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o3", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        assertEquals(97, stockOf(productId).intValue(), "下单占用库存 100-3=97");

        // 时钟推到截止之后（10:20 > 10:15）
        payService.setClock(fixedClock(BASE.plusMinutes(20)));
        assertEquals(1, payService.closeExpiredOrders(), "到期未付款单应被关闭");
        assertEquals(103, statusOf(orderId).intValue(), "超时关单后订单应为 103");
        assertEquals(100, stockOf(productId).intValue(), "库存应恢复到 100");
        assertEquals("CLOSED", jdbcTemplate.queryForObject(
                "select status from jxc_payment where pay_sn = ?", String.class, paySn),
                "未确认支付意图应作废");
        Integer cartsLeft = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where id = ? and deleted = 0", Integer.class, cartId);
        assertEquals(0, cartsLeft.intValue(), "关单不恢复购物车（下单时已逻辑清除）");

        // 重复执行：不再关单、不再释放库存
        assertEquals(0, payService.closeExpiredOrders(), "重复关单必须为 0");
        assertEquals(100, stockOf(productId).intValue(), "库存不能二次释放");
        assertEquals(103, statusOf(orderId).intValue());
    }

    // ------------------------------------------------- 4. 付款与关单并发互斥

    @Test
    public void o4_confirmAndCloseConcurrentOnlyOneWins() throws Exception {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);

        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o4", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        Integer stockAfterSubmit = stockOf(productId);

        // 确认线程时钟 = 截止时刻（可付）；关单线程时钟 = 截止后 1 秒（可关）。
        // 两个 CAS 条件同时成立，真正竞争同一订单行。
        payService.setClock(fixedClock(BASE.plusMinutes(15)));
        LocalDateTime closeNow = BASE.plusMinutes(15).plusSeconds(1);
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        Future<Object> confirmResult = pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return payService.confirmMock(userA, paySn, "req-" + RUN_ID + "-race");
        });
        Future<Integer> closeResult = pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            // 走 worker 同款链路（关单线程时钟推后 1 秒，构造真实 CAS 竞争）
            return payService.closeExpiredOrders(fixedClock(closeNow));
        });

        Object confirmResp = confirmResult.get(30, TimeUnit.SECONDS);
        Integer closeCount = closeResult.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        System.out.println("[O4] confirm响应=" + confirmResp + " 关单数=" + closeCount);
        // closeCount>0 即关单线程在竞争中获胜（本用例只有一张订单）
        int closeRows = closeCount > 0 ? 1 : 0;

        Short finalStatus = jdbcTemplate.queryForObject(
                "select order_status from litemall_order where id = ?", Short.class, orderId);
        Integer paidRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where pay_sn = ? and status = 'SUCCESS'",
                Integer.class, paySn);
        Integer stockFinal = stockOf(productId);

        if (closeRows == 1) {
            // 关单赢：确认必须失败，库存恰好恢复一次，支付意图作废
            assertEquals(103, finalStatus.intValue(), "关单赢时订单应为 103");
            assertEquals(9022, errno(asMap(confirmResp)), "关单赢时确认必须被拒绝");
            assertEquals(0, paidRows.intValue(), "关单赢时支付不能是 SUCCESS");
            assertEquals(stockAfterSubmit.intValue() + 1, stockFinal.intValue(),
                    "库存恰好恢复一次（占用 1 件）");
        } else {
            // 确认赢：关单 CAS 影响为 0，库存不恢复
            assertEquals(0, closeRows, "确认赢时关单 CAS 必须影响 0 行");
            assertEquals(201, finalStatus.intValue(), "确认赢时订单应为 201");
            assertEquals(0, errno(asMap(confirmResp)), "确认赢时确认应成功");
            assertEquals(1, paidRows.intValue(), "支付回执 SUCCESS");
            assertEquals(stockAfterSubmit, stockFinal, "已付款订单不得被超时任务释放库存");
        }
        // 无论哪方赢，支付行只能有一条且状态唯一
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where pay_sn = ?", Integer.class, paySn).intValue());
    }

    // ------------------------------------------------- 5. 越权 / 已关单 / 闭店 / 超期意图

    @Test
    public void o5_foreignOrderCannotPay() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o5", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();

        Map<String, Object> resp = asMap(payService.createIntent(userB, orderId));
        assertEquals(721, errno(resp), "越权发起支付意图必须拒绝");
        Integer payRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where order_id = ?", Integer.class, orderId);
        assertEquals(0, payRows.intValue(), "越权请求不产生支付意图");

        Map<String, Object> confirmResp = asMap(payService.confirmMock(userB, "PAY-fake", "req-x"));
        assertTrue(errno(confirmResp) != 0, "伪造 paySn 不能确认成功");
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_payment where user_id = ?", Integer.class, userB).intValue());
    }

    @Test
    public void o6_closedOrderCannotPay() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o6", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");

        payService.setClock(fixedClock(BASE.plusMinutes(20)));
        assertEquals(1, payService.closeExpiredOrders());

        Map<String, Object> intentResp = asMap(payService.createIntent(userA, orderId));
        assertEquals(9022, errno(intentResp), "已关单订单不能再次发起支付意图");
        Map<String, Object> confirmResp = asMap(payService.confirmMock(userA, paySn, "req-late"));
        assertEquals(9022, errno(confirmResp), "已关单订单的支付确认必须拒绝");
        assertEquals(100, stockOf(productId).intValue(), "关单释放库存后不能再被付款占用");
    }

    @Test
    public void o7_paySucceedsOutsideOperatingHours() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        // 默认营业时间 09:30-18:00，10:00 正常下单
        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o7", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");

        // 模拟"下单后闭店"：把开门时间推迟到 10:30，10:10 落在闭店时段但在付款期限内
        shopPolicy.save(new JxcShopPolicy.Operating(LocalDateTime.of(2026, 11, 3, 10, 30).toLocalTime(),
                savedPolicy.closeTime(), savedPolicy.paused(), savedPolicy.payMinutes()));
        payService.setClock(fixedClock(BASE.plusMinutes(10)));
        Map<String, Object> paid = ok(payService.confirmMock(userA, paySn, "req-closed-hours"));
        assertEquals("SUCCESS", paid.get("status"));
        assertEquals(201, statusOf(orderId).intValue(), "闭店时段内付款期限内付款应成功");
    }

    @Test
    public void o8_intentRejectedAfterDeadlineBeforeWorkerRuns() {
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA,
                body("k-" + RUN_ID + "-o8", cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();

        // 超过截止时间但 worker 还没跑：不能新发起支付
        payService.setClock(fixedClock(BASE.plusMinutes(16)));
        Map<String, Object> resp = asMap(payService.createIntent(userA, orderId));
        assertEquals(9022, errno(resp), "超期订单不能新发起支付意图");
        assertEquals(101, statusOf(orderId).intValue(), "worker 未运行前订单保持 101");
        assertEquals(99, stockOf(productId).intValue(), "未关单前库存保持占用");
    }

    // ------------------------------------------------- 工具

    @Autowired
    private org.linlinjava.litemall.wx.service.WxOrderService wxOrderService;

    private static Clock fixedClock(LocalDateTime time) {
        return Clock.fixed(time.atZone(ZONE).toInstant(), ZONE);
    }

    /** 与服务端同一格式化器构造期望值，避免对 ISO 输出细节的猜测。 */
    private static String iso(LocalDateTime time) {
        return time.atOffset(java.time.ZoneOffset.of("+08:00"))
                .format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private Short statusOf(int orderId) {
        return jdbcTemplate.queryForObject(
                "select order_status from litemall_order where id = ?", Short.class, orderId);
    }

    private Integer stockOf(int pid) {
        return jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, pid);
    }

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "O2验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, now(), now(), 0)",
                "O2收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "O2-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "O2验证商品" + RUN_ID, PRICE);
        goodsId = jdbcTemplate.queryForObject("select id from litemall_goods where goods_sn = ?", Integer.class, sn);
        jdbcTemplate.update("insert into litemall_goods_product (goods_id, specifications, price, number, url, " +
                "deleted, add_time, update_time) values (?, ?, ?, ?, '', 0, now(), now())",
                goodsId, "[\"1份\"]", PRICE, stock);
        productId = jdbcTemplate.queryForObject(
                "select id from litemall_goods_product where goods_id = ?", Integer.class, goodsId);
    }

    private int addCartFor(int uid, int number) {
        jdbcTemplate.update("insert into litemall_cart (user_id, goods_id, goods_sn, goods_name, product_id, price, " +
                "number, specifications, checked, pic_url, add_time, update_time, deleted) " +
                "values (?, ?, ?, ?, ?, ?, ?, ?, 1, '', now(), now(), 0)",
                uid, goodsId, "O2-夹具", "O2验证商品", productId, new BigDecimal("1.00"), number, "[\"1份\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private String body(String key, int cartId) {
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\"}";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    private static Map<String, Object> ok(Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(0, errno(map), "期望成功，实际响应 " + map);
        return asMap(map.get("data"));
    }

    private static int errno(Map<String, Object> map) {
        return ((Number) map.get("errno")).intValue();
    }
}
