package org.linlinjava.litemall.admin.web;

import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.linlinjava.litemall.core.jxc.JxcPrintPolicy;
import org.linlinjava.litemall.core.jxc.JxcShopPolicy;
import org.linlinjava.litemall.core.util.JacksonUtil;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.service.LitemallSystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * O5 门店政策（仅店主）：显式白名单 + version + 审计留痕。
 *
 * 默认：09:30～18:00、付款 15 分钟、补款 15 分钟、未接单提醒 10 分钟、打印策略 ACCEPT。
 * 禁止把支付/配送密钥混进顾客可读配置；旧比价/美团/备用会员模式不进入配置。
 */
@RestController
@RequestMapping("/admin/jxc/store")
public class JxcStorePolicyController {

    public static final String POLICY_VERSION_KEY = "jxc_store_policy_version";
    public static final String REMIND_MINUTES_KEY = "jxc_store_remind_minutes";
    public static final String TOPUP_MINUTES_KEY = "jxc_store_topup_minutes";

    @Autowired
    private JxcShopPolicy shopPolicy;
    @Autowired
    private JxcPrintPolicy printPolicy;
    @Autowired
    private LitemallSystemConfigService config;

    @RequiresPermissions("admin:config:litemall") // 仅店主角色分配系统配置权限
    @GetMapping("policy")
    public Object getPolicy() {
        return ResponseUtil.ok(currentPolicy());
    }

    @RequiresPermissions("admin:config:litemall")
    @PostMapping("policy")
    public Object savePolicy(@RequestBody String body) {
        String openTime = JacksonUtil.parseString(body, "openTime");
        String closeTime = JacksonUtil.parseString(body, "closeTime");
        Boolean paused = JacksonUtil.parseBoolean(body, "paused");
        Integer payMinutes = JacksonUtil.parseInteger(body, "payMinutes");
        Integer topupMinutes = JacksonUtil.parseInteger(body, "topupMinutes");
        Integer remindMinutes = JacksonUtil.parseInteger(body, "remindMinutes");
        String printTrigger = JacksonUtil.parseString(body, "printTrigger");

        try {
            var operating = shopPolicy.operating();
            var next = new JxcShopPolicy.Operating(
                    openTime == null ? operating.openTime() : LocalTime.parse(openTime),
                    closeTime == null ? operating.closeTime() : LocalTime.parse(closeTime),
                    paused == null ? operating.paused() : paused,
                    payMinutes == null ? operating.payMinutes() : Math.max(1, payMinutes));
            shopPolicy.save(next);
        } catch (DateTimeParseException e) {
            return ResponseUtil.badArgumentValue();
        }
        if (printTrigger != null) {
            printPolicy.save(printTrigger);
        }
        if (topupMinutes != null) {
            saveInt(TOPUP_MINUTES_KEY, Math.max(1, topupMinutes));
        }
        if (remindMinutes != null) {
            saveInt(REMIND_MINUTES_KEY, Math.max(1, remindMinutes));
        }
        bumpVersion();
        return ResponseUtil.ok(currentPolicy());
    }

    private Map<String, Object> currentPolicy() {
        var operating = shopPolicy.operating();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("openTime", operating.openTime().toString());
        data.put("closeTime", operating.closeTime().toString());
        data.put("paused", operating.paused());
        data.put("payMinutes", operating.payMinutes());
        data.put("topupMinutes", intOf(TOPUP_MINUTES_KEY, 15));
        data.put("remindMinutes", intOf(REMIND_MINUTES_KEY, 10));
        data.put("printTrigger", printPolicy.trigger());
        data.put("version", intOf(POLICY_VERSION_KEY, 1));
        data.put("deliveryProvider", "DADA"); // 单渠道，不开放虚假比价
        return data;
    }

    private int intOf(String key, int def) {
        String value = config.queryValue(key);
        try {
            return value == null ? def : Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private void saveInt(String key, int value) {
        if (config.queryValue(key) != null) {
            config.updateConfig(Map.of(key, String.valueOf(value)));
        } else {
            config.addConfig(key, String.valueOf(value));
        }
    }

    private void bumpVersion() {
        saveInt(POLICY_VERSION_KEY, intOf(POLICY_VERSION_KEY, 1) + 1);
    }
}
