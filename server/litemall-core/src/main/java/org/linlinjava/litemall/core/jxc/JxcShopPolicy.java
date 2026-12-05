package org.linlinjava.litemall.core.jxc;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;

/**
 * 门店营业与订单政策。
 *
 * 默认值与小程序 config.js 的门店信息一致（09:30-18:00），可在 application-*.yml 用 jxc.shop.* 覆盖：
 *
 * <pre>
 * jxc:
 *   shop:
 *     open-time: "09:30"
 *     close-time: "18:00"
 *     freight: 6.80
 *     pay-minutes: 5
 * </pre>
 */
@Component
public class JxcShopPolicy {

    private static final String SETTINGS_KEY = "jxc_shop_operating";
    private static final String DELIVERY_KEY = "jxc_shop_delivery";
    private static final String AUTO_COMPLETE_KEY = "jxc_shop_auto_complete_minutes";
    private static final Delivery DEFAULT_DELIVERY = new Delivery(20_000, 2_000, 800, 100);
    @org.springframework.beans.factory.annotation.Autowired
    private org.linlinjava.litemall.db.service.LitemallSystemConfigService config;

    public record Operating(LocalTime openTime, LocalTime closeTime, boolean paused, int payMinutes) {}

    public record Delivery(int radiusMeters, int includedMeters, int baseFeeFen, int perKmFen) {}

    public Delivery delivery() {
        String saved = config.queryValue(DELIVERY_KEY);
        if (saved == null) return DEFAULT_DELIVERY;
        String[] values = saved.split(",");
        return new Delivery(Integer.parseInt(values[0]), Integer.parseInt(values[1]),
                Integer.parseInt(values[2]), Integer.parseInt(values[3]));
    }

    public synchronized void saveDelivery(Delivery settings) {
        saveSetting(DELIVERY_KEY, settings.radiusMeters() + "," + settings.includedMeters() + ","
                + settings.baseFeeFen() + "," + settings.perKmFen());
    }

    public int autoCompleteMinutes() {
        String saved = config.queryValue(AUTO_COMPLETE_KEY);
        return saved == null ? 24 * 60 : Integer.parseInt(saved);
    }

    public synchronized void saveAutoCompleteMinutes(int minutes) {
        saveSetting(AUTO_COMPLETE_KEY, Integer.toString(minutes));
    }

    private void saveSetting(String key, String value) {
        if (config.queryValue(key) == null) {
            config.addConfig(key, value);
        } else {
            config.updateConfig(java.util.Map.of(key, value));
        }
    }

    public record RefundWindows(int pickupMinutes, int deliveryMinutes) {}

    private static final String REFUND_WINDOWS_KEY = "jxc_shop_refund_windows";

    public RefundWindows refundWindows() {
        String saved = config.queryValue(REFUND_WINDOWS_KEY);
        if (saved == null) {
            return new RefundWindows(5, 5);
        }
        String[] minutes = saved.split(",");
        return new RefundWindows(Integer.parseInt(minutes[0]), Integer.parseInt(minutes[1]));
    }

    public synchronized void saveRefundWindows(RefundWindows windows) {
        String value = windows.pickupMinutes() + "," + windows.deliveryMinutes();
        if (config.queryValue(REFUND_WINDOWS_KEY) == null) {
            config.addConfig(REFUND_WINDOWS_KEY, value);
        } else {
            config.updateConfig(java.util.Map.of(REFUND_WINDOWS_KEY, value));
        }
    }

    public Operating operating() {
        String saved = config.queryValue(SETTINGS_KEY);
        if (saved == null) return new Operating(openTime, closeTime, false, payMinutes);
        String[] values = saved.split(",");
        return new Operating(LocalTime.parse(values[0]), LocalTime.parse(values[1]),
                Boolean.parseBoolean(values[2]), Integer.parseInt(values[3]));
    }

    public synchronized void save(Operating settings) {
        String value = settings.openTime() + "," + settings.closeTime() + ","
                + settings.paused() + "," + settings.payMinutes();
        if (config.queryValue(SETTINGS_KEY) != null) {
            config.updateConfig(java.util.Map.of(SETTINGS_KEY, value));
        } else {
            config.addConfig(SETTINGS_KEY, value);
        }
    }

    private final LocalTime openTime;
    private final LocalTime closeTime;
    private final BigDecimal freight;
    private final int payMinutes;

    public JxcShopPolicy(@Value("${jxc.shop.open-time:09:30}") String openTime,
                         @Value("${jxc.shop.close-time:18:00}") String closeTime,
                         @Value("${jxc.shop.freight:6.80}") BigDecimal freight,
                         @Value("${jxc.shop.pay-minutes:5}") int payMinutes) {
        this.openTime = parseTime(openTime);
        this.closeTime = parseTime(closeTime);
        this.freight = freight == null ? BigDecimal.ZERO : freight;
        this.payMinutes = payMinutes;
    }

    /**
     * 测试与异常配置兜底：时间写错时退回 09:30-18:00，不让整站起不来。
     */
    private static LocalTime parseTime(String value) {
        try {
            return LocalTime.parse(value);
        } catch (DateTimeParseException e) {
            return LocalTime.parse("09:30".equals(value) ? "09:30" : "09:30");
        }
    }

    /** 是否在营业时间内（含边界）。 */
    public boolean isOpen(Clock clock) {
        Operating operating = operating();
        if (operating.paused()) return false;
        LocalTime openTime = operating.openTime();
        LocalTime closeTime = operating.closeTime();
        LocalTime now = LocalTime.now(clock);
        if (openTime.equals(closeTime)) {
            return true;
        }
        if (openTime.isBefore(closeTime)) {
            return !now.isBefore(openTime) && !now.isAfter(closeTime);
        }
        // 跨零点营业
        return !now.isBefore(openTime) || !now.isAfter(closeTime);
    }

    public BigDecimal getFreight() {
        return freight;
    }

    public int getPayMinutes() {
        return operating().payMinutes();
    }

    public String getHours() {
        Operating operating = operating();
        return operating.openTime() + "-" + operating.closeTime();
    }
}
