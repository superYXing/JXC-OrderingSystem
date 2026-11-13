package org.linlinjava.litemall.wx.web;

import org.linlinjava.litemall.core.jxc.JxcFulfillmentService;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.service.LitemallOrderService;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * O3 顾客自取确认（契约：自取顾客确认 401，需已付且 READY）。
 *
 * POST /wx/order/pickup/confirm {orderId}
 * 店主补记 402 走 /admin/jxc/order/completePickup。
 */
@RestController
@RequestMapping("/wx/order/pickup")
public class JxcPickupController {

    @Autowired
    private JxcFulfillmentService fulfillmentService;
    @Autowired
    private LitemallOrderService orderService;

    @PostMapping("confirm")
    public Object confirm(@LoginUser Integer userId, @RequestBody String body) {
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
            return ResponseUtil.fail(721, "不是当前用户的订单");
        }
        return fulfillmentService.completePickup(orderId, "customer:" + userId, true);
    }
}
