package org.linlinjava.litemall.db.domain;

import java.math.BigDecimal;

/**
 * 地址地图选点行：litemall_address 上 4 个可空地点字段的读取视图。
 *
 * 生成实体不手改（项目惯例，同 JxcOrderSubmitRow），这些列通过 JxcAddressMapper 定向读写。
 * 4 字段全 NULL = 「未选地图点」。
 */
public class JxcAddressLocationRow {

    private Integer addressId;
    private String locationName;
    private String locationAddress;
    private BigDecimal latitude;
    private BigDecimal longitude;

    public Integer getAddressId() {
        return addressId;
    }

    public void setAddressId(Integer addressId) {
        this.addressId = addressId;
    }

    public String getLocationName() {
        return locationName;
    }

    public void setLocationName(String locationName) {
        this.locationName = locationName;
    }

    public String getLocationAddress() {
        return locationAddress;
    }

    public void setLocationAddress(String locationAddress) {
        this.locationAddress = locationAddress;
    }

    public BigDecimal getLatitude() {
        return latitude;
    }

    public void setLatitude(BigDecimal latitude) {
        this.latitude = latitude;
    }

    public BigDecimal getLongitude() {
        return longitude;
    }

    public void setLongitude(BigDecimal longitude) {
        this.longitude = longitude;
    }
}
