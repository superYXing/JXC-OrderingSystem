package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/**
 * 订单履约状态（自取），对应表 jxc_order_fulfillment。
 *
 * 手写实体（对应手写 JxcFulfillmentMapper），不动 MyBatis 生成文件。
 * 状态机：ACCEPTED（已接单，含自取码）→ READY（已备好）→ PICKED_UP（已取餐）。
 * version 乐观锁，每次状态迁移 +1。
 */
public class JxcOrderFulfillment {

    private Integer id;
    private Integer orderId;
    private String state;
    private String pickupCode;
    private LocalDateTime acceptAt;
    private String acceptActor;
    private String acceptRequestId;
    private LocalDateTime readyAt;
    private String readyActor;
    private String readyRequestId;
    private LocalDateTime pickedAt;
    private String pickedActor;
    private String mode;
    private String stockState;
    private String requestFingerprint;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public Integer getOrderId() {
        return orderId;
    }

    public void setOrderId(Integer orderId) {
        this.orderId = orderId;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public String getPickupCode() {
        return pickupCode;
    }

    public void setPickupCode(String pickupCode) {
        this.pickupCode = pickupCode;
    }

    public LocalDateTime getAcceptAt() {
        return acceptAt;
    }

    public void setAcceptAt(LocalDateTime acceptAt) {
        this.acceptAt = acceptAt;
    }

    public String getAcceptActor() {
        return acceptActor;
    }

    public void setAcceptActor(String acceptActor) {
        this.acceptActor = acceptActor;
    }

    public String getAcceptRequestId() {
        return acceptRequestId;
    }

    public void setAcceptRequestId(String acceptRequestId) {
        this.acceptRequestId = acceptRequestId;
    }

    public LocalDateTime getReadyAt() {
        return readyAt;
    }

    public void setReadyAt(LocalDateTime readyAt) {
        this.readyAt = readyAt;
    }

    public String getReadyActor() {
        return readyActor;
    }

    public void setReadyActor(String readyActor) {
        this.readyActor = readyActor;
    }

    public String getReadyRequestId() {
        return readyRequestId;
    }

    public void setReadyRequestId(String readyRequestId) {
        this.readyRequestId = readyRequestId;
    }

    public LocalDateTime getPickedAt() {
        return pickedAt;
    }

    public void setPickedAt(LocalDateTime pickedAt) {
        this.pickedAt = pickedAt;
    }

    public String getPickedActor() {
        return pickedActor;
    }

    public void setPickedActor(String pickedActor) {
        this.pickedActor = pickedActor;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getMode() { return mode; }
    public void setMode(String mode) { this.mode = mode; }
    public String getStockState() { return stockState; }
    public void setStockState(String stockState) { this.stockState = stockState; }
    public String getRequestFingerprint() { return requestFingerprint; }
    public void setRequestFingerprint(String requestFingerprint) { this.requestFingerprint = requestFingerprint; }
}
