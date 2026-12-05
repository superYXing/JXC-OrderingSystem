package org.linlinjava.litemall.admin.web;

import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.core.jxc.JxcStores;
import org.linlinjava.litemall.db.dao.JxcOutboxTaskMapper;
import org.linlinjava.litemall.db.dao.JxcRefundRecordMapper;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.linlinjava.litemall.db.domain.JxcTopupRequest;
import org.linlinjava.litemall.db.dao.JxcTopupRequestMapper;
import org.linlinjava.litemall.db.domain.LitemallAdmin;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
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
    private JxcOrderMapper orders;
    @Autowired
    private JxcRefundRecordMapper refundRecordMapper;
    @Autowired
    private JxcTopupRequestMapper topupMapper;

    @RequiresPermissions("admin:order:ship")
    @PostMapping("accept")
    public Object accept(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return fulfillmentService.accept(orderId, currentActor(), requestId);
    }

    @RequiresPermissions("admin:order:ship")
    @PostMapping("ready")
    public Object ready(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Integer version = JacksonUtil.parseInteger(body, "version");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return fulfillmentService.ready(orderId, version, currentActor(), requestId);
    }

    @RequiresPermissions("admin:order:ship")
    @PostMapping("completePickup")
    public Object completePickup(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        return fulfillmentService.completePickup(orderId, currentActor(), false);
    }

    /** 补打（店员可用）：未知任务先查原单，不盲目重提；业务键含 requestId 保证可重试。 */
    @RequiresPermissions("admin:order:read")
    @Transactional
    @PostMapping("reprint")
    public Object reprint(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        if (orderId == null || requestId == null || !requestId.matches("[A-Za-z0-9_-]{1,64}")) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        if (orders.lockOrder(orderId) == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgumentValue();
        }
        String key = "ORDER:" + orderId + ":PRINT:REPRINT:" + requestId;
        if (outboxTaskMapper.selectByBusinessKey(key) != null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.ok(Map.of("replayed", true));
        }
        var order = orderService.findById(orderId);
        if (order == null || !canReprint(order.getOrderStatus())) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgumentValue();
        }
        if (outboxTaskMapper.selectUnresolvedPrint(orderId) != null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(9044,
                    "原打印任务尚未确认，请先核对");
        }
        if (outboxTaskMapper.selectLatestPrint(orderId) == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(9044, "订单尚无首次打印任务");
        }
        LocalDateTime now = LocalDateTime.now();
        JxcOutboxTask task = new JxcOutboxTask();
        task.setBusinessKey(key);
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

    @RequiresPermissions("admin:order:read")
    @PostMapping("resolve-unknown-print")
    public Object resolveUnknownPrint(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Integer taskId = JacksonUtil.parseInteger(body, "taskId");
        Boolean printed = JacksonUtil.parseBoolean(body, "printed");
        if (orderId == null || taskId == null || printed == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgument();
        }
        if (outboxTaskMapper.resolveUnknownPrint(orderId, taskId, printed, LocalDateTime.now()) != 1) {
            return org.linlinjava.litemall.core.util.ResponseUtil.fail(9044, "原任务状态已变化，请刷新");
        }
        return org.linlinjava.litemall.core.util.ResponseUtil.ok();
    }

    private static boolean canReprint(Short status) {
        return status != null && (status == 201 || status == 401 || status == 402);
    }

    @RequiresPermissions("admin:order:ship")
    @PostMapping("complete-delivery")
    public Object completeDelivery(@RequestBody String body) {
        return fulfillmentService.completeDelivery(JacksonUtil.parseInteger(body, "orderId"), currentActor());
    }

    /** 店主拒单（全退，默认不回补已制作库存）。 */
    @RequiresPermissions("admin:order:refund")
    @PostMapping("reject")
    public Object reject(@RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        String reason = JacksonUtil.parseString(body, "reason");
        return cancelService.adminReject(orderId, currentActor(), requestId, reason);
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
        return cancelService.adminRefund(orderId, approve, JacksonUtil.parseInteger(body, "amountFen"),
                Boolean.TRUE.equals(JacksonUtil.parseBoolean(body, "keepFulfillment")),
                currentActor(), requestId, JacksonUtil.parseString(body, "reason"));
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
        return cancelService.convertPickup(orderId, currentActor(), requestId, consent);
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
    @RequiresPermissions("admin:order:read")
    @GetMapping("detail")
    public Object detail(@RequestParam Integer orderId) {
        var order = orderService.findById(orderId);
        if (order == null) {
            return org.linlinjava.litemall.core.util.ResponseUtil.badArgumentValue();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", order.getId());
        data.put("orderSn", order.getOrderSn());
        String storeCode = JxcStores.orderStore(orders.selectSubmitByOrderId(orderId));
        data.put("storeName", JxcStores.storeName(storeCode));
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
        List<Map<String, Object>> refunds = new ArrayList<>();
        for (var record : refundRecordMapper.selectByOrder(orderId)) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("amountFen", record.getAmountFen());
            r.put("purpose", record.getPurpose());
            r.put("status", record.getStatus());
            r.put("reason", record.getReason());
            refunds.add(r);
        }
        data.put("refunds", refunds);
        data.put("refundableFen", refundService.refundableFen(orderId));
        boolean refundReviewPending = orders.isRefundReviewPending(orderId);
        data.put("refundReviewPending", refundReviewPending);

        // 先按订单状态列出操作，再应用对应写接口的权限。
        List<String> actions = new ArrayList<>();
        short status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        if (status == 101) {
            actions.add("CANCEL_UNPAID");
        } else if (status == 201) {
            if (refundService.refundableFen(orderId) > 0) actions.add("MERCHANT_REFUND");
            if (refundReviewPending) actions.add("REFUND_REVIEW");
            if (fulfillment != null && "DELIVERY".equals(fulfillment.getMode())) actions.add("CONVERT_PICKUP");
            if (fulfillment == null) {
                actions.add("ACCEPT");
            } else if ("ACCEPTED".equals(fulfillment.getState())) {
                actions.add("READY");
            } else if ("READY".equals(fulfillment.getState())) {
                if ("DELIVERY".equals(fulfillment.getMode())) {
                    actions.add("COMPLETE_DELIVERY");
                } else if (!refundReviewPending) {
                    actions.add("COMPLETE_PICKUP");
                }
            }
        } else if ((status == 401 || status == 402) && refundReviewPending) {
            actions.add("REFUND_REVIEW");
            if (refundService.refundableFen(orderId) > 0) actions.add("MERCHANT_REFUND");
        } else if (status == 202) {
            if (refundService.refundableFen(orderId) > 0 && refundService.canRestartCancelledRefund(orderId)) {
                actions.add("MERCHANT_REFUND");
            }
            if (!refundService.hasCancelRefund(orderId)) actions.add("REFUND_REVIEW");
        }
        JxcOutboxTask unresolvedPrint = outboxTaskMapper.selectUnresolvedPrint(orderId);
        JxcOutboxTask print = unresolvedPrint == null ? outboxTaskMapper.selectLatestPrint(orderId) : unresolvedPrint;
        if (print != null) {
            Map<String, Object> printView = new LinkedHashMap<>();
            printView.put("id", print.getId());
            printView.put("status", print.getStatus());
            printView.put("providerOrderId", print.getProviderOrderId());
            printView.put("note", print.getResultNote());
            data.put("print", printView);
            if ("UNKNOWN".equals(print.getStatus()) && print.getProviderOrderId() == null) {
                actions.add("RESOLVE_UNKNOWN_PRINT");
            }
        }
        if (canReprint(status) && print != null && unresolvedPrint == null) {
            actions.add("REPRINT");
        }
        var subject = SecurityUtils.getSubject();
        if (!subject.isPermitted("admin:order:refund")) {
            actions.removeAll(List.of("MERCHANT_REFUND", "REFUND_REVIEW", "CONVERT_PICKUP"));
        }
        if (!subject.isPermitted("admin:order:ship")) {
            actions.removeAll(List.of("ACCEPT", "READY", "COMPLETE_PICKUP", "COMPLETE_DELIVERY"));
        }
        if (!subject.isPermitted("admin:order:read")) {
            actions.removeAll(List.of("REPRINT", "RESOLVE_UNKNOWN_PRINT"));
        }
        data.put("actions", actions);
        return org.linlinjava.litemall.core.util.ResponseUtil.ok(data);
    }

    // ------------------------------------------------------------------ 内部

    private String currentActor() {
        Object principal = SecurityUtils.getSubject().getPrincipal();
        if (principal instanceof LitemallAdmin) {
            return "admin:" + ((LitemallAdmin) principal).getUsername();
        }
        return "admin:unknown";
    }
}
