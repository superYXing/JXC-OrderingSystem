package org.linlinjava.litemall.core.jxc;

import com.github.binarywang.wxpay.exception.WxPayException;
import org.linlinjava.litemall.core.jxc.pay.WxPayGateway;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.dao.JxcRefundRecordMapper;
import org.linlinjava.litemall.db.domain.JxcPayment;
import org.linlinjava.litemall.db.domain.JxcRefundRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * O4 退款预算服务（补充契约 §5.2.7）。
 *
 * 关键约束：
 * 1. 每笔 payment 行独立记账：可退余额 = paid_fen − refund_reserved_fen − refunded_fen；
 *    预算占用 CAS 保证并发部分退 + 全退不超实收（9041）；
 * 2. 多笔收款按原款优先、再按补款 id 顺序分配，拆独立 refund 行；
 * 3. UNKNOWN 保留预算，查询确认失败后才释放；重复/乱序回执不重复退款（状态机 + CAS）；
 * 4. 差额退款（FREIGHT_DIFFERENCE）与整单取消退款（CANCEL）共用本预算服务，
 *    不绕回旧整单 AdminOrderService.refund；
 * 5. 本期仅本地 Mock 网关（jxc.refund.mock-enabled，仅 local profile），行为可注入：
 *    ok / unknown / failed，供预算与乱序用例验证。
 */
@Service
public class JxcRefundService {

    private static final Logger logger = LoggerFactory.getLogger(JxcRefundService.class);

    public static final String PURPOSE_CANCEL = "CANCEL";
    public static final String PURPOSE_FREIGHT_DIFFERENCE = "FREIGHT_DIFFERENCE";
    public static final String PURPOSE_KEEP_FULFILLMENT = "KEEP_FULFILLMENT";
    private static final String PURPOSE_LATE_PAYMENT = "LATE_PAYMENT";

    @Autowired
    private JxcPaymentMapper paymentMapper;
    @Autowired
    private JxcRefundRecordMapper refundMapper;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcOrderMapper orderMapper;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private ObjectProvider<WxPayGateway> wechat;

    @Value("${jxc.refund.mock-enabled:false}")
    private boolean mockEnabled;
    @Autowired
    private org.springframework.core.env.Environment environment;

    private boolean mockAllowed() {
        return mockEnabled && !environment.matchesProfiles("cloud | prod | production");
    }

    @Value("${jxc.refund.mock.behavior:ok}")
    private String behavior;

    private Clock clock = Clock.system(java.time.ZoneId.of("Asia/Shanghai"));

    public void setClock(Clock clock) {
        this.clock = clock;
    }

    public boolean mockAvailable() {
        return mockAllowed();
    }

    /** 当前注入的 Mock 行为（测试探针）。 */
    public String behavior() {
        return behavior;
    }

    /** 测试注入行为（ok/unknown/failed）；生产路径用 application 配置。 */
    public void setBehaviorForTest(String behavior) {
        this.behavior = behavior;
    }

    /**
     * 申请退款：事务内占用预算并登记 PENDING 流水；提交后调用 Mock 网关并按回执结算。
     * request_id 幂等：同号重复申请返回原流水。
     */
    public Object apply(Integer orderId, int amountFen, String purpose, String requestId, String actor) {
        return apply(orderId, amountFen, purpose, requestId, actor, null);
    }

