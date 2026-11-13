package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.core.jxc.notify.NotifyGateway;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcFulfillmentMapper;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.db.dao.JxcPickupNoticeMapper;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcPickupNotice;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.LitemallUser;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.db.service.LitemallUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「可以取餐」一次性订阅提醒（设计稿 2026-11-03-pickup-ready-subscription-design.md）。
 *
 * 关键约束：
 * 1. 仅本人、已付款（201）、自取模式、已接单且尚未备好（ACCEPTED）的订单可登记；
 *    备好先完成时登记返回当前 READY 状态，由客户端刷新，不再补发通知；
 * 2. 登记与「备好」都以订单行锁串行：登记先提交，备好事务写入唯一通知任务；
 *    备好先提交，登记看到 READY 直接返回；
 * 3. 通知任务复用 outbox（task_type=NOTIFY:PICKUP，业务键 ORDER:{id}:NOTIFY:PICKUP 唯一），
 *    与打印任务按类型区分；重复备好/并发登记至多一条任务；
 * 4. open_id / template_id 由服务端从用户记录与受信配置取得，客户端只提交订单标识；
 *    模板未配置时登记仍可完成（notifyEnabled=false），正式发送在消费处保持关闭；
 * 5. 发送失败/结果未知独立于备餐与取餐状态，不影响顾客取餐。
 */
@Service
public class JxcPickupNoticeService {

    private static final Logger logger = LoggerFactory.getLogger(JxcPickupNoticeService.class);

    public static final String TASK_TYPE = "NOTIFY:PICKUP";

    @Autowired
    private JxcPickupNoticeMapper noticeMapper;
    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcOrderMapper orderMapper;
    @Autowired
    private JxcFulfillmentMapper fulfillmentMapper;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private LitemallUserService userService;
    @Autowired
    private NotifyGateway notifyGateway;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Value("${jxc.notify.template-id:}")
    private String templateId;

    private Clock clock = Clock.systemDefaultZone();

    public void setClock(Clock clock) {
        this.clock = clock;
    }

    /** 正式发送是否具备条件：模板已配置且网关可用。 */
    public boolean notifyEnabled() {
        return templateId != null && !templateId.trim().isEmpty() && notifyGateway.available();
    }

    /**
     * 订阅登记。只核验本人订单；模板与微信收件身份都由服务端取得。
     */
    public Object subscribe(Integer userId, Integer orderId, String requestId) {
        if (userId == null || orderId == null) {
            return ResponseUtil.badArgument();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        try {
            return transactionTemplate.execute(tx -> doSubscribe(userId, orderId, requestId, now));
        } catch (JxcSubmitException e) {
            return ResponseUtil.fail(e.getErrno(), e.getMessage());
        } catch (DuplicateKeyException e) {
            // 并发登记：另一请求已写入，按幂等返回原结果
            return ResponseUtil.ok(subscribeData(orderId, true));
        }
    }

    private Object doSubscribe(Integer userId, Integer orderId, String requestId, LocalDateTime now) {
        // 与「备好」共用订单行锁，保证登记与首次 READY 之间的一致串行化
        if (orderMapper.lockOrder(orderId) == null) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单不存在");
        }
        LitemallOrder order = orderService.findById(orderId);
        if (order == null) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单不存在");
        }
        if (!order.getUserId().equals(userId)) {
            return ResponseUtil.fail(JxcOrderCode.ORDER_NOT_OWNER, "不是当前用户的订单");
        }
        short status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        if (status != 201) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "仅已付款订单可订阅取餐提醒");
        }
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderIdForUpdate(orderId);
        if (fulfillment == null) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "商家尚未接单");
        }
        if (!"PICKUP".equals(fulfillment.getMode())) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "仅到店自取订单可订阅取餐提醒");
        }
        if (JxcFulfillmentService.STATE_READY.equals(fulfillment.getState())) {
            // 备好先完成：不登记不补发，客户端刷新看可取餐状态
            Map<String, Object> data = subscribeData(orderId, false);
            data.put("subscribed", false);
            data.put("pickupState", JxcFulfillmentService.STATE_READY);
            return ResponseUtil.ok(data);
        }
        if (JxcFulfillmentService.STATE_PICKED_UP.equals(fulfillment.getState())) {
            throw new JxcSubmitException(JxcOrderCode.STATE_NOT_ALLOWED, "订单已取餐，无需订阅提醒");
        }
        JxcPickupNotice existing = noticeMapper.selectByOrderId(orderId);
        if (existing != null) {
            // 重复登记返回原结果（设计稿：重复登记同一订单时返回原结果）
            return ResponseUtil.ok(subscribeData(orderId, true));
        }
        JxcPickupNotice notice = new JxcPickupNotice();
        notice.setOrderId(orderId);
        notice.setUserId(userId);
        LitemallUser user = userService.findById(userId);
        // 收件身份取自用户记录；本地登录是固定测试 openid，不代表真实微信收件人
        notice.setOpenId(user == null ? null : user.getWeixinOpenid());
        notice.setTemplateId(templateId == null || templateId.trim().isEmpty() ? null : templateId.trim());
        notice.setRequestId(requestId == null ? "" : requestId);
        notice.setCreatedAt(now);
        notice.setUpdatedAt(now);
        try {
            noticeMapper.insert(notice);
        } catch (DuplicateKeyException e) {
            return ResponseUtil.ok(subscribeData(orderId, true));
        }
        logger.info("取餐提醒登记成功 orderId=" + orderId + " userId=" + userId
                + " notifyEnabled=" + notifyEnabled());
        return ResponseUtil.ok(subscribeData(orderId, false));
    }

    private Map<String, Object> subscribeData(Integer orderId, boolean duplicate) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("subscribed", true);
        data.put("duplicate", duplicate);
        JxcOrderFulfillment fulfillment = fulfillmentMapper.selectByOrderId(orderId);
        data.put("pickupState", fulfillment == null ? null : fulfillment.getState());
        data.put("notifyEnabled", notifyEnabled());
        return data;
    }

    /**
     * 首次进入 READY 时调用（备好事务内）：已登记的订单登记唯一通知任务。
     * 未登记/重复调用/并发备好都至多一条任务（业务键唯一）。
     */
    public void registerReadyTask(Integer orderId, String orderSn, String pickupCode, LocalDateTime now) {
        JxcPickupNotice notice = noticeMapper.selectByOrderId(orderId);
        if (notice == null) {
            return; // 顾客没有要求提醒
        }
        JxcOutboxTask task = new JxcOutboxTask();
        task.setBusinessKey("ORDER:" + orderId + ":" + TASK_TYPE);
        task.setTaskType(TASK_TYPE);
        task.setOrderId(orderId);
        task.setPayload("orderSn=" + orderSn + " pickupCode=" + pickupCode
                + " openId=" + notice.getOpenId() + " templateId=" + notice.getTemplateId());
        task.setStatus("PENDING");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        try {
            outboxTaskMapper.insert(task);
            logger.info("取餐提醒任务已登记 orderId=" + orderId);
        } catch (DuplicateKeyException ignored) {
            // 重复备好/并发登记：任务已存在
        }
    }
}
