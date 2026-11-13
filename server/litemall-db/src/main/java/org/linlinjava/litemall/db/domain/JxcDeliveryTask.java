package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/** 配送任务（V008）。接单后创建；UNKNOWN 仍占有效槽位，不允许再建有效任务。 */
public class JxcDeliveryTask {
    private Integer id;
    private Integer orderId;
    private String quoteId;
    private String businessKey;
    private String externalOrderNo;
    private String status;
    private Integer quotedFen;
    private Integer actualFen;
    private Integer cancelFeeFen;
    private Integer version;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Integer getId() { return id; }
    public void setId(Integer id) { this.id = id; }
    public Integer getOrderId() { return orderId; }
    public void setOrderId(Integer orderId) { this.orderId = orderId; }
    public String getQuoteId() { return quoteId; }
    public void setQuoteId(String quoteId) { this.quoteId = quoteId; }
    public String getBusinessKey() { return businessKey; }
    public void setBusinessKey(String businessKey) { this.businessKey = businessKey; }
    public String getExternalOrderNo() { return externalOrderNo; }
    public void setExternalOrderNo(String externalOrderNo) { this.externalOrderNo = externalOrderNo; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Integer getQuotedFen() { return quotedFen; }
    public void setQuotedFen(Integer quotedFen) { this.quotedFen = quotedFen; }
    public Integer getActualFen() { return actualFen; }
    public void setActualFen(Integer actualFen) { this.actualFen = actualFen; }
    public Integer getCancelFeeFen() { return cancelFeeFen; }
    public void setCancelFeeFen(Integer cancelFeeFen) { this.cancelFeeFen = cancelFeeFen; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
