package org.linlinjava.litemall.wx.web;

import com.github.binarywang.wxpay.bean.notify.SignatureHeader;
import com.github.binarywang.wxpay.exception.WxPayException;
import org.linlinjava.litemall.core.jxc.JxcPayService;
import org.linlinjava.litemall.core.jxc.JxcRefundService;
import org.linlinjava.litemall.core.jxc.pay.WxPayGateway;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * O2 本地支付接口（顾客端）。
 *
 * - POST /wx/order/pay/intent  {orderId}：发起支付意图（金额由服务端订单快照决定）
 * - POST /wx/order/pay/confirm {paySn, requestId}：本地模拟确认，仅隔离本地环境可用
 *
 * 闭店/暂停营业不影响这两步：付款有效期以订单固化的 pay_deadline 为准。
 */
@RestController
@RequestMapping("/wx/order/pay")
public class JxcPayController {

    @Autowired
    private JxcPayService payService;
    @Autowired
    private JxcRefundService refundService;
    @Autowired
    private ObjectProvider<WxPayGateway> wechat;

    @PostMapping("intent")
    public Object intent(@LoginUser Integer userId, @RequestBody String body) {
        Integer orderId = JacksonUtil.parseInteger(body, "orderId");
        return payService.createIntent(userId, orderId);
    }

    @PostMapping("confirm")
    public Object confirm(@LoginUser Integer userId, @RequestBody String body) {
        String paySn = JacksonUtil.parseString(body, "paySn");
        String requestId = JacksonUtil.parseString(body, "requestId");
        return payService.confirmMock(userId, paySn, requestId);
    }

    @PostMapping("status")
    public Object status(@LoginUser Integer userId, @RequestBody String body) {
        return payService.queryWechat(userId, JacksonUtil.parseString(body, "paySn"));
    }

    @PostMapping("notify/wechat")
    public ResponseEntity<?> payNotify(@RequestHeader Map<String, String> headers, @RequestBody String body) {
        return notify(headers, body, false);
    }

    @PostMapping("notify/refund")
    public ResponseEntity<?> refundNotify(@RequestHeader Map<String, String> headers, @RequestBody String body) {
        return notify(headers, body, true);
    }

    private ResponseEntity<?> notify(Map<String, String> headers, String body, boolean refund) {
        WxPayGateway gateway = wechat.getIfAvailable();
        if (gateway == null) {
            return ResponseEntity.notFound().build();
        }
        var http = new org.springframework.http.HttpHeaders();
        headers.forEach(http::add);
        String serial = http.getFirst("Wechatpay-Serial");
        String timestamp = http.getFirst("Wechatpay-Timestamp");
        String nonce = http.getFirst("Wechatpay-Nonce");
        String signature = http.getFirst("Wechatpay-Signature");
        if (serial == null || timestamp == null || nonce == null || signature == null) {
            return ResponseEntity.badRequest().body(Map.of("code", "FAIL", "message", "缺少签名"));
        }
        var header = SignatureHeader.builder().serial(serial).timeStamp(timestamp)
                .nonce(nonce).signature(signature).build();
        try {
            if (refund) {
                refundService.acceptWechatReceipt(gateway.readRefund(body, header));
            } else {
                payService.acceptWechatReceipt(gateway.readPayment(body, header));
            }
            return ResponseEntity.noContent().build();
        } catch (WxPayException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("code", "FAIL", "message", "通知校验失败"));
        }
    }
}
