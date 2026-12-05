package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * O3 商家接单/备餐/自取码。
 *
 * 关键约束（补充契约 §订单履约）：
 * 1. 履约状态用扩展表表达（契约：201 已付但履约由扩展字段表达）：
 *    ACCEPTED（接单，生成自取码）→ READY（备好）→ PICKED_UP（取餐完成）；
 * 2. 接单只对已付款（201）订单生效；唯一键保证并发接单只产生一份履约意图，
 *    重复接单幂等返回当前状态，不重复生成自取码、不重复建打印任务；
 * 3. 备好要求 ACCEPTED→READY 且 version 匹配（乐观锁），重复/过期请求幂等或明确冲突；
 * 4. 取餐完成要求已付且 READY：顾客确认 401 / 店主补记 402，两组 CAS 只有一方能生效；
 * 5. 接单成功即登记初始打印 outbox 任务（业务键 ORDER:{id}:PRINT:INITIAL 唯一），
 *    本期由 Mock 打印网关消费，不产生真实打印；打印策略矩阵（付款时/接单时/不打印）留 O5 配置切片。
 */
@Service
public class JxcFulfillmentService {

    private static final Logger logger = LoggerFactory.getLogger(JxcFulfillmentService.class);

    public static final String STATE_ACCEPTED = "ACCEPTED";
    public static final String STATE_READY = "READY";
    public static final String STATE_PICKED_UP = "PICKED_UP";

    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;
    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired(required = false)
    private org.linlinjava.litemall.core.jxc.delivery.DeliveryGateway deliveryGateway;
    @Autowired
    private JxcPrintPolicy printPolicy;
    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcPickupNoticeService pickupNoticeService;
    @Autowired
    private JxcPickupCodeService pickupCodes;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @org.springframework.beans.factory.annotation.Value("${jxc.order.revised-flow:false}")
    private boolean revisedFlow;

    private Clock clock = Clock.system(JxcPickupCodeService.STORE_ZONE);

    /** 测试注入固定时钟。 */
    public void setClock(Clock clock) {
        this.clock = clock;
    }

    /** 付款事务已锁定订单。取餐和打印依赖同一份号码。 */
    void preparePaidPickup(Integer orderId, LocalDateTime paidAt) {
        if (fulfillmentMapper.selectByOrderId(orderId) != null) return;
        String code = pickupCodes.allocate(orderId, LocalDateTime.now(clock).toLocalDate());
        if (code == null) {
            logger.warn("今日取餐码已用完，已付款订单待门店处理 orderId={}", orderId);
            return;
        }
        JxcOrderFulfillment row = new JxcOrderFulfillment();
        row.setOrderId(orderId);
        row.setMode("PICKUP");
        row.setState(STATE_READY);
        row.setPickupCode(code);
        row.setStockState("CONSUMED");
        row.setReadyAt(paidAt);
        row.setReadyActor("system:payment");
        row.setVersion(0);
        row.setCreatedAt(paidAt);
        row.setUpdatedAt(paidAt);
        fulfillmentMapper.insert(row);
        createInitialPrintTask(orderService.findById(orderId), code, paidAt);
    }

    // ------------------------------------------------------------------ 接单

