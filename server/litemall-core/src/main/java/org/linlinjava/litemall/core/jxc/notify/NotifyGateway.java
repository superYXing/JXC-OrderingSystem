package org.linlinjava.litemall.core.jxc.notify;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;

/**
 * 「可以取餐」订阅消息网关接口：本地 Mock 实现与后续真实（微信 subscribeMessage）实现共用。
 *
 * 契约（设计稿）：发送前由调用方复核订单仍为可取餐；发送结果未知时不盲目重发，
 * 由调用方把任务标为 UNKNOWN 保留现场；通知失败不影响备餐与取餐状态。
 */
public interface NotifyGateway {

    /** 渠道是否可用（模板与凭据齐备）。不可用时任务按 SKIPPED 结束，正式发送保持关闭。 */
    boolean available();

    /**
     * 发送订阅消息；返回结果说明（如 MOCK_NOTIFIED）。
     * 结果未知抛 {@link NotifyUnknownException}；其它异常视为失败。
     */
    String send(JxcOutboxTask task) throws NotifyUnknownException;
}
