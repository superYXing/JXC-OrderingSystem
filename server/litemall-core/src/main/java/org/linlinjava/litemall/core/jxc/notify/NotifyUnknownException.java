package org.linlinjava.litemall.core.jxc.notify;

/**
 * 发送结果未知：微信侧可能已发出但回执丢失。调用方必须保留任务状态供排查，
 * 不得按失败盲目重发（重复打扰顾客）。
 */
public class NotifyUnknownException extends RuntimeException {
    public NotifyUnknownException(String message) {
        super(message);
    }
}
