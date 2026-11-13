package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcPayment;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.LitemallOrderGoods;
import org.linlinjava.litemall.db.service.LitemallGoodsProductService;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * O2 本地支付与超时关单。
 *
 * 关键约束（补充契约 §订单/资金；O2 切片口径）：
 * 1. 付款金额只认服务端订单快照（actual_price → amountFen），客户端提交金额一律忽略；
 * 2. 付款截止时间在创建订单时按当时政策固化到订单行（pay_deadline），
 *    改门店配置只影响之后新建的订单；原键重试、列表、详情读同一值；
 * 3. 模拟确认仅在隔离本地环境启用（jxc.pay.mock-enabled=true，默认 false），
 *    未接真实微信支付前不产生任何真实资金行为；
 * 4. 重复确认只生效一次：订单 CAS（101→201）与支付行 CAS（WAIT_PAY→SUCCESS）双重保证，
 *    并发确认输的一方重读后返回与赢家一致的响应；
 * 5. 超时关单 CAS（101→103）与付款确认 CAS 竞争同一订单行，只有一方能完成状态迁移；
 *    关单与库存释放同事务，CAS 成功才释放，重复执行只释放一次；
 *    已付款订单不会被超时任务关单或释放库存；
 * 6. 闭店/暂停营业不影响付款：确认与关单都不检查营业时间，只看订单自己的截止时间。
 */
@Service
public class JxcPayService {

    private static final Logger logger = LoggerFactory.getLogger(JxcPayService.class);

    private static final DateTimeFormatter OFFSET_ISO = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private JxcPaymentMapper paymentMapper;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallOrderGoodsService orderGoodsService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcPrintPolicy printPolicy;

    @Value("${jxc.pay.mock-enabled:false}")
    private boolean mockEnabled;

    private Clock clock = Clock.systemDefaultZone();

