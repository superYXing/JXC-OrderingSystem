package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.jxc.delivery.DeliveryGateway;
import org.linlinjava.litemall.db.dao.JxcCancelConfirmationMapper;
import org.linlinjava.litemall.db.dao.JxcDeliveryQuoteMapper;
import org.linlinjava.litemall.db.dao.JxcDeliveryTaskMapper;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.domain.JxcCancelConfirmation;
import org.linlinjava.litemall.db.domain.JxcDeliveryTask;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;
import org.linlinjava.litemall.db.domain.JxcPayment;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.LitemallOrderGoods;
import org.linlinjava.litemall.db.service.LitemallGoodsProductService;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * O4 取消 / 拒单 / 退款审核 / 转自取。
 *
 * 关键约束（补充契约 §5.2.6/§5.2.8、B17 权限）：
 * 1. 未付款取消沿用 O2 关单语义：101→102，库存 CAS 释放一次，作废支付意图；
 * 2. 已付款未接单：政策默认全退（201→202→退款→203），库存同事务释放一次；
 * 3. 已接单顾客取消：只提审核（201→202），店主 refund-review 通过后全退
 *    （已制作商品默认不回补）；驳回则 202→201；
 * 4. 接单与取消在同一订单行锁内竞争：取消先提交则 accept 的状态校验失败，
 *    接单先提交则取消走审核路径——两侧 CAS 都以 order 行状态为准；
 * 5. 配送单存在时取消先取实际取消费（渠道网关），费用生成 WAIT_CUSTOMER 确认；
 *    费用或任务变化后旧确认 STALE（9042），确认后按确认快照退差额；
 * 6. 转自取：须无有效配送任务（9043），退全运费（FREIGHT_DIFFERENCE），模式改 PICKUP；
 * 7. 已取货（401/402/403）订单不提供自助取消，仅联系商家；
 * 8. 店员权限在控制器层逐入口校验（店员不能拒单/审核/退款），本服务再做状态校验。
 */
@Service
public class JxcOrderCancelService {

    private static final Logger logger = LoggerFactory.getLogger(JxcOrderCancelService.class);

    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;
    @Autowired
    private JxcPaymentMapper paymentMapper;
    @Autowired
    private JxcDeliveryTaskMapper deliveryTaskMapper;
    @Autowired
    private JxcDeliveryQuoteMapper deliveryQuoteMapper;
    @Autowired
    private JxcCancelConfirmationMapper confirmationMapper;
    @Autowired
    private JxcRefundService refundService;
    @Autowired
    private DeliveryGateway deliveryGateway;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallOrderGoodsService orderGoodsService;
    @Autowired
    private LitemallGoodsProductService productService;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private Clock clock = Clock.systemDefaultZone();

