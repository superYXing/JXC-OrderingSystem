package org.linlinjava.litemall.core.jxc.pay;

import com.github.binarywang.wxpay.bean.notify.SignatureHeader;
import com.github.binarywang.wxpay.exception.WxPayException;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class WxPayGatewayTest {
    private static final String APP_ID = "wx-test";
    private static final String MERCHANT = "1010000000";
    private static final String PUBLIC_KEY_ID = "PUB_KEY_ID_000000000000000000000000000000000000";
    private static final String SDK_KEY = "00000000000000000000000000000000";
    private static final String NONCE = "12abcdefghij";
    private static final String ASSOCIATED_DATA = "transaction";

    @Test
    void verifiesAndDecryptsPaymentAndRejectsTampering() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        WxPayGateway gateway = gateway(key, false);
        String payment = """
                {"appid":"wx-test","mchid":"1010000000","out_trade_no":"W00001",
                 "transaction_id":"42000001","trade_type":"JSAPI","trade_state":"SUCCESS",
                 "success_time":"2026-11-19T11:30:00+08:00","payer":{"openid":"synthetic-payer"},
                 "amount":{"total":199,"payer_total":199,"currency":"CNY","payer_currency":"CNY"}}
                """;
        String body = encryptedNotification("TRANSACTION.SUCCESS", ASSOCIATED_DATA, payment);
        SignatureHeader signature = sign(key, body);
        WxPayGateway.Payment result = gateway.readPayment(body, signature);
        assertTrue(gateway.owns(result));
        assertEquals("W00001", result.tradeNo());
        assertEquals(199, result.orderAmount());
        assertEquals("synthetic-payer", result.openId());
        assertThrows(WxPayException.class, () -> gateway.readPayment(body + " ", signature));
    }

    @Test
    void verifiesAndDecryptsOriginalRefundAmount() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        WxPayGateway gateway = gateway(key, false);
        String refund = """
                {"mchid":"1010000000","out_trade_no":"W00001","transaction_id":"42000001",
                 "out_refund_no":"R00001","refund_id":"500001","refund_status":"SUCCESS",
                 "amount":{"total":199,"refund":100,"payer_total":199,"payer_refund":100}}
                """;
        String body = encryptedNotification("REFUND.SUCCESS", "refund", refund);
        WxPayGateway.Refund result = gateway.readRefund(body, sign(key, body));
        assertTrue(gateway.owns(result));
        assertEquals("R00001", result.refundNo());
        assertEquals(199, result.orderAmount());
        assertEquals(100, result.refundAmount());
    }

    @Test
    void keepsRealChannelSeparateFromMockChannel() throws Exception {
        KeyPair key = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        assertThrows(IllegalStateException.class, () -> gateway(key, true));
    }

    private static WxPayGateway gateway(KeyPair key, boolean mockPay) {
        return new WxPayGateway(APP_ID, MERCHANT, "1234ABCD",
                pem("PRIVATE KEY", key.getPrivate().getEncoded()), SDK_KEY,
                PUBLIC_KEY_ID, pem("PUBLIC KEY", key.getPublic().getEncoded()),
                "https://example.com/wx/pay", "https://example.com/wx/refund", mockPay, false);
    }

    private static String pem(String type, byte[] content) {
        String pem = "-----BEGIN " + type + "-----\n" + Base64.getEncoder().encodeToString(content)
                + "\n-----END " + type + "-----\n";
        return Base64.getEncoder().encodeToString(pem.getBytes(StandardCharsets.UTF_8));
    }

    private static String encryptedNotification(String event, String associatedData, String json) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(SDK_KEY.getBytes(StandardCharsets.UTF_8), "AES"),
                new GCMParameterSpec(128, NONCE.getBytes(StandardCharsets.UTF_8)));
        cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
        String value = Base64.getEncoder().encodeToString(cipher.doFinal(json.getBytes(StandardCharsets.UTF_8)));
        return """
                {"id":"fixture","event_type":"%s","resource_type":"encrypt-resource","resource":{
                  "algorithm":"AEAD_AES_256_GCM","nonce":"%s","associated_data":"%s","ciphertext":"%s"}}
                """.formatted(event, NONCE, associatedData, value);
    }

    private static SignatureHeader sign(KeyPair key, String body) throws Exception {
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = "signature-nonce";
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(key.getPrivate());
        signature.update((timestamp + "\n" + nonce + "\n" + body + "\n").getBytes(StandardCharsets.UTF_8));
        return SignatureHeader.builder().serial(PUBLIC_KEY_ID).nonce(nonce).timeStamp(timestamp)
                .signature(Base64.getEncoder().encodeToString(signature.sign())).build();
    }
}
