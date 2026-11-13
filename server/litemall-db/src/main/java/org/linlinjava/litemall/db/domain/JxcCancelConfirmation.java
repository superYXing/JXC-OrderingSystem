package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/** 取消实际费确认（O4，V008）。费用或任务变化后旧确认 STALE。 */
public class JxcCancelConfirmation {
    private Integer id;
    private Integer orderId;
    private Integer cancelFeeFen;
    private Integer refundableFen;
    private String quoteFingerprint;
    private String status;
    private LocalDateTime expiresAt;
    private LocalDateTime confirmedAt;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }
    public Integer getOrderId() { return orderId; }
    public void setOrderId(Integer orderId) { this.orderId = orderId; }
    public Integer getCancelFeeFen() { return cancelFeeFen; }
    public void setCancelFeeFen(Integer cancelFeeFen) { this.cancelFeeFen = cancelFeeFen; }
    public Integer getRefundableFen() { return refundableFen; }
    public void setRefundableFen(Integer refundableFen) { this.refundableFen = refundableFen; }
    public String getQuoteFingerprint() { return quoteFingerprint; }
    public void setQuoteFingerprint(String quoteFingerprint) { this.quoteFingerprint = quoteFingerprint; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public LocalDateTime getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(LocalDateTime confirmedAt) { this.confirmedAt = confirmedAt; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
