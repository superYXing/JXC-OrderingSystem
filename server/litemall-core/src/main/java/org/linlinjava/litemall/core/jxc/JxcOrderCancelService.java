package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcPaymentMapper;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.service.LitemallGoodsProductService;
import org.linlinjava.litemall.db.service.LitemallOrderGoodsService;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

@Service
public class JxcOrderCancelService {
    private final JxcOrderMapper orders;
    private final JxcFulfillmentMapper fulfillment;
    private final JxcPaymentMapper payments;
    private final JxcRefundService refunds;
    private final JxcPayService pay;
    private final LitemallOrderService orderService;
    private final LitemallOrderGoodsService goods;
    private final LitemallGoodsProductService products;
    private final TransactionTemplate transactions;
    private final JxcPickupCodeService pickupCodes;
    private Clock clock = Clock.system(java.time.ZoneId.of("Asia/Shanghai"));

    public JxcOrderCancelService(JxcOrderMapper orders, JxcFulfillmentMapper fulfillment,
                                 JxcPaymentMapper payments, JxcRefundService refunds, JxcPayService pay,
                                 LitemallOrderService orderService, LitemallOrderGoodsService goods,
                                 LitemallGoodsProductService products, TransactionTemplate transactions,
                                 JxcPickupCodeService pickupCodes) {
        this.orders = orders;
        this.fulfillment = fulfillment;
        this.payments = payments;
        this.refunds = refunds;
        this.pay = pay;
        this.orderService = orderService;
        this.goods = goods;
        this.products = products;
        this.transactions = transactions;
        this.pickupCodes = pickupCodes;
    }

    @org.springframework.beans.factory.annotation.Value("${jxc.order.revised-flow:false}")
    private boolean revisedFlow;

    public void setClock(Clock clock) {
        this.clock = clock;
    }

    public Object customerCancel(Integer userId, Integer orderId, String requestId, String reason) {
        return customerCancel(userId, orderId, requestId, reason, false);
    }

    public Object customerCancel(Integer userId, Integer orderId, String requestId, String reason, boolean unpaidOnly) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (orderId == null || !validRequest(requestId)) {
            return ResponseUtil.badArgument();
        }
        return run(orderId, requestId, () -> {
            LitemallOrder order = lockOrder(orderId);
            if (!Objects.equals(order.getUserId(), userId)) {
                throw new JxcSubmitException(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
            }
            short status = order.getOrderStatus();
            if (unpaidOnly && status != 101 && status != 102) {
                throw disallowed("订单付款状态已变化，请刷新后查看");
            }
            LocalDateTime now = LocalDateTime.now(clock);
            return switch (status) {
                case 101 -> cancelUnpaid(orderId, now);
                case 102 -> result(orderId, 102, "CANCELLED_UNPAID");
                case 201 -> {
                    if (orders.isRefundReviewPending(orderId)) {
                        yield result(orderId, 201, "ALREADY_REVIEWING");
                    }
                    if (autoRefundEligible(order, fulfillment.selectByOrderIdForUpdate(orderId) != null, now)) {
                        yield cancelPaid(order, refunds.refundableFen(orderId), "customer:" + userId,
                                requestId, "顾客在自动退款时限内取消", now, "AUTO_REFUND_FULL");
                    }
                    orders.setRefundReviewPending(orderId, true);
                    yield result(orderId, 201, "REVIEW_PENDING");
                }
                case 202, 203 -> result(orderId, status, "ALREADY_REVIEWING");
                default -> throw disallowed("订单已完成或关闭，如需售后请联系商家");
            };
        });
    }

    public boolean autoRefundEligible(LitemallOrder order, boolean accepted, LocalDateTime now) {
        if (revisedFlow) return false;
        LocalDateTime until = orders.selectAutoRefundUntil(order.getId());
        // 历史订单没有支付时的配置快照，统一走人工审核。
        return !accepted && until != null && now.isBefore(until);
    }

