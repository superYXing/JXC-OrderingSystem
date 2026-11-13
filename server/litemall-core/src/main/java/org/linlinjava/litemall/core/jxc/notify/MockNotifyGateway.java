package org.linlinjava.litemall.core.jxc.notify;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 本地 Mock 通知网关：只记录调用并返回成功，不产生真实微信订阅消息。
 *
 * 契约（对齐 Mock 配送/退款口径）：
 * 1. 仅 jxc.notify.mock-enabled=true（仅 local profile 配置）时 available()；
 * 2. 不产生真实发送，结果一律标注 MOCK，不得记为真实送达；
 * 3. behavior = ok / unknown / failed（故障注入，供用例验证），默认 ok。
 */
@Component
public class MockNotifyGateway implements NotifyGateway {

    @Value("${jxc.notify.mock-enabled:false}")
    private boolean enabled;

    @Value("${jxc.notify.mock.behavior:ok}")
    private String behavior;

    /** 测试探针：当前注入的故障行为（ok/unknown/failed）。 */
    public String getBehavior() {
        return behavior;
    }

    @Override
    public boolean available() {
        return enabled;
    }

    @Override
    public String send(JxcOutboxTask task) throws NotifyUnknownException {
        if (!enabled) {
            throw new NotifyUnknownException("Mock 通知未启用");
        }
        switch (behavior) {
            case "unknown":
                throw new NotifyUnknownException("发送结果未知（Mock 注入）");
            case "failed":
                throw new IllegalStateException("发送失败（Mock 注入）");
            default:
                return "MOCK_NOTIFIED";
        }
    }
}