    public Object apply(Integer orderId, int amountFen, String purpose, String requestId, String actor, String reason) {
        if (orderId == null || amountFen <= 0 || requestId == null || requestId.isBlank()
                || requestId.length() > 50 || (reason != null && reason.length() > 80)) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        if (!mockAllowed() && wechat.getIfAvailable() == null) {
            return JxcOrderCode.mockDeliveryDisabled(); // 9033：资金网关未配置，拒绝资金操作
        }
        LocalDateTime now = LocalDateTime.now(clock);
        // 幂等重放：同 requestId（含多笔分配的 ":paymentId" 后缀）返回原流水，不重复占用预算
        for (JxcRefundRecord prior : refundMapper.selectByOrder(orderId)) {
            if (prior.getRequestId().equals(requestId) || prior.getRequestId().startsWith(requestId + ":")) {
                return appliedData(prior, true);
            }
        }
        try {
            List<JxcRefundRecord> records = transactionTemplate.execute(
                    tx -> doReserve(orderId, amountFen, purpose, requestId, actor, reason, now, null));
            // 成功返回汇总视图（多笔分配时 refundId 为首笔，流水按 order 查询可查全）
            JxcRefundRecord first = records.get(0);
            java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("refundId", first.getId());
            data.put("amountFen", records.stream().mapToInt(JxcRefundRecord::getAmountFen).sum());
            data.put("status", "PENDING");
            data.put("replayed", false);
            return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    /** 事务体：按 payment 顺序占用预算 + 写 PENDING 流水。 */
    private List<JxcRefundRecord> doReserve(Integer orderId, int amountFen, String purpose,
                                            String requestId, String actor, String reason, LocalDateTime now,
                                            Integer onlyPaymentId) {
        orderMapper.lockOrder(orderId);
        List<JxcPayment> payments = paymentMapper.selectSuccessByOrder(orderId);
        if (payments.isEmpty()) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单没有可退的成功收款");
        }
        int remaining = amountFen;
        List<int[]> allocations = new ArrayList<>(); // [paymentId, amount]
        boolean real = wechat.getIfAvailable() != null;
        for (JxcPayment payment : payments) {
            if (real != "WECHAT".equals(payment.getProvider())
                    || (onlyPaymentId != null && !onlyPaymentId.equals(payment.getId()))) {
                continue;
            }
            // 按顺序逐笔锁行（id 升序，避免交叉死锁），当前余额再分配
            JxcPayment locked = paymentMapper.selectByIdForUpdate(payment.getId());
            int available = locked.getPaidFen() - locked.getRefundReservedFen() - locked.getRefundedFen();
            if (available <= 0) {
                continue;
            }
            int take = Math.min(available, remaining);
            if (take > 0) {
                allocations.add(new int[]{locked.getId(), take});
                remaining -= take;
            }
            if (remaining == 0) {
                break;
            }
        }
        if (remaining > 0) {
            throw new JxcSubmitException(JxcOrderCode.REFUND_BUDGET_EXCEEDED, "退款金额超过可退余额");
        }
        List<JxcRefundRecord> records = new ArrayList<>(allocations.size());
        for (int[] alloc : allocations) {
            if (paymentMapper.reserveRefund(alloc[0], alloc[1], now) != 1) {
                throw new JxcSubmitException(JxcOrderCode.REFUND_BUDGET_EXCEEDED, "退款金额超过可退余额");
            }
            JxcRefundRecord record = new JxcRefundRecord();
            record.setId("RF" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase());
            record.setPaymentId(alloc[0]);
            record.setOrderId(orderId);
            record.setPurpose(purpose);
            record.setAmountFen(alloc[1]);
            record.setOutRefundNo("R" + record.getId().substring(2));
            record.setStatus("PENDING");
            // 每笔分配独立 request_id；同一 requestId 的重放由入口幂等拦截
            record.setRequestId(allocations.size() == 1 ? requestId : requestId + ":" + alloc[0]);
            record.setActor(actor);
            record.setReason(reason);
            record.setCreatedAt(now);
            record.setUpdatedAt(now);
            try {
                refundMapper.insert(record);
            } catch (DuplicateKeyException e) {
                throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "退款请求已存在，请勿重复提交");
            }
            records.add(record);
        }
        logger.info("退款预算占用 orderId=" + orderId + " amountFen=" + amountFen
                + " purpose=" + purpose + " 笔数=" + records.size());
        return records;
    }

    /** 与迟到的微信收款在同一事务入账，重启后也能继续退款。 */
    public void reserveLatePayment(Integer orderId, int totalFen, String tradeNo) {
        JxcPayment payment = paymentMapper.selectByPaySn(tradeNo);
        doReserve(orderId, totalFen, PURPOSE_LATE_PAYMENT, "late-" + tradeNo, "system",
                "订单已关闭，退回迟到付款", LocalDateTime.now(clock), payment.getId());
    }

    public int refundableFen(Integer orderId) {
        boolean real = wechat.getIfAvailable() != null;
        return paymentMapper.selectSuccessByOrder(orderId).stream()
                .filter(p -> real == "WECHAT".equals(p.getProvider()))
                .mapToInt(p -> p.getPaidFen() - p.getRefundReservedFen() - p.getRefundedFen()).sum();
    }

    public JxcRefundRecord findRequest(Integer orderId, String requestId) {
        return refundMapper.selectByOrder(orderId).stream()
                .filter(r -> requestId.equals(requestGroup(r))).findFirst().orElse(null);
    }

    public boolean hasCancelRefund(Integer orderId) {
        return refundMapper.selectByOrder(orderId).stream().anyMatch(r -> PURPOSE_CANCEL.equals(r.getPurpose()));
    }

