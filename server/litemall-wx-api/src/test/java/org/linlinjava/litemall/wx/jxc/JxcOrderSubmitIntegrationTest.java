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
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * O1 下单提交集成测试：幂等、服务端计价、价格快照、库存占用、营业时间、必填校验。
 *
 * 只连本地隔离库；每个用例自建用户/地址/商品/SKU/购物车，结束时按前缀清理。
 */
@SpringBootTest(classes = Application.class, properties = {
        "jxc.store.haibin-enabled=true", "jxc.print.feie-enabled=false",
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcOrderSubmitIntegrationTest {

    private static final String RUN_ID = "o1" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE = new BigDecimal("22.00");

    @Autowired
    private JxcOrderSubmitService submitService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userId;
    private int addressId;
    private int goodsId;
    private int productId;

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url, "必须能读到数据源地址");
        assertTrue(url.contains("127.0.0.1:13306") || url.contains("jxc-mysql"),
                "只允许在本地隔离库上运行，实际为 " + url);
        // 营业时间内，避免用例受真实时间影响
        submitService.setClock(clockAt("2026-11-02T10:00:00"));
        createUserAndAddress();
        createGoodsAndSku(PRICE, 100);
    }

    @AfterEach
    public void cleanUp() {
        runQuietly("delete from litemall_order_goods where order_id in (select id from (select id from litemall_order where user_id = ?) t)", userId);
        runQuietly("delete from litemall_order where user_id = ?", userId);
        runQuietly("delete from jxc_order_submit where user_id = ?", userId);
        runQuietly("delete from litemall_cart where user_id = ?", userId);
        runQuietly("delete from litemall_address where user_id = ?", userId);
        runQuietly("delete from jxc_member_audit where user_id = ?", userId);
        runQuietly("delete from jxc_member_profile where user_id = ?", userId);
        runQuietly("delete from litemall_user where id = ?", userId);
        runQuietly("delete from litemall_goods_product where goods_id = ?", goodsId);
        runQuietly("delete from litemall_goods where id = ?", goodsId);
    }

    private void runQuietly(String sql, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
        } catch (Exception e) {
            // 清理失败不掩盖测试结论
        }
    }

    // ------------------------------------------------------------------ 1. 幂等

    @Test
    public void haibinPickupStoresBranchAndSameKeyCannotChangeIt() {
        int cartId = addCart(2);
        String original = body("k-" + RUN_ID + "-haibin", cartId);
        String branch = "{\"storeCode\":\"haibin\"," + original.substring(1);
        Map<String, Object> created = ok(submitService.submit(userId, branch));
        int orderId = ((Number) created.get("orderId")).intValue();
        assertEquals("haibin", jdbcTemplate.queryForObject(
                "select store_code from jxc_order_submit where order_id = ?", String.class, orderId));
        assertEquals(created.get("orderId"), ok(submitService.submit(userId, branch)).get("orderId"));
        assertErrno(9020, submitService.submit(userId, original));
    }

    @Test
    public void sameKeySameRequestReturnsSameOrder() {
        int cartId = addCart(2);

        String key = "k-" + RUN_ID + "-1";
        Map<String, Object> first = ok(submitService.submit(userId, body(key, cartId)));
        Map<String, Object> second = ok(submitService.submit(userId, body(key, cartId)));

        assertEquals(first.get("orderId"), second.get("orderId"), "同键同内容必须返回同一张单");
        assertEquals(first.get("orderSn"), second.get("orderSn"));
        Integer orders = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, userId);
        assertEquals(Integer.valueOf(1), orders, "重复提交只能产生一张订单");
    }

    @Test
    public void sameKeyDifferentCartIsRejected() {
        int cartId = addCart(1);
        String key = "k-" + RUN_ID + "-2";
        ok(submitService.submit(userId, body(key, cartId)));

        // 换一份购物车内容，复用同一个 submitKey
        int another = addCart(3);
        assertErrno(9020, submitService.submit(userId, body(key, another)));
    }

    // ------------------------------------------------------------------ 2. 库存

    @Test
    public void lastStockOnlyOneOrderSucceeds() {
        jdbcTemplate.update("update litemall_goods_product set number = 1 where id = ?", productId);
        int cartId = addCart(1);
        ok(submitService.submit(userId, body("k-" + RUN_ID + "-3a", cartId)));

        int otherUser = createSecondUser();
        int otherCart = addCartFor(otherUser, 1);
        try {
            assertErrno(9024, submitService.submit(otherUser, bodyFor(otherUser, "k-" + RUN_ID + "-3b", otherCart)));
            Integer stock = jdbcTemplate.queryForObject(
                    "select number from litemall_goods_product where id = ?", Integer.class, productId);
            assertEquals(Integer.valueOf(0), stock, "库存不能被扣成负数");
        } finally {
            runQuietly("delete from litemall_cart where user_id = ?", otherUser);
            runQuietly("delete from litemall_address where user_id = ?", otherUser);
            runQuietly("delete from litemall_user where id = ?", otherUser);
        }
    }

    // ------------------------------------------------------------------ 3. 价格快照

    @Test
    public void orderKeepsPriceSnapshotAfterSkuPriceChange() {
        int cartId = addCart(2);
        Map<String, Object> res = ok(submitService.submit(userId, body("k-" + RUN_ID + "-4", cartId)));
        int orderId = (int) res.get("orderId");

        // 改商品价格，历史订单不能跟着变
        jdbcTemplate.update("update litemall_goods_product set price = 30.00 where id = ?", productId);

        BigDecimal orderPrice = jdbcTemplate.queryForObject(
                "select goods_price from litemall_order where id = ?", BigDecimal.class, orderId);
        BigDecimal linePrice = jdbcTemplate.queryForObject(
                "select price from litemall_order_goods where order_id = ?", BigDecimal.class, orderId);
        BigDecimal listPrice = jdbcTemplate.queryForObject(
                "select list_price from litemall_order_goods where order_id = ?", BigDecimal.class, orderId);

        assertEquals(0, new BigDecimal("38.72").compareTo(orderPrice), "订单总额按提交时的会员价锁定");
        assertEquals(0, new BigDecimal("19.36").compareTo(linePrice), "订单行单价保持 19.36");
        assertEquals(0, PRICE.compareTo(listPrice), "普通价快照保持 22.00");

        // 新订单按新价
        int cartId2 = addCart(1);
        Map<String, Object> res2 = ok(submitService.submit(userId, body("k-" + RUN_ID + "-4b", cartId2)));
        BigDecimal newPrice = jdbcTemplate.queryForObject(
                "select goods_price from litemall_order where id = ?", BigDecimal.class, (int) res2.get("orderId"));
        assertEquals(0, new BigDecimal("26.40").compareTo(newPrice), "新订单按改后的会员价计价");
    }

    @Test
    public void memberOrderSnapshotsDiscount() {
        int cartId = addCart(2);
        Map<String, Object> res = ok(submitService.submit(userId, body("k-" + RUN_ID + "-5", cartId)));
        int orderId = (int) res.get("orderId");

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "select price_type, goods_price, list_amount, member_discount from litemall_order where id = ?", orderId);
        assertEquals("MEMBER_88", row.get("price_type"), "会员下单标记会员价");
        assertEquals(0, new BigDecimal("38.72").compareTo((BigDecimal) row.get("goods_price")), "成交价 19.36×2");
        assertEquals(0, new BigDecimal("44.00").compareTo((BigDecimal) row.get("list_amount")), "普通价总额 44.00");
        assertEquals(0, new BigDecimal("5.28").compareTo((BigDecimal) row.get("member_discount")), "省 5.28");

        BigDecimal unit = jdbcTemplate.queryForObject(
                "select price from litemall_order_goods where order_id = ?", BigDecimal.class, orderId);
        assertEquals(0, new BigDecimal("19.36").compareTo(unit), "订单行单价为会员价");
    }

    // ------------------------------------------------------------------ 4. 营业时间与必填

    @Test
    public void closedShopRejectsNewOrder() {
        int cartId = addCart(1);
        submitService.setClock(clockAt("2026-11-02T22:00:00"));
        assertErrno(9022, submitService.submit(userId, body("k-" + RUN_ID + "-6", cartId)));

        // 回到营业时间可以正常下单
        submitService.setClock(clockAt("2026-11-02T10:00:00"));
        ok(submitService.submit(userId, body("k-" + RUN_ID + "-6b", cartId)));
    }

    @Test
    public void deliveryRequiresAddressAndPhone() {
        int cartId = addCart(1);
        // 配送但没给地址
        assertErrno(401, submitService.submit(userId, bodyWith("k-" + RUN_ID + "-7", cartId, "delivery", null, null)));
        // 自取但没给电话
        assertErrno(401, submitService.submit(userId, bodyWith("k-" + RUN_ID + "-7b", cartId, "pickup", null, null)));
        // 自取给了电话即可
        ok(submitService.submit(userId, bodyWith("k-" + RUN_ID + "-7c", cartId, "pickup", null, "13800000000")));
    }

    @Test
    public void deliveryWithoutQuoteIsRejectedWithNoSideEffects() {
        // R04（2026-11-03）：固定 6.80 演示运费建单路径已封死——
        // 无有效报价的配送提交必须拒绝，且不写订单、不扣库存、不清购物车、不留幂等占位。
        int cartId = addCart(1);
        int stockBefore = jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class,
                jdbcTemplate.queryForObject("select product_id from litemall_cart where id = ?", Integer.class, cartId));
        int ordersBefore = jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, userId);
        int claimsBefore = jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, userId);

        Map<String, Object> res = asMap(submitService.submit(userId,
                bodyWith("k-" + RUN_ID + "-8", cartId, "delivery", addressId, null)));
        assertTrue(res.get("errno").equals(9032) || res.get("errno").equals(9031),
                "无报价配送应 9031/9032 拒绝，实际 " + res);
        assertEquals(ordersBefore, (int) jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, userId), "不应写订单");
        assertEquals(claimsBefore, (int) jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, userId), "不留幂等占位");
        assertEquals(stockBefore, (int) jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class,
                jdbcTemplate.queryForObject("select product_id from litemall_cart where id = ?", Integer.class, cartId)),
                "不应扣库存");
        assertEquals(1, (int) jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where id = ? and deleted = 0", Integer.class, cartId),
                "不应清购物车");
    }

    @Test
    public void cartIsClearedAfterSubmit() {
        int cartId = addCart(1);
        ok(submitService.submit(userId, body("k-" + RUN_ID + "-9", cartId)));
        // 购物车是逻辑删除，统计时必须带 deleted = 0
        Integer left = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id = ? and deleted = 0", Integer.class, userId);
        assertEquals(Integer.valueOf(0), left, "下单后购物车应清空");
    }

    // ------------------------------------------------------------------ 夹具

    private Clock clockAt(String isoLocalDateTime) {
        return Clock.fixed(Instant.parse(isoLocalDateTime + "+08:00"), ZONE);
    }

    private void createUserAndAddress() {
        String username = "jxc" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "下单测试", "13800000000", "");
        userId = jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
        addressId = createAddressFor(userId);
    }

    private int createSecondUser() {
        String username = "jxc" + RUN_ID + "-other-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "抢库存", "13900000000", "");
        int id = jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
        createAddressFor(id);
        return id;
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, now(), now(), 0)",
                "测试收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(BigDecimal price, int stock) {
        String sn = "O1-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "下单夹具商品" + RUN_ID, price);
        goodsId = jdbcTemplate.queryForObject("select id from litemall_goods where goods_sn = ?", Integer.class, sn);
        jdbcTemplate.update("insert into litemall_goods_product (goods_id, specifications, price, number, url, " +
                "deleted, add_time, update_time) values (?, ?, ?, ?, '', 0, now(), now())",
                goodsId, "[\"1个\"]", price, stock);
        productId = jdbcTemplate.queryForObject(
                "select id from litemall_goods_product where goods_id = ?", Integer.class, goodsId);
    }

    private int addCart(int number) {
        return addCartFor(userId, number);
    }

    private int addCartFor(int uid, int number) {
        jdbcTemplate.update("insert into litemall_cart (user_id, goods_id, goods_sn, goods_name, product_id, price, " +
                "number, specifications, checked, pic_url, add_time, update_time, deleted) " +
                "values (?, ?, ?, ?, ?, ?, ?, ?, 1, '', now(), now(), 0)",
                uid, goodsId, "O1-夹具", "下单夹具商品", productId, PRICE, number, "[\"1个\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private String body(String key, int cartId) {
        return bodyWith(key, cartId, "pickup", addressId, "13800000000");
    }

    private String bodyFor(int uid, String key, int cartId) {
        Integer addr = jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addr + ",\"contactPhone\":\"13900000000\"}";
    }

    private String bodyWith(String key, int cartId, String mode, Integer addr, String phone) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"submitKey\":\"").append(key).append("\",")
                .append("\"mode\":\"").append(mode).append("\",")
                .append("\"cartIds\":[").append(cartId).append("]");
        if (addr != null) {
            sb.append(",\"addressId\":").append(addr);
        }
        if (phone != null) {
            sb.append(",\"contactPhone\":\"").append(phone).append("\"");
        }
        sb.append("}");
        return sb.toString();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    private static Map<String, Object> ok(Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) map.get("errno")).intValue()),
                "期望成功，实际响应 " + map);
        return asMap(map.get("data"));
    }

    private static void assertErrno(int expected, Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(Integer.valueOf(expected), Integer.valueOf(((Number) map.get("errno")).intValue()),
                "期望 errno=" + expected + "，实际响应 " + map);
    }
}
