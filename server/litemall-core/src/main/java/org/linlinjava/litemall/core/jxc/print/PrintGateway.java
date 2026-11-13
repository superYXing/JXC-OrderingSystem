package org.linlinjava.litemall.core.jxc.print;

import org.linlinjava.litemall.db.domain.JxcOutboxTask;

/**
 * 打印网关接口：本地 Mock 实现与后续真实（飞鹅云）实现共用。
 */
public interface PrintGateway {

    /**
     * 打印小票；返回结果说明（如 MOCK_PRINTED）。抛异常视为失败，由调用方标记任务。
     */
    String print(JxcOutboxTask task);
}
