package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.jxc.JxcOrderCode;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcOrderMapper;
import org.linlinjava.litemall.db.dao.JxcRefundRecordMapper;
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

/** 顾客本人订单履约、退款流水和操作入口。 */
@RestController
@RequestMapping("/wx/order")
public class JxcCustomerOrderController {

    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @Autowired
    private org.linlinjava.litemall.core.jxc.JxcPickupNoticeService pickupNoticeService;
    @Autowired
    private LitemallOrderService orderService;
    @Autowired
    private JxcOrderMapper orders;
    @Autowired
    private JxcRefundRecordMapper refundRecordMapper;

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

        // 顾客 actions[] 白名单：待付款不能提示取餐；退款受理不显示到账；已取货只联系商家
        List<String> actions = new ArrayList<>();
        short status = order.getOrderStatus() == null ? 0 : order.getOrderStatus();
        boolean pendingReview = orders.isRefundReviewPending(orderId);
        data.put("refundReviewPending", pendingReview);
        if (status == 101) {
            actions.add("PAY");
            actions.add("CANCEL");
        } else if (status == 201) {
            if (!pendingReview) actions.add("CANCEL");
            actions.add("CONTACT_MERCHANT");
            if (fulfillment != null && "READY".equals(fulfillment.getState())) {
                if ("DELIVERY".equals(fulfillment.getMode())) actions.add("DELIVERY_COMPLETE");
                else if (!pendingReview) actions.add("PICKUP_COMPLETE");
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
