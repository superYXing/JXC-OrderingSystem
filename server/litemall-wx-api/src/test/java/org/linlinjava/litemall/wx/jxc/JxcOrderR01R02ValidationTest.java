package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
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
 * R01～R03 独立复现验证（2026-11-03 自取下单测试）。
 *
 * 断言的是契约要求的正确行为；当前若失败，失败消息里的"实际"即为缺陷现场数据。
 * 并发用例用 CyclicBarrier 保证两个请求真正重叠，并打印各线程起止时间作为重叠证据。
 * 只连本地隔离库 127.0.0.1:13306，夹具按 runId 前缀清理，不触碰演示商品数据。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcOrderR01R02ValidationTest {

    private static final String RUN_ID = "r1" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE = new BigDecimal("10.00");

    @Autowired
    private JxcOrderSubmitService submitService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userA;
    private int userB;
    private int addressA;
    private int addressB;
    private int goodsId;
    private int productId;

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        submitService.setClock(Clock.fixed(Instant.parse("2026-11-03T10:00:00+08:00"), ZONE));
        userA = createUser("A");
        addressA = createAddressFor(userA);
        userB = createUser("B");
        addressB = createAddressFor(userB);
    }

    @AfterEach
    public void cleanUp() {
        int[] users = {userA, userB};
        for (int uid : users) {
            if (uid == 0) {
                continue;
            }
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

    // ---------------------------------------------------------- R01 并发幂等

    @Test
    public void r01a_concurrentSameSubmitKeyMustProduceSingleOrder() throws Exception {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 2);

        String key = "k-" + RUN_ID + "-r01a";
        String body = body(userA, key, cartId);

        List<CallResult> results = runConcurrently(2,
                () -> submitService.submit(userA, body),
                () -> submitService.submit(userA, body));

        for (int i = 0; i < results.size(); i++) {
            System.out.println("[R01a] 线程" + i + " 响应=" + results.get(i).response
                    + " 开始=" + results.get(i).startMs + " 结束=" + results.get(i).endMs);
        }
        dumpState("R01a");

        // 契约：同一用户 + 同一 submitKey 并发提交，只允许一张订单、一次扣库
        Integer orders = orderCount(userA);
        Integer lines = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order_goods where order_id in (select id from litemall_order where user_id = ?)",
                Integer.class, userA);
        Integer submitRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, userA);
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);

        assertEquals(1, orders.intValue(), "并发同键必须只产生一张订单");
        assertEquals(1, lines.intValue(), "订单行只能有一条");
        assertEquals(1, submitRows.intValue(), "幂等记录只能有一条");
        assertEquals(98, stock.intValue(), "库存 100 只能被扣一次（100-2=98）");

        // 补查（2026-11-03 CURRENT 要求）：并发同键双方都必须成功且返回同一张订单
        Map<String, Object> resp0 = asMap(results.get(0).response);
        Map<String, Object> resp1 = asMap(results.get(1).response);
        assertEquals(0, errno(resp0), "并发同键：请求0 应成功，实际 " + resp0);
        assertEquals(0, errno(resp1), "并发同键：请求1 应成功，实际 " + resp1);
        assertEquals(((Number) asMap(resp0.get("data")).get("orderId")).intValue(),
                ((Number) asMap(resp1.get("data")).get("orderId")).intValue(),
                "并发同键双方必须返回同一订单号");
    }

    @Test
    public void r01b_sameKeyDifferentContentIsRejected() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        String key = "k-" + RUN_ID + "-r01b";
        Map<String, Object> first = ok(submitService.submit(userA, body(userA, key, cartId)));

        int another = addCartFor(userA, 3);
        Map<String, Object> second = asMap(submitService.submit(userA, body(userA, key, another)));
        System.out.println("[R01b] 首单=" + first + " 同键换内容响应=" + second);

        assertEquals(9020, errno(second), "同键换内容必须返回 9020");
        assertEquals(1, orderCount(userA).intValue(), "同键换内容被拒后不应产生第二张订单");
    }

    @Test
    public void r01c_retryAfterSuccessWithSameKeyReturnsOriginalOrder() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 2);
        String key = "k-" + RUN_ID + "-r01c";

        Map<String, Object> first = ok(submitService.submit(userA, body(userA, key, cartId)));
        Map<String, Object> retry = ok(submitService.submit(userA, body(userA, key, cartId)));

        System.out.println("[R01c] 首次=" + first + " 原键重试=" + retry);
        assertEquals(first.get("orderId"), retry.get("orderId"), "原键重试必须返回原单");
        assertEquals(1, orderCount(userA).intValue(), "重试不产生新订单");
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);
        assertEquals(98, stock.intValue(), "重试不重复扣库（100-2=98）");
    }

    // ---------------------------------------------------------- R02 库存竞争与回滚

    @Test
    public void r02a_twoUsersRaceLastStockOnlyOneOrderSucceeds() throws Exception {
        createGoodsAndSku(1);
        int cartA = addCartFor(userA, 1);
        int cartB = addCartFor(userB, 1);

        List<CallResult> results = runConcurrently(2,
                () -> submitService.submit(userA, body(userA, "k-" + RUN_ID + "-r02a-a", cartA)),
                () -> submitService.submit(userB, body(userB, "k-" + RUN_ID + "-r02a-b", cartB)));

        for (int i = 0; i < results.size(); i++) {
            System.out.println("[R02a] 线程" + i + " 响应=" + results.get(i).response
                    + " 开始=" + results.get(i).startMs + " 结束=" + results.get(i).endMs);
        }
        dumpState("R02a");

        Integer ordersAll = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id in (?, ?)", Integer.class, userA, userB);
        Integer linesAll = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order_goods where order_id in (select id from litemall_order where user_id in (?, ?))",
                Integer.class, userA, userB);
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);
        Integer loserCarts = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id in (?, ?) and deleted = 0",
                Integer.class, userA, userB);

        assertEquals(1, ordersAll.intValue(), "最后一件库存最多一人成功，只留一张订单");
        assertEquals(1, linesAll.intValue(), "订单行只有一条");
        assertEquals(0, stock.intValue(), "库存正好扣到 0，不超卖");
        assertEquals(1, loserCarts.intValue(), "失败方的购物车应保留");
    }

    @Test
    public void r02b_duplicateCartIdMustNotLeavePartialOrder() {
        createGoodsAndSku(1);
        int cartId = addCartFor(userA, 1);
        String body = "{\"submitKey\":\"k-" + RUN_ID + "-r02b\",\"mode\":\"pickup\","
                + "\"cartIds\":[" + cartId + "," + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\"}";

        Map<String, Object> resp = asMap(submitService.submit(userA, body));
        System.out.println("[R02b] 重复cartId响应=" + resp);
        dumpState("R02b");

        Integer orders = orderCount(userA);
        Integer lines = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order_goods where order_id in (select id from litemall_order where user_id = ?)",
                Integer.class, userA);
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);
        Integer submitRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, userA);

        assertEquals(0, orders.intValue(), "重复 cartId 应被拒绝，不能留下订单");
        assertEquals(0, lines.intValue(), "不能留下重复订单行");
        assertEquals(1, stock.intValue(), "库存不应被扣减");
        assertEquals(0, submitRows.intValue(), "失败请求不应登记幂等记录");
    }

    @Test
    public void r02c_sameSkuTwoCartsOverStockMustRollBackCompletely() {
        createGoodsAndSku(1);
        int cartA = addCartFor(userA, 1);
        int cartB2 = addCartFor(userA, 1);
        String body = "{\"submitKey\":\"k-" + RUN_ID + "-r02c\",\"mode\":\"pickup\","
                + "\"cartIds\":[" + cartA + "," + cartB2 + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\"}";

        Map<String, Object> resp = asMap(submitService.submit(userA, body));
        System.out.println("[R02c] 同SKU超库存响应=" + resp);
        dumpState("R02c");

        Integer orders = orderCount(userA);
        Integer lines = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order_goods where order_id in (select id from litemall_order where user_id = ?)",
                Integer.class, userA);
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);
        Integer cartsLeft = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id = ? and deleted = 0", Integer.class, userA);

        assertEquals(0, orders.intValue(), "扣库失败的请求不能留下半成品订单");
        assertEquals(0, lines.intValue(), "失败请求的订单行应整体回滚");
        assertEquals(1, stock.intValue(), "失败请求不应扣库存");
        assertEquals(2, cartsLeft.intValue(), "失败请求的购物车应保留");
    }

    // ---------------------------------------------------------- R03 新链路归属校验（服务层）

    @Test
    public void r03_newPathRejectsForeignCartId() {
        createGoodsAndSku(100);
        int cartB = addCartFor(userB, 1);

        Map<String, Object> resp = asMap(submitService.submit(userA,
                body(userA, "k-" + RUN_ID + "-r03", cartB)));
        System.out.println("[R03] A 提交 B 的 cartId 响应=" + resp);

        assertEquals(402, errno(resp), "新链路必须拒绝他人购物车（购物车为空按参数错误拒绝）");
        assertEquals(0, orderCount(userA).intValue(), "不应产生订单");
        Integer bCartLeft = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where id = ? and deleted = 0", Integer.class, cartB);
        assertEquals(1, bCartLeft.intValue(), "B 的购物车不应被动");
        Integer stock = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, productId);
        assertEquals(100, stock.intValue(), "库存不应被扣减");
    }

    // ---------------------------------------------------------- 并发执行器

    private interface Call {
        Object invoke();
    }

    private static class CallResult {
        Object response;
        long startMs;
        long endMs;
    }

    /** barrier 保证两个请求同时起跑；打印起止时间作为请求重叠证据。 */
    private List<CallResult> runConcurrently(int n, Call... calls) throws Exception {
        assertEquals(n, calls.length);
        CyclicBarrier barrier = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<Future<CallResult>> futures = new ArrayList<>();
        for (Call call : calls) {
            futures.add(pool.submit(() -> {
                CallResult r = new CallResult();
                barrier.await(10, TimeUnit.SECONDS);
                r.startMs = System.currentTimeMillis();
                r.response = call.invoke();
                r.endMs = System.currentTimeMillis();
                return r;
            }));
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS), "并发请求应在 60 秒内结束");
        List<CallResult> results = new ArrayList<>();
        for (Future<CallResult> f : futures) {
            results.add(f.get());
        }
        return results;
    }

    private void dumpState(String tag) {
        try {
            Map<String, Object> state = jdbcTemplate.queryForMap(
                    "select (select count(*) from litemall_order where user_id in (?, ?)) as orders, "
                            + "(select count(*) from litemall_order_goods g join litemall_order o on g.order_id = o.id where o.user_id in (?, ?)) as order_lines, "
                            + "(select count(*) from jxc_order_submit where user_id in (?, ?)) as submit_rows, "
                            + "(select number from litemall_goods_product where id = ?) as stock",
                    userA, userB, userA, userB, userA, userB, productId);
            System.out.println("[" + tag + "] 库存与订单状态: " + state);
        } catch (Exception e) {
            System.out.println("[" + tag + "] 状态读取失败: " + e.getMessage());
        }
    }

    // ---------------------------------------------------------- 夹具与断言工具

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "R验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, now(), now(), 0)",
                "验证收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "R1-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "R验证商品" + RUN_ID, PRICE);
        goodsId = jdbcTemplate.queryForObject("select id from litemall_goods where goods_sn = ?", Integer.class, sn);
        jdbcTemplate.update("insert into litemall_goods_product (goods_id, specifications, price, number, url, " +
                "deleted, add_time, update_time) values (?, ?, ?, ?, '', 0, now(), now())",
                goodsId, "[\"1个\"]", PRICE, stock);
        productId = jdbcTemplate.queryForObject(
                "select id from litemall_goods_product where goods_id = ?", Integer.class, goodsId);
    }

    private int addCartFor(int uid, int number) {
        jdbcTemplate.update("insert into litemall_cart (user_id, goods_id, goods_sn, goods_name, product_id, price, " +
                "number, specifications, checked, pic_url, add_time, update_time, deleted) " +
                "values (?, ?, ?, ?, ?, ?, ?, ?, 1, '', now(), now(), 0)",
                uid, goodsId, "R1-夹具", "R验证商品", productId, PRICE, number, "[\"1个\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private String body(int uid, String key, int cartId) {
        int addr = uid == userA ? addressA : addressB;
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addr + ",\"contactPhone\":\"13800000000\"}";
    }

    private Integer orderCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, uid);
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
