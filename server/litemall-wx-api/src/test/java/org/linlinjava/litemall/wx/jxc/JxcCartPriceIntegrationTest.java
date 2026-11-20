package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcMemberService;
import org.linlinjava.litemall.db.domain.LitemallCart;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.web.WxCartController;
import org.linlinjava.litemall.wx.web.WxGoodsController;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C3 统一 88 折计价的接口级集成测试（真实库 + 小程序控制器）。
 *
 * 覆盖：客户端传价被拒、服务端按身份定价、会员激活后购物车重算但不清空、
 * 停用后回落普通价、商品列表与详情返回只读的 listPrice/memberPrice/memberApplied。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcCartPriceIntegrationTest {

    private static final String RUN_ID = "c3" + Long.toString(System.currentTimeMillis(), 36);
    private static final java.util.concurrent.atomic.AtomicInteger SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final BigDecimal LIST_PRICE = new BigDecimal("22.00");
    private static final BigDecimal MEMBER_PRICE = new BigDecimal("19.36");

    @Autowired
    private WxCartController cartController;
    @Autowired
    private WxGoodsController goodsController;
    @Autowired
    private JxcMemberService memberService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;
    /** 与 Spring MVC 同一个 Jackson 3 序列化器，用来核对真实 JSON 字段名。 */
    @Autowired
    private JsonMapper jsonMapper;

    private int userId;
    private int goodsId;
    private int productId;

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url, "必须能读到数据源地址");
        assertTrue(url.contains("127.0.0.1:13306") || url.contains("jxc-mysql"),
                "只允许在本地隔离库上运行，实际为 " + url);
        createUser();
        createGoods();
    }

    @AfterEach
    public void cleanUp() {
        runQuietly("delete from litemall_cart where user_id = ?", userId);
        runQuietly("delete from litemall_footprint where user_id = ?", userId);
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

    // ------------------------------------------------------------------ 1. 客户端不能定价

    @Test
    public void addRejectsClientSuppliedPrice() {
        LitemallCart cart = cartRequest();
        cart.setPrice(new BigDecimal("0.01"));

        assertErrno(693, cartController.add(userId, cart));
        Integer rows = jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id = ?", Integer.class, userId);
        assertEquals(Integer.valueOf(0), rows, "被拒绝的请求不能写入购物车");
    }

    @Test
    public void addUsesServerPriceForNormalUser() {
        assertErrno(0, cartController.add(userId, cartRequest()));

        BigDecimal stored = jdbcTemplate.queryForObject(
                "select price from litemall_cart where user_id = ?", BigDecimal.class, userId);
        assertEquals(0, LIST_PRICE.compareTo(stored), "非会员按普通价入缓存");
    }

    // ------------------------------------------------------------------ 2. 会员后重算，不清空

    @Test
    public void memberActivationRepricesCartWithoutClearing() {
        assertErrno(0, cartController.add(userId, cartRequest()));
        Integer cartIdBefore = jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ?", Integer.class, userId);

        assertErrno(0, memberService.activateByCode(userId,
                System.getenv().getOrDefault("JXC_TEST_MEMBER_CODE", "TEST-MEMBER-CODE"), "req-" + RUN_ID + "-act"));

        Map<String, Object> body = asMap(cartController.index(userId));
        assertEquals(Integer.valueOf(0), errno(body));

        Map<String, Object> data = asMap(body.get("data"));
        List<?> cartList = (List<?>) data.get("cartList");
        assertEquals(1, cartList.size(), "会员激活不能清空购物车");
        Map<String, Object> row = json(cartList.get(0));
        assertEquals(cartIdBefore, ((Number) row.get("id")).intValue(), "购物车行必须是原来那一行");
        assertEquals(0, MEMBER_PRICE.compareTo(decimal(row.get("price"))), "会员看到 88 折单价");
        assertEquals(0, LIST_PRICE.compareTo(decimal(row.get("listPrice"))), "同时返回普通价");
        assertEquals(Boolean.TRUE, row.get("memberApplied"), "会员行标记已应用会员价");

        Map<String, Object> total = asMap(data.get("cartTotal"));
        assertEquals(0, new BigDecimal("38.72").compareTo(decimal(total.get("goodsAmount"))),
                "两件会员价合计 38.72，不是 44.00");

        BigDecimal cached = jdbcTemplate.queryForObject(
                "select price from litemall_cart where user_id = ?", BigDecimal.class, userId);
        assertEquals(0, MEMBER_PRICE.compareTo(cached), "缓存价同步刷新，供下单锁价使用");
    }

    @Test
    public void disabledMemberFallsBackToListPrice() {
        assertErrno(0, cartController.add(userId, cartRequest()));
        assertErrno(0, memberService.activateByCode(userId, System.getenv().getOrDefault("JXC_TEST_MEMBER_CODE", "TEST-MEMBER-CODE"), "req-" + RUN_ID + "-d1"));
        Integer version = memberService.currentProfile(userId, java.time.Clock.systemDefaultZone()).getVersion();
        assertErrno(0, memberService.disable(userId, version, "req-" + RUN_ID + "-d2", "tester", "欠费"));

        Map<String, Object> body = asMap(cartController.index(userId));
        Map<String, Object> data = asMap(body.get("data"));
        List<?> cartList = (List<?>) data.get("cartList");
        assertEquals(1, cartList.size(), "停用不能清空购物车");
        Map<String, Object> row = json(cartList.get(0));
        assertEquals(0, LIST_PRICE.compareTo(decimal(row.get("price"))), "停用后回到普通价");
        assertEquals(Boolean.FALSE, row.get("memberApplied"), "停用后不应用会员价");

        Map<String, Object> total = asMap(data.get("cartTotal"));
        assertEquals(0, new BigDecimal("44.00").compareTo(decimal(total.get("goodsAmount"))),
                "两件按普通价合计 44.00");
    }

    // ------------------------------------------------------------------ 3. 商品列表与详情

    @Test
    public void goodsListExposesFourPriceFields() {
        Map<String, Object> body = asMap(cartPriceCallList());
        assertEquals(Integer.valueOf(0), errno(body));
        Map<String, Object> data = asMap(body.get("data"));
        List<?> list = (List<?>) data.get("list");
        assertFalse(list.isEmpty(), "隔离库里应能查到商品");

        Map<String, Object> first = json(list.get(0));
        for (String field : new String[]{"price", "listPrice", "memberPrice", "memberApplied"}) {
            assertTrue(first.containsKey(field), "商品列表每项必须包含 " + field);
        }
        assertFalse(first.containsKey("productList"), "列表不能伪造 productList");
    }

    @Test
    public void goodsDetailPricesEachSku() {
        Map<String, Object> body = asMap(goodsController.detail(userId, goodsId));
        assertEquals(Integer.valueOf(0), errno(body));
        Map<String, Object> data = asMap(body.get("data"));
        List<?> productList = (List<?>) data.get("productList");
        assertEquals(1, productList.size(), "夹具商品只有一个 SKU");

        Map<String, Object> sku = json(productList.get(0));
        assertEquals(0, LIST_PRICE.compareTo(decimal(sku.get("listPrice"))), "listPrice 是普通价");
        assertEquals(0, MEMBER_PRICE.compareTo(decimal(sku.get("memberPrice"))), "memberPrice 是派生 88 折");
        assertEquals(0, LIST_PRICE.compareTo(decimal(sku.get("price"))), "非会员 price 取普通价");
        assertEquals(Boolean.FALSE, sku.get("memberApplied"), "非会员不应用会员价");

        Map<String, Object> info = json(data.get("info"));
        assertEquals(0, LIST_PRICE.compareTo(decimal(info.get("retailPrice"))),
                "info.retailPrice 仍是最低普通价，不混入会员价");
    }

    @Test
    public void memberSeesDiscountedDetail() {
        assertErrno(0, memberService.activateByCode(userId, System.getenv().getOrDefault("JXC_TEST_MEMBER_CODE", "TEST-MEMBER-CODE"), "req-" + RUN_ID + "-g1"));

        Map<String, Object> body = asMap(goodsController.detail(userId, goodsId));
        Map<String, Object> data = asMap(body.get("data"));
        List<?> productList = (List<?>) data.get("productList");
        Map<String, Object> sku = json(productList.get(0));
        assertEquals(0, MEMBER_PRICE.compareTo(decimal(sku.get("price"))), "会员详情价 19.36");
        assertEquals(Boolean.TRUE, sku.get("memberApplied"), "会员详情标记已应用会员价");
    }

    // ------------------------------------------------------------------ 夹具与工具

    private Object cartPriceCallList() {
        return goodsController.list(null, null, null, null, null, null, 1, 5, "add_time", "desc");
    }

    private LitemallCart cartRequest() {
        LitemallCart cart = new LitemallCart();
        cart.setGoodsId(goodsId);
        cart.setProductId(productId);
        cart.setNumber((short) 2);
        return cart;
    }

    private void createUser() {
        String username = "jxc" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "计价测试", "13900000000", "");
        userId = jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private void createGoods() {
        String sn = "C3-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, " +
                "is_new, is_hot, retail_price, deleted, add_time, update_time) " +
                "values (?, ?, 1005000, 1001000, 1, 0, 0, ?, 0, now(), now())",
                sn, "计价夹具商品" + RUN_ID, LIST_PRICE);
        goodsId = jdbcTemplate.queryForObject("select id from litemall_goods where goods_sn = ?", Integer.class, sn);
        jdbcTemplate.update("insert into litemall_goods_product (goods_id, specifications, price, number, url, " +
                "deleted, add_time, update_time) values (?, ?, ?, 100, '', 0, now(), now())",
                goodsId, "[\"半斤\"]", LIST_PRICE);
        productId = jdbcTemplate.queryForObject(
                "select id from litemall_goods_product where goods_id = ?", Integer.class, goodsId);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> json(Object value) {
        String text = jsonMapper.writeValueAsString(value);
        return jsonMapper.readValue(text, Map.class);
    }

    private static BigDecimal decimal(Object value) {
        assertNotNull(value, "金额字段不能为空");
        return new BigDecimal(value.toString());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    private static int errno(Map<String, Object> body) {
        Object errno = body.get("errno");
        assertNotNull(errno, "响应必须包含 errno");
        return ((Number) errno).intValue();
    }

    private static void assertErrno(int expected, Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(Integer.valueOf(expected), Integer.valueOf(errno(map)),
                "期望 errno=" + expected + "，实际响应 " + map);
    }
}
