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

import java.security.SecureRandom;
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

    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;
    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private org.linlinjava.litemall.db.dao.JxcDeliveryTaskMapper deliveryTaskMapper;
    @Autowired(required = false)
    private org.linlinjava.litemall.core.jxc.delivery.DeliveryGateway deliveryGateway;
    @Autowired
    private JxcPrintPolicy printPolicy;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcPickupNoticeService pickupNoticeService;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private Clock clock = Clock.systemDefaultZone();

    /** 测试注入固定时钟。 */
    public void setClock(Clock clock) {
        this.clock = clock;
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
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doAccept(order, actor, requestId, now));
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        }
    }

    private Object doAccept(LitemallOrder order, String actor, String requestId, LocalDateTime now) {
        Integer orderId = order.getId();
        // O4：接单与取消在同一订单行锁内竞争——先锁订单行并复核状态，
        // 取消先提交（101→102 / 201→202）时这里的状态校验失败，不会创建履约任务。
        if (orderMapper.lockOrder(orderId) == null) {
            return JxcOrderCode.stateNotAllowed("订单不存在");
        }
        LitemallOrder locked = orderService.findById(orderId);
        if (locked.getOrderStatus() == null || locked.getOrderStatus() != 201) {
            return JxcOrderCode.stateNotAllowed("仅已付款订单可接单");
        }
        JxcOrderFulfillment existing = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
        if (existing != null) {
            // 幂等：接单事实已存在，返回当前状态（不重复生成自取码/打印任务）
            return ResponseUtil.ok(acceptData(existing, true));
        }
        // 下单模式读回：PICKUP 生成自取码；DELIVERY 建配送任务（人工接单后才叫骑手）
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
            row.setPickupCode(generatePickupCode());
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
        if ("DELIVERY".equals(mode)) {
            createDeliveryTask(orderId, submitRow, now);
        } else if (printPolicy.isTriggerAccept()) {
            // 初始打印任务（业务键唯一；任务已存在则忽略）——O5 打印策略默认接单后打印
            createInitialPrintTask(order, row.getPickupCode(), now);
        } else {
            logger.info("打印策略={}，接单时不建初始打印任务 orderId=" + orderId,
                    printPolicy.trigger());
        }
        logger.info("订单接单成功 orderId=" + orderId + " actor=" + actor
                + " mode=" + mode + " pickupCode=" + row.getPickupCode());
        return ResponseUtil.ok(acceptData(row, false));
    }

    /** 配送任务：唯一业务键保证同一订单只有一个有效任务；网关可用时直接 WAIT_RIDER。 */
    private void createDeliveryTask(Integer orderId,
                                    org.linlinjava.litemall.db.domain.JxcOrderSubmitRow submitRow,
                                    LocalDateTime now) {
        JxcOutboxTask sentinel = new JxcOutboxTask();
        sentinel.setBusinessKey("ORDER:" + orderId + ":DELIVERY:1");
        sentinel.setTaskType("DELIVERY:CREATE");
        sentinel.setOrderId(orderId);
        sentinel.setStatus("DONE");
        sentinel.setResultNote("配送任务登记");
        sentinel.setCreatedAt(now);
        sentinel.setUpdatedAt(now);
        try {
            outboxTaskMapper.insert(sentinel);
        } catch (DuplicateKeyException ignored) {
            return; // 已有有效任务，不重复叫骑手
        }
        org.linlinjava.litemall.db.domain.JxcDeliveryTask task = new org.linlinjava.litemall.db.domain.JxcDeliveryTask();
        task.setOrderId(orderId);
        task.setBusinessKey(sentinel.getBusinessKey());
        task.setStatus(deliveryGateway != null && deliveryGateway.available() ? "WAIT_RIDER" : "CREATED");
        task.setVersion(0);
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        try {
            deliveryTaskMapper.insert(task);
        } catch (DuplicateKeyException ignored) {
            // 并发接单：任务已存在
        }
    }

    private void createInitialPrintTask(LitemallOrder order, String pickupCode, LocalDateTime now) {
        JxcOutboxTask task = new JxcOutboxTask();
        task.setBusinessKey("ORDER:" + order.getId() + ":PRINT:INITIAL");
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
            pickupNoticeService.registerReadyTask(orderId,
                    order.getOrderSn(), updated.getPickupCode(), LocalDateTime.now(clock));
            return ResponseUtil.ok(readyData(updated, false));
        });
    }

    // ------------------------------------------------------------------ 取餐完成

    /**
     * 取餐完成：履约 READY → PICKED_UP，订单 201 → 401（顾客确认）/ 402（店主补记）。
     * 两组 CAS 同事务；任一失败整体回滚。
     */
    public Object completePickup(Integer orderId, String actor, boolean byCustomer) {
        if (orderId == null) {
            return ResponseUtil.badArgument();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> {
                JxcOrderFulfillment row = fulfillmentMapper.selectByOrderId(orderId);
                if (row == null) {
                    throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单尚未接单");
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
                logger.info("取餐完成 orderId=" + orderId + " by=" + (byCustomer ? "customer" : actor));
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

    private static String generatePickupCode() {
        return String.format("%06d", RANDOM.nextInt(1000000));
    }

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
        data.put("pickedAt", pickedAt.atOffset(java.time.ZoneOffset.of("+08:00")).toString());
        return data;
    }
}
