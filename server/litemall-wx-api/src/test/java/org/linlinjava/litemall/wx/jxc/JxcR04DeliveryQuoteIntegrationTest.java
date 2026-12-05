package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcDeliveryQuoteService;
import org.linlinjava.litemall.core.jxc.JxcBicycleRoute;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.web.JxcCheckoutController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R04 配送报价与 M4 结算验收（2026-11-03 切片）。
 *
 * 覆盖：无有效报价拒绝建单且零写入副作用（订单/库存/购物车/幂等占位），
 * 地图选址报价与提交、过期/跨用户/地址或购物车变更拒绝、
 * 有效报价提交锁定运费快照并转 USED、原键重放可用。Mock 渠道仅本地启用。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=true",
        "jxc.store.haibin-enabled=true",
        "jxc.pay.expiry-worker=false",
        "jxc.delivery.mock-enabled=true",
        "jxc.delivery.mock.behavior=ok",
        "jxc.refund.mock-enabled=true",
        "jxc.refund.mock.behavior=ok"
})
public class JxcR04DeliveryQuoteIntegrationTest {

    private static final String RUN_ID = "r04" + Long.toString(System.currentTimeMillis(), 36);
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final BigDecimal PRICE = new BigDecimal("10.00");
    private static final LocalDateTime BASE = LocalDateTime.of(2026, 11, 3, 10, 0);