    private Map<String, Object> cancelUnpaid(Integer orderId, LocalDateTime now) {
        if (!pay.closeWechatPending(orderId)) {
            return result(orderId, 101, "PAYMENT_PENDING");
        }
        if (orders.markCustomerCancelUnpaid(orderId, now) != 1) {
            throw disallowed("订单状态已变化，请刷新后重试");
        }
        releaseStock(orderId);
        var pending = payments.selectWaitPayByOrder(orderId);
        if (pending != null) {
            payments.markClosed(pending.getId(), now);
        }
        return result(orderId, 102, "CANCELLED_UNPAID");
    }

    public Object adminReject(Integer orderId, String actor, String requestId, String reason) {
        return adminRefund(orderId, true, null, false, actor, requestId,
                reason == null || reason.isBlank() ? "商家拒单" : reason);
    }

    public Object adminRefundReview(Integer orderId, boolean approve, String actor, String requestId) {
        return adminRefund(orderId, approve, null, false, actor, requestId, "商家审核退款");
    }

    public Object adminRefund(Integer orderId, boolean approve, Integer amountFen, boolean keepFulfillment,
                              String actor, String requestId, String reason) {
        if (orderId == null || !validRequest(requestId) || (approve
                && (reason == null || reason.isBlank() || reason.length() > 80
                    || amountFen != null && amountFen <= 0))) {
            return ResponseUtil.badArgumentValue();
        }
        return run(orderId, requestId, () -> {
            LitemallOrder order = lockOrder(orderId);
            var existing = refunds.findRequest(orderId, requestId);
            if (existing != null) {
                return result(orderId, order.getOrderStatus(), "REFUND_SUBMITTED");
            }
            short status = order.getOrderStatus();
            boolean completedReview = revisedFlow && (status == 401 || status == 402)
                    && orders.isRefundReviewPending(orderId);
            if (!approve) {
                if (completedReview || (status == 201 && orders.isRefundReviewPending(orderId))) {
                    orders.setRefundReviewPending(orderId, false);
                } else if (order.getOrderStatus() == 202 && !refunds.hasCancelRefund(orderId)) {
                    // 老版人工审核中的订单仍可驳回。
                    orders.markRefundRejected(orderId, LocalDateTime.now(clock));
                } else {
                    throw disallowed("没有待审核的退款申请");
                }
                return result(orderId, completedReview ? status : 201, "REVIEW_REJECTED");
            }
            int amount = amountFen == null ? refunds.refundableFen(orderId) : amountFen;
            if (completedReview) {
                reserve(orderId, amount, JxcRefundService.PURPOSE_KEEP_FULFILLMENT, requestId, actor, reason);
                orders.setRefundReviewPending(orderId, false);
                return result(orderId, status, "REFUND_SUBMITTED");
            }
            if (order.getOrderStatus() == 202 && refunds.canRestartCancelledRefund(orderId)) {
                reserve(orderId, amount, JxcRefundService.PURPOSE_CANCEL, requestId, actor, reason);
                return result(orderId, 202, "REFUND_SUBMITTED");
            }
            if (order.getOrderStatus() != 201) {
                throw disallowed("订单已完成或关闭，请线下处理售后");
            }
            if (keepFulfillment) {
                reserve(orderId, amount, JxcRefundService.PURPOSE_KEEP_FULFILLMENT, requestId, actor, reason);
                orders.setRefundReviewPending(orderId, false);
                return result(orderId, 201, "REFUND_SUBMITTED");
            }
            return cancelPaid(order, amount, actor, requestId, reason, LocalDateTime.now(clock), "REFUND_SUBMITTED");
        });
    }

