package org.linlinjava.litemall.wx.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.linlinjava.litemall.db.domain.LitemallAddress;

/**
 * 地址保存命令（M1 切片）：基础字段沿用 LitemallAddress 白名单清洗，
 * 另带可选的 location 选点对象。
 *
 * 三态语义（区分旧客户端省略字段与新客户端主动清除选点）：
 * - 请求体不带 location           → LOCATION_ABSENT：服务端不碰已存的选点（旧客户端兼容）；
 * - "location": null              → LOCATION_CLEAR：新客户端主动清除选点，4 列置 NULL；
 * - "location": {...}             → LOCATION_SET：校验后整体覆盖选点。
 *
 * 实现依赖 Jackson 行为：属性缺省不调用 setter（保持 ABSENT 初值），
 * 显式 null 调用 setter(null)（转 CLEAR）。
 */
public class JxcAddressSaveCommand extends LitemallAddress {

    public static final int LOCATION_ABSENT = 0;
    public static final int LOCATION_CLEAR = 1;
    public static final int LOCATION_SET = 2;

    private int locationMode = LOCATION_ABSENT;
    private JxcAddressLocationPayload location;

    @JsonProperty("location")
    public void setLocation(JxcAddressLocationPayload location) {
        this.location = location;
        this.locationMode = (location == null) ? LOCATION_CLEAR : LOCATION_SET;
    }

    public JxcAddressLocationPayload getLocation() {
        return location;
    }

    public int getLocationMode() {
        return locationMode;
    }
}
