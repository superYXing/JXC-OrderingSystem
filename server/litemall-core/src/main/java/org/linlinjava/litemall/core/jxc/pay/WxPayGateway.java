package org.linlinjava.litemall.core.jxc.pay;

import com.github.binarywang.wxpay.bean.notify.SignatureHeader;
import com.github.binarywang.wxpay.bean.request.WxPayRefundV3Request;
import com.github.binarywang.wxpay.bean.request.WxPayUnifiedOrderV3Request;
import com.github.binarywang.wxpay.bean.result.WxPayUnifiedOrderV3Result;
import com.github.binarywang.wxpay.bean.result.enums.TradeTypeEnum;
import com.github.binarywang.wxpay.config.WxPayConfig;
import com.github.binarywang.wxpay.exception.WxPayException;
import com.github.binarywang.wxpay.service.WxPayService;
import com.github.binarywang.wxpay.service.impl.WxPayServiceImpl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;

@Component
@ConditionalOnProperty(name = "jxc.pay.wechat-enabled", havingValue = "true")
public class WxPayGateway {
    private final String appId;
    private final String merchantId;
    private final String paymentNotifyUrl;
    private final String refundNotifyUrl;
    private final WxPayService client;

    public WxPayGateway(
            @Value("${litemall.wx.app-id:}") String appId,
            @Value("${jxc.pay.merchant-id:}") String merchantId,
            @Value("${jxc.pay.merchant-serial:}") String serial,
            @Value("${jxc.pay.private-key-base64:}") String privateKeyBase64,
            @Value("${jxc.pay.api-v3-key:}") String apiV3Key,
            @Value("${jxc.pay.public-key-id:}") String publicKeyId,
            @Value("${jxc.pay.public-key-base64:}") String publicKeyBase64,
            @Value("${jxc.pay.payment-notify-url:}") String paymentNotifyUrl,
            @Value("${jxc.pay.refund-notify-url:}") String refundNotifyUrl,
            @Value("${jxc.pay.mock-enabled:false}") boolean mockPay,
            @Value("${jxc.refund.mock-enabled:false}") boolean mockRefund) {
        if (mockPay || mockRefund) {
            throw new IllegalStateException("启用微信支付前必须关闭模拟支付和模拟退款");
        }
        this.appId = require(appId, "AppID");
        this.merchantId = require(merchantId, "商户号");
        this.paymentNotifyUrl = httpsUrl(paymentNotifyUrl, "支付回调");
        this.refundNotifyUrl = httpsUrl(refundNotifyUrl, "退款回调");
        if (this.paymentNotifyUrl.equals(this.refundNotifyUrl)
                || apiV3Key.getBytes(StandardCharsets.UTF_8).length != 32
                || !publicKeyId.startsWith("PUB_KEY_ID_")) {
            throw new IllegalStateException("请核对微信支付回调地址、APIv3 密钥长度和公钥 ID");
        }

        WxPayConfig config = new WxPayConfig();
        config.setAppId(appId);
        config.setMchId(merchantId);
        config.setCertSerialNo(require(serial, "商户证书序列号"));
        config.setPrivateKeyContent(decode(privateKeyBase64, "商户私钥"));
        config.setApiV3Key(apiV3Key);
        config.setPublicKeyId(publicKeyId);
        config.setPublicKeyContent(decode(publicKeyBase64, "微信支付公钥"));
        config.setFullPublicKeyModel(true);
        config.setStrictlyNeedWechatPaySerial(true);
        config.setIfSaveApiData(false);
        config.setHttpConnectionTimeout(2500);
        config.setHttpTimeout(5000);
        client = new WxPayServiceImpl();
        client.setConfig(config);
    }

    public record Payment(String appId, String merchantId, String tradeNo, String transactionId,
                          String tradeType, String status, String successTime, String openId,
                          Integer orderAmount, String currency) {}

    public record Refund(String merchantId, String tradeNo, String transactionId, String refundNo,
                         String refundId, String status, Integer orderAmount, Integer refundAmount) {}

