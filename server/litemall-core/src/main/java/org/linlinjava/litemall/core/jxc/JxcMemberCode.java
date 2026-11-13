package org.linlinjava.litemall.core.jxc;

/**
 * 会员相关业务错误码。
 *
 * 9001 已停用或已到期，不能自助恢复（需商家操作）
 * 9002 激活码不正确
 * 9023 会员资料版本冲突，请刷新后重试
 */
public final class JxcMemberCode {

    public static final int MEMBER_CANNOT_SELF_ACTIVATE = 9001;
    public static final int ACTIVATION_CODE_INVALID = 9002;
    public static final int MEMBER_VERSION_CONFLICT = 9023;

    private JxcMemberCode() {
    }
}
