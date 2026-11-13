package org.linlinjava.litemall.wx.dto;

import org.linlinjava.litemall.db.domain.JxcAddressLocationRow;
import org.linlinjava.litemall.db.domain.LitemallAddress;
import org.springframework.beans.BeanUtils;

import java.math.BigDecimal;

/**
 * 地址视图（M1 切片）：列表/详情读回时在基础字段之上合并 4 个地点字段。
 *
 * 4 字段为 null 表示「未选地图点」，客户端据此显示徽标（3A/Q5）。
 */
public class JxcAddressView extends LitemallAddress {

    private String locationName;
    private String locationAddress;
    private BigDecimal latitude;
    private BigDecimal longitude;

    public static JxcAddressView from(LitemallAddress source, JxcAddressLocationRow location) {
        JxcAddressView view = new JxcAddressView();
        BeanUtils.copyProperties(source, view);
        if (location != null) {
            view.locationName = location.getLocationName();
            view.locationAddress = location.getLocationAddress();
            view.latitude = location.getLatitude();
            view.longitude = location.getLongitude();
        }
        return view;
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
