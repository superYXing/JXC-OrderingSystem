package org.linlinjava.litemall.core.jxc;

import com.github.binarywang.wxpay.exception.WxPayException;
import org.linlinjava.litemall.core.jxc.pay.WxPayGateway;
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
import org.linlinjava.litemall.db.service.LitemallUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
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
    @Autowired
    private JxcPickupCodeService pickupCodes;
    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @org.springframework.beans.factory.annotation.Value("${jxc.order.revised-flow:false}")
    private boolean revisedFlow;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private LitemallUserService userService;
    @Autowired
    private ObjectProvider<WxPayGateway> wechat;
    @Autowired
    private JxcRefundService refundService;

    @Value("${jxc.pay.mock-enabled:false}")
    private boolean mockEnabled;
    @Autowired
    private org.springframework.core.env.Environment environment;

    private boolean mockAllowed() {
        return mockEnabled && !environment.matchesProfiles("cloud | prod | production");
    }

    private Clock clock = Clock.system(ZoneId.of("Asia/Shanghai"));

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
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway != null) {
            try {
                return transactionTemplate.execute(tx -> createWechatIntent(userId, orderId));
            } catch (JxcSubmitException e) {
                return ResponseUtil.fail(e.getErrno(), e.getMessage());
            }
        }
        if (!mockAllowed()) {
            return JxcOrderCode.mockPayDisabled();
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

    private Object createWechatIntent(Integer userId, Integer orderId) {
        if (orderMapper.lockOrder(orderId) == null) {
            return ResponseUtil.badArgumentValue();
        }
        LitemallOrder order = orderService.findById(orderId);
        if (order == null || !Objects.equals(order.getUserId(), userId)) {
            return ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime deadline = orderMapper.selectPayDeadline(orderId);
        if (!Short.valueOf((short) 101).equals(order.getOrderStatus()) || deadline == null
                || !now.isBefore(deadline)) {
            return JxcOrderCode.stateNotAllowed("订单当前状态不可付款");
        }
        var user = userService.findById(userId);
        String openId = user == null ? null : user.getWeixinOpenid();
        if (openId == null || openId.isBlank() || openId.startsWith("local_")) {
            return JxcOrderCode.stateNotAllowed("请使用微信重新登录后付款");
        }
        JxcPayment payment = paymentMapper.selectWechatByOrder(orderId);
        if (payment == null) {
            payment = new JxcPayment();
            payment.setPaySn("W" + UUID.randomUUID().toString().replace("-", "").substring(0, 31));
            payment.setOrderId(orderId);
            payment.setUserId(userId);
            payment.setAmountFen(toFen(order.getActualPrice()));
            payment.setStatus("WAIT_PAY");
            payment.setProvider("WECHAT");
            payment.setPayerOpenId(openId);
            payment.setCreatedAt(now);
            payment.setUpdatedAt(now);
            paymentMapper.insert(payment);
        }
        if (!"WAIT_PAY".equals(payment.getStatus()) || !openId.equals(payment.getPayerOpenId())) {
            return JxcOrderCode.stateNotAllowed("支付状态已变化，请刷新订单");
        }
        try {
            Map<String, Object> data = intentData(payment, deadline);
            data.put("wechatPayment", wechat.getObject().prepay(payment.getPaySn(), openId,
                    payment.getAmountFen(), toOffsetText(deadline)));
            return ResponseUtil.ok(data);
        } catch (WxPayException e) {
            // 保留支付单号。预下单结果未知时，继续付款和关单均引用原单。
            return JxcOrderCode.stateNotAllowed("微信暂未返回支付参数，请刷新订单后重试");
        }
    }

    public Object queryWechat(Integer userId, String paySn) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        JxcPayment payment = paySn == null ? null : paymentMapper.selectByPaySn(paySn);
        if (payment == null || !Objects.equals(payment.getUserId(), userId)) {
            return ResponseUtil.badArgumentValue();
        }
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway == null || !"WECHAT".equals(payment.getProvider())) {
            return JxcOrderCode.stateNotAllowed("微信支付未配置");
        }
        if (!"SUCCESS".equals(payment.getStatus())) {
            try {
                WxPayGateway.Payment result = gateway.queryPayment(paySn);
                if (!gateway.owns(result) || !paySn.equals(result.tradeNo())) {
                    return JxcOrderCode.stateNotAllowed("支付结果待确认，请刷新订单");
                }
                if ("SUCCESS".equals(result.status())) {
                    acceptWechatReceipt(result);
                    payment = paymentMapper.selectByPaySn(paySn);
                }
            } catch (WxPayException | IllegalArgumentException e) {
                return JxcOrderCode.stateNotAllowed("支付结果待确认，请刷新订单");
            }
        }
        LitemallOrder order = orderService.findById(payment.getOrderId());
        String status = "SUCCESS".equals(payment.getStatus()) && order != null
                && (order.getOrderStatus() == 102 || order.getOrderStatus() == 103)
                ? "REFUND_PENDING" : payment.getStatus();
        return ResponseUtil.ok(Map.of("status", status, "orderId", payment.getOrderId()));
    }

    public void acceptWechatReceipt(WxPayGateway.Payment receipt) {
        if (receipt == null || !wechat.getObject().owns(receipt) || !"SUCCESS".equals(receipt.status())
                || !"JSAPI".equals(receipt.tradeType()) || !"CNY".equals(receipt.currency())
                || receipt.transactionId() == null || receipt.transactionId().isBlank()) {
            throw new IllegalArgumentException("微信支付结果校验失败");
        }
        JxcPayment match = paymentMapper.selectByPaySn(receipt.tradeNo());
        if (match == null || !"WECHAT".equals(match.getProvider())
                || !Objects.equals(match.getPayerOpenId(), receipt.openId())
                || !Objects.equals(match.getAmountFen(), receipt.orderAmount())) {
            throw new IllegalArgumentException("微信支付流水不匹配");
        }
        LocalDateTime paidAt = OffsetDateTime.parse(receipt.successTime())
                .atZoneSameInstant(ZoneId.of("Asia/Shanghai")).toLocalDateTime();
        transactionTemplate.executeWithoutResult(tx -> {
            if (orderMapper.lockOrder(match.getOrderId()) == null) {
                throw new IllegalArgumentException("微信支付订单不存在");
            }
            JxcPayment payment = paymentMapper.selectByIdForUpdate(match.getId());
            if ("SUCCESS".equals(payment.getStatus())) {
                if (!Objects.equals(payment.getTransactionId(), receipt.transactionId())) {
                    throw new IllegalArgumentException("微信交易号与已确认交易不一致");
                }
                return;
            }
            paymentMapper.markWechatSuccess(payment.getId(), receipt.transactionId(), paidAt);
            if ("WAIT_PAY".equals(payment.getStatus()) && orderMapper.markPaid(payment.getOrderId(), paidAt, paidAt) == 1) {
                if (!revisedFlow) saveRefundWindow(payment.getOrderId(), paidAt);
                schedulePayPrint(payment.getOrderId(), paidAt);
            } else {
                closeOne(payment.getOrderId(), LocalDateTime.now(clock));
                refundService.reserveLatePayment(payment.getOrderId(), payment.getAmountFen(), payment.getPaySn());
            }
        });
    }

    private void saveRefundWindow(Integer orderId, LocalDateTime paidAt) {
        var windows = shopPolicy.refundWindows();
        String mode = orderMapper.selectSubmittedMode(orderId);
        int minutes = "PICKUP".equalsIgnoreCase(mode) ? windows.pickupMinutes() : windows.deliveryMinutes();
        if (mode == null) {
            minutes = windows.pickupMinutes();
        }
        orderMapper.saveAutoRefundUntil(orderId, paidAt.plusMinutes(minutes));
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
        if (!mockAllowed()) {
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
        if (!mockAllowed()) {
            return JxcOrderCode.mockPayDisabled();
        }
        if (paySn == null || paySn.trim().isEmpty()) {
            return ResponseUtil.badArgument();
        }
        JxcPayment payment = paymentMapper.selectByPaySn(paySn.trim());
        if (payment == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (!payment.getUserId().equals(userId) || "WECHAT".equals(payment.getProvider())) {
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
        if (!revisedFlow) saveRefundWindow(payment.getOrderId(), now);
        schedulePayPrint(payment.getOrderId(), now);
        logger.info("模拟支付确认成功 orderId=" + payment.getOrderId());
        return ResponseUtil.ok(paidData(payment));
    }

    private void schedulePayPrint(Integer orderId, LocalDateTime now) {
        // O5 打印策略=PAY：付款成功即登记初始打印任务（业务键唯一，幂等）
        String mode = orderMapper.selectSubmittedMode(orderId);
        if (revisedFlow && "pickup".equalsIgnoreCase(mode)) {
            fulfillmentService.preparePaidPickup(orderId, now);
            return;
        }
        if (printPolicy.isTriggerPay()) {
            if (!"delivery".equalsIgnoreCase(mode)) {
                LocalDate issueDate = LocalDate.now(clock.withZone(JxcPickupCodeService.STORE_ZONE));
                if (pickupCodes.allocate(orderId, issueDate) == null) {
                    logger.warn("今日取餐码已用完，暂停此单的付款后打印 orderId={}", orderId);
                    return;
                }
            }
            JxcOutboxTask task = new JxcOutboxTask();
            task.setBusinessKey("ORDER:" + orderId + ":PRINT:INITIAL");
            task.setTaskType("PRINT:INITIAL");
            task.setOrderId(orderId);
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
        int closed = 0;
        int lastId = 0;
        int batchSize = 100;
        List<Integer> ids;
        do {
            ids = orderMapper.selectExpiredOrderIds(now, lastId, batchSize);
            for (Integer orderId : ids) {
                lastId = orderId;
                try {
                    Integer result = transactionTemplate.execute(tx -> {
                        if (orderMapper.lockExpiredOrder(orderId, now) == null || !closeWechatPending(orderId)) {
                            return 0;
                        }
                        return closeOne(orderId, now);
                    });
                    if (result != null && result == 1) {
                        closed++;
                    }
                } catch (RuntimeException e) {
                    logger.error("超时关单失败，下一轮将重试，orderId=" + orderId, e);
                }
            }
        } while (ids.size() == batchSize);
        if (closed > 0) {
            logger.info("超时关单完成 count=" + closed);
        }
        return closed;
    }

    /** 调用方须持有订单行锁。微信结果仍不明时不得结束订单或释放库存。 */
    public boolean closeWechatPending(Integer orderId) {
        JxcPayment pending = paymentMapper.selectWechatByOrder(orderId);
        if (pending == null) {
            return true;
        }
        if ("CLOSED".equals(pending.getStatus())) {
            return true;
        }
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway == null || !"WAIT_PAY".equals(pending.getStatus())) {
            return false;
        }
        try {
            WxPayGateway.Payment result = gateway.queryPayment(pending.getPaySn());
            if (!gateway.owns(result) || !pending.getPaySn().equals(result.tradeNo())) {
                return false;
            }
            if ("SUCCESS".equals(result.status())) {
                acceptWechatReceipt(result);
                return false;
            }
            if ("NOTPAY".equals(result.status())) {
                gateway.closePayment(pending.getPaySn());
            } else if (!"CLOSED".equals(result.status())) {
                return false;
            }
        } catch (WxPayException e) {
            if (!"ORDER_NOT_EXIST".equals(e.getErrCode()) && !"ORDERNOTEXIST".equals(e.getErrCode())) {
                return false;
            }
        } catch (IllegalArgumentException e) {
            return false;
        }
        paymentMapper.markClosed(pending.getId(), LocalDateTime.now(clock));
        return true;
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
            if (productService.addStock(line.getProductId(), line.getNumber()) != 1) {
                throw new IllegalStateException("超时关单回库失败，orderId=" + orderId
                        + ", productId=" + line.getProductId());
            }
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