    /** 测试注入固定时钟，避免用例依赖真实时间。 */
    public void setClock(Clock clock) {
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 支付意图

    /**
     * 发起支付意图：只允许本人、未付款、未过截止时间的订单。
     * 同一订单重复发起返回同一意图（不产生新 paySn）。
     */
    public Object createIntent(Integer userId, Integer orderId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }
        LitemallOrder order = orderService.findById(orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        if (order.getOrderStatus() == null || order.getOrderStatus() != 101) {
            return JxcOrderCode.stateNotAllowed("订单当前状态不可付款");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime deadline = orderMapper.selectPayDeadline(orderId);
        if (deadline != null && now.isAfter(deadline)) {
            return JxcOrderCode.stateNotAllowed("已超付款期限，订单将自动关闭");
        }

        JxcPayment existing = paymentMapper.selectWaitPayByOrder(orderId);
        if (existing != null) {
            return ResponseUtil.ok(intentData(existing, deadline));
        }

        JxcPayment payment = new JxcPayment();
        payment.setOrderId(orderId);
        payment.setUserId(userId);
        payment.setAmountFen(toFen(order.getActualPrice()));
        payment.setStatus("WAIT_PAY");
        payment.setCreatedAt(now);
        payment.setUpdatedAt(now);
        try {
            payment.setPaySn(generatePaySn());
            paymentMapper.insert(payment);
        } catch (DuplicateKeyException e) {
            // paySn 撞号重试一次即可，概率极低
            payment.setPaySn(generatePaySn());
            paymentMapper.insert(payment);
        }
        return ResponseUtil.ok(intentData(payment, deadline));
    }

    // ------------------------------------------------------------------ O4 补款意图

    /**
     * 补款支付意图：金额取补款请求快照；与原款独立记账（purpose=TOPUP）。
     * 同一补款请求重复发起返回同一意图。
     */
    public Object createTopupIntent(Integer userId, org.linlinjava.litemall.db.domain.JxcTopupRequest topup) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (!mockEnabled) {
            return JxcOrderCode.mockPayDisabled();
        }
        JxcPayment existing = paymentMapper.selectWaitPayByOrder(topup.getOrderId());
        if (existing != null && "TOPUP".equals(existing.getPurpose())
                && existing.getAmountFen().equals(topup.getAmountFen())) {
            return ResponseUtil.ok(intentData(existing, null));
        }
        LocalDateTime now = LocalDateTime.now(clock);
        JxcPayment payment = new JxcPayment();
        payment.setOrderId(topup.getOrderId());
        payment.setUserId(userId);
        payment.setAmountFen(topup.getAmountFen());
        payment.setPurpose("TOPUP");
        payment.setStatus("WAIT_PAY");
        payment.setCreatedAt(now);
        payment.setUpdatedAt(now);
        try {
            payment.setPaySn(generatePaySn());
            paymentMapper.insert(payment);
        } catch (DuplicateKeyException e) {
            payment.setPaySn(generatePaySn());
            paymentMapper.insert(payment);
        }
        topupMapper.markStatus(topup.getId(), "WAIT_PAY", payment.getId(), now);
        return ResponseUtil.ok(intentData(payment, null));
    }

    @Autowired
    private org.linlinjava.litemall.db.dao.JxcTopupRequestMapper topupMapper;

    // ------------------------------------------------------------------ 模拟确认

    /**
     * 本地模拟支付确认（模拟网关回执 SUCCESS）。
     * 幂等：重复确认返回与首次一致的响应，不产生新的资金/状态变更。
     */
    public Object confirmMock(Integer userId, String paySn, String requestId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (!mockEnabled) {
            return JxcOrderCode.mockPayDisabled();
        }
        if (paySn == null || paySn.trim().isEmpty()) {
            return ResponseUtil.badArgument();
        }
        JxcPayment payment = paymentMapper.selectByPaySn(paySn.trim());
        if (payment == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!payment.getUserId().equals(userId)) {
            return ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的支付");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doConfirm(payment, requestId, now));
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doConfirm(JxcPayment payment, String requestId, LocalDateTime now) {
        // 幂等重放：已确认的意图原样返回，不再改任何状态
        if ("SUCCESS".equals(payment.getStatus())) {
            return ResponseUtil.ok(paidData(payment));
        }
        if ("CLOSED".equals(payment.getStatus())) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单已关闭，支付未生效");
        }
        if ("TOPUP".equals(payment.getPurpose())) {
            // O4 补款：每笔独立支付，不推进订单状态、不触发首次打印/接单
            paymentMapper.markSuccess(payment.getId(), requestId, now);
            payment.setStatus("SUCCESS");
            payment.setPaidFen(payment.getAmountFen());
            payment.setConfirmedAt(now);
            logger.info("补款支付成功 orderId=" + payment.getOrderId() + " paySn=" + payment.getPaySn()
                    + " amountFen=" + payment.getAmountFen());
            return ResponseUtil.ok(paidData(payment));
        }
        // 订单 CAS：未付款且未过截止时间才推进；与超时关单互斥，只有一方影响 1 行
        int rows = orderMapper.markPaid(payment.getOrderId(), now, now);
        if (rows == 0) {
            LitemallOrder current = orderService.findById(payment.getOrderId());
            if (current != null && current.getOrderStatus() != null && current.getOrderStatus() == 201) {
                // 并发确认：对方 CAS 成功，本次幂等归并为同一结果
                paymentMapper.markSuccess(payment.getId(), requestId, now);
                payment.setStatus("SUCCESS");
                payment.setPaidFen(payment.getAmountFen());
                payment.setConfirmedAt(now);
                return ResponseUtil.ok(paidData(payment));
            }
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单已超时关闭，支付未生效");
        }
        paymentMapper.markSuccess(payment.getId(), requestId, now);
        payment.setStatus("SUCCESS");
        payment.setPaidFen(payment.getAmountFen());
        payment.setConfirmedAt(now);
        // O5 打印策略=PAY：付款成功即登记初始打印任务（业务键唯一，幂等）
        if (printPolicy.isTriggerPay()) {
            JxcOutboxTask task = new JxcOutboxTask();
            task.setBusinessKey("ORDER:" + payment.getOrderId() + ":PRINT:INITIAL");
            task.setTaskType("PRINT:INITIAL");
            task.setOrderId(payment.getOrderId());
            task.setPayload("小票摘要 orderSn（付款后打印策略）");
            task.setStatus("PENDING");
            task.setCreatedAt(now);
            task.setUpdatedAt(now);
            try {
                outboxTaskMapper.insert(task);
            } catch (DuplicateKeyException ignored) {
                // 接单路径已建过任务
            }
        }
        logger.info("模拟支付确认成功 orderId=" + payment.getOrderId() + " paySn=" + payment.getPaySn()
                + " amountFen=" + payment.getAmountFen());
        return ResponseUtil.ok(paidData(payment));
    }

    // ------------------------------------------------------------------ 超时关单

    /**
     * 关闭到期未付款订单并同事务释放库存；返回本轮实际关单数。
     * 可重复执行：CAS 保证每张订单只关一次、库存只释放一次。
     */
    public int closeExpiredOrders() {
        return closeExpiredOrders(this.clock);
    }

    /** 指定时钟的关单（worker 用服务时钟；并发测试用独立时钟构造真实竞争）。 */
    public int closeExpiredOrders(Clock closeClock) {
        LocalDateTime now = LocalDateTime.now(closeClock);
        List<Integer> ids = orderMapper.selectExpiredOrderIds(now, 100);
        int closed = 0;
        for (Integer orderId : ids) {
            Integer result = transactionTemplate.execute(tx -> closeOne(orderId, now));
            if (result != null && result == 1) {
                closed++;
            }
        }
        if (closed > 0) {
            logger.info("超时关单完成 count=" + closed);
        }
        return closed;
    }

    /** 关单事务体：CAS 成功才释放库存并作废未确认支付意图。 */
    private int closeOne(Integer orderId, LocalDateTime now) {
        int rows = orderMapper.markAutoCancel(orderId, now, now);
        if (rows == 0) {
            // 已被付款确认抢先、或被另一轮关单处理；不能释放库存
            return 0;
        }
        List<LitemallOrderGoods> lines = orderGoodsService.queryByOid(orderId);
        for (LitemallOrderGoods line : lines) {
            productService.addStock(line.getProductId(), line.getNumber());
        }
        JxcPayment pending = paymentMapper.selectWaitPayByOrder(orderId);
        if (pending != null) {
            paymentMapper.markClosed(pending.getId(), now);
        }
        return 1;
    }

    // ------------------------------------------------------------------ 内部工具

    private static int toFen(java.math.BigDecimal amount) {
        if (amount == null) {
            return 0;
        }
        return amount.movePointRight(2).intValueExact();
    }

    private static String generatePaySn() {
        return "PAY" + System.currentTimeMillis() + ThreadLocalRandom.current().nextInt(100, 1000);
    }

    private static Map<String, Object> intentData(JxcPayment payment, LocalDateTime deadline) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paySn", payment.getPaySn());
        data.put("orderId", payment.getOrderId());
        data.put("amountFen", payment.getAmountFen());
        data.put("status", payment.getStatus());
        if (deadline != null) {
            data.put("payDeadline", toOffsetText(deadline));
        }
        return data;
    }

    private static Map<String, Object> paidData(JxcPayment payment) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", payment.getOrderId());
        data.put("paySn", payment.getPaySn());
        data.put("amountFen", payment.getAmountFen());
        data.put("status", "SUCCESS");
        data.put("paidAt", payment.getConfirmedAt() == null ? null : toOffsetText(payment.getConfirmedAt()));
        return data;
    }

    /** ISO8601 带时区（契约：营业和到期日按 Asia/Shanghai）。 */
    private static String toOffsetText(LocalDateTime value) {
        return value.atOffset(ZoneId.of("Asia/Shanghai").getRules().getOffset(value)).format(OFFSET_ISO);
    }
}