    @Autowired
    private JxcOrderSubmitService submitService;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private JxcDeliveryQuoteService quoteService;
    @MockitoBean
    private JxcBicycleRoute bicycleRoute;
    @Autowired
    private JxcCheckoutController checkoutController;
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
        userA = createUser("A");
        userB = createUser("B");
        addressA = createAddressFor(userA, true);
        createAddressFor(userB, true);
        createGoodsAndSku(100);
        quoteService.setClock(fixedClock(BASE));
    }

    @AfterEach
    public void cleanUp() {
        shopPolicy.save(savedPolicy);
        cleanupUser(userA);
        cleanupUser(userB);
        if (goodsId > 0) {
            runQuietly("delete from jxc_delivery_quote where user_id in (?, ?)", userA, userB);
            runQuietly("delete from litemall_goods_product where goods_id = ?", goodsId);
            runQuietly("delete from litemall_goods where id = ?", goodsId);
        }
        runQuietly("delete from jxc_delivery_task where order_id not in (select id from litemall_order)");
        runQuietly("delete from jxc_outbox_task where order_id not in (select id from litemall_order)");
        runQuietly("delete from jxc_order_fulfillment where order_id not in (select id from litemall_order)");
    }

    private void cleanupUser(int uid) {
        if (uid == 0) {
            return;
        }
        runQuietly("delete from jxc_payment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
        runQuietly("delete from jxc_refund_record where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
        runQuietly("delete from litemall_order_goods where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
        runQuietly("delete from litemall_order where user_id = ?", uid);
        runQuietly("delete from jxc_order_submit where user_id = ?", uid);
        runQuietly("delete from litemall_cart where user_id = ?", uid);
        runQuietly("delete from litemall_address where user_id = ?", uid);
        runQuietly("delete from litemall_user where id = ?", uid);
    }

    // ------------------------------------------------- 1. 无有效报价拒绝且零副作用

    @Test
    public void r01_deliveryWithoutQuoteRejectedWithZeroSideEffects() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 2);
        int stockBefore = stockOf(productId);
        int ordersBefore = orderCount(userA);
        int claimsBefore = claimCount(userA);
        int cartsBefore = cartCount(userA);

        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r01", cartId, null)));
        assertEquals(9032, errno(resp), "缺少报价应拒绝，实际 " + resp);

        assertEquals(ordersBefore, orderCount(userA), "不应写订单");
        assertEquals(stockBefore, stockOf(productId), "不应扣库存");
        assertEquals(cartsBefore, cartCount(userA), "不应清购物车");
        assertEquals(claimsBefore, claimCount(userA), "不应留幂等占位");
    }

    // ------------------------------------------------- 2. 地图选址报价与提交

    @Test
    public void r02_selectedLocationCanQuoteAndSubmit() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 2);
        Map<String, Object> quote = asMap(checkoutController.createQuote(userA,
                "{\"addressId\":" + addressA + ",\"cartIds\":[" + cartId + "]}"));
        assertEquals(0, errno(quote), "已选地图位置的地址可询价");
        String quoteId = (String) asMap(quote.get("data")).get("quoteId");
        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r02", cartId, quoteId)));
        assertEquals(0, errno(resp), "有效报价可用于提交有地图位置的订单");
    }

    @Test
    public void quoteFromOneStoreCannotBeUsedToSubmitAtTheOtherStore() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 2);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID", BASE.plusMinutes(10));
        String main = deliveryBody("k-" + RUN_ID + "-wrong-store", cartId, quoteId);
        String branch = "{\"storeCode\":\"haibin\"," + main.substring(1);
        assertEquals(9032, errno(asMap(submitService.submit(userA, branch))));
        assertEquals(0, errno(asMap(submitService.submit(userA, main))));
    }

    // ------------------------------------------------- 3. 报价创建 → 提交锁运费 → USED → 原键重放

    @Test
    public void r04_validQuoteSubmitLocksFreightAndReplays() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 2);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID",
                BASE.plusMinutes(10));

        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r04", cartId, quoteId)));
        assertEquals(0, errno(resp), "有效报价应提交成功，实际 " + resp);
        int orderId = ((Number) asMap(resp.get("data")).get("orderId")).intValue();

        // 运费快照 = 报价 500 分 = 5.00
        assertEquals(0, jdbcTemplate.queryForObject(
                "select freight_price from litemall_order where id = ?", BigDecimal.class, orderId)
                .compareTo(new BigDecimal("5.00")), "运费应锁定为报价金额");
        assertEquals("USED", jdbcTemplate.queryForObject(
                "select status from jxc_delivery_quote where id = ?", String.class, quoteId),
                "报价应转 USED");

        // 原键重放：返回同一订单，不再新建
        Map<String, Object> replay = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r04", cartId, quoteId)));
        assertEquals(0, errno(replay));
        assertEquals(orderId, ((Number) asMap(replay.get("data")).get("orderId")).intValue(),
                "原键重放应返回同一订单");

        // 换键复用同一 USED 报价被拒（报价只能用一次；先补购物车因为首单已清空）
        int cartId2 = addCartFor(userA, 1);
        Map<String, Object> second = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r04b", cartId2, quoteId)));
        assertEquals(9032, errno(second), "换键用 USED 报价应 9032");
    }

    // ------------------------------------------------- 4. 过期报价拒绝（零副作用）

    @Test
    public void r05_expiredQuoteRejectedWithZeroSideEffects() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 1);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID",
                BASE.minusSeconds(1)); // 已过期

        int stockBefore = stockOf(productId);
        int ordersBefore = orderCount(userA);
        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r05", cartId, quoteId)));
        assertEquals(9032, errno(resp), "过期报价应拒绝，实际 " + resp);
        assertEquals(ordersBefore, orderCount(userA), "不应写订单");
        assertEquals(stockBefore, stockOf(productId), "不应扣库存");
    }

    // ------------------------------------------------- 5. 跨用户报价拒绝

    @Test
    public void r06_crossUserQuoteRejected() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 1);
        int cartB = addCartFor(userB, 1);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID", BASE.plusMinutes(10));
        Map<String, Object> resp = asMap(submitService.submit(userB,
                deliveryBodyFor(userB, "k-" + RUN_ID + "-r06", cartB, quoteId)));
        assertEquals(9032, errno(resp), "跨用户报价应拒绝，实际 " + resp);
    }

    // ------------------------------------------------- 6. 购物车变更拒绝

    @Test
    public void r07_cartChangeInvalidatesQuote() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 1);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID", BASE.plusMinutes(10));
        // 报价后改购物车数量 → 指纹变化
        jdbcTemplate.update("update litemall_cart set number = 5 where id = ?", cartId);
        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r07", cartId, quoteId)));
        assertEquals(9032, errno(resp), "购物车变更后旧报价应拒绝，实际 " + resp);
    }

    // ------------------------------------------------- 7. 地址变更拒绝

    @Test
    public void r08_addressChangeInvalidatesQuote() {
        submitService.setClock(fixedClock(BASE));
        int cartId = addCartFor(userA, 1);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID", BASE.plusMinutes(10));
        // 报价后改地址详址 → 地址指纹变化
        jdbcTemplate.update("update litemall_address set address_detail = '政远路999号' where id = ?", addressA);
        Map<String, Object> resp = asMap(submitService.submit(userA,
                deliveryBody("k-" + RUN_ID + "-r08", cartId, quoteId)));
        assertEquals(9032, errno(resp), "地址变更后旧报价应拒绝，实际 " + resp);
    }

    // ------------------------------------------------------------------ 夹具

    private String deliveryBody(String key, int cartId, String quoteId) {
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"delivery\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\","
                + "\"quoteId\":" + (quoteId == null ? "null" : "\"" + quoteId + "\"") + "}";
    }

    private String deliveryBodyFor(int uid, String key, int cartId, String quoteId) {
        int addr = addressOf(uid);
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"delivery\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addr + ",\"contactPhone\":\"13800000000\","
                + "\"quoteId\":" + (quoteId == null ? "null" : "\"" + quoteId + "\"") + "}";
    }

    private int addressOf(int uid) {
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id limit 1", Integer.class, uid);
    }

    /** 直接落一条报价（服务创建路径由 HTTP 层验收；此处覆盖提交侧语义）。 */
    private String insertQuote(int uid, int addrId, int cartId, int amountFen, String status,
                               java.time.LocalDateTime expiresAt) {
        var cart = jdbcTemplate.queryForMap(
                "select product_id, number from litemall_cart where id = ?", cartId);
        org.linlinjava.litemall.db.domain.LitemallCart cartLine = new org.linlinjava.litemall.db.domain.LitemallCart();
        cartLine.setProductId(((Number) cart.get("product_id")).intValue());
        cartLine.setNumber((short) ((Number) cart.get("number")).intValue());
        String cartFp = JxcDeliveryQuoteService.cartFingerprint(java.util.List.of(cartLine));
        var addr = jdbcTemplate.queryForMap("select * from litemall_address where id = ?", addrId);
        org.linlinjava.litemall.db.domain.LitemallAddress address = new org.linlinjava.litemall.db.domain.LitemallAddress();
        address.setId(addrId);
        address.setName((String) addr.get("name"));
        address.setTel((String) addr.get("tel"));
        address.setProvince((String) addr.get("province"));
        address.setCity((String) addr.get("city"));
        address.setCounty((String) addr.get("county"));
        address.setAddressDetail((String) addr.get("address_detail"));
        address.setLatitude(addr.get("latitude") == null ? null : new BigDecimal(addr.get("latitude").toString()));
        address.setLongitude(addr.get("longitude") == null ? null : new BigDecimal(addr.get("longitude").toString()));
        String addrFp = JxcDeliveryQuoteService.addressFingerprint(uid, address);
        String id = "DQTEST" + RUN_ID + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into jxc_delivery_quote (id, user_id, address_id, address_fingerprint, "
                        + "cart_fingerprint, amount_fen, provider, environment, status, expires_at, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, 'DADA', 'LOCAL', ?, ?, now(), now())",
                id, uid, addrId, addrFp, cartFp, amountFen, status,
                java.sql.Timestamp.valueOf(expiresAt));
        return id;
    }

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "R04验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid, boolean withLocation) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                        "tel, is_default, latitude, longitude, add_time, update_time, deleted) " +
                        "values (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, now(), now(), 0)",
                "R04收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000",
                withLocation ? new BigDecimal("39.714000") : null,
                withLocation ? new BigDecimal("117.304000") : null);
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "R04-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "R04验证商品" + RUN_ID, PRICE);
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
                uid, goodsId, "R04-夹具", "R04验证商品", productId, PRICE, number, "[\"1份\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private int stockOf(int skuId) {
        return jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, skuId);
    }

    private int orderCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, uid);
    }

    private int claimCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, uid);
    }

    private int cartCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id = ? and deleted = 0", Integer.class, uid);
    }

    private Clock fixedClock(LocalDateTime base) {
        return Clock.fixed(base.atZone(ZONE).toInstant(), ZONE);
    }

    private void runQuietly(String sql, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
        } catch (Exception ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    private static int errno(Map<String, Object> map) {
        return ((Number) map.get("errno")).intValue();
    }
}
