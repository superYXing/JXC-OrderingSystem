package org.linlinjava.litemall.db.domain;

import java.time.LocalDateTime;

/** 配送有效报价（R04，V008）。金额整数分；绑定用户/地址指纹/购物车指纹/有效期。 */
public class JxcDeliveryQuote {
    private String id;
    private Integer userId;
    private Integer addressId;
    private String addressFingerprint;
    private String cartFingerprint;
    private Integer amountFen;
    private Integer distanceMeters;
    private String provider;
    private String environment;
    private String status;
    private String requestId;
    private LocalDateTime expiresAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public Integer getUserId() { return userId; }
    public void setUserId(Integer userId) { this.userId = userId; }
    public Integer getAddressId() { return addressId; }
    public void setAddressId(Integer addressId) { this.addressId = addressId; }
    public String getAddressFingerprint() { return addressFingerprint; }
    public void setAddressFingerprint(String addressFingerprint) { this.addressFingerprint = addressFingerprint; }
    public String getCartFingerprint() { return cartFingerprint; }
    public void setCartFingerprint(String cartFingerprint) { this.cartFingerprint = cartFingerprint; }
    public Integer getAmountFen() { return amountFen; }
    public void setAmountFen(Integer amountFen) { this.amountFen = amountFen; }
    public Integer getDistanceMeters() { return distanceMeters; }
    public void setDistanceMeters(Integer distanceMeters) { this.distanceMeters = distanceMeters; }
    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getEnvironment() { return environment; }
    public void setEnvironment(String environment) { this.environment = environment; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public void setExpiresAt(LocalDateTime expiresAt) { this.expiresAt = expiresAt; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void setCreatedAt(LocalDateTime createdAt) { this.createdAt = createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(LocalDateTime updatedAt) { this.updatedAt = updatedAt; }
}
