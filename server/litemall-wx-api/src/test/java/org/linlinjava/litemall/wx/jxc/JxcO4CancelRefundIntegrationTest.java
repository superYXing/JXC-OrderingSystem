package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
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
 * O4 取消/退款预算/转自取验收（2026-11-03 切片）。
 *
 * 覆盖：未付款取消（102 + 库存释放一次 + 意图作废）、已付款未接单自动全退（202→203），
 * 已接单顾客取消只提审核 + 店主审核通过/驳回、并发退款不超实收（9041）、
 * UNKNOWN 保留预算 + 查询结算、接单与取消并发互斥、已取货拒绝取消、
 * 转自取（无有效配送任务 + 退全运费流水）、补款不触发首次打印。Mock 资金网关仅本地启用。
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
public class JxcO4CancelRefundIntegrationTest {

    private static final String RUN_ID = "o4" + Long.toString(System.currentTimeMillis(), 36);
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
    private JxcRefundService refundService;
    @Autowired
    private org.linlinjava.litemall.core.jxc.print.JxcReceiptRenderer receiptRenderer;
    @Autowired
    private org.linlinjava.litemall.wx.service.WxOrderService customerOrders;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userA;
    private int addressA;
    private int goodsId;
    private int productId;
    private JxcShopPolicy.Operating savedPolicy;
    private final ExecutorService pool = Executors.newFixedThreadPool(4);

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        savedPolicy = shopPolicy.operating();
        refundService.setBehaviorForTest("ok");
        userA = createUser();
        addressA = createAddressFor(userA);
        createGoodsAndSku(100);
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        cancelService.setClock(fixedClock(BASE));
    }

    @AfterEach
    public void cleanUp() {
        shopPolicy.save(savedPolicy);
        refundService.setBehaviorForTest("ok");
        pool.shutdownNow();
        int uid = userA;
        if (uid != 0) {
            runQuietly("delete from jxc_refund_record where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_payment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_cancel_confirmation where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_topup_request where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_delivery_task where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_outbox_task where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_order_fulfillment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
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

    // ------------------------------------------------- 1. 未付款取消：102 + 库存释放一次

    @Test
    public void o1_unpaidCancelClosesOnceAndRestoresStockOnce() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 3);
        int orderId = submitPickup("o1", cartId);
        payService.createIntent(userA, orderId);
        assertEquals(97, stockOf(productId));

        Map<String, Object> resp = ok(cancelService.customerCancel(userA, orderId,
                "req-" + RUN_ID + "-o1", "不想买了"));
        assertEquals(102, ((Number) resp.get("orderStatus")).intValue(), "未付款取消应为 102");
        assertEquals(100, stockOf(productId), "库存应释放回 100");

        // 重复取消：无副作用（状态不变、库存不再回补）
        Map<String, Object> again = ok(cancelService.customerCancel(userA, orderId,
                "req-" + RUN_ID + "-o1b", "重复"));
        assertEquals("CANCELLED_UNPAID", again.get("action"));
        assertEquals(100, stockOf(productId), "库存不应重复回补");
        assertEquals("CLOSED", jdbcTemplate.queryForObject(
                "select status from jxc_payment where order_id = ? and status = 'CLOSED'",
                String.class, orderId), "支付意图应作废");
    }

    // ------------------------------------------------- 2. 已付款未接单自动全退

    @Test
    public void o2_paidUnacceptedCancelAutoRefunds() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 2);
        int orderId = submitAndPay("o2", cartId);
        assertEquals(98, stockOf(productId));

        // 取消（202 自动全退）+ 预算退款 + 回执结算
        Map<String, Object> resp = ok(cancelService.customerCancel(userA, orderId,
                "req-" + RUN_ID + "-o2", "计划有变"));
        assertEquals(202, ((Number) resp.get("orderStatus")).intValue());
        assertEquals(100, stockOf(productId), "未接单取消应释放库存回 100");
        assertEquals(203, statusOf(orderId).intValue(), "退款到账后应为 203");
        assertEquals(2000, refundedFen(orderId), "退款记账应等于实收");
        // 重复回执不重复退款
        refundService.handleReceipt(outRefundNoOf(orderId), "SUCCESS");
        assertEquals(2000, refundedFen(orderId), "重复回执不得重复退款");
    }

    // ------------------------------------------------- 3. 并发退款不超实收（9041）

    @Test
    public void o3_concurrentRefundsNeverExceedPaid() throws Exception {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        int orderId = submitAndPay("o3", cartId); // 实收 = 1000 分（10.00，含 0 运费）

        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<Object> f1 = pool.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            return refundService.apply(orderId, 1000, JxcRefundService.PURPOSE_CANCEL,
                    "req-o3-a-" + RUN_ID, "customer");
        });
        Future<Object> f2 = pool.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            return refundService.apply(orderId, 1000, JxcRefundService.PURPOSE_CANCEL,
                    "req-o3-b-" + RUN_ID, "customer");
        });
        Object r1 = f1.get(10, TimeUnit.SECONDS);
        Object r2 = f2.get(10, TimeUnit.SECONDS);
        int okCount = 0;
        int budgetRejected = 0;
        for (Object r : new Object[]{r1, r2}) {
            Map<String, Object> map = asMap(r);
            if (errno(map) == 0) {
                okCount++;
            } else if (errno(map) == 9041) {
                budgetRejected++;
            }
        }
        assertEquals(1, okCount, "并发两笔全退应恰好一笔成功");
        assertEquals(1, budgetRejected, "另一笔应 9041 预算不足");
        settle(orderId);
        assertEquals(1000, refundedFen(orderId), "退款总额不得超过实收 1000");
    }

    // ------------------------------------------------- 4. UNKNOWN 保留预算 + 查询结算

    @Test
    public void o4_unknownKeepsReservationUntilQuerySettles() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        int orderId = submitAndPay("o4", cartId);
        refundService.setBehaviorForTest("unknown");
        Map<String, Object> refund = ok(refundService.apply(orderId, 1000,
                JxcRefundService.PURPOSE_CANCEL, "req-o4-" + RUN_ID, "customer"));
        // Mock 网关回执 UNKNOWN：流水推进 UNKNOWN，预算保留
        refundService.handleReceipt(outRefundNoOf(orderId), "UNKNOWN");
        assertEquals("UNKNOWN", refundStatus(orderId), "未知回执应记 UNKNOWN");
        assertEquals(1000, reservedFen(orderId), "未知结果应保留预算");
        assertEquals(0, refundedFen(orderId), "未知结果不得提前记账");

        // 乱序迟到 SUCCESS 回执：预算转已退，且只转一次
        refundService.handleReceipt(outRefundNoOf(orderId), "SUCCESS");
        refundService.handleReceipt(outRefundNoOf(orderId), "SUCCESS");
        assertEquals(1000, refundedFen(orderId));
        assertEquals(0, reservedFen(orderId));
        // 查询结算兜底：再跑一次 settle 不产生重复
        refundService.settleUnknownByOrder(orderId);
        assertEquals(1000, refundedFen(orderId));
    }

    // ------------------------------------------------- 5. 已接单顾客取消 → 审核通过/驳回

    @Test
    public void o5_acceptedCancelGoesThroughReview() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 2);
        int orderId = submitAndPay("o5", cartId);
        ok(fulfillmentService.accept(orderId, "admin:shop", "req-acc-" + RUN_ID));
        assertEquals(98, stockOf(productId), "接单不回补库存");

        // 退款审核与履约独立，现有订单状态保持 201。
        Map<String, Object> resp = ok(cancelService.customerCancel(userA, orderId,
                "req-o5-" + RUN_ID, "做错了"));
        assertEquals("REVIEW_PENDING", resp.get("action"));
        assertEquals(201, statusOf(orderId).intValue());
        assertEquals(1, reviewPending(orderId));
        ok(fulfillmentService.ready(orderId, 0, "admin:shop", "req-o5-ready-" + RUN_ID));
        assertEquals(98, stockOf(productId), "审核中不回补库存");

        // 驳回 → 恢复 201
        ok(cancelService.adminRefundReview(orderId, false, "admin:owner", "req-o5r-" + RUN_ID));
        assertEquals(201, statusOf(orderId).intValue());
        assertEquals(0, reviewPending(orderId));

        // 再取消 → 通过 → 全退到账 203 + 履约 CANCELLED + 默认不回补已制作库存
        ok(cancelService.customerCancel(userA, orderId, "req-o5b-" + RUN_ID, "再取消"));
        Map<String, Object> approve = ok(cancelService.adminRefundReview(orderId, true,
                "admin:owner", "req-o5c-" + RUN_ID));
        assertEquals("REFUND_SUBMITTED", approve.get("action"));
        assertEquals(203, statusOf(orderId).intValue());
        assertEquals(98, stockOf(productId), "已制作商品默认不回补");
        assertEquals("CANCELLED", fulfillmentState(orderId), "履约应取消");
        assertEquals(2000, refundedFen(orderId), "审核通过应全额退款");
    }

    // ------------------------------------------------- 6. 接单与取消并发互斥

    @Test
    public void o6_acceptAndCancelRaceIsSerializedByOrderLock() throws Exception {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        int orderId = submitAndPay("o6", cartId);

        CyclicBarrier barrier = new CyclicBarrier(2);
        Future<Object> acceptF = pool.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            return fulfillmentService.accept(orderId, "admin:shop", "req-o6-acc");
        });
        Future<Object> cancelF = pool.submit(() -> {
            barrier.await(5, TimeUnit.SECONDS);
            return cancelService.customerCancel(userA, orderId, "req-o6-cancel", "竞态");
        });
        acceptF.get(10, TimeUnit.SECONDS);
        Object cancelResult = cancelF.get(10, TimeUnit.SECONDS);
        assertNotNull(cancelResult);

        Integer status = statusOf(orderId);
        Integer fulfillmentRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ?", Integer.class, orderId);
        int stock = stockOf(productId);
        if (fulfillmentRows == 1) {
            assertEquals(201, status);
            assertEquals(1, reviewPending(orderId));
            assertEquals(99, stock, "接单先成功库存不回补");
        } else {
            // 取消先成功：不得创建履约任务；库存释放一次
            assertEquals(0, fulfillmentRows, "取消先成功时不得有履约行");
            assertEquals(203, status, "模拟网关成功后订单关闭");
            assertEquals(100, stock, "取消先成功库存应释放一次");
        }
    }

    // ------------------------------------------------- 7. 已取货只联系商家

    @Test
    public void o7_pickedOrderCannotSelfCancel() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        int orderId = submitAndPay("o7", cartId);
        ok(fulfillmentService.accept(orderId, "admin:shop", "req-o7-acc"));
        ok(fulfillmentService.ready(orderId, 0, "admin:shop", "req-o7-ready"));
        ok(fulfillmentService.completePickup(orderId, "customer", true));
        Map<String, Object> resp = asMap(cancelService.customerCancel(userA, orderId,
                "req-o7-cancel", "晚了"));
        assertEquals(9022, errno(resp), "已取货订单应拒绝自助取消");
        assertEquals(401, statusOf(orderId).intValue());
    }

    @Test
    public void manualDeliveryPrintsAndCanRefundWithoutCancellingFulfillment() {
        createGoodsAndSku(100);
        int orderId = submitDeliveryAndPay("o8", addCartFor(userA, 1));
        ok(fulfillmentService.accept(orderId, "admin:shop", "req-o8-acc"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_delivery_task where order_id = ?", Integer.class, orderId));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId));

        var receiptTask = new org.linlinjava.litemall.db.domain.JxcOutboxTask();
        receiptTask.setOrderId(orderId);
        receiptTask.setTaskType("PRINT:INITIAL");
        String receipt = receiptRenderer.render(receiptTask);
        assertTrue(receipt.contains("结账单 · 外送"));
        assertTrue(receipt.contains("电话 13800000000"));
        assertTrue(receipt.replace("\n", "").contains("政远路菜市场"));
        assertTrue(!receipt.contains("手机尾号") && !receipt.contains("取餐码") && !receipt.contains("备注"));

        ok(cancelService.adminRefund(orderId, true, 300, true,
                "admin:owner", "req-o8-refund", "补偿差额"));
        assertEquals(300, refundedFen(orderId));
        assertEquals(201, statusOf(orderId));
        assertEquals("ACCEPTED", fulfillmentState(orderId));
        ok(fulfillmentService.ready(orderId, 0, "admin:shop", "req-o8-ready"));
        ok(fulfillmentService.completeDelivery(orderId, "admin:shop"));
        assertEquals(402, statusOf(orderId));
        assertEquals(9022, errno(asMap(cancelService.adminRefund(orderId, true, 100, false,
                "admin:owner", "req-o8-late-refund", "已完成"))));
    }

    @Test
    public void convertingReadyDeliveryAllocatesOnePickupCodeAndRefundsFreightOnce() {
        int orderId = submitDeliveryAndPay("convert-pickup", addCartFor(userA, 1));
        var accepted = ok(fulfillmentService.accept(orderId, "admin:shop", "convert-accept"));
        assertEquals(null, accepted.get("pickupCode"));
        ok(fulfillmentService.ready(orderId, 0, "admin:shop", "convert-ready"));
        var task = new org.linlinjava.litemall.db.domain.JxcOutboxTask();
        task.setOrderId(orderId);
        task.setTaskType("PRINT:REPRINT");
        assertTrue(!receiptRenderer.render(task).contains("取餐码"));

        ok(cancelService.convertPickup(orderId, "admin:shop", "convert", "customer-agreed"));
        var pickup = fulfillmentService.findByOrderId(orderId);
        assertEquals("READY", pickup.getState());
        assertEquals("PICKUP", pickup.getMode());
        assertEquals(2, pickup.getVersion());
        String code = pickup.getPickupCode();
        assertTrue(code.matches("03[0-9]{4}"));
        assertTrue(receiptRenderer.render(task).matches("(?s).*取餐码\s*\n\s*" + code + ".*"));
        Map<String, Object> detail = asMap(ok(customerOrders.detail(userA, orderId)).get("orderInfo"));
        assertEquals(code, detail.get("pickupCode"));
        assertEquals(true, detail.get("showPickupCode"));
        assertEquals(true, detail.get("canConfirmPickup"));

        ok(cancelService.convertPickup(orderId, "admin:shop", "convert", "customer-agreed"));
        assertEquals(code, fulfillmentService.findByOrderId(orderId).getPickupCode());
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_refund_record where order_id = ? and purpose = 'FREIGHT_DIFFERENCE'",
                Integer.class, orderId));
    }

    @Test
    public void refundWindowsAreModeSpecificAndFrozenAtPayment() {
        createGoodsAndSku(100);
        var saved = shopPolicy.refundWindows();
        try {
            shopPolicy.saveRefundWindows(new JxcShopPolicy.RefundWindows(5, 10));
            int pickup = submitAndPay("windp", addCartFor(userA, 1));
            int delivery = submitDeliveryAndPay("windd", addCartFor(userA, 1));
            shopPolicy.saveRefundWindows(new JxcShopPolicy.RefundWindows(0, 0));
            cancelService.setClock(fixedClock(BASE.plusMinutes(5)));
            assertEquals("REVIEW_PENDING", ok(cancelService.customerCancel(userA, pickup,
                    "req-window-pickup", "到达截止时间")).get("action"));
            assertEquals("AUTO_REFUND_FULL", ok(cancelService.customerCancel(userA, delivery,
                    "req-window-delivery", "外送窗口内")).get("action"));
            assertEquals(203, statusOf(delivery));
        } finally {
            shopPolicy.saveRefundWindows(saved);
            cancelService.setClock(fixedClock(BASE));
        }
    }

    private int reviewPending(int orderId) {
        return jdbcTemplate.queryForObject("select jxc_refund_review from litemall_order where id = ?",
                Integer.class, orderId);
    }

    // ------------------------------------------------- 9. 补款不触发首次打印/接单

    @Test
    public void o9_topupDoesNotRetriggerInitialPrint() {
        createGoodsAndSku(100);
        int cartId = addCartFor(userA, 1);
        int orderId = submitAndPay("o9", cartId);
        int printsBefore = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId);
        // 补款 300 分入账（purpose=TOPUP）
        jdbcTemplate.update("insert into jxc_topup_request (id, order_id, reason, amount_fen, status, expires_at, "
                + "version, created_at, updated_at) values (?, ?, '运费差额', 300, 'WAIT_PAY', "
                + "date_add(now(), interval 15 minute), 0, now(), now())", "TP" + RUN_ID + "1", orderId);
        var topup = jdbcTemplate.queryForMap("select * from jxc_topup_request where id = ?", "TP" + RUN_ID + "1");
        Object intent = payService.createTopupIntent(userA,
                topupRequestFrom(topup));
        String paySn = (String) ok(intent).get("paySn");
        ok(payService.confirmMock(userA, paySn, "req-o9-pay"));
        assertEquals(300, jdbcTemplate.queryForObject(
                "select paid_fen from jxc_payment where pay_sn = ?", Integer.class, paySn),
                "补款应独立入账");
        int printsAfter = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId);
        assertEquals(printsBefore, printsAfter, "补款不得重触发首次打印");
        assertEquals(201, statusOf(orderId).intValue(), "补款不得改变订单状态");
    }

    // ------------------------------------------------------------------ 夹具

    private org.linlinjava.litemall.db.domain.JxcTopupRequest topupRequestFrom(Map<String, Object> row) {
        var t = new org.linlinjava.litemall.db.domain.JxcTopupRequest();
        t.setId((String) row.get("id"));
        t.setOrderId(((Number) row.get("order_id")).intValue());
        t.setAmountFen(((Number) row.get("amount_fen")).intValue());
        t.setStatus((String) row.get("status"));
        return t;
    }

    /** 未接单自动全退 + Mock 回执结算（模拟控制器编排）。 */
    private void settle(int orderId) {
        refundService.setBehaviorForTest("ok");
        refundService.settleUnknownByOrder(orderId);
    }

    private int submitPickup(String tag, int cartId) {
        Map<String, Object> order = ok(submitService.submit(userA,
                "{\"submitKey\":\"k-" + RUN_ID + "-" + tag + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                        + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\"}"));
        return ((Number) order.get("orderId")).intValue();
    }

    private int submitAndPay(String tag, int cartId) {
        int orderId = submitPickup(tag, cartId);
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        ok(payService.confirmMock(userA, paySn, "req-pay-" + tag + "-" + RUN_ID));
        return orderId;
    }

    private int submitDeliveryAndPay(String tag, int cartId) {
        String quoteId = "DQO4" + RUN_ID + tag;
        jdbcTemplate.update("insert into jxc_delivery_quote (id, user_id, address_id, address_fingerprint, "
                        + "cart_fingerprint, amount_fen, provider, environment, status, expires_at, created_at, updated_at) "
                        + "values (?, ?, ?, 'x', 'x', 500, 'DADA', 'LOCAL', 'VALID', date_add(now(), interval 10 minute), now(), now())",
                quoteId, userA, addressA);
        // 指纹列用真实值：先算出
        var cart = jdbcTemplate.queryForMap("select product_id, number from litemall_cart where id = ?", cartId);
        var addr = jdbcTemplate.queryForMap("select * from litemall_address where id = ?", addressA);
        org.linlinjava.litemall.db.domain.LitemallCart cartLine = new org.linlinjava.litemall.db.domain.LitemallCart();
        cartLine.setProductId(((Number) cart.get("product_id")).intValue());
        cartLine.setNumber((short) ((Number) cart.get("number")).intValue());
        org.linlinjava.litemall.db.domain.LitemallAddress address = new org.linlinjava.litemall.db.domain.LitemallAddress();
        address.setId(addressA);
        address.setName((String) addr.get("name"));
        address.setTel((String) addr.get("tel"));
        address.setProvince((String) addr.get("province"));
        address.setCity((String) addr.get("city"));
        address.setCounty((String) addr.get("county"));
        address.setAddressDetail((String) addr.get("address_detail"));
        address.setLatitude(addr.get("latitude") == null ? null : new BigDecimal(addr.get("latitude").toString()));
        address.setLongitude(addr.get("longitude") == null ? null : new BigDecimal(addr.get("longitude").toString()));
        jdbcTemplate.update("update jxc_delivery_quote set address_fingerprint = ?, cart_fingerprint = ? where id = ?",
                org.linlinjava.litemall.core.jxc.JxcDeliveryQuoteService.addressFingerprint(userA, address),
                org.linlinjava.litemall.core.jxc.JxcDeliveryQuoteService.cartFingerprint(java.util.List.of(cartLine)),
                quoteId);
        Map<String, Object> order = ok(submitService.submit(userA,
                "{\"submitKey\":\"k-" + RUN_ID + "-" + tag + "\",\"mode\":\"delivery\",\"cartIds\":[" + cartId + "],"
                        + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\",\"quoteId\":\"" + quoteId + "\"}"));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        ok(payService.confirmMock(userA, paySn, "req-pay-" + tag + "-" + RUN_ID));
        return orderId;
    }

    private int createUser() {
        String username = "jxc" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "O4验证", "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, latitude, longitude, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, " +
                "39.714000, 117.304000, now(), now(), 0)",
                "O4收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        if (goodsId > 0) {
            return; // 已创建
        }
        String sn = "O4-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '个', ?, 0, 0, now(), now())",
                sn, "O4验证商品" + RUN_ID, PRICE);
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
                uid, goodsId, "O4-夹具", "O4验证商品", productId, PRICE, number, "[\"1份\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private int stockOf(int skuId) {
        return jdbcTemplate.queryForObject(
                "select number from litemall_goods_product where id = ?", Integer.class, skuId);
    }

    private Integer statusOf(int orderId) {
        return jdbcTemplate.queryForObject(
                "select order_status from litemall_order where id = ?", Integer.class, orderId);
    }

    private String fulfillmentState(int orderId) {
        return jdbcTemplate.queryForObject(
                "select state from jxc_order_fulfillment where order_id = ?", String.class, orderId);
    }

    private int refundedFen(int orderId) {
        Integer total = jdbcTemplate.queryForObject(
                "select coalesce(sum(refunded_fen), 0) from jxc_payment where order_id = ?", Integer.class, orderId);
        return total == null ? 0 : total;
    }

    private int reservedFen(int orderId) {
        Integer total = jdbcTemplate.queryForObject(
                "select coalesce(sum(refund_reserved_fen), 0) from jxc_payment where order_id = ?", Integer.class, orderId);
        return total == null ? 0 : total;
    }

    private String refundStatus(int orderId) {
        return jdbcTemplate.queryForObject(
                "select status from jxc_refund_record where order_id = ? order by id limit 1", String.class, orderId);
    }

    private String outRefundNoOf(int orderId) {
        return jdbcTemplate.queryForObject(
                "select out_refund_no from jxc_refund_record where order_id = ? order by id limit 1", String.class, orderId);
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

    private static Map<String, Object> ok(Object body) {
        Map<String, Object> map = asMap(body);
        assertEquals(0, errno(map), "期望成功，实际响应 " + map);
        return asMap(map.get("data"));
    }

    private static int errno(Map<String, Object> map) {
        return ((Number) map.get("errno")).intValue();
    }
}
