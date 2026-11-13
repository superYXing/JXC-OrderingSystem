package org.linlinjava.litemall.admin.web;

import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.db.dao.JxcDeliveryTaskMapper;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.db.dao.JxcRefundRecordMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcTopupRequest;
import org.linlinjava.litemall.db.dao.JxcTopupRequestMapper;
import org.linlinjava.litemall.db.domain.LitemallAdmin;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * O3/O4/O5 商家订单履约与资金动作（网页后台/手机接单端共用）。
 *
 * 店员可用（B17：仅订单查看/接单/备餐/补打）：
 * - POST /admin/jxc/order/accept、/ready、/completePickup、/reprint
 * 仅店主（Shiro 权限 admin:order:refund 拦截店员 → 506）：
 * - POST /admin/jxc/order/reject、/refund-review、/convert-pickup、/topup
 * 聚合查询（双端共用）：GET /admin/jxc/order/detail?orderId=
 */
@RestController
@RequestMapping("/admin/jxc/order")
public class JxcOrderActionController {

    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @Autowired
    private JxcOrderCancelService cancelService;
    @Autowired
    private JxcRefundService refundService;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcOutboxTaskMapper outboxTaskMapper;
    @Autowired
    private JxcDeliveryTaskMapper deliveryTaskMapper;
    @Autowired
    private JxcRefundRecordMapper refundRecordMapper;
    @Autowired
    private JxcTopupRequestMapper topupMapper;

    @PostMapping("accept")
    public Object accept(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return fulfillmentService.accept(orderId, currentActor(), requestId);
    }

    @PostMapping("ready")
    public Object ready(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Integer version = JacksonUtil.parseInteger(body, "version");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return fulfillmentService.ready(orderId, version, currentActor(), requestId);
    }

    @PostMapping("completePickup")
    public Object completePickup(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        return fulfillmentService.completePickup(orderId, currentActor(), false);
    }

