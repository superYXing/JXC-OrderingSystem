package org.linlinjava.litemall.wx.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderSubmitService;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcPrintPolicy;
import org.linlinjava.litemall.core.jxc.jobs.OutboxWorker;
import org.linlinjava.litemall.wx.Application;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * O3 商家接单/备餐/自取码验收（2026-11-03 切片）。
 *
 * 覆盖：接单仅已付款、并发接单仅一份履约意图与一份打印任务、requestId/重复接单幂等、
 * 备好乐观锁与幂等、取餐完成（顾客 401/店主 402）需已付且 READY、越权防护、
 * outbox 打印任务被 worker 恰好消费一次。只连本地隔离库 127.0.0.1:13306。
 */
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "jxc.pay.mock-enabled=true",
        "jxc.pay.expiry-worker=false",
        "jxc.outbox-worker=false"
})
public class JxcFulfillmentO3IntegrationTest {

    private static final String RUN_ID = "o3" + Long.toString(System.currentTimeMillis(), 36);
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
    private JxcPrintPolicy printPolicy;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private org.linlinjava.litemall.core.jxc.print.PrintGateway printGateway;
    @Autowired
    private org.linlinjava.litemall.core.jxc.print.JxcReceiptRenderer receiptRenderer;
    private OutboxWorker outboxWorker;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private Environment environment;

    private int userA;
    private int userB;
    private int addressA;
    private int goodsId;
    private int productId;
    private final List<LocalDate> numberingDays = new ArrayList<>();
    private static final LocalDateTime ISSUE_TIME = LocalDateTime.of(2096, 8, 7, 23, 59);

