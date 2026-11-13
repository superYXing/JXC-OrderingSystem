package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCancelService;
import org.linlinjava.litemall.core.jxc.JxcOrderCode;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcDeliveryTaskMapper;
import org.linlinjava.litemall.db.dao.JxcRefundRecordMapper;
import org.linlinjava.litemall.db.domain.JxcDeliveryTask;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * O4 顾客侧订单动作（类名与 admin 端 JxcOrderActionController 区分）（补充契约 §6）。
 *
 * - POST /wx/order/cancel {orderId, requestId, reason}：未付款关单；未接单自动全退；
 *   已接单只提审核；已取货拒绝（联系商家）。
 * - POST /wx/order/cancel-fee/request：配送单取消取消费（生成 WAIT_CUSTOMER 确认）。
 * - POST /wx/order/cancel-fee/confirm {orderId, confirmationId, requestId}：确认后按快照退差额。
 * - GET/POST /wx/order/jxc-detail：聚合状态 + actions[]（顾客侧白名单）。
 *
 * 顾客只能操作本人订单（服务端逐单校验）；自动退款走独立预算服务，
 * 不绕回旧整单退款入口。
 */
@RestController
@RequestMapping("/wx/order")
public class JxcCustomerOrderController {

    @Autowired
    private JxcOrderCancelService cancelService;
    @Autowired
    private JxcRefundService refundService;
    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @Autowired
    private org.linlinjava.litemall.core.jxc.JxcPickupNoticeService pickupNoticeService;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcDeliveryTaskMapper deliveryTaskMapper;
    @Autowired
    private JxcRefundRecordMapper refundRecordMapper;

    @PostMapping("cancel-fee/request")
    public Object cancelFeeRequest(@LoginUser Integer userId, @RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return cancelService.requestCancelFee(userId, orderId, requestId);
    }

    @PostMapping("cancel-fee/confirm")
    public Object cancelFeeConfirm(@LoginUser Integer userId, @RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        Integer confirmationId = JacksonUtil.parseInteger(body, "confirmationId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        if (confirmationId == null) {
            return ResponseUtil.badArgument();
        }
        return cancelService.confirmCancelFee(userId, orderId, confirmationId, requestId);
    }

    /**
     * 「可以取餐」订阅登记：仅本人已付款、尚未备好的自取订单。
     * 客户端只提交订单标识；收件身份与模板由服务端从用户记录和受信配置取得。
     */
    @PostMapping("pickup-notify/subscribe")
    public Object subscribePickupNotice(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return pickupNoticeService.subscribe(userId, orderId, requestId);
    }

    /** 聚合详情：本人订单 + 履约/配送/退款 + 顾客 actions[]（服务端白名单）。 */
    @PostMapping("jxc-detail")
    public Object detail(@LoginUser Integer userId, @RequestBody String body) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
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
        return ResponseUtil.ok(aggregate(order));
    }

    private Map<String, Object> aggregate(LitemallOrder order) {
        Integer orderId = order.getId();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderId", orderId);
        data.put("orderSn", order.getOrderSn());
        data.put("orderStatus", order.getOrderStatus());
        data.put("actualPrice", order.getActualPrice());
        data.put("freightPrice", order.getFreightPrice());

        JxcOrderFulfillment fulfillment = fulfillmentService.findByOrderId(orderId);
        if (fulfillment != null) {
            Map<String, Object> f = new LinkedHashMap<>();
            f.put("state", fulfillment.getState());
            f.put("mode", fulfillment.getMode());
            f.put("pickupCode", fulfillment.getPickupCode());
            f.put("version", fulfillment.getVersion());
            data.put("fulfillment", f);
        }

        JxcDeliveryTask task = deliveryTaskMapper.selectByOrderId(orderId);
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

        // 顾客 actions[] 白名单：待付款不能提示取餐；退款受理不显示到账；已取货只联系商家
        List<String> actions = new ArrayList<>();
        short status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        if (status == 101) {
            actions.add("PAY");
            actions.add("CANCEL");
        } else if (status == 201) {
            actions.add("CANCEL");
            if (fulfillment != null && "READY".equals(fulfillment.getState())) {
                actions.add("PICKUP_COMPLETE");
            }
        } else if (status == 202) {
            actions.add("REFUND_REVIEWING");
        } else if (status == 401 || status == 402) {
            actions.add("CONTACT_MERCHANT");
        }
        data.put("actions", actions);
        data.put("paymentGuide", status == 101 ? "待付款" : null);
        return data;
    }
}
