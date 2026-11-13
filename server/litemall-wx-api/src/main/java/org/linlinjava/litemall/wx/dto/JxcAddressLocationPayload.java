package org.linlinjava.litemall.wx.dto;

import java.math.BigDecimal;

/**
 * 地址地图选点负载（M1/M2 切片）：save 请求体 location 对象的结构。
 *
 * latitude/longitude 为 GCJ-02 坐标，二者必须成对出现；地点名称/地址可空。
 * 非数值坐标由 Jackson 绑定直接拒绝（400 参数错误），服务端再做范围校验。
 */
public class JxcAddressLocationPayload {

    private String locationName;
    private String locationAddress;
    private BigDecimal latitude;
    private BigDecimal longitude;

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
