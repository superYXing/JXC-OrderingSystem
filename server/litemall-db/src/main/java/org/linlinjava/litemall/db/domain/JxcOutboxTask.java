package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/**
 * 履约 outbox 任务，对应表 jxc_outbox_task。
 *
 * 手写实体。business_key 全局唯一：同一业务事件只建一次任务（如初始打印）。
 */
public class JxcOutboxTask {

    private Integer id;
    private String businessKey;
    private String taskType;
    private Integer orderId;
    private String payload;
    /** PENDING / PROCESSING / SUBMITTED / DONE / FAILED / UNKNOWN */
    private String status;
    private LocalDateTime leasedAt;
    private Integer attempts;
    private String resultNote;
    private String providerOrderId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getBusinessKey() {
        return businessKey;
    }

    public void setBusinessKey(String businessKey) {
        this.businessKey = businessKey;
    }

    public String getTaskType() {
        return taskType;
    }

    public void setTaskType(String taskType) {
        this.taskType = taskType;
    }

    public Integer getOrderId() {
        return orderId;
    }

    public void setOrderId(Integer orderId) {
        this.orderId = orderId;
    }

    public String getPayload() {
        return payload;
    }

    public void setPayload(String payload) {
        this.payload = payload;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getLeasedAt() {
        return leasedAt;
    }

    public void setLeasedAt(LocalDateTime leasedAt) {
        this.leasedAt = leasedAt;
    }

    public Integer getAttempts() {
        return attempts;
    }

    public void setAttempts(Integer attempts) {
        this.attempts = attempts;
    }

    public String getResultNote() {
        return resultNote;
    }

    public void setResultNote(String resultNote) {
        this.resultNote = resultNote;
    }

    public String getProviderOrderId() { return providerOrderId; }
    public void setProviderOrderId(String providerOrderId) { this.providerOrderId = providerOrderId; }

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
}
