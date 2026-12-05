package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcDeliveryQuoteService;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.db.dao.JxcCatalogMapper;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R08 幂等恢复与 R09 锁内成交校验（2026-11-03 切片）。
 *
 * R08：身份与请求格式校验后先按用户 + submitKey 识别已有请求；已成功订单的原键重放
 * 在关店、地址删除/修改、购物车清空、报价已消费/过期时仍恢复原单（不扣库存、不消费报价）；
 * 显式请求字段（contactPhone/addressId/message/cartIds/mode）变化返回 9020；
 * 旧格式指纹的历史记录按 legacy 回退比对仍可恢复。
 *
 * R09：成交所用的商品归属、上下架、价格、库存以取得行锁后的当前读为准。
 * 用锁与一次性钩子构造两种确定顺序：后台改价先提交 / 下单先取得锁。
 * 只连本地隔离库 127.0.0.1:13306，夹具按 runId 清理。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=true",
        "jxc.pay.expiry-worker=false",
        "jxc.delivery.mock-enabled=true",
        "jxc.delivery.mock.behavior=ok",
        "jxc.refund.mock-enabled=true",
        "jxc.refund.mock.behavior=ok"
})
public class JxcOrderR08R09ValidationTest {

    private static final String RUN_ID = "r89" + Long.toString(System.currentTimeMillis(), 36);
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
    @Autowired
    private JxcCatalogMapper catalogMapper;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private Environment environment;