    public Map<String, String> prepay(String tradeNo, String openId, int amountFen, String expiresAt)
            throws WxPayException {
        var request = new WxPayUnifiedOrderV3Request()
                .setAppid(appId).setMchid(merchantId)
                .setOutTradeNo(tradeNo).setDescription("津乡厨-熟食点单")
                .setTimeExpire(expiresAt).setNotifyUrl(paymentNotifyUrl)
                .setAmount(new WxPayUnifiedOrderV3Request.Amount().setTotal(amountFen).setCurrency("CNY"))
                .setPayer(new WxPayUnifiedOrderV3Request.Payer().setOpenid(openId));
        WxPayUnifiedOrderV3Result.JsapiResult result = client.createOrderV3(TradeTypeEnum.JSAPI, request);
        return Map.of("timeStamp", result.getTimeStamp(), "nonceStr", result.getNonceStr(),
                "package", result.getPackageValue(), "signType", result.getSignType(), "paySign", result.getPaySign());
    }

    public Payment queryPayment(String tradeNo) throws WxPayException {
        var result = client.queryOrderV3(null, tradeNo);
        var amount = result.getAmount();
        return new Payment(result.getAppid(), result.getMchid(), result.getOutTradeNo(), result.getTransactionId(),
                result.getTradeType(), result.getTradeState(), result.getSuccessTime(),
                result.getPayer() == null ? null : result.getPayer().getOpenid(),
                amount == null ? null : amount.getTotal(), amount == null ? null : amount.getCurrency());
    }

    public Payment readPayment(String body, SignatureHeader header) throws WxPayException {
        var result = client.parseOrderNotifyV3Result(body, header).getResult();
        var amount = result.getAmount();
        return new Payment(result.getAppid(), result.getMchid(), result.getOutTradeNo(), result.getTransactionId(),
                result.getTradeType(), result.getTradeState(), result.getSuccessTime(),
                result.getPayer() == null ? null : result.getPayer().getOpenid(),
                amount == null ? null : amount.getTotal(), amount == null ? null : amount.getCurrency());
    }

    public boolean owns(Payment payment) {
        return Objects.equals(appId, payment.appId()) && Objects.equals(merchantId, payment.merchantId());
    }

    public void closePayment(String tradeNo) throws WxPayException {
        client.closeOrderV3(tradeNo);
    }

    public void requestRefund(String transactionId, String refundNo, int totalFen, int refundFen, String reason)
            throws WxPayException {
        client.refundV3(new WxPayRefundV3Request().setTransactionId(transactionId).setOutRefundNo(refundNo)
                .setReason(reason).setNotifyUrl(refundNotifyUrl)
                .setAmount(new WxPayRefundV3Request.Amount().setTotal(totalFen).setRefund(refundFen).setCurrency("CNY")));
    }

    public Refund queryRefund(String refundNo) throws WxPayException {
        var result = client.refundQueryV3(refundNo);
        var amount = result.getAmount();
        return new Refund(merchantId, result.getOutTradeNo(), result.getTransactionId(), result.getOutRefundNo(),
                result.getRefundId(), result.getStatus(), amount.getTotal(), amount.getRefund());
    }

    public Refund readRefund(String body, SignatureHeader header) throws WxPayException {
        var result = client.parseRefundNotifyV3Result(body, header).getResult();
        var amount = result.getAmount();
        return new Refund(result.getMchid(), result.getOutTradeNo(), result.getTransactionId(), result.getOutRefundNo(),
                result.getRefundId(), result.getRefundStatus(), amount.getTotal(), amount.getRefund());
    }

    public boolean owns(Refund refund) {
        return Objects.equals(merchantId, refund.merchantId());
    }

    private static String require(String value, String label) {
        if (value.isBlank()) {
            throw new IllegalStateException("缺少微信支付配置：" + label);
        }
        return value;
    }

    private static String httpsUrl(String value, String label) {
        try {
            URI uri = URI.create(require(value, label));
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null && uri.getPath().length() > 1) {
                return value;
            }
        } catch (IllegalArgumentException ignored) {
            // 不把配置值写进异常。
        }
        throw new IllegalStateException("微信支付需要有效的 HTTPS 回调地址：" + label);
    }

    private static byte[] decode(String value, String label) {
        try {
            return Base64.getDecoder().decode(require(value, label));
        } catch (IllegalArgumentException ignored) {
            throw new IllegalStateException("微信支付密钥文件编码无效：" + label);
        }
    }
}