    /**
     * 商家接单：仅已付款订单；并发/重复接单幂等，只产生一份履约记录与一份初始打印任务。
     */
    public Object accept(Integer orderId, String actor, String requestId) {
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }
        LitemallOrder order = orderService.findById(orderId);
        if (order == null) {
            return ResponseUtil.badArgumentValue();
        }
        if (order.getOrderStatus() == null || order.getOrderStatus() != 201) {
            return JxcOrderCode.stateNotAllowed("仅已付款订单可接单");
        }
        try {
            return transactionTemplate.execute(tx -> doAccept(orderId, actor, requestId));
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doAccept(Integer orderId, String actor, String requestId) {
        // O4：接单与取消在同一订单行锁内竞争——先锁订单行并复核状态，
        // 取消先提交（101→102 / 201→202）时这里的状态校验失败，不会创建履约任务。
        if (orderMapper.lockOrder(orderId) == null) {
            return JxcOrderCode.stateNotAllowed("订单不存在");
        }
        LitemallOrder locked = orderService.findById(orderId);
        if (locked.getOrderStatus() == null || locked.getOrderStatus() != 201) {
            return JxcOrderCode.stateNotAllowed("仅已付款订单可接单");
        }
        // 订单行锁已经串行化同一订单。缺失履约行时使用普通读，避免间隙锁阻塞其他订单插入。
        JxcOrderFulfillment existing = fulfillmentMapper.selectByOrderId(orderId);
        if (existing != null) {
            // 幂等：接单事实已存在，返回当前状态（不重复生成自取码/打印任务）
            return ResponseUtil.ok(acceptData(existing, true));
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(JxcPickupCodeService.STORE_ZONE));
        // 自取登记取餐码，付款时已出票的订单沿用原码。
        String mode = "PICKUP";
        org.linlinjava.litemall.db.domain.JxcOrderSubmitRow submitRow =
                orderMapper.selectSubmitByOrderId(orderId);
        if (submitRow != null && "delivery".equalsIgnoreCase(submitRow.getMode())) {
            mode = "DELIVERY";
        }
        JxcOrderFulfillment row = new JxcOrderFulfillment();
        row.setOrderId(orderId);
        row.setState(STATE_ACCEPTED);
        row.setMode(mode);
        row.setStockState("CONSUMED"); // 库存已在下单事务扣减；释放只经取消/关单 CAS
        row.setRequestFingerprint(requestId);
        if ("PICKUP".equals(mode)) {
            String code = pickupCodes.allocate(orderId, now.toLocalDate());
            if (code == null) {
                throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "今日取餐码已用完");
            }
            row.setPickupCode(code);
        }
        row.setAcceptAt(now);
        row.setAcceptActor(actor);
        row.setAcceptRequestId(requestId);
        row.setVersion(0);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            fulfillmentMapper.insert(row);
        } catch (DuplicateKeyException e) {
            // 并发接单：对方已建履约行。用当前读回查（普通一致性读受本事务快照影响，
            // 可能看不到刚提交的行——与 R01 同根因），返回其状态
            return ResponseUtil.ok(acceptData(fulfillmentMapper.selectByOrderIdForUpdate(orderId), true));
        }
        if ("PICKUP".equals(mode) || printPolicy.isTriggerAccept()) {
            createInitialPrintTask(locked, row.getPickupCode(), now);
        }
        logger.info("订单接单成功 orderId={} actor={} mode={}", orderId, actor, mode);
        return ResponseUtil.ok(acceptData(row, false));
    }

    private void createInitialPrintTask(LitemallOrder order, String pickupCode, LocalDateTime now) {
        String businessKey = "ORDER:" + order.getId() + ":PRINT:INITIAL";
        if (outboxTaskMapper.selectByBusinessKey(businessKey) != null) {
            return;
        }
        JxcOutboxTask task = new JxcOutboxTask();
        task.setBusinessKey(businessKey);
        task.setTaskType("PRINT:INITIAL");
        task.setOrderId(order.getId());
        task.setPayload("小票摘要 orderSn=" + order.getOrderSn() + " 取货码=" + pickupCode);
        task.setStatus("PENDING");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        try {
            outboxTaskMapper.insert(task);
        } catch (DuplicateKeyException ignored) {
            // 任务已存在：接单幂等重放
        }
    }

    // ------------------------------------------------------------------ 备好

    /**
     * 备好：ACCEPTED → READY，version 乐观锁；重复请求幂等，过期版本明确冲突。
     * 与取餐提醒登记共用订单行锁：登记先提交则此处写入唯一通知任务；备好先提交则登记返回 READY。
     */
    public Object ready(Integer orderId, Integer version, String actor, String requestId) {
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }
        if (version == null) {
            return ResponseUtil.badArgument();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return transactionTemplate.execute(tx -> {
            // 先锁订单行（与 accept/cancel/订阅登记同序），避免登记与备好的竞态漏发
            if (orderMapper.lockOrder(orderId) == null) {
                return JxcOrderCode.stateNotAllowed("订单不存在");
            }
            LitemallOrder order = orderService.findById(orderId);
            if (order == null || order.getOrderStatus() == null || order.getOrderStatus() != 201) {
                // 取消退款（202/203）或已关单：履约行还在，但订单不能再备餐（O4 状态优先）
                return JxcOrderCode.stateNotAllowed("订单已取消或已退款，不能备餐");
            }
            JxcOrderFulfillment row = fulfillmentMapper.selectByOrderId(orderId);
            if (row == null) {
                return JxcOrderCode.stateNotAllowed("订单尚未接单");
            }
            if (STATE_READY.equals(row.getState())) {
                return ResponseUtil.ok(readyData(row, true));
            }
            if (STATE_PICKED_UP.equals(row.getState())) {
                return JxcOrderCode.stateNotAllowed("订单已取餐，不能再备餐");
            }
            int rows = fulfillmentMapper.markReady(orderId, version, now, actor, requestId);
            if (rows == 0) {
                // 状态未变而版本不匹配：请求基于过期状态。当前读回查避免快照误判
                JxcOrderFulfillment current = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
                if (current != null && STATE_READY.equals(current.getState())) {
                    return ResponseUtil.ok(readyData(current, true));
                }
                return JxcOrderCode.versionConflict();
            }
            JxcOrderFulfillment updated = fulfillmentMapper.selectByOrderId(orderId);
            // 首次进入 READY：已登记取餐提醒的订单登记唯一通知任务（未登记则跳过）
            if ("PICKUP".equals(updated.getMode())) {
                pickupNoticeService.registerReadyTask(orderId, order.getOrderSn(), updated.getPickupCode(), now);
            }
            return ResponseUtil.ok(readyData(updated, false));
        });
    }

    // ------------------------------------------------------------------ 取餐完成

    /**
     * 取餐完成：履约 READY → PICKED_UP，订单 201 → 401（顾客确认）/ 402（店主补记）。
     * 两组 CAS 同事务；任一失败整体回滚。
     */
    public Object completePickup(Integer orderId, String actor, boolean byCustomer) {
        return complete(orderId, actor, byCustomer, "PICKUP");
    }

    public Object completeDelivery(Integer orderId, String actor) {
        return completeDelivery(orderId, actor, false);
    }

    public Object completeDelivery(Integer orderId, String actor, boolean byCustomer) {
        return complete(orderId, actor, byCustomer, "DELIVERY");
    }

    /** 支付时钟是 Asia/Shanghai，数据库保存当地时间。每次扫描至多处理一批。 */
    public int completeExpiredPaidOrders() {
        var now = LocalDateTime.now(clock);
        var cutoff = now.minusMinutes(shopPolicy.autoCompleteMinutes());
        int count = 0;
        for (Integer orderId : orderMapper.findPaidForCompletion(cutoff)) {
            if (Boolean.TRUE.equals(transactionTemplate.execute(tx -> {
                if (orderMapper.lockOrder(orderId) == null) return false;
                if (orderMapper.markPaidAutoCompleted(orderId, cutoff, now) != 1) return false;
                fulfillmentMapper.markAutoCompleted(orderId, now);
                return true; // 待审核退款留在订单上，仍可由商家处理。
            }))) count++;
        }
        return count;
    }

    private Object complete(Integer orderId, String actor, boolean byCustomer, String mode) {
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> {
                if (orderMapper.lockOrder(orderId) == null) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单不存在");
                }
                JxcOrderFulfillment row = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
                LitemallOrder current = orderService.findById(orderId);
                if (revisedFlow && current != null && !Boolean.TRUE.equals(current.getDeleted())
                        && (current.getOrderStatus() == 401 || current.getOrderStatus() == 402)
                        && mode.equalsIgnoreCase(row == null ? orderMapper.selectSubmittedMode(orderId) : row.getMode())) {
                    return ResponseUtil.ok(pickupData(orderId, current.getConfirmTime()));
                }
                if (revisedFlow && "PICKUP".equals(mode) && orderMapper.isRefundReviewPending(orderId)) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "退款申请待审核，已暂停取餐核销");
                }
                if (row == null || !mode.equals(row.getMode())) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单尚未接单或履约方式已变");
                }
                if (!STATE_READY.equals(row.getState())) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED,
                            STATE_ACCEPTED.equals(row.getState()) ? "订单尚未备好，不能取餐" : "订单已完成取餐");
                }
                int fulfillmentRows = fulfillmentMapper.markPicked(orderId, now, actor);
                int orderRows = byCustomer
                        ? orderMapper.markPickupConfirmed(orderId, now)
                        : orderMapper.markPickupAdminDone(orderId, now);
                if (fulfillmentRows == 0 || orderRows == 0) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单状态已变化，取餐未完成");
                }
                if (!revisedFlow) orderMapper.setRefundReviewPending(orderId, false);
                logger.info("订单履约完成 orderId=" + orderId + " by=" + (byCustomer ? "customer" : actor));
                return ResponseUtil.ok(pickupData(orderId, now));
            });
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ 查询

    /** 按订单读履约状态（wx 详情/列表用）。 */
    public JxcOrderFulfillment findByOrderId(Integer orderId) {
        return fulfillmentMapper.selectByOrderId(orderId);
    }

    /** 批量读履约状态（列表 VO 用）；每行含 orderId/state/pickupCode。 */
    public java.util.List<Map<String, Object>> selectByOrderIds(java.util.List<Integer> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return java.util.Collections.emptyList();
        }
        return fulfillmentMapper.selectByOrderIds(orderIds);
    }

    // ------------------------------------------------------------------ 内部

    private static Map<String, Object> acceptData(JxcOrderFulfillment row, boolean alreadyAccepted) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", row.getOrderId());
        data.put("state", row.getState());
        data.put("pickupCode", row.getPickupCode());
        data.put("version", row.getVersion());
        data.put("alreadyAccepted", alreadyAccepted);
        return data;
    }

    private static Map<String, Object> readyData(JxcOrderFulfillment row, boolean alreadyReady) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", row.getOrderId());
        data.put("state", row.getState());
        data.put("pickupCode", row.getPickupCode());
        data.put("version", row.getVersion());
        data.put("alreadyReady", alreadyReady);
        return data;
    }

    private static Map<String, Object> pickupData(Integer orderId, LocalDateTime pickedAt) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("state", STATE_PICKED_UP);
        data.put("pickedAt", pickedAt == null ? null : pickedAt.atOffset(java.time.ZoneOffset.of("+08:00")).toString());
        return data;
    }
}
