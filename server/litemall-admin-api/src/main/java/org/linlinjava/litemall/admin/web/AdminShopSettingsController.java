package org.linlinjava.litemall.admin.web;

import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.admin.annotation.RequiresPermissionsDesc;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.springframework.web.bind.annotation.*;

import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.Map;

@RestController
@RequestMapping("/admin")
public class AdminShopSettingsController {
    private final JxcShopPolicy policy;

    public AdminShopSettingsController(JxcShopPolicy policy) {
        this.policy = policy;
    }

    public record Settings(String openTime, String closeTime, Boolean paused, Integer payMinutes,
                           Integer pickupRefundMinutes, Integer deliveryRefundMinutes) {}

    public record DeliverySettings(Integer radiusMeters, Integer includedMeters, Integer baseFeeFen, Integer perKmFen) {}

    public record CompletionSettings(Integer autoCompleteMinutes) {}

    @GetMapping("/shop-settings/delivery")
    @RequiresPermissions("admin:shop-settings:read")
    public Object readDelivery() {
        return ResponseUtil.ok(policy.delivery());
    }

    @PostMapping("/shop-settings/delivery")
    @RequiresPermissions("admin:shop-settings:save")
    public Object saveDelivery(@RequestBody DeliverySettings settings) {
        if ((settings.radiusMeters() != null && settings.radiusMeters() < 1)
                || settings.includedMeters() == null || settings.includedMeters() < 0
                || settings.baseFeeFen() == null || settings.baseFeeFen() < 0
                || settings.perKmFen() == null || settings.perKmFen() < 0) {
            return ResponseUtil.badArgumentValue();
        }
        var delivery = new JxcShopPolicy.Delivery(policy.delivery().radiusMeters(), settings.includedMeters(),
                settings.baseFeeFen(), settings.perKmFen());
        policy.saveDelivery(delivery);
        return ResponseUtil.ok(delivery);
    }

    @GetMapping("/shop-settings/completion")
    @RequiresPermissions("admin:shop-settings:read")
    public Object readCompletion() {
        return ResponseUtil.ok(new CompletionSettings(policy.autoCompleteMinutes()));
    }

    @PostMapping("/shop-settings/completion")
    @RequiresPermissions("admin:shop-settings:save")
    public Object saveCompletion(@RequestBody CompletionSettings settings) {
        if (settings.autoCompleteMinutes() == null || settings.autoCompleteMinutes() < 1) {
            return ResponseUtil.badArgumentValue();
        }
        policy.saveAutoCompleteMinutes(settings.autoCompleteMinutes());
        return ResponseUtil.ok(settings);
    }

    @GetMapping("/shop-settings")
    @RequiresPermissions("admin:shop-settings:read")
    @RequiresPermissionsDesc(menu = {"门店设置", "营业设置"}, button = "读取")
    public Object read() {
        var settings = policy.operating();
        var refund = policy.refundWindows();
        return ResponseUtil.ok(Map.of("openTime", settings.openTime().toString(),
                "closeTime", settings.closeTime().toString(), "paused", settings.paused(),
                "payMinutes", settings.payMinutes(), "pickupRefundMinutes", refund.pickupMinutes(),
                "deliveryRefundMinutes", refund.deliveryMinutes(), "deliveryFee", policy.getFreight()));
    }

    @PostMapping("/shop-settings")
    @RequiresPermissions("admin:shop-settings:save")
    @RequiresPermissionsDesc(menu = {"门店设置", "营业设置"}, button = "保存")
    public Object save(@RequestBody Settings settings) {
        if (settings.openTime() == null || !settings.openTime().matches("[0-9]{2}:[0-9]{2}")
                || settings.closeTime() == null || !settings.closeTime().matches("[0-9]{2}:[0-9]{2}")
                || settings.paused() == null || settings.payMinutes() == null
                || settings.payMinutes() < 1 || settings.payMinutes() > 1440
                || !validRefundWindow(settings.pickupRefundMinutes())
                || !validRefundWindow(settings.deliveryRefundMinutes())) {
            return ResponseUtil.badArgumentValue();
        }
        LocalTime open;
        LocalTime close;
        try {
            open = LocalTime.parse(settings.openTime());
            close = LocalTime.parse(settings.closeTime());
        } catch (DateTimeParseException e) {
            return ResponseUtil.badArgumentValue();
        }
        policy.save(new JxcShopPolicy.Operating(open, close, settings.paused(), settings.payMinutes()));
        var previous = policy.refundWindows();
        policy.saveRefundWindows(new JxcShopPolicy.RefundWindows(
                settings.pickupRefundMinutes() == null ? previous.pickupMinutes() : settings.pickupRefundMinutes(),
                settings.deliveryRefundMinutes() == null ? previous.deliveryMinutes() : settings.deliveryRefundMinutes()));
        return read();
    }
    private static boolean validRefundWindow(Integer minutes) {
        return minutes == null || minutes >= 0 && minutes <= 1440;
    }
}

