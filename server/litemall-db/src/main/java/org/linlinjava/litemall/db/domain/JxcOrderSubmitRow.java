package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/**
 * 下单幂等记录：同一用户 + 同一 submitKey 只允许一条。
 *
 * 存 request_hash 是为了识别"同键但内容不同"的误用（例如客户端复用了 submitKey 却改了购物车），
 * 这种情况返回 9020 而不是把旧单当成新单返回。
 */
public class JxcOrderSubmitRow {

    private Integer id;
    private Integer userId;
    private String submitKey;
    private String requestHash;
    private Integer orderId;
    private String orderSn;
    private String mode;
    private String storeCode;
    private LocalDateTime addTime;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public Integer getUserId() {
        return userId;
    }

    public void setUserId(Integer userId) {
        this.userId = userId;
    }

    public String getSubmitKey() {
        return submitKey;
    }

    public void setSubmitKey(String submitKey) {
        this.submitKey = submitKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public void setRequestHash(String requestHash) {
        this.requestHash = requestHash;
    }

    public Integer getOrderId() {
        return orderId;
    }

    public void setOrderId(Integer orderId) {
        this.orderId = orderId;
    }

    public String getOrderSn() {
        return orderSn;
    }

    public void setOrderSn(String orderSn) {
        this.orderSn = orderSn;
    }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getStoreCode() { return storeCode; }
    public void setStoreCode(String storeCode) { this.storeCode = storeCode; }

    public LocalDateTime getAddTime() {
        return addTime;
    }

    public void setAddTime(LocalDateTime addTime) {
        this.addTime = addTime;
    }
}
