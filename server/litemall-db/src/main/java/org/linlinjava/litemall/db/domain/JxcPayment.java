package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/**
 * 支付意图与回执（本地模拟），对应表 jxc_payment。
 *
 * 手写实体（对应手写 Mapper JxcPaymentMapper），不动 MyBatis 生成文件。
 * 金额单位为整数分（契约 §资金：新增资金字段用 Fen 结尾的整数）。
 * pay_sn 为不透明业务号，不得当数字处理。
 */
public class JxcPayment {

    private Integer id;
    private String paySn;
    private Integer orderId;
    private Integer userId;
    private Integer amountFen;
    /** WAIT_PAY / SUCCESS / CLOSED */
    private String status;
    private String requestId;
    private String purpose;
    private Integer paidFen;
    private Integer refundReservedFen;
    private Integer refundedFen;
    private Integer version;
    private String provider;
    private String transactionId;
    private String payerOpenId;
    private LocalDateTime createdAt;
    private LocalDateTime confirmedAt;
    private LocalDateTime updatedAt;

    public Integer getId() {
        return id;
    }

    public void setId(Integer id) {
        this.id = id;
    }

    public String getPaySn() {
        return paySn;
    }

    public void setPaySn(String paySn) {
        this.paySn = paySn;
    }

    public Integer getOrderId() {
        return orderId;
    }

    public void setOrderId(Integer orderId) {
        this.orderId = orderId;
    }

    public Integer getUserId() {
        return userId;
    }

    public void setUserId(Integer userId) {
        this.userId = userId;
    }

    public Integer getAmountFen() {
        return amountFen;
    }

    public void setAmountFen(Integer amountFen) {
        this.amountFen = amountFen;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public void setConfirmedAt(LocalDateTime confirmedAt) {
        this.confirmedAt = confirmedAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getPurpose() { return purpose; }
    public void setPurpose(String purpose) { this.purpose = purpose; }
    public Integer getPaidFen() { return paidFen; }
    public void setPaidFen(Integer paidFen) { this.paidFen = paidFen; }
    public Integer getRefundReservedFen() { return refundReservedFen; }
    public void setRefundReservedFen(Integer refundReservedFen) { this.refundReservedFen = refundReservedFen; }
    public Integer getRefundedFen() { return refundedFen; }
    public void setRefundedFen(Integer refundedFen) { this.refundedFen = refundedFen; }
    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getTransactionId() { return transactionId; }
    public void setTransactionId(String transactionId) { this.transactionId = transactionId; }
    public String getPayerOpenId() { return payerOpenId; }
    public void setPayerOpenId(String payerOpenId) { this.payerOpenId = payerOpenId; }
}
