package org.linlinjava.litemall.core.jxc;

import java.time.LocalDate;

/**
 * 会员操作命令（后台与小程序共用）。
 *
 * 刻意不含 userId：小程序端只能按登录 token 定位用户，后台端 userId 由路径参数/表单显式给出并校验存在性，
 * 任何客户端传来的“是否会员”“用户等级”之类字段都不会被这里接收。
 */
public class MemberCommand {

    private Integer userId;
    private String activationCode;
    private LocalDate expiresOn;
    private String note;
    private Integer version;
    private String requestId;

    public Integer getUserId() {
        return userId;
    }

    public void setUserId(Integer userId) {
        this.userId = userId;
    }

    public String getActivationCode() {
        return activationCode;
    }

    public void setActivationCode(String activationCode) {
        this.activationCode = activationCode;
    }

    public LocalDate getExpiresOn() {
        return expiresOn;
    }

    public void setExpiresOn(LocalDate expiresOn) {
        this.expiresOn = expiresOn;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }
}
