package org.linlinjava.litemall.core.jxc.delivery;

import java.math.BigDecimal;

/**
 * 配送渠道网关（R04）。唯一渠道：达达／京东秒送直连。
 *
 * 本期只实现本地 Mock（{@link MockDeliveryGateway}，仅 local profile 启用）；
 * 真实达达适配属 I 系列协议核验任务，凭据未配置时网关不可用 → 拒绝建单（不虚构报价）。
 */
public interface DeliveryGateway {

    /** 渠道标识（契约：provider=DADA）。 */
    String provider();

    /** 当前环境：LOCAL / PRODUCTION。 */
    String environment();

    boolean available();

    /**
     * 根据已保存的文字地址报价。lat 和 lng 可为空。失败抛 {@link DeliveryGatewayException}：
     * unreachable（渠道不可达）/ rejected（渠道拒单，如超出服务范围）。
     */
    QuoteResult quote(String addressFingerprint, String addressText, BigDecimal lat, BigDecimal lng,
                      String cartFingerprint);

    /** 取消配送单，返回实际取消费（分）；未知结果抛 UNKNOWN。 */
    int cancelDelivery(String externalOrderNo);

    /** 网关异常类型。 */
    class DeliveryGatewayException extends RuntimeException {
        public enum Kind { UNREACHABLE, REJECTED, UNKNOWN }

        private final Kind kind;

        public DeliveryGatewayException(Kind kind, String message) {
            super(message);
            this.kind = kind;
        }

        public Kind getKind() { return kind; }
    }

    /** 报价结果。 */
    record QuoteResult(int amountFen, String externalQuoteId) {}
}