    /** 补打（店员可用）：未知任务先查原单，不盲目重提；业务键含 requestId 保证可重试。 */
    @PostMapping("reprint")
    public Object reprint(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        if (orderId == null || requestId == null || requestId.isBlank()) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        // 未知（PROCESSING）任务先不重提：查询原单状态
        JxcOutboxTask unknown = outboxTaskMapper.selectUnknownByOrder(orderId);
        if (unknown != null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(9044,
                    "存在结果未知的打印任务，请稍后刷新查询原单");
        }
        LocalDateTime now = LocalDateTime.now();
        JxcOutboxTask task = new JxcOutboxTask();
        task.setBusinessKey("ORDER:" + orderId + ":PRINT:REPRINT:" + requestId);
        task.setTaskType("PRINT:REPRINT");
        task.setOrderId(orderId);
        task.setPayload("补打 request=" + requestId);
        task.setStatus("PENDING");
        task.setCreatedAt(now);
        task.setUpdatedAt(now);
        try {
            outboxTaskMapper.insert(task);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("replayed", true));
        }
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("taskId", task.getBusinessKey()));
    }

    /** 店主拒单（全退，默认不回补已制作库存）。 */
    @RequiresPermissions("admin:order:refund")
    @PostMapping("reject")
    public Object reject(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        String reason = JacksonUtil.parseString(body, "reason");
        Object result = cancelService.adminReject(orderId, currentActor(), requestId, reason);
        return settleAutoRefund(orderId, requestId, result);
    }

    /** 店主退款审核：approve 全退到账；reject 恢复已付款。 */
    @RequiresPermissions("admin:order:refund")
    @PostMapping("refund-review")
    public Object refundReview(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Boolean approve = JacksonUtil.parseBoolean(body, "approve");
        String requestId = JacksonUtil.parseString(body, "requestId");
        if (approve == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        Object result = cancelService.adminRefundReview(orderId, approve, currentActor(), requestId);
        return approve ? settleAutoRefund(orderId, requestId, result) : result;
    }

    /** 转自取（须无有效配送任务且顾客同意）：退全运费由预算服务执行。 */
    @RequiresPermissions("admin:order:refund")
    @PostMapping("convert-pickup")
    public Object convertPickup(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        String consent = JacksonUtil.parseString(body, "customerConsentRef");
        if (consent == null || consent.isBlank()) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        Object result = cancelService.convertPickup(orderId, currentActor(), requestId, consent);
        // 退全运费（FREIGHT_DIFFERENCE）：订单 freight_price 快照
        if (result instanceof Map<?, ?> outer && outer.get("data") instanceof Map<?, ?> inner
                && "CONVERTED_PICKUP".equals(inner.get("action"))) {
            int freightFen = ((Number) inner.get("freightRefundFen")).intValue();
            if (freightFen > 0) {
                Object refund = refundService.apply(orderId, freightFen,
                        JxcRefundService.PURPOSE_FREIGHT_DIFFERENCE, requestId + ":freight", currentActor());
                settleRefundResult(refund);
                ((Map<String, Object>) outer.get("data")).put("freightRefund", refund);
            }
        }
        return result;
    }

    /** 店主发起补款（差额）：独立 WAIT_PAY 请求，顾客支付后记账，不触发打印/接单。 */
    @RequiresPermissions("admin:order:refund")
    @PostMapping("topup")
    public Object createTopup(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Integer amountFen = JacksonUtil.parseInteger(body, "amountFen");
        String reason = JacksonUtil.parseString(body, "reason");
        if (orderId == null || amountFen == null || amountFen <= 0) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        var existing = topupMapper.selectWaitPayByOrder(orderId);
        if (existing != null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("topupId", existing.getId(),
                    "amountFen", existing.getAmountFen(), "status", existing.getStatus()));
        }
        LocalDateTime now = LocalDateTime.now();
        JxcTopupRequest topup = new JxcTopupRequest();
        topup.setId("TP" + UUID.randomUUID().toString().replace("-", "").substring(0, 24).toUpperCase());
        topup.setOrderId(orderId);
        topup.setReason(reason);
        topup.setAmountFen(amountFen);
        topup.setStatus("WAIT_PAY");
        topup.setExpiresAt(now.plusMinutes(15));
        topup.setVersion(0);
        topup.setCreatedAt(now);
        topup.setUpdatedAt(now);
        topupMapper.insert(topup);
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("topupId", topup.getId(),
                "amountFen", topup.getAmountFen(), "status", topup.getStatus()));
    }

    /** 聚合详情（电脑后台 + 移动端共用）：状态 + 履约 + 配送 + 退款 + actions[]。 */
    @GetMapping("detail")
    public Object detail(@RequestParam Integer orderId) {
        var order = orderService.findById(orderId);
        if (order == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgumentValue();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderSn", order.getOrderSn());
        data.put("orderStatus", order.getOrderStatus());
        data.put("consignee", order.getConsignee());
        data.put("mobile", order.getMobile());
        data.put("address", order.getAddress());
        data.put("message", order.getMessage());
        data.put("goodsPrice", order.getGoodsPrice());
        data.put("freightPrice", order.getFreightPrice());
        data.put("actualPrice", order.getActualPrice());
        data.put("addTime", order.getAddTime());

        var fulfillment = fulfillmentService.findByOrderId(orderId);
        if (fulfillment != null) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("state", fulfillment.getState());
            f.put("mode", fulfillment.getMode());
            f.put("pickupCode", fulfillment.getPickupCode());
            f.put("version", fulfillment.getVersion());
            f.put("acceptAt", fulfillment.getAcceptAt());
            data.put("fulfillment", f);
        }
        var task = deliveryTaskMapper.selectByOrderId(orderId);
        if (task != null) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("status", task.getStatus());
            t.put("quotedFen", task.getQuotedFen());
            t.put("cancelFeeFen", task.getCancelFeeFen());
            data.put("deliveryTask", t);
        }
        List<Map<String, Object>> refunds = new ArrayList<>();
        for (var record : refundRecordMapper.selectByOrder(orderId)) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("amountFen", record.getAmountFen());
            r.put("purpose", record.getPurpose());
            r.put("status", record.getStatus());
            refunds.add(r);
        }
        data.put("refunds", refunds);

        // actions[] 服务端白名单：店主入口与店员入口由前端按角色渲染，服务端 Shiro 兜底
        List<String> actions = new ArrayList<>();
        short status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        if (status == 101) {
            actions.add("CANCEL_UNPAID");
        } else if (status == 201) {
            actions.add("REJECT");
            actions.add("CONVERT_PICKUP");
            if (fulfillment == null) {
                actions.add("ACCEPT");
            } else if ("ACCEPTED".equals(fulfillment.getState())) {
                actions.add("READY");
            } else if ("READY".equals(fulfillment.getState())) {
                actions.add("COMPLETE_PICKUP");
            }
        } else if (status == 202) {
            actions.add("REFUND_REVIEW");
        }
        if (status >= 201 && status <= 402) {
            actions.add("REPRINT");
        }
        data.put("actions", actions);
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
    }

    // ------------------------------------------------------------------ 内部

    /** 拒单/审核通过后的自动退款结算（事务外 Mock 网关回执）。 */
    @SuppressWarnings("unchecked")
    private Object settleAutoRefund(Integer orderId, String requestId, Object result) {
        if (result instanceof Map<?, ?> outer && outer.get("data") instanceof Map<?, ?> inner
                && "REFUNDED_FULL".equals(inner.get("action"))) {
            int amountFen = ((Number) inner.get("amountFen")).intValue();
            Object refund = refundService.apply(orderId, amountFen,
                    JxcRefundService.PURPOSE_CANCEL, requestId + ":refund", currentActor());
            settleRefundResult(refund);
            if (refund instanceof Map<?, ?> rOuter && rOuter.get("data") instanceof Map<?, ?> rInner) {
                ((Map<String, Object>) outer.get("data")).put("refund", rInner);
            }
        }
        return result;
    }

    private void settleRefundResult(Object refund) {
        if (refund instanceof Map<?, ?> rOuter && rOuter.get("data") instanceof Map<?, ?> rdata
                && rdata.get("refundId") != null) {
            var record = refundRecordMapper.findById((String) rdata.get("refundId"));
            if (record != null) {
                String behavior = refundService.behavior();
                if ("unknown".equals(behavior)) {
                    refundService.handleReceipt(record.getOutRefundNo(), "UNKNOWN");
                } else if ("failed".equals(behavior)) {
                    refundService.handleReceipt(record.getOutRefundNo(), "FAILED");
                } else {
                    refundService.handleReceipt(record.getOutRefundNo(), "SUCCESS");
                }
            }
        }
    }

    private String currentActor() {
        Object principal = SecurityUtils.getSubject().getPrincipal();
        if (principal instanceof LitemallAdmin) {
            return "admin:" + ((LitemallAdmin) principal).getUsername();
        }
        return "admin:unknown";
    }
}