    private int userA;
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
        submitService.setClock(fixedClock(BASE));
        quoteService.setClock(fixedClock(BASE));
        userA = createUser("A");
        addressA = createAddressFor(userA, true);
        createGoodsAndSku(100);
    }

    @AfterEach
    public void cleanUp() {
        submitService.setPostLockHookForTest(null);
        submitService.setClock(Clock.systemDefaultZone());
        shopPolicy.save(savedPolicy);
        cleanupUser(userA);
        if (goodsId > 0) {
            runQuietly("delete from jxc_delivery_quote where user_id = ?", userA);
            runQuietly("delete from litemall_goods_product where goods_id = ?", goodsId);
            runQuietly("delete from litemall_goods where id = ?", goodsId);
        }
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

    // ---------------------------------------------------------- R08 重放恢复

    @Test
    public void r08a_replayRecoversAfterCloseAddressDeleteAndCartClear() {
        int cartId = addCartFor(userA, 2);
        String key = "k-" + RUN_ID + "-r08a";
        String body = body(key, cartId);

        Map<String, Object> first = ok(submitService.submit(userA, body));
        int orderId = ((Number) first.get("orderId")).intValue();

        // 重放前制造"创建新单必被拒"的状态：关店 + 地址删除 + 购物车清空（首单已清）+ 改地址内容
        submitService.setClock(fixedClock(BASE.plusHours(11))); // 21:00，默认 09:30-18:00 之外
        jdbcTemplate.update("delete from litemall_address where id = ?", addressA);

        Map<String, Object> replay = asMap(submitService.submit(userA, body));
        System.out.println("[R08a] 首单=" + orderId + " 关店+地址删除重放=" + replay);

        assertEquals(0, errno(replay), "已成功订单的原键重放必须恢复原单，不受关店/地址删除影响：" + replay);
        assertEquals(orderId, ((Number) asMap(replay.get("data")).get("orderId")).intValue(),
                "重放必须返回原订单");
        assertEquals(1, orderCount(userA).intValue(), "重放不产生新订单");
        assertEquals(98, stockOf(productId), "重放不重复扣库（100-2=98）");
        assertEquals(1, claimCount(userA).intValue(), "幂等记录只有一条");
    }

    @Test
    public void r08b_deliveryReplayRecoversAfterQuoteConsumedAndExpired() {
        int cartId = addCartFor(userA, 2);
        String quoteId = insertQuote(userA, addressA, cartId, 500, "VALID", BASE.plusMinutes(10));
        String key = "k-" + RUN_ID + "-r08b";

        Map<String, Object> first = ok(submitService.submit(userA, deliveryBody(key, cartId, quoteId)));
        int orderId = ((Number) first.get("orderId")).intValue();
        assertEquals("USED", quoteStatus(quoteId), "首单应消费报价");

        // 报价已消费且已过期 + 关店 + 地址删除：重放仍恢复原单，报价状态不变
        jdbcTemplate.update("update jxc_delivery_quote set status = 'EXPIRED', expires_at = ? where id = ?",
                java.sql.Timestamp.valueOf(BASE.minusMinutes(1)), quoteId);
        submitService.setClock(fixedClock(BASE.plusHours(11)));
        jdbcTemplate.update("delete from litemall_address where id = ?", addressA);

        Map<String, Object> replay = asMap(submitService.submit(userA, deliveryBody(key, cartId, quoteId)));
        System.out.println("[R08b] 首单=" + orderId + " 报价消费/过期+关店重放=" + replay);

        assertEquals(0, errno(replay), "报价已消费/过期后原键重放仍应恢复原单：" + replay);
        assertEquals(orderId, ((Number) asMap(replay.get("data")).get("orderId")).intValue(),
                "重放返回原订单");
        assertEquals("EXPIRED", quoteStatus(quoteId), "重放不得再消费报价（状态保持 EXPIRED）");
        assertEquals(1, orderCount(userA).intValue(), "重放不产生新订单");
        assertEquals(98, stockOf(productId), "重放不重复扣库");
    }

    @Test
    public void r08c_sameKeyChangedContactPhoneRejected9020() {
        int cartId = addCartFor(userA, 1);
        String key = "k-" + RUN_ID + "-r08c";
        ok(submitService.submit(userA, body(key, cartId)));

        String changedPhone = "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13900000000\"}";
        Map<String, Object> resp = asMap(submitService.submit(userA, changedPhone));
        System.out.println("[R08c] 同键改联系电话响应=" + resp);

        assertEquals(9020, errno(resp), "同键修改联系电话必须 9020");
        assertEquals(1, orderCount(userA).intValue(), "拒绝后不产生新订单");
    }

    @Test
    public void r08d_sameKeyChangedExplicitFieldsRejected9020() {
        // cartIds 变化
        int cartId = addCartFor(userA, 1);
        String key = "k-" + RUN_ID + "-r08d1";
        ok(submitService.submit(userA, body(key, cartId)));
        int another = addCartFor(userA, 1);
        assertEquals(9020, errno(asMap(submitService.submit(userA, body(key, another)))),
                "同键换 cartIds 必须 9020");

        // addressId 变化（新键先成功，再用原键带另一地址重试）
        int cartId2 = addCartFor(userA, 1);
        int addr2 = createAddressFor(userA, true);
        String key2 = "k-" + RUN_ID + "-r08d2";
        ok(submitService.submit(userA, body(key2, cartId2)));
        String changedAddr = "{\"submitKey\":\"" + key2 + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId2 + "],"
                + "\"addressId\":" + addr2 + ",\"contactPhone\":\"13800000000\"}";
        assertEquals(9020, errno(asMap(submitService.submit(userA, changedAddr))),
                "同键换 addressId 必须 9020");

        // message 变化
        int cartId3 = addCartFor(userA, 1);
        String key3 = "k-" + RUN_ID + "-r08d3";
        ok(submitService.submit(userA, body(key3, cartId3)));
        String changedMsg = "{\"submitKey\":\"" + key3 + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId3 + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\",\"message\":\"少放辣\"}";
        assertEquals(9020, errno(asMap(submitService.submit(userA, changedMsg))),
                "同键换 message 必须 9020");
    }

    @Test
    public void r08e_legacyFingerprintRecordStillRecovers() {
        int cartId = addCartFor(userA, 2);
        String key = "k-" + RUN_ID + "-r08e";
        String body = body(key, cartId);

        Map<String, Object> first = ok(submitService.submit(userA, body));
        int orderId = ((Number) first.get("orderId")).intValue();

        // 把幂等行回写成 R08 修复前的旧格式指纹（模拟历史存量记录）
        String legacyHash = JxcOrderSubmitService.legacyRequestHash(userA, "pickup", addressA, null,
                List.of(cartId));
        jdbcTemplate.update("update jxc_order_submit set request_hash = ? where user_id = ? and submit_key = ?",
                legacyHash, userA, key);

        // 关店后重试：旧记录按 legacy 格式回退比对，仍恢复原单
        submitService.setClock(fixedClock(BASE.plusHours(11)));
        Map<String, Object> replay = asMap(submitService.submit(userA, body));
        System.out.println("[R08e] 旧格式指纹记录 关店重放=" + replay);

        assertEquals(0, errno(replay), "旧格式指纹的历史记录在显式字段一致时必须仍可恢复");
        assertEquals(orderId, ((Number) asMap(replay.get("data")).get("orderId")).intValue(),
                "旧记录重放返回原订单");

        // 旧记录对电话变化不可辨别（已知边界）：按 legacy 比对命中即恢复，而不是误报 9020
        String changedPhone = "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13900000000\"}";
        Map<String, Object> legacyReplay = asMap(submitService.submit(userA, changedPhone));
        assertEquals(0, errno(legacyReplay),
                "旧格式指纹不含电话，电话变化不可辨别，按既有记录恢复（已知边界）");
        assertEquals(orderId, ((Number) asMap(legacyReplay.get("data")).get("orderId")).intValue());
    }

    // ---------------------------------------------------------- R09 锁内成交校验

    /**
     * 顺序一：后台改价先取得锁并提交（下单在 SKU 行锁上等待）。
     * 成交价必须是锁后当前读的新价 12.00，而不是锁前一致性读的 10.00。
     * 锁通过事务绑定连接持有（DataSourceUtils），提交方被 FOR UPDATE 阻塞直至改价事务提交。
     */
    @Test
    public void r09a_priceChangeCommitsWhileSubmitWaitsOnLock() throws Exception {
        int cartId = addCartFor(userA, 1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        AtomicReference<String> adminError = new AtomicReference<>();

        // 竞争方：事务内先锁 SKU 行 → 等提交方起跑 → 持锁改价 → 事务提交释放锁
        Future<?> admin = pool.submit(() -> {
            try {
                transactionTemplate.executeWithoutResult(tx -> {
                    java.sql.Connection con = org.springframework.jdbc.datasource.DataSourceUtils
                            .getConnection(dataSource);
                    try (var st = con.prepareStatement(
                            "select id from litemall_goods_product where id = ? for update")) {
                        st.setInt(1, productId);
                        try (var rs = st.executeQuery()) {
                            assertTrue(rs.next(), "锁读必须命中夹具 SKU");
                        }
                    } catch (Exception e) {
                        adminError.set("锁读失败：" + e.getMessage());
                        lockAcquired.countDown();
                        return;
                    }
                    lockAcquired.countDown();
                    try {
                        if (!releaseLock.await(15, TimeUnit.SECONDS)) {
                            adminError.set("等待提交方起跑超时");
                            return;
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        adminError.set("被中断");
                        return;
                    }
                    // 持锁改价，随本事务提交（等价于后台编辑在提交方取得锁之前完成）
                    try (var st = con.prepareStatement(
                            "update litemall_goods_product set price = 12.00 where id = ?")) {
                        st.setInt(1, productId);
                        st.executeUpdate();
                    } catch (Exception e) {
                        adminError.set("改价失败：" + e.getMessage());
                    }
                });
            } catch (Exception e) {
                adminError.set(e.getMessage());
            }
        });

        assertTrue(lockAcquired.await(10, TimeUnit.SECONDS), "竞争方应先取得 SKU 行锁");

        // 提交方：先锁商品行（空闲），随后在 SKU 行锁上等待；取得锁后必须读到新价
        Future<Map<String, Object>> submitFuture = pool.submit(
                () -> asMap(submitService.submit(userA, body("k-" + RUN_ID + "-r09a", cartId))));
        Thread.sleep(500); // 让提交方进入锁等待（若调度更慢则直接读提交后的新价，断言同样成立）
        releaseLock.countDown();

        Map<String, Object> resp = submitFuture.get(30, TimeUnit.SECONDS);
        admin.get(15, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        if (adminError.get() != null) {
            throw new IllegalStateException("竞争方失败：" + adminError.get());
        }
        System.out.println("[R09a] 锁等待期间后台改价提交后的下单响应=" + resp);

        assertEquals(0, errno(resp), "下单应成功，实际 " + resp);
        int orderId = ((Number) asMap(resp.get("data")).get("orderId")).intValue();
        BigDecimal goodsPrice = jdbcTemplate.queryForObject(
                "select goods_price from litemall_order where id = ?", BigDecimal.class, orderId);
        assertEquals(0, goodsPrice.compareTo(new BigDecimal("10.56")),
                "成交价必须以取得行锁后的当前普通价 12.00 计算会员价（应为 10.56），实际 " + goodsPrice);
        assertEquals(99, stockOf(productId), "库存恰扣 1");
    }

    /**
     * 顺序二：下单先取得全部行锁（钩子确认持锁时刻），后台编辑随后才尝试取锁。
     * 订单按取得锁时的普通价 10.00 计算会员价 8.80；后台编辑基于过期 expectedNumber（100）按 C2 协议
     * 在锁内复核被拒（505），库存保持 99，不留半成品改价。
     */
    @Test
    public void r09b_submitHoldsLocksFirstAdminEditWaitsThenConflicts() throws Exception {
        int cartId = addCartFor(userA, 1);
        CountDownLatch locksHeld = new CountDownLatch(1);
        submitService.setPostLockHookForTest(locksHeld::countDown);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Map<String, Object>> submitFuture = pool.submit(
                () -> asMap(submitService.submit(userA, body("k-" + RUN_ID + "-r09b", cartId))));
        assertTrue(locksHeld.await(15, TimeUnit.SECONDS), "提交方应已取得全部商品/SKU 行锁");

        // 后台编辑走 C2 锁协议（guard → goods → SKU）：编辑内容基于提交方扣库前的旧库存 100
        Future<Map<String, Object>> adminFuture = pool.submit(() -> transactionTemplate.execute(tx -> {
            if (catalogMapper.lockCatalogGuard() == null) {
                return Map.of("errno", 500);
            }
            if (catalogMapper.lockGoods(goodsId) == null) {
                return Map.of("errno", 400);
            }
            Integer version = catalogMapper.readGoodsVersion(goodsId);
            if (!Integer.valueOf(0).equals(version)) {
                return Map.of("errno", 505, "step", "version");
            }
            int currentStock = -1;
            for (org.linlinjava.litemall.db.domain.JxcSkuStock stock : catalogMapper.lockSkuStocks(goodsId)) {
                if (stock.getId().equals(productId)) {
                    currentStock = stock.getNumber();
                }
            }
            if (currentStock != 100) {
                // 编辑方携带的 expectedNumber=100 与锁后实际库存不符：按 C2 协议要求前端刷新
                return Map.of("errno", 505, "step", "expectedNumber", "actual", currentStock);
            }
            catalogMapper.updateSkuBasic(productId, goodsId, new BigDecimal("12.00"), 100, "");
            catalogMapper.updateGoodsVersion(goodsId, 0);
            return Map.of("errno", 0);
        }));

        Map<String, Object> resp = submitFuture.get(30, TimeUnit.SECONDS);
        Map<String, Object> adminResp = adminFuture.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS));
        System.out.println("[R09b] 下单响应=" + resp + " 后台编辑结果=" + adminResp);

        assertEquals(0, errno(resp), "下单应成功，实际 " + resp);
        int orderId = ((Number) asMap(resp.get("data")).get("orderId")).intValue();
        BigDecimal goodsPrice = jdbcTemplate.queryForObject(
                "select goods_price from litemall_order where id = ?", BigDecimal.class, orderId);
        assertEquals(0, goodsPrice.compareTo(new BigDecimal("8.80")),
                "下单先取得锁：按取得锁时的普通价 10.00 计算会员价 8.80，实际 " + goodsPrice);
        assertEquals(505, ((Number) adminResp.get("errno")).intValue(),
                "后台编辑锁后复核到库存已变化，应按 C2 协议返回 505：" + adminResp);
        assertEquals(99, stockOf(productId), "库存保持提交方扣减后的 99，不留半成品改价");
    }

    @Test
    public void r09c_delistedGoodsRejectsNewOrderWithZeroSideEffects() {
        int cartId = addCartFor(userA, 1);
        jdbcTemplate.update("update litemall_goods set is_on_sale = 0 where id = ?", goodsId);

        Map<String, Object> resp = asMap(submitService.submit(userA, body("k-" + RUN_ID + "-r09c", cartId)));
        System.out.println("[R09c] 下架后下单响应=" + resp);

        assertEquals(9021, errno(resp), "下架商品应 9021 拒绝，实际 " + resp);
        assertEquals(0, orderCount(userA).intValue(), "不应产生订单");
        assertEquals(100, stockOf(productId), "不应扣库存");
        assertEquals(1, cartCount(userA), "购物车应保留");
        assertEquals(0, claimCount(userA), "不应留幂等占位");
    }

    @Test
    public void r09d_deletedSkuRejectsNewOrder() {
        int cartId = addCartFor(userA, 1);
        jdbcTemplate.update("update litemall_goods_product set deleted = 1 where id = ?", productId);

        Map<String, Object> resp = asMap(submitService.submit(userA, body("k-" + RUN_ID + "-r09d", cartId)));
        System.out.println("[R09d] 规格删除后下单响应=" + resp);

        assertEquals(9021, errno(resp), "规格删除应 9021 拒绝，实际 " + resp);
        assertEquals(0, orderCount(userA).intValue(), "不应产生订单");
        assertEquals(0, claimCount(userA), "不应留幂等占位");
    }

    // ------------------------------------------------------------------ 夹具与工具

    private static Clock fixedClock(LocalDateTime t) {
        return Clock.fixed(t.atZone(ZONE).toInstant(), ZONE);
    }

    private String body(String key, int cartId) {
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\"}";
    }

    private String deliveryBody(String key, int cartId, String quoteId) {
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"delivery\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\","
                + "\"quoteId\":" + (quoteId == null ? "null" : "\"" + quoteId + "\"") + "}";
    }

    private String insertQuote(int uid, int addrId, int cartId, int amountFen, String status,
                               LocalDateTime expiresAt) {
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
        String id = "DQ" + RUN_ID + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into jxc_delivery_quote (id, user_id, address_id, address_fingerprint, "
                        + "cart_fingerprint, amount_fen, provider, environment, status, expires_at, created_at, updated_at) "
                        + "values (?, ?, ?, ?, ?, ?, 'DADA', 'LOCAL', ?, ?, now(), now())",
                id, uid, addrId, addrFp, cartFp, amountFen, status, java.sql.Timestamp.valueOf(expiresAt));
        return id;
    }

    private String quoteStatus(String quoteId) {
        return jdbcTemplate.queryForObject(
                "select status from jxc_delivery_quote where id = ?", String.class, quoteId);
    }

    private int createUser(String suffix) {
        String username = "jxc" + RUN_ID + "-" + suffix + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "R89验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid, boolean withLocation) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, "
                        + "tel, is_default, latitude, longitude, add_time, update_time, deleted) "
                        + "values (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, now(), now(), 0)",
                "R89收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000",
                withLocation ? new BigDecimal("39.714000") : null,
                withLocation ? new BigDecimal("117.304000") : null);
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "R89-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "R89验证商品" + RUN_ID, PRICE);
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
                uid, goodsId, "R89-夹具", "R89验证商品", productId, PRICE, number, "[\"1个\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private Integer stockOf(int pid) {
        return jdbcTemplate.queryForObject(
                "select `number` from litemall_goods_product where id = ?", Integer.class, pid);
    }

    private Integer orderCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_order where user_id = ?", Integer.class, uid);
    }

    private Integer claimCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_submit where user_id = ?", Integer.class, uid);
    }

    private Integer cartCount(int uid) {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_cart where user_id = ? and deleted = 0", Integer.class, uid);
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

    private static Map<String, Object> ok(Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(0, errno(map), "期望成功，实际响应 " + map);
        return asMap(map.get("data"));
    }

    private static int errno(Map<String, Object> map) {
        return ((Number) map.get("errno")).intValue();
    }
}