    private Map<String, Object> cancelPaid(LitemallOrder order, int amount, String actor, String requestId,
                                           String reason, LocalDateTime now, String action) {
        Integer orderId = order.getId();
        reserve(orderId, amount, JxcRefundService.PURPOSE_CANCEL, requestId, actor, reason);
        if (orders.markRefundReviewing(orderId, now) != 1) {
            throw disallowed("订单状态已变化，请刷新后重试");
        }
        orders.setRefundReviewPending(orderId, false);
        if (fulfillment.selectByOrderIdForUpdate(orderId) == null) {
            releaseStock(orderId);
        } else {
            fulfillment.markCancelled(orderId, now);
        }
        return result(orderId, 202, action);
    }

    public Object convertPickup(Integer orderId, String actor, String requestId, String customerConsentRef) {
        if (orderId == null || !validRequest(requestId) || customerConsentRef == null || customerConsentRef.isBlank()) {
            return ResponseUtil.badArgumentValue();
        }
        return run(orderId, requestId, () -> {
            LitemallOrder order = lockOrder(orderId);
            var row = fulfillment.selectByOrderIdForUpdate(orderId);
            if (order.getOrderStatus() != 201 || row == null) {
                throw disallowed("只有已接单的外送订单可以转自取");
            }
            if ("PICKUP".equals(row.getMode()) && row.getPickupCode() != null
                    && "delivery".equalsIgnoreCase(orders.selectSubmittedMode(orderId))) {
                return result(orderId, 201, "CONVERTED_PICKUP");
            }
            if (!"DELIVERY".equals(row.getMode())) {
                throw disallowed("只有已接单的外送订单可以转自取");
            }
            LocalDateTime now = LocalDateTime.now(clock.withZone(JxcPickupCodeService.STORE_ZONE));
            String code = pickupCodes.allocate(orderId, now.toLocalDate());
            if (code == null) {
                throw disallowed("今日取餐码已用完");
            }
            if (fulfillment.markModePickup(orderId, code, now) != 1) {
                throw disallowed("订单状态已变化，请刷新后重试");
            }
            if (revisedFlow && "ACCEPTED".equals(row.getState())
                    && fulfillment.markReady(orderId, row.getVersion() + 1, now, actor, requestId) != 1) {
                throw disallowed("订单状态已变化，请刷新后重试");
            }
            int freight = order.getFreightPrice().movePointRight(2).intValueExact();
            if (freight > 0) {
                reserve(orderId, freight, JxcRefundService.PURPOSE_FREIGHT_DIFFERENCE, requestId, actor, "外送改为自取");
            }
            return result(orderId, 201, "CONVERTED_PICKUP");
        });
    }

    private void reserve(Integer orderId, int amountFen, String purpose, String requestId, String actor, String reason) {
        Object result = refunds.apply(orderId, amountFen, purpose, requestId, actor, reason);
        if (result instanceof Map<?, ?> response && response.get("errno") instanceof Number errno
                && errno.intValue() != 0) {
            throw new JxcSubmitException(errno.intValue(), String.valueOf(response.get("errmsg")));
        }
    }

    private Object run(Integer orderId, String requestId, java.util.function.Supplier<Map<String, Object>> operation) {
        try {
            Map<String, Object> data = transactions.execute(tx -> operation.get());
            refunds.dispatchRequest(orderId, requestId);
            return ResponseUtil.ok(data);
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private LitemallOrder lockOrder(Integer orderId) {
        if (orders.lockOrder(orderId) == null) {
            throw disallowed("订单不存在");
        }
        return orderService.findById(orderId);
    }

    private void releaseStock(Integer orderId) {
        goods.queryByOid(orderId).forEach(line -> products.addStock(line.getProductId(), line.getNumber()));
    }

    private static boolean validRequest(String requestId) {
        return requestId != null && !requestId.isBlank() && requestId.length() <= 50 && !requestId.contains(":");
    }

    private static JxcSubmitException disallowed(String message) {
        return new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, message);
    }

    private static Map<String, Object> result(Integer orderId, int status, String action) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("orderStatus", status);
        data.put("action", action);
        return data;
    }
}
