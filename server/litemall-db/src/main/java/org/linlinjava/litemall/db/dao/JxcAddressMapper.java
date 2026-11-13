package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcAddressLocationRow;

import java.math.BigDecimal;
import java.util.List;

/**
 * 地址地图选点（M1 切片）：litemall_address 新增 4 个可空地点列的定向读写。
 *
 * 不改生成实体/生成 mapper（项目惯例）：基础字段仍走 LitemallAddressMapper，
 * 本 mapper 只负责 location_name/location_address/latitude/longitude。
 */
public interface JxcAddressMapper {

    /**
     * 写入（或整体覆盖）一个地址的地点选点。调用方保证 addressId 已存在、
     * 坐标成对且在范围内；name/address 可为 null。
     */
    int upsertLocation(@Param("addressId") Integer addressId,
                       @Param("locationName") String locationName,
                       @Param("locationAddress") String locationAddress,
                       @Param("latitude") BigDecimal latitude,
                       @Param("longitude") BigDecimal longitude);

    /** 清除一个地址的地点选点（4 列全部置 NULL）。 */
    int clearLocation(@Param("addressId") Integer addressId);

    /** 按地址 id 批量读地点选点（列表/详情读回用），无选点的地址不出现在结果里。 */
    List<JxcAddressLocationRow> selectLocationsByAddressIds(@Param("addressIds") List<Integer> addressIds);
}
