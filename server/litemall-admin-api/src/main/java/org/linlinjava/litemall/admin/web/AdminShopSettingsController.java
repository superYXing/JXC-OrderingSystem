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

    public record Settings(String openTime, String closeTime, Boolean paused, Integer payMinutes) {}

    @GetMapping("/shop-settings")
    @RequiresPermissions("admin:shop-settings:read")
    @RequiresPermissionsDesc(menu = {"门店设置", "营业设置"}, button = "读取")
    public Object read() {
        var settings = policy.operating();
        return ResponseUtil.ok(Map.of("openTime", settings.openTime().toString(),
                "closeTime", settings.closeTime().toString(), "paused", settings.paused(),
                "payMinutes", settings.payMinutes()));
    }

    @PostMapping("/shop-settings")
    @RequiresPermissions("admin:shop-settings:save")
    @RequiresPermissionsDesc(menu = {"门店设置", "营业设置"}, button = "保存")
    public Object save(@RequestBody Settings settings) {
        if (settings.openTime() == null || !settings.openTime().matches("[0-9]{2}:[0-9]{2}")
                || settings.closeTime() == null || !settings.closeTime().matches("[0-9]{2}:[0-9]{2}")
                || settings.paused() == null || settings.payMinutes() == null
                || settings.payMinutes() < 1 || settings.payMinutes() > 1440) {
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
        return read();
    }
}