    public boolean canRestartCancelledRefund(Integer orderId) {
        var cancelled = refundMapper.selectByOrder(orderId).stream()
                .filter(r -> PURPOSE_CANCEL.equals(r.getPurpose())).toList();
        return cancelled.isEmpty() || cancelled.stream().allMatch(r ->
                "FAILED".equals(r.getStatus()) || "SUCCESS".equals(r.getStatus()));
    }

    public void dispatchRequest(Integer orderId, String requestId) {
        List<JxcRefundRecord> queued = refundMapper.selectByOrder(orderId).stream()
                .filter(r -> requestId.equals(requestGroup(r)) && "PENDING".equals(r.getStatus())).toList();
        if (queued.isEmpty()) {
            return;
        }
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway != null) {
            queued.forEach(record -> submitWechatRefund(gateway, record));
        } else if (mockAllowed()) {
            settleWithMockGateway(queued, requestId);
        }
    }

    private static String requestGroup(JxcRefundRecord record) {
        String request = record.getRequestId();
        String suffix = ":" + record.getPaymentId();
        return request.endsWith(suffix) ? request.substring(0, request.length() - suffix.length()) : request;
    }

    public void acceptWechatReceipt(WxPayGateway.Refund receipt) {
        if (receipt == null || !wechat.getObject().owns(receipt)) {
            throw new IllegalArgumentException("退款商户不匹配");
        }
        JxcRefundRecord record = refundMapper.findByOutRefundNo(receipt.refundNo());
        JxcPayment payment = record == null ? null : paymentMapper.selectByPaySn(receipt.tradeNo());
        if (payment == null || !"WECHAT".equals(payment.getProvider())
                || !Objects.equals(record.getPaymentId(), payment.getId())
                || !Objects.equals(payment.getTransactionId(), receipt.transactionId())
                || !Objects.equals(payment.getAmountFen(), receipt.orderAmount())
                || !Objects.equals(record.getAmountFen(), receipt.refundAmount())) {
            throw new IllegalArgumentException("微信退款流水不匹配");
        }
        switch (receipt.status()) {
            case "SUCCESS", "ABNORMAL", "PROCESSING" -> settleReceipt(record, receipt.status(), true);
            case "CLOSED" -> settleReceipt(record, "FAILED", true);
            default -> throw new IllegalArgumentException("微信退款状态不匹配");
        }
    }

    @Scheduled(fixedDelay = 15000)
    public void reconcileWechatRefunds() {
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway == null) {
            return;
        }
        for (JxcRefundRecord record : refundMapper.pendingWechat(LocalDateTime.now(clock).minusSeconds(15))) {
            try {
                WxPayGateway.Refund result = gateway.queryRefund(record.getOutRefundNo());
                if (!record.getOutRefundNo().equals(result.refundNo())) {
                    throw new IllegalArgumentException("微信退款查询单号不匹配");
                }
                acceptWechatReceipt(result);
            } catch (WxPayException e) {
                if ("RESOURCE_NOT_EXISTS".equals(e.getErrCode())) {
                    submitWechatRefund(gateway, record);
                } else {
                    settleReceipt(record, "UNKNOWN", true);
                }
            } catch (IllegalArgumentException e) {
                logger.warn("退款查询结果与原流水不匹配 refundId={}", record.getId());
                settleReceipt(record, "ABNORMAL", true);
            }
        }
    }

    private void submitWechatRefund(WxPayGateway gateway, JxcRefundRecord record) {
        if (!"PENDING".equals(record.getStatus()) && !"UNKNOWN".equals(record.getStatus())) {
            settleReceipt(record, record.getStatus(), true);
            return;
        }
        JxcPayment payment = paymentMapper.selectByOrderAndId(record.getOrderId(), record.getPaymentId());
        try {
            gateway.requestRefund(payment.getTransactionId(), record.getOutRefundNo(), payment.getAmountFen(),
                    record.getAmountFen(), record.getReason());
            settleReceipt(record, "PROCESSING", true);
        } catch (WxPayException e) {
            String code = e.getErrCode();
            String status = "PARAM_ERROR".equals(code) || "INVALID_REQUEST".equals(code)
                    ? "ABNORMAL" : "UNKNOWN";
            settleReceipt(record, status, true);
            logger.warn("微信退款待确认 refundId={} code={}", record.getId(), e.getErrCode());
        }
    }

    /**
     * 提交后结算：调用 Mock 网关并处理回执。返回最终成功金额。
     * 行为注入：unknown → 回执 UNKNOWN（预算保留）；failed → 释放预算。
     */
    public int settleWithMockGateway(List<JxcRefundRecord> records, String requestId) {
        int settled = 0;
        for (JxcRefundRecord record : records) {
            if ("unknown".equals(behavior)) {
                handleReceipt(record.getOutRefundNo(), "UNKNOWN");
            } else if ("failed".equals(behavior)) {
                handleReceipt(record.getOutRefundNo(), "FAILED");
            } else {
                handleReceipt(record.getOutRefundNo(), "SUCCESS");
                settled += record.getAmountFen();
            }
        }
        return settled;
    }

    /**
     * 回执处理：SUCCESS（占用转已退）/ FAILED（释放）/ UNKNOWN（保留预算待查询）。
     * 幂等：重复/乱序回执只在 PENDING/UNKNOWN 状态迁移，已完成流水原样返回。
     */
    public void handleReceipt(String outRefundNo, String status) {
        if (!mockAllowed()) {
            return;
        }
        JxcRefundRecord record = refundMapper.findByOutRefundNo(outRefundNo);
        if (record != null) {
            settleReceipt(record, status, false);
        }
    }

    private void settleReceipt(JxcRefundRecord initial, String status, boolean real) {
        LocalDateTime now = LocalDateTime.now(clock);
        transactionTemplate.executeWithoutResult(tx -> {
            orderMapper.lockOrder(initial.getOrderId());
            JxcPayment payment = paymentMapper.selectByIdForUpdate(initial.getPaymentId());
            JxcRefundRecord record = refundMapper.findById(initial.getId());
            if (record == null) {
                return;
            }
            if (payment == null || real != "WECHAT".equals(payment.getProvider())) {
                throw new IllegalArgumentException("退款资金来源不匹配");
            }
            String current = record.getStatus();
            if ("SUCCESS".equals(current) || "FAILED".equals(current)) {
                return; // 已终态：重复/乱序回执不重复退款
            }
            if ("SUCCESS".equals(status)) {
                // 双 CAS：流水状态 + 预算占用转已退；任一失败整体回滚
                if (paymentMapper.commitRefund(record.getPaymentId(), record.getAmountFen(), now) != 1) {
                    throw new IllegalStateException("预算提交失败 refundId=" + record.getId());
                }
                refundMapper.markStatus(record.getId(), "SUCCESS", now);
                // 整单取消退款到账后推进 202→203（尽力而为：运费差额退款时订单不在 202，忽略）
                if (PURPOSE_CANCEL.equals(record.getPurpose())
                        && refundMapper.selectByOrder(record.getOrderId()).stream()
                        .filter(r -> PURPOSE_CANCEL.equals(r.getPurpose()) && requestGroup(r).equals(requestGroup(record)))
                        .allMatch(r -> "SUCCESS".equals(r.getStatus()))) {
                    orderMapper.markRefundCompleted(record.getOrderId(), now);
                }
            } else if ("FAILED".equals(status)) {
                if (paymentMapper.releaseRefund(record.getPaymentId(), record.getAmountFen(), now) != 1) {
                    throw new IllegalStateException("预算释放失败 refundId=" + record.getId());
                }
                refundMapper.markStatus(record.getId(), "FAILED", now);
            } else {
                // UNKNOWN：保留预算，仅推进流水状态为 UNKNOWN（仍占可退余额）
                String next = "ABNORMAL".equals(current) || "PROCESSING".equals(current) && "UNKNOWN".equals(status)
                        ? current : status;
                refundMapper.markStatus(record.getId(), next, now);
            }
        });
    }

    /** 查询未知退款并按查询结果结算（Mock 查询视为成功）；返回结算笔数。 */
    public int settleUnknownByOrder(Integer orderId) {
        if (!mockAllowed()) {
            reconcileWechatRefunds();
            return 0;
        }
        List<JxcRefundRecord> records = refundMapper.selectByOrder(orderId);
        int settled = 0;
        for (JxcRefundRecord record : records) {
            if ("UNKNOWN".equals(record.getStatus()) || "PENDING".equals(record.getStatus())) {
                handleReceipt(record.getOutRefundNo(), "SUCCESS");
                settled++;
            }
        }
        return settled;
    }

    // ------------------------------------------------------------------ 内部

    private static Object appliedData(JxcRefundRecord record, boolean replay) {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("refundId", record.getId());
        data.put("amountFen", record.getAmountFen());
        data.put("status", record.getStatus());
        data.put("replayed", replay);
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
    }
}
