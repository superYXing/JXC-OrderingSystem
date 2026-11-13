package org.linlinjava.litemall.core.jxc.delivery;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 本地 Mock 配送网关（R04）。
 *
 * 三条底线（对齐 O2 模拟支付口径）：
 * 1. 仅当 jxc.delivery.mock-enabled=true（仅 local profile 配置）时 available()；
 *    cloud/生产不配置即为关闭，真实能力未配置时保持拒绝建单；
 * 2. 不产生真实配送请求，不写任何外部状态；
 * 3. 故障注入属性 jxc.delivery.mock.behavior = ok / expired / unreachable / rejected，
 *    供失效与不可达用例验证，默认 ok。
 */
@Component
public class MockDeliveryGateway implements DeliveryGateway {

    @Value("${jxc.delivery.mock-enabled:false}")
    private boolean enabled;

    @Value("${jxc.delivery.mock.fee-fen:500}")
    private int feeFen;

    @Value("${jxc.delivery.mock.behavior:ok}")
    private String behavior;

    /** 测试探针：当前注入的故障行为（ok/expired/unreachable/rejected/unknown）。 */
    public String getBehavior() {
        return behavior;
    }

    @Override
    public String provider() {
        return "DADA";
    }

    @Override
    public String environment() {
        return "LOCAL";
    }

    @Override
    public boolean available() {
        return enabled;
    }

    @Override
    public QuoteResult quote(String addressFingerprint, String addressText, BigDecimal lat, BigDecimal lng,
                             String cartFingerprint) {
        if (!enabled) {
            throw new DeliveryGatewayException(DeliveryGatewayException.Kind.UNREACHABLE, "Mock 配送未启用");
        }
        switch (behavior) {
            case "unreachable":
                throw new DeliveryGatewayException(DeliveryGatewayException.Kind.UNREACHABLE, "渠道不可达（Mock 注入）");
            case "rejected":
                throw new DeliveryGatewayException(DeliveryGatewayException.Kind.REJECTED, "超出服务范围（Mock 注入）");
            case "expired":
                // 立即过期的报价：服务层会因 expires_at 已过而拒绝使用
                return new QuoteResult(feeFen, "MOCK-Q" + System.currentTimeMillis());
            default:
                return new QuoteResult(feeFen, "MOCK-Q" + System.currentTimeMillis()
                        + ThreadLocalRandom.current().nextInt(100, 999));
        }
    }

    @Override
    public int cancelDelivery(String externalOrderNo) {
        if (!enabled) {
            throw new DeliveryGatewayException(DeliveryGatewayException.Kind.UNREACHABLE, "Mock 配送未启用");
        }
        if ("unknown".equals(behavior)) {
            throw new DeliveryGatewayException(DeliveryGatewayException.Kind.UNKNOWN, "取消结果未知（Mock 注入）");
        }
        // Mock：取消费为运费的 20%（最低 100 分），供取消费确认流程验证
        return Math.max(100, feeFen / 5);
    }
}