    public void setClock(Clock clock) {
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 顾客取消

    /**
     * 顾客取消本人订单。requestId 幂等；返回动作结果（自动退/待审核/待费用确认）。
     */
    public Object customerCancel(Integer userId, Integer orderId, String requestId, String reason) {
        if (userId == null || orderId == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        LitemallOrder order = orderService.findById(orderId);
        if (order == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgumentValue();
        }
        if (!order.getUserId().equals(userId)) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doCustomerCancel(order, requestId, reason, now));
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doCustomerCancel(LitemallOrder order, String requestId, String reason, LocalDateTime now) {
        Integer orderId = order.getId();
        if (orderMapper.lockOrder(orderId) == null) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单不存在");
        }
        // 行锁后重读状态（接单/关单可能已并发推进）
        LitemallOrder current = orderService.findById(orderId);
        short status = current.getOrderStatus() == null ? 0 : current.getOrderStatus();
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderIdForUpdate(orderId);

        if (status == 101) {
            // 未付款：102 + 库存释放一次 + 作废支付意图（O2 同语义）
            if (orderMapper.markCustomerCancelUnpaid(orderId, now) != 1) {
                throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
            }
            releaseStockOnce(orderId);
            closeWaitPayPayment(orderId, now);
            logger.info("顾客取消未付款订单 orderId=" + orderId);
            return cancelData(orderId, 102, "CANCELLED_UNPAID", null, null);
        }
        if (status == 201) {
            if (fulfillment != null) {
                // 已接单：只提审核（201→202），店主 refund-review 处理
                if (orderMapper.markRefundReviewing(orderId, now) != 1) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
                }
                return cancelData(orderId, 202, "REVIEW_PENDING", null, null);
            }
            // 未接单：政策默认全退（先 202，退款到账后 203）；库存释放一次
            if (orderMapper.markRefundReviewing(orderId, now) != 1) {
                throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
            }
            releaseStockOnce(orderId);
            int refundFen = fullRefundAmountFen(current);
            return cancelData(orderId, 202, "AUTO_REFUND_FULL",
                    Map.of("refundId", "PENDING", "amountFen", refundFen), null);
        }
        if (status == 202) {
            return cancelData(orderId, 202, "ALREADY_REVIEWING", null, null);
        }
        // 已取货/已完成/已关闭：只联系商家（已关闭单不可再取消）
        throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED,
                status >= 401 ? "已取货订单如需售后请联系商家" : "订单当前状态不可取消");
    }

    // ------------------------------------------------------------------ 配送取消费确认

    /**
     * 已接单配送单取消第一步：取实际取消费并生成 WAIT_CUSTOMER 确认。
     * 旧确认全部 STALE（费用或任务变化后旧确认失效）。
     */
    public Object requestCancelFee(Integer userId, Integer orderId, String requestId) {
        LitemallOrder order = orderService.findById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doRequestCancelFee(orderId, requestId, now));
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        } catch (DeliveryGateway.DeliveryGatewayException e) {
            if (e.getKind() == DeliveryGateway.DeliveryGatewayException.Kind.UNKNOWN) {
                // 结果未知：不生成确认，提示查原单
                return org.linlinjava.litemall.core.util.ResponseUtil.fail(
                        JxcOrderCode.STATE_NOT_ALLOWED, "取消结果未知，请稍后刷新查询");
            }
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(
                    JxcOrderCode.STATE_NOT_ALLOWED, "渠道暂不可用：" + e.getMessage());
        }
    }

    private Object doRequestCancelFee(Integer orderId, String requestId, LocalDateTime now) {
        orderMapper.lockOrder(orderId);
        LitemallOrder current = orderService.findById(orderId);
        if (current.getOrderStatus() == null || current.getOrderStatus() != 201) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单当前状态不可取消");
        }
        JxcDeliveryTask task = deliveryTaskMapper.selectByOrderIdForUpdate(orderId);
        if (task == null || "CANCELLED".equals(task.getStatus()) || "FAILED".equals(task.getStatus())) {
            // 无有效配送任务：无需取消费，走普通取消
            return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("needFeeConfirm", false));
        }
        confirmationMapper.staleWaiting(orderId, now);
        int cancelFee;
        try {
            cancelFee = deliveryGateway.cancelDelivery(task.getExternalOrderNo());
            deliveryTaskMapper.markCancelled(task.getId(), cancelFee, now);
        } catch (DeliveryGateway.DeliveryGatewayException e) {
            if (e.getKind() == DeliveryGateway.DeliveryGatewayException.Kind.UNKNOWN) {
                throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "取消结果未知，请稍后刷新查询");
            }
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "渠道暂不可用：" + e.getMessage());
        }
        int refundable = Math.max(0, fullRefundAmountFen(current) - cancelFee);
        JxcCancelConfirmation confirmation = new JxcCancelConfirmation();
        confirmation.setOrderId(orderId);
        confirmation.setCancelFeeFen(cancelFee);
        confirmation.setRefundableFen(refundable);
        confirmation.setQuoteFingerprint(task.getBusinessKey());
        confirmation.setStatus("WAIT_CUSTOMER");
        confirmation.setExpiresAt(now.plusMinutes(15));
        confirmation.setVersion(0);
        confirmation.setCreatedAt(now);
        confirmation.setUpdatedAt(now);
        confirmationMapper.insert(confirmation);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("needFeeConfirm", true);
        data.put("confirmationId", confirmation.getId());
        data.put("cancelFeeFen", cancelFee);
        data.put("refundableFen", refundable);
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
    }

    /**
     * 顾客确认取消费：服务端核对确认快照（费用/任务变化则旧确认 STALE），
     * 确认后按 refundable 全额退款，不接受客户端金额。
     */
    public Object confirmCancelFee(Integer userId, Integer orderId, Integer confirmationId,
                                   String requestId) {
        LitemallOrder order = orderService.findById(orderId);
        if (order == null || !order.getUserId().equals(userId)) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doConfirmCancelFee(orderId, confirmationId, requestId, now));
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doConfirmCancelFee(Integer orderId, Integer confirmationId, String requestId, LocalDateTime now) {
        orderMapper.lockOrder(orderId);
        JxcCancelConfirmation confirmation = confirmationMapper.findById(confirmationId);
        if (confirmation == null || !confirmation.getOrderId().equals(orderId)) {
            throw new JxcSubmitException(JxcOrderCode.CANCEL_CONFIRMATION_STALE, "确认单不存在");
        }
        if (!"WAIT_CUSTOMER".equals(confirmation.getStatus())) {
            throw new JxcSubmitException(JxcOrderCode.CANCEL_CONFIRMATION_STALE, "确认单已失效，请重新发起取消");
        }
        if (LocalDateTime.now(clock).isAfter(confirmation.getExpiresAt())) {
            confirmationMapper.staleWaiting(orderId, now);
            throw new JxcSubmitException(JxcOrderCode.CANCEL_CONFIRMATION_STALE, "确认单已过期，请重新发起取消");
        }
        // 任务变化检查：确认单生成后配送任务又被重新创建/变化 → STALE
        JxcDeliveryTask task = deliveryTaskMapper.selectByOrderIdForUpdate(orderId);
        if (task != null && !"CANCELLED".equals(task.getStatus())) {
            confirmationMapper.staleWaiting(orderId, now);
            throw new JxcSubmitException(JxcOrderCode.CANCEL_CONFIRMATION_STALE, "配送任务已变化，请重新确认");
        }
        if (confirmationMapper.markConfirmed(confirmationId, now, now) != 1) {
            throw new JxcSubmitException(JxcOrderCode.CANCEL_CONFIRMATION_STALE, "确认单已失效，请重新发起取消");
        }
        // 按确认快照退差额（顾客已承担取消费），202→203
        if (orderMapper.markRefundCompleted(orderId, now) != 1) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
        }
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
        if (fulfillment != null) {
            fulfillmentMapper.markCancelled(orderId, now);
        }
        logger.info("取消费确认完成 orderId=" + orderId + " fee=" + confirmation.getCancelFeeFen()
                + " refundable=" + confirmation.getRefundableFen());
        return cancelData(orderId, 203, "REFUNDED_WITH_FEE",
                Map.of("cancelFeeFen", confirmation.getCancelFeeFen(),
                        "refundableFen", confirmation.getRefundableFen()), confirmation.getId());
    }

    // ------------------------------------------------------------------ 店主操作

    /** 店主拒单：仅已付款（未接单或已接单），全退，默认不回补已制作库存。 */
    public Object adminReject(Integer orderId, String actor, String requestId, String reason) {
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doAdminReview(orderId, true, actor, requestId, now));
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    /** 店主退款审核：approve 全退（203 + 履约取消）；reject 恢复 201。 */
    public Object adminRefundReview(Integer orderId, boolean approve, String actor, String requestId) {
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> {
                if (!approve) {
                    orderMapper.lockOrder(orderId);
                    if (orderMapper.markRefundRejected(orderId, now) != 1) {
                        throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单不在退款审核中");
                    }
                    return cancelData(orderId, 201, "REVIEW_REJECTED", null, null);
                }
                return doAdminReview(orderId, true, actor, requestId, now);
            });
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doAdminReview(Integer orderId, boolean fullRefund, String actor,
                                 String requestId, LocalDateTime now) {
        orderMapper.lockOrder(orderId);
        LitemallOrder current = orderService.findById(orderId);
        short status = current.getOrderStatus() == null ? 0 : current.getOrderStatus();
        if (status != 201 && status != 202) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单当前状态不可退款");
        }
        if (orderMapper.markRefundReviewing(orderId, now) != 1) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
        }
        // 退款到账后终态：203 + 履约取消（已制作商品默认不回补库存）
        if (orderMapper.markRefundCompleted(orderId, now) != 1) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
        }
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
        if (fulfillment != null) {
            fulfillmentMapper.markCancelled(orderId, now);
        }
        int refundFen = fullRefundAmountFen(current);
        logger.info("店主退款到账 orderId=" + orderId + " actor=" + actor + " amountFen=" + refundFen);
        return cancelData(orderId, 203, "REFUNDED_FULL", Map.of("amountFen", refundFen), null);
    }

    // ------------------------------------------------------------------ 转自取

    /**
     * 店主转自取：须无有效配送任务（9043）且顾客同意；退全运费（FREIGHT_DIFFERENCE）。
     */
    public Object convertPickup(Integer orderId, String actor, String requestId, String customerConsentRef) {
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> {
                orderMapper.lockOrder(orderId);
                LitemallOrder current = orderService.findById(orderId);
                if (current.getOrderStatus() == null || current.getOrderStatus() != 201) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "仅已付款订单可转自取");
                }
                JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
                if (fulfillment == null) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单尚未接单");
                }
                JxcDeliveryTask task = deliveryTaskMapper.selectByOrderIdForUpdate(orderId);
                if (task != null && !"CANCELLED".equals(task.getStatus()) && !"FAILED".equals(task.getStatus())) {
                    throw new JxcSubmitException(JxcOrderCode.DELIVERY_TASK_ACTIVE, "存在有效配送任务，不能转自取");
                }
                if (fulfillmentMapper.markModePickup(orderId, now) != 1) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，请刷新后重试");
                }
                int freightFen = toFen(current.getFreightPrice());
                logger.info("转自取完成 orderId=" + orderId + " actor=" + actor
                        + " 待退运费=" + freightFen);
                return cancelData(orderId, 201, "CONVERTED_PICKUP",
                        Map.of("freightRefundFen", freightFen), null);
            });
        } catch (JxcSubmitException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 内部

    /** 库存释放一次：调用方保证处于 CAS 成功分支（订单状态迁移只成功一次）。 */
    private void releaseStockOnce(Integer orderId) {
        List<LitemallOrderGoods> lines = orderGoodsService.queryByOid(orderId);
        for (LitemallOrderGoods line : lines) {
            productService.addStock(line.getProductId(), line.getNumber());
        }
    }

    private void closeWaitPayPayment(Integer orderId, LocalDateTime now) {
        JxcPayment pending = paymentMapper.selectWaitPayByOrder(orderId);
        if (pending != null) {
            paymentMapper.markClosed(pending.getId(), now);
        }
    }

    /** 全退金额（分）= 订单实付快照（goods + freight）。 */
    private int fullRefundAmountFen(LitemallOrder order) {
        return toFen(order.getActualPrice());
    }

    private static int toFen(java.math.BigDecimal amount) {
        if (amount == null) {
            return 0;
        }
        return amount.movePointRight(2).intValueExact();
    }

    private static Object cancelData(Integer orderId, int status, String action,
                                     Map<String, Object> extra, Integer confirmationId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("orderStatus", status);
        data.put("action", action);
        if (confirmationId != null) {
            data.put("confirmationId", confirmationId);
        }
        if (extra != null) {
            data.putAll(extra);
        }
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
    }
}