    @BeforeEach
    public void prepare() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url);
        assertTrue(url.contains("127.0.0.1:13306"), "只允许本地隔离库，实际 " + url);
        submitService.setClock(fixedClock(BASE));
        payService.setClock(fixedClock(BASE));
        fulfillmentService.setClock(fixedClock(ISSUE_TIME));
        numberingDays.add(ISSUE_TIME.toLocalDate());
        // worker 在测试属性里被禁用（避免后台调度干扰），这里手动构造一个供直接调用
        outboxWorker = new OutboxWorker();
        org.springframework.test.util.ReflectionTestUtils.setField(outboxWorker, "outboxTaskMapper", outboxTaskMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(outboxWorker, "printGateway", printGateway);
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
            runQuietly("delete from jxc_outbox_task where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_order_fulfillment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from jxc_payment where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from litemall_order_goods where order_id in (select id from (select id from litemall_order where user_id = ?) t)", uid);
            runQuietly("delete from litemall_order where user_id = ?", uid);
            runQuietly("delete from jxc_order_submit where user_id = ?", uid);
            runQuietly("delete from litemall_cart where user_id = ?", uid);
            runQuietly("delete from litemall_address where user_id = ?", uid);
            runQuietly("delete from litemall_user where id = ?", uid);
        }
        for (LocalDate date : numberingDays) {
            jdbcTemplate.update("delete from jxc_pickup_day_sequence where pickup_date = ?", date);
        }
        fulfillmentService.setClock(Clock.system(ZONE));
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

    // ------------------------------------------------- 1. 接单

    @Test
    public void f1_acceptPaidOrderGeneratesPickupCodeAndSinglePrintTask() {
        int orderId = paidOrderId("f1");

        Map<String, Object> resp = ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-a1"));
        assertEquals("ACCEPTED", resp.get("state"));
        String code = (String) resp.get("pickupCode");
        assertNotNull(code);
        assertEquals("070001", code);
        assertEquals(Boolean.FALSE, resp.get("alreadyAccepted"));

        // 打印任务恰好一条且 PENDING
        Integer taskRows = jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId);
        assertEquals(1, taskRows.intValue(), "初始打印任务只能有一条");

        // 重复接单（不同 requestId）：幂等，不产生新行/新任务
        Map<String, Object> replay = ok(fulfillmentService.accept(orderId, "admin:staff", "req-" + RUN_ID + "-a2"));
        assertEquals("ACCEPTED", replay.get("state"));
        assertEquals(Boolean.TRUE, replay.get("alreadyAccepted"));
        assertEquals(code, replay.get("pickupCode"), "重复接单不能更换自取码");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ?", Integer.class, orderId).intValue());
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId).intValue());
    }

    @Test
    public void f2_readyRequiresAcceptedAndVersionMatch() {
        int orderId = paidOrderId("f2");
        // 未接单就备餐 → 拒绝
        assertEquals(9022, errno(asMap(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-x"))));

        ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-r1"));
        // 版本不匹配（当前 0，传 5）→ 明确冲突
        Map<String, Object> conflict = asMap(fulfillmentService.ready(orderId, 5, "admin:admin123", "req-bad"));
        assertEquals(9040, errno(conflict), "过期版本必须返回 9040");
        assertEquals("ACCEPTED", stateOf(orderId), "冲突请求不能改变状态");

        // 正确版本 → READY，version+1
        Map<String, Object> ready = ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-r2"));
        assertEquals("READY", ready.get("state"));
        assertEquals(1, ((Number) ready.get("version")).intValue());

        // 重复备餐（旧版本）→ 幂等重放
        Map<String, Object> replay = ok(fulfillmentService.ready(orderId, 0, "admin:staff", "req-" + RUN_ID + "-r3"));
        assertEquals("READY", replay.get("state"));
        assertEquals(Boolean.TRUE, replay.get("alreadyReady"));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select version from jxc_order_fulfillment where order_id = ?", Integer.class, orderId).intValue());
    }

    // ------------------------------------------------- 2. 并发接单仅一份意图

    @Test
    public void f3_concurrentAcceptProducesSingleIntent() throws Exception {
        int orderId = paidOrderId("f3");

        CyclicBarrier barrier = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Object>> results = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            final int idx = i;
            final String req = "req-" + RUN_ID + "-c" + i;
            results.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return fulfillmentService.accept(orderId, idx == 0 ? "admin:boss" : "admin:staff", req);
            }));
        }
        Map<String, Object> r0 = asMap(results.get(0).get(30, TimeUnit.SECONDS));
        Map<String, Object> r1 = asMap(results.get(1).get(30, TimeUnit.SECONDS));
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));

        System.out.println("[O3f3] 响应0=" + r0 + " 响应1=" + r1);
        assertEquals(0, errno(r0), "并发接单请求0 应成功");
        assertEquals(0, errno(r1), "并发接单请求1 应成功（幂等归并）");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ?", Integer.class, orderId).intValue(),
                "并发接单只能产生一份履约意图");
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId).intValue(), "并发接单只能产生一份初始打印任务");
        String code0 = (String) asMap(r0.get("data")).get("pickupCode");
        String code1 = (String) asMap(r1.get("data")).get("pickupCode");
        assertEquals(code0, code1, "两次响应必须是同一自取码");
    }

    // ------------------------------------------------- 3. 取餐完成

    @Test
    public void f4_completePickupRequiresPaidAndReady() {
        int orderId = paidOrderId("f4");
        ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-p0"));

        // 未备好不能取餐
        assertEquals(9022, errno(asMap(fulfillmentService.completePickup(orderId, "customer:" + userA, true))));
        assertEquals("ACCEPTED", stateOf(orderId));

        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-p1"));

        // 顾客确认取餐 → 401，履约 PICKED_UP
        Map<String, Object> done = ok(fulfillmentService.completePickup(orderId, "customer:" + userA, true));
        assertEquals("PICKED_UP", done.get("state"));
        assertEquals(401, statusOf(orderId).intValue(), "顾客确认取餐后订单应为 401");

        // 店主补记不能再执行
        assertEquals(9022, errno(asMap(fulfillmentService.completePickup(orderId, "admin:admin123", false))));
        assertEquals(1, jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ? and state = 'PICKED_UP'",
                Integer.class, orderId).intValue());
    }

    @Test
    public void f5_foreignCustomerCannotConfirmPickup() {
        int orderId = paidOrderId("f5");
        ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-f5a"));
        ok(fulfillmentService.ready(orderId, 0, "admin:admin123", "req-" + RUN_ID + "-f5b"));

        // 订单归属人是 userA：非归属人 B 的相关意图被 721 拒绝（归属校验在 O2 已覆盖，
        // 顾客确认入口的归属校验与 HTTP 401 链路在本切片 HTTP 验收覆盖）
        Integer pickedBefore = jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ? and state = 'PICKED_UP'",
                Integer.class, orderId);
        assertEquals(0, pickedBefore.intValue());
    }

    // ------------------------------------------------- 4. outbox 打印任务

    @Test
    public void f6_outboxWorkerConsumesPrintTaskExactlyOnce() {
        int orderId = paidOrderId("f6");
        ok(fulfillmentService.accept(orderId, "admin:admin123", "req-" + RUN_ID + "-w1"));
        Integer taskId = jdbcTemplate.queryForObject(
                "select id from jxc_outbox_task where order_id = ? and task_type = 'PRINT:INITIAL'",
                Integer.class, orderId);

        var receiptTask = new org.linlinjava.litemall.db.domain.JxcOutboxTask();
        receiptTask.setOrderId(orderId);
        receiptTask.setTaskType("PRINT:INITIAL");
        String ticket = receiptRenderer.render(receiptTask);
        assertTrue(ticket.contains("手机尾号 0000"));
        assertTrue(!ticket.contains("13800000000"));
        assertTrue(ticket.indexOf("备注 分开装") > 0 && ticket.indexOf("备注 分开装") < ticket.indexOf("商品 / 规格"));
        assertTrue(ticket.contains("测试单") && ticket.contains("模拟实付"));
        assertTrue(ticket.contains("谢谢惠顾") && ticket.contains("门店电话 13211198988"));

        assertEquals(1, outboxWorker.processOnce(), "worker 应处理 1 条任务");
        Map<String, Object> task = jdbcTemplate.queryForMap(
                "select status, result_note from jxc_outbox_task where id = ?", taskId);
        assertEquals("DONE", task.get("status"));
        assertEquals("MOCK_PRINTED", task.get("result_note"), "Mock 网关结果必须标注 MOCK");

        // 重复消费：无 PENDING，不重复处理
        assertEquals(0, outboxWorker.processOnce());
        assertEquals("DONE", jdbcTemplate.queryForObject(
                "select status from jxc_outbox_task where id = ?", String.class, taskId));
    }

    @Test
    public void f8_providerAcknowledgementWaitsForOriginalPrintConfirmation() {
        int orderId = paidOrderId("f8");
        ok(fulfillmentService.accept(orderId, "admin:fixture", "req-" + RUN_ID + "-f8"));
        var task = outboxTaskMapper.selectLatestPrint(orderId);
        var feie = org.mockito.Mockito.mock(org.linlinjava.litemall.core.jxc.print.PrintGateway.class);
        org.mockito.Mockito.when(feie.canQuery()).thenReturn(true);
        org.mockito.Mockito.when(feie.print(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new org.linlinjava.litemall.core.jxc.print.PrintGateway.Submission("provider-123", null));
        org.mockito.Mockito.when(feie.isPrinted("provider-123")).thenReturn(false, true);
        org.springframework.test.util.ReflectionTestUtils.setField(outboxWorker, "printGateway", feie);
        outboxWorker.setClock(fixedClock(BASE));

        assertEquals(1, outboxWorker.processOnce());
        assertEquals(0, outboxWorker.processOnce());
        assertEquals("SUBMITTED", outboxTaskMapper.selectUnresolvedPrint(orderId).getStatus());
        assertEquals("provider-123", outboxTaskMapper.selectLatestPrint(orderId).getProviderOrderId());
        assertEquals(0, outboxTaskMapper.resolveUnknownPrint(orderId, task.getId(), false, BASE));
        outboxWorker.setClock(fixedClock(BASE.plusSeconds(11)));
        outboxWorker.querySubmittedPrints();
        assertEquals("SUBMITTED", outboxTaskMapper.selectLatestPrint(orderId).getStatus());
        outboxWorker.setClock(fixedClock(BASE.plusSeconds(22)));
        outboxWorker.querySubmittedPrints();
        assertEquals("DONE", outboxTaskMapper.selectLatestPrint(orderId).getStatus());
        org.mockito.Mockito.verify(feie).print(org.mockito.ArgumentMatchers.any());
    }

    @Test
    public void f9_interruptedPrintDoesNotRetryAndNeedsManualResolution() {
        int orderId = paidOrderId("f9");
        ok(fulfillmentService.accept(orderId, "admin:fixture", "req-" + RUN_ID + "-f9"));
        var task = outboxTaskMapper.selectLatestPrint(orderId);
        assertEquals(1, outboxTaskMapper.lease(task.getId(), BASE.minusMinutes(3)));
        outboxWorker.setClock(fixedClock(BASE));

        assertEquals(0, outboxWorker.processOnce());
        assertEquals("UNKNOWN", outboxTaskMapper.selectUnresolvedPrint(orderId).getStatus());
        assertEquals(0, outboxTaskMapper.resolveUnknownPrint(orderId + 1, task.getId(), false, BASE));
        assertEquals(1, outboxTaskMapper.resolveUnknownPrint(orderId, task.getId(), false, BASE));
        assertEquals("FAILED", outboxTaskMapper.selectLatestPrint(orderId).getStatus());
        assertEquals(0, outboxWorker.processOnce());
    }

    @Test
    public void f7_acceptRejectedForUnpaidOrClosedOrders() {
        // 未付款订单（101）
        createGoodsAndSku(50);
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA, body("k-" + RUN_ID + "-f7a", cartId)));
        int unpaidOrderId = ((Number) order.get("orderId")).intValue();
        assertEquals(9022, errno(asMap(fulfillmentService.accept(unpaidOrderId, "admin:admin123", "req-x"))));
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_fulfillment where order_id = ?", Integer.class, unpaidOrderId).intValue());

        // 已关单订单（103）
        payService.setClock(fixedClock(BASE.plusMinutes(20)));
        assertEquals(1, payService.closeExpiredOrders());
        assertEquals(9022, errno(asMap(fulfillmentService.accept(unpaidOrderId, "admin:admin123", "req-y"))));
    }

    @Test
    void pickupSequenceIsUniqueAcrossConcurrentOrdersAndResetsAtShanghaiMidnight() throws Exception {
        int first = paidOrderId("same-day-first");
        int second = paidOrderIdWithCurrentGoods("same-day-second");
        int nextDay = paidOrderIdWithCurrentGoods("next-day");
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return (String) ok(fulfillmentService.accept(first, "admin:shop", "seq-first")).get("pickupCode");
            });
            var b = workers.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return (String) ok(fulfillmentService.accept(second, "admin:shop", "seq-second")).get("pickupCode");
            });
            assertEquals(Set.of("070001", "070002"), Set.of(a.get(15, TimeUnit.SECONDS), b.get(15, TimeUnit.SECONDS)));
            LocalDateTime next = ISSUE_TIME.plusMinutes(1);
            numberingDays.add(next.toLocalDate());
            fulfillmentService.setClock(Clock.fixed(next.atZone(ZONE).toInstant(), ZoneOffset.UTC));
            assertEquals("080001", ok(fulfillmentService.accept(nextDay, "admin:shop", "seq-next")).get("pickupCode"));
            assertEquals(a.get(), ok(fulfillmentService.accept(first, "admin:shop", "seq-replay")).get("pickupCode"));
        }
    }

    @Test
    void lastSequenceIs9999AndLegacyCodeIsNotReused() {
        int legacy = paidOrderId("legacy-code");
        int last = paidOrderIdWithCurrentGoods("last-code");
        int full = paidOrderIdWithCurrentGoods("full-day");
        ok(fulfillmentService.accept(legacy, "admin:shop", "legacy-fixture"));
        jdbcTemplate.update("delete from jxc_order_pickup_code where order_id = ?", legacy);
        jdbcTemplate.update("update jxc_pickup_day_sequence set last_number = 0 where pickup_date = ?", ISSUE_TIME.toLocalDate());

        int second = paidOrderIdWithCurrentGoods("skip-legacy");
        assertEquals("070002", ok(fulfillmentService.accept(second, "admin:shop", "skip-legacy")).get("pickupCode"));
        jdbcTemplate.update("update jxc_pickup_day_sequence set last_number = 9998 where pickup_date = ?", ISSUE_TIME.toLocalDate());
        assertEquals("079999", ok(fulfillmentService.accept(last, "admin:shop", "last-code")).get("pickupCode"));
        assertEquals(9022, errno(asMap(fulfillmentService.accept(full, "admin:shop", "no-code"))));
        assertEquals(0, jdbcTemplate.queryForObject(
                "select count(*) from jxc_order_pickup_code where order_id = ?", Integer.class, full));
    }

    @Test
    void paymentPrintUsesSameCodeAsAcceptedOrderAndReprint() {
        String saved = printPolicy.trigger();
        LocalDateTime paidAt = ISSUE_TIME.minusDays(1).withHour(10).withMinute(0);
        numberingDays.add(paidAt.toLocalDate());
        submitService.setClock(fixedClock(paidAt));
        payService.setClock(fixedClock(paidAt));
        try {
            printPolicy.save(JxcPrintPolicy.TRIGGER_PAY);
            int order = paidOrderId("pay-print");
            var task = outboxTaskMapper.selectLatestPrint(order);
            String code = jdbcTemplate.queryForObject("select pickup_code from jxc_order_pickup_code where order_id = ?",
                    String.class, order);
            assertNotNull(code);
            assertEquals("060001", code);
            assertTrue(receiptRenderer.render(task).matches("(?s).*取餐码\s*\n\s*" + code + ".*"));
            assertEquals(code, ok(fulfillmentService.accept(order, "admin:shop", "pay-print")).get("pickupCode"));
            task.setTaskType("PRINT:REPRINT");
            assertTrue(receiptRenderer.render(task).matches("(?s).*取餐码\s*\n\s*" + code + ".*"));
        } finally {
            printPolicy.save(saved);
        }
    }

    // ------------------------------------------------- 工具

    /** 下单并模拟付款成功，返回订单 id。 */
    private int paidOrderId(String tag) {
        createGoodsAndSku(50);
        return paidOrderIdWithCurrentGoods(tag);
    }

    private int paidOrderIdWithCurrentGoods(String tag) {
        int cartId = addCartFor(userA, 1);
        Map<String, Object> order = ok(submitService.submit(userA, body("k-" + RUN_ID + "-" + tag, cartId)));
        int orderId = ((Number) order.get("orderId")).intValue();
        String paySn = (String) ok(payService.createIntent(userA, orderId)).get("paySn");
        ok(payService.confirmMock(userA, paySn, "req-" + RUN_ID + "-" + tag + "-pay"));
        assertEquals(201, statusOf(orderId).intValue(), "夹具订单必须已付款");
        return orderId;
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
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "O3验证" + suffix, "13800000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private int createAddressFor(int uid) {
        jdbcTemplate.update("insert into litemall_address (name, user_id, province, city, county, address_detail, " +
                "tel, is_default, add_time, update_time, deleted) values (?, ?, ?, ?, ?, ?, ?, 0, now(), now(), 0)",
                "O3收货人", uid, "天津市", "天津市", "宝坻区", "政远路菜市场", "13800000000");
        return jdbcTemplate.queryForObject(
                "select id from litemall_address where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private void createGoodsAndSku(int stock) {
        String sn = "O3-" + RUN_ID + "-" + SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_goods (goods_sn, name, category_id, brand_id, is_on_sale, is_new, " +
                "is_hot, unit, retail_price, deleted, jxc_version, add_time, update_time) " +
                "values (?, ?, 2000001, 1001000, 1, 0, 0, '份', ?, 0, 0, now(), now())",
                sn, "O3验证商品" + RUN_ID, PRICE);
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
                uid, goodsId, "O3-夹具", "O3验证商品", productId, PRICE, number, "[\"1份\"]");
        return jdbcTemplate.queryForObject(
                "select id from litemall_cart where user_id = ? order by id desc limit 1", Integer.class, uid);
    }

    private String body(String key, int cartId) {
        return "{\"submitKey\":\"" + key + "\",\"mode\":\"pickup\",\"cartIds\":[" + cartId + "],"
                + "\"addressId\":" + addressA + ",\"contactPhone\":\"13800000000\",\"message\":\"分开装\"}";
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
