package org.linlinjava.litemall.core.jxc;

/**
 * 下单业务失败异常。
 *
 * 在下单事务内抛出，触发整体回滚（包括幂等认领行）；
 * 由 {@link JxcOrderSubmitService} 在事务外捕获并转换为接口错误码。
 * 关键点：事务内用 return 表达失败不会回滚（R02 缺陷根因），
 * 所以认领之后的任何业务失败都必须抛异常，不允许 return 错误对象。
 */
public class JxcSubmitException extends RuntimeException {

    private final int errno;

    public JxcSubmitException(int errno, String message) {
        super(message);
        this.errno = errno;
    }

    public int getErrno() {
        return errno;
    }
}
