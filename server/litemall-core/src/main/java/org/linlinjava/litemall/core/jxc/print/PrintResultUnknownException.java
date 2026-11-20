package org.linlinjava.litemall.core.jxc.print;

/** 飞鹅是否已受理未能确认。保留原任务，等待核对。 */
public class PrintResultUnknownException extends RuntimeException {
    public PrintResultUnknownException(String message) {
        super(message);
    }
}
