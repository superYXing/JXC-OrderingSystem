package org.linlinjava.litemall.core.jxc;

import org.linlinjava.litemall.db.service.LitemallSystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * O5 打印策略：PAY（付款后打印）/ ACCEPT（接单后打印，默认）。
 *
 * 存储于系统配置键 jxc_shop_print；已在创建订单/接单时按当时的策略快照执行，
 * 之后修改策略只影响之后的触发点。打印异常不阻塞履约（outbox worker 独立消费）。
 */
@Component
public class JxcPrintPolicy {

    public static final String SETTINGS_KEY = "jxc_shop_print";
    public static final String TRIGGER_PAY = "PAY";
    public static final String TRIGGER_ACCEPT = "ACCEPT";

    @Autowired
    private LitemallSystemConfigService config;

    @Value("${jxc.shop.print-trigger:ACCEPT}")
    private String defaultTrigger;

    public String trigger() {
        String saved = config.queryValue(SETTINGS_KEY);
        if (saved == null || saved.isBlank()) {
            return TRIGGER_ACCEPT.equalsIgnoreCase(defaultTrigger) ? TRIGGER_ACCEPT : TRIGGER_PAY;
        }
        return TRIGGER_PAY.equalsIgnoreCase(saved.trim()) ? TRIGGER_PAY : TRIGGER_ACCEPT;
    }

    public boolean isTriggerPay() {
        return TRIGGER_PAY.equals(trigger());
    }

    public boolean isTriggerAccept() {
        return TRIGGER_ACCEPT.equals(trigger());
    }

    public synchronized void save(String trigger) {
        String value = TRIGGER_PAY.equalsIgnoreCase(trigger) ? TRIGGER_PAY : TRIGGER_ACCEPT;
        if (config.queryValue(SETTINGS_KEY) != null) {
            config.updateConfig(java.util.Map.of(SETTINGS_KEY, value));
        } else {
            config.addConfig(SETTINGS_KEY, value);
        }
    }
}
