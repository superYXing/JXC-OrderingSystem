package org.linlinjava.litemall.core.jxc;

/**
 * 小程序端自助激活命令。
 *
 * 只有激活码与幂等键，没有 userId：用户身份一律取登录 token，
 * 客户端无法通过请求体指定“给谁开通”，也不能传 isMember 之类的标志。
 */
public class MemberActivationCommand {

    private String activationCode;
    private String requestId;

    public String getActivationCode() {
        return activationCode;
    }

    public void setActivationCode(String activationCode) {
        this.activationCode = activationCode;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
