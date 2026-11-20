package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcPickupNoticeService;
import org.linlinjava.litemall.core.jxc.jobs.OutboxWorker;
import org.linlinjava.litemall.core.jxc.notify.MockNotifyGateway;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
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
 * 「可以取餐」一次性订阅提醒本地验收（2026-11-03 切片，V009）。
 *
 * 覆盖：本人已付款未备好自取单登记与幂等、登记与首次 READY 的并发唯一任务、
 * 重复备好、跨账号拒绝、非自取/未付款拒绝、备好先完成不补发、
 * 退款取消后不发送、已取餐后 worker 跳过、发送失败与结果未知不影响备餐取餐。
 * 只连本地隔离库 127.0.0.1:13306；Mock 通知网关，不产生真实微信订阅消息。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=true",
        "jxc.refund.mock-enabled=true",
        "jxc.pay.expiry-worker=false",
        "jxc.outbox-worker=false",
        "jxc.notify.mock-enabled=true",
        "jxc.notify.template-id=TMPL-TEST-PICKUP"
})
public class JxcPickupNoticeIntegrationTest {

    private static final String RUN_ID = "pn" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE = new BigDecimal("10.00");
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 3, 10, 0);

    @Autowired
    private JxcOrderSubmitService submitService;
    @Autowired
    private JxcPayService payService;
    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @Autowired
    private JxcOrderCancelService cancelService;
    @Autowired
    private JxcPickupNoticeService noticeService;
    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;
    @Autowired
    private org.linlinjava.litemall.core.jxc.print.PrintGateway printGateway;
    @Autowired
    private MockNotifyGateway notifyGateway;
    @Autowired
    private org.linlinjava.litemall.db.service.LitemallOrderService orderService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private OutboxWorker outboxWorker;
    private int userA;
    private int userB;
    private int addressA;
    private int goodsId;
    private int productId;

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        // worker 在测试属性里被禁用（避免后台调度干扰），这里手动构造一个供直接调用
        outboxWorker = new OutboxWorker();
        ReflectionTestUtils.setField(outboxWorker, "outboxTaskMapper", outboxTaskMapper);
        ReflectionTestUtils.setField(outboxWorker, "printGateway", printGateway);
        ReflectionTestUtils.setField(outboxWorker, "notifyGateway", notifyGateway);
        ReflectionTestUtils.setField(outboxWorker, "orderService", orderService);
        ReflectionTestUtils.setField(outboxWorker, "fulfillmentMapper", fulfillmentMapper);
        // 手动构造的 worker 不走 @Value 装配，模板 ID 必须显式注入，否则 NOTIFY 一律 SKIPPED
        ReflectionTestUtils.setField(outboxWorker, "notifyTemplateId", "TMPL-TEST-PICKUP");
        ReflectionTestUtils.setField(notifyGateway, "behavior", "ok");
        userA = createUser("A");
        addressA = createAddressFor(userA);
        userB = createUser("B");
    }

    @AfterEach
    public void cleanUp() {
        int[] users = {userA, userB};
        for (int uid : users) {
            if (uid == 0) {
                continue;
            }
            runQuietly("delete from jxc_pickup_notice where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_outbox_task where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_order_fulfillment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_refund_record where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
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

    // ------------------------------------------------- 1. 登记

    @Test
    public void n1_subscribeRecordsIdentityFromServerAndIsIdempotent() {
        int orderId = acceptedOrderId("n1");

        Map<String, Object> first = ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-s1"));
        assertEquals(Boolean.TRUE, first.get("subscribed"));
        assertEquals(Boolean.FALSE, first.get("duplicate"));
        assertEquals("ACCEPTED", first.get("pickupState"));
        assertEquals(Boolean.TRUE, first.get("notifyEnabled"), "模板与 Mock 网关齐备时应可发送");

        // 收件身份与模板都来自服务端（用户记录 + 受信配置），客户端不提交
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select user_id, open_id, template_id from jxc_pickup_notice where order_id = ?", orderId);
        assertEquals(userA, ((Number) row.get("user_id")).intValue());
        assertEquals("mock-openid-A", row.get("open_id"));
        assertEquals("TMPL-TEST-PICKUP", row.get("template_id"));

        // 重复登记返回原结果，不产生第二行
        Map<String, Object> again = ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-s2"));
        assertEquals(Boolean.TRUE, again.get("subscribed"));
        assertEquals(Boolean.TRUE, again.get("duplicate"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_pickup_notice where order_id = ?", Integer.class, orderId).intValue());
    }

    @Test
    public void n2_firstReadyRegistersSingleNotifyTask() {
        int orderId = acceptedOrderId("n2");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n2s"));

        String orderSn = jdbcTemplate.queryForObject(
                "select order_sn from litemall_order where id = ?", String.class, orderId);
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n2r"));

        Integer tasks = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'",
                Integer.class, orderId);
        assertEquals(1, tasks.intValue(), "首次备好只登记一条通知任务");

        Map<String, Object> task = jdbcTemplate.queryForMap(
                "select payload, status from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'", orderId);
        assertEquals("PENDING", task.get("status"));
        String payload = (String) task.get("payload");
        assertTrue(payload.contains("orderSn=" + orderSn), "payload 必须带订单号");
        assertTrue(payload.contains("openId=mock-openid-A"), "payload 必须带服务端取得的收件身份");

        // 重复备好（幂等重放）不得新增任务
        ok(fulfillmentService.ready(orderId, 1, "admin:admin123", "req-" + RUN_ID + "-n2r2"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'",
                Integer.class, orderId).intValue());
    }

    @Test
    public void n3_concurrentSubscribeAndReadyYieldConsistentResult() throws Exception {
        int orderId = acceptedOrderId("n3");
        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Object> subscribe = pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-c1");
        });
        Future<Object> ready = pool.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-c2");
        });
        Map<String, Object> subscribeResp = asMap(subscribe.get(30, TimeUnit.SECONDS));
        Map<String, Object> readyResp = asMap(ready.get(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        Integer notices = jdbcTemplate.queryForObject(
                "select count(*) from jxc_pickup_notice where order_id = ?", Integer.class, orderId);
        Integer tasks = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'",
                Integer.class, orderId);
        assertEquals("READY", stateOf(orderId), "备好必须成功");
        // 并发两种合法结局：登记先提交 → 1 条登记；备好先提交 → 登记看到 READY 不登记（0 条）。
        // 下方 if/else 分别断言两种结局的任务数，这里只约束"至多一条"。
        assertTrue(notices == 0 || notices == 1, "并发下至多一条登记，实际 " + notices);
        // 登记先提交 → 任务恰一条；备好先提交 → 登记看到 READY 不建任务
        if (notices.intValue() == 1) {
            Map<String, Object> data = ok(subscribeResp);
            if (Boolean.TRUE.equals(data.get("subscribed"))) {
                assertEquals(1, tasks.intValue(), "已登记就必须有且只有一条任务");
            } else {
                assertEquals(0, tasks.intValue(), "备好先完成的登记不建任务");
                assertEquals("READY", data.get("pickupState"));
            }
        }
        assertEquals(0, errno(readyResp), "备好在并发下仍应成功");
    }

    // ------------------------------------------------- 2. 拒绝路径

    @Test
    public void n4_foreignUserCannotSubscribe() {
        int orderId = acceptedOrderId("n4");
        assertEquals(721, errno(asMap(noticeService.subscribe(userB, orderId, "req-" + RUN_ID + "-x1"))));
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_pickup_notice where order_id = ?", Integer.class, orderId).intValue());
    }

    @Test
    public void n5_onlyPaidPickupOrdersCanBeSubscribed() {
        // 未付款订单
        createGoodsAndSku(50);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA, body("k-" + RUN_ID + "-n5a", cartId)));
        int unpaidOrderId = ((Number) order.get("orderId")).intValue();
        assertEquals(9022, errno(asMap(noticeService.subscribe(userA, unpaidOrderId, "req-" + RUN_ID + "-n5u"))));

        // 非自取（把履约模式改为 DELIVERY 模拟配送单）
        int orderId = acceptedOrderId("n5b");
        jdbcTemplate.update("update jxc_order_fulfillment set mode = 'DELIVERY' where order_id = ?", orderId);
        assertEquals(9022, errno(asMap(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n5d"))));
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_pickup_notice where order_id = ?", Integer.class, orderId).intValue());
    }

    @Test
    public void n6_subscribeAfterReadyReturnsStateWithoutTask() {
        int orderId = acceptedOrderId("n6");
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n6r"));

        Map<String, Object> resp = ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n6s"));
        assertEquals(Boolean.FALSE, resp.get("subscribed"), "备好先完成：不登记不补发");
        assertEquals("READY", resp.get("pickupState"), "客户端应刷新看到可取餐");
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'",
                Integer.class, orderId).intValue());
    }

    // ------------------------------------------------- 3. 发送

    @Test
    public void n7_workerSendsMockNoticeExactlyOnce() {
        int orderId = acceptedOrderId("n7");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n7s"));
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n7r"));

        assertTrue(outboxWorker.processOnce() >= 1, "worker 应处理通知任务（可能连同打印任务）");
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "select status, result_note from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'", orderId);
        assertEquals("DONE", task.get("status"));
        assertEquals("MOCK_NOTIFIED", task.get("result_note"), "Mock 结果必须标注 MOCK，不得记为真实送达");

        // 打印任务（若有）与通知任务互不影响：worker 按类型分发
        Integer printPending = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type like 'PRINT%' and status = 'PENDING'",
                Integer.class, orderId);
        if (printPending.intValue() > 0) {
            outboxWorker.processOnce();
            assertEquals(0, jdbcTemplate.queryForObject(
                    "select count(*) from jxc_outbox_task where order_id = ? and task_type like 'PRINT%' and status = 'PENDING'",
                    Integer.class, orderId).intValue());
        }
    }

    @Test
    public void n8_unknownResultIsRetainedNotRetried() {
        int orderId = acceptedOrderId("n8");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n8s"));
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n8r"));
        ReflectionTestUtils.setField(notifyGateway, "behavior", "unknown");

        assertTrue(outboxWorker.processOnce() >= 1);
        Integer taskId = jdbcTemplate.queryForObject(
                "select id from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'", Integer.class, orderId);
        assertEquals("UNKNOWN", jdbcTemplate.queryForObject(
                "select status from jxc_outbox_task where id = ?", String.class, taskId),
                "结果未知必须保留 UNKNOWN 供排查");

        // 不盲目重发：再跑 worker 不会重置或重发该任务
        int processedAgain = outboxWorker.processOnce();
        assertEquals("UNKNOWN", jdbcTemplate.queryForObject(
                "select status from jxc_outbox_task where id = ?", String.class, taskId));
        assertTrue(processedAgain == 0 || countPending(orderId) == 0);
    }

    @Test
    public void n9_sendFailureDoesNotBlockPickup() {
        int orderId = acceptedOrderId("n9");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n9s"));
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n9r"));
        ReflectionTestUtils.setField(notifyGateway, "behavior", "failed");

        assertTrue(outboxWorker.processOnce() >= 1);
        Integer taskId = jdbcTemplate.queryForObject(
                "select id from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'", Integer.class, orderId);
        assertEquals("FAILED", jdbcTemplate.queryForObject(
                "select status from jxc_outbox_task where id = ?", String.class, taskId));

        // 通知失败不影响顾客取餐：READY → PICKED_UP / 401 照常
        Map<String, Object> done = ok(fulfillmentService.completePickup(orderId, "customer:" + userA, true));
        assertEquals("PICKED_UP", done.get("state"));
        assertEquals(401, statusOf(orderId).intValue());
    }

    @Test
    public void n10_cancelledOrderNeverSends() {
        int orderId = acceptedOrderId("n10");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n10s"));
        assertEquals("REVIEW_PENDING", ok(cancelService.customerCancel(userA, orderId,
                "req-" + RUN_ID + "-n10c", "用户取消")).get("action"));
        ok(cancelService.adminRefundReview(orderId, true, "admin:test", "req-" + RUN_ID + "-n10a"));
        assertEquals(203, statusOf(orderId).intValue());

        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'",
                Integer.class, orderId).intValue(), "退款取消的订单不得再建通知任务");
        // 备好也不应再被允许
        assertEquals(9022, errno(asMap(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n10r"))));
    }

    @Test
    public void n11_pickedUpOrderIsSkippedByWorker() {
        int orderId = acceptedOrderId("n11");
        ok(noticeService.subscribe(userA, orderId, "req-" + RUN_ID + "-n11s"));
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-n11r"));
        ok(fulfillmentService.completePickup(orderId, "customer:" + userA, true));

        assertTrue(outboxWorker.processOnce() >= 1);
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "select status, result_note from jxc_outbox_task where order_id = ? and task_type = 'NOTIFY:PICKUP'", orderId);
        assertEquals("DONE", task.get("status"));
        String note = String.valueOf(task.get("result_note"));
        assertTrue(note.startsWith("SKIPPED"), "已取餐后必须跳过发送，实际 " + note);
    }

    // ------------------------------------------------- 工具

    /** 下单、付款、接单（未备好），返回订单 id。 */
    private int acceptedOrderId(String tag) {
        int orderId = paidOrderId(tag);
        ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-" + tag + "-acc"));
        assertEquals("ACCEPTED", stateOf(orderId));
        return orderId;
    }

    /** 下单并模拟付款成功，返回订单 id。 */
    private int paidOrderId(String tag) {
        createGoodsAndSku(50);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA, body("k-" + RUN_ID + "-" + tag, cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        ok(payService.confirmMock(userA, paySn, "req-" + RUN_ID + "-" + tag + "-pay"));
        assertEquals(201, statusOf(orderId).intValue(), "夹具订单必须已付款");
        return orderId;
    }

    private int countPending(int orderId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and status = 'PENDING'",
                Integer.class, orderId);
    }

    private Short statusOf(int orderId) {
        return jdbcTemplate.queryForObject(
                "select order_status from litemall_order where id = ?", Short.class, orderId);
    }

    private String stateOf(int orderId) {
        return jdbcTemplate.queryForObject(
                "select state from jxc_order_fulfillment where order_id = ?", String.class, orderId);
    }

    private static Clock fixedClock(LocalDateTime time) {
        return Clock.fixed(time.atZone(ZONE).toInstant(), ZONE);
    }

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "weixin_openid, add_time, update_time) values (?, ?, ?, ?, 0, 0, ?, now(), now())",
                username, "PN验证" + suffix, "13800000000", "", "mock-openid-" + suffix);
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, now(), now(), 0)",
                "PN收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "PN-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '份', ?, 0, 0, now(), now())",
                sn, "PN验证商品" + RUN_ID, PRICE);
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
                uid, goodsId, "PN-夹具", "PN验证商品", productId, PRICE, number, "[\"1份\"]");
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
