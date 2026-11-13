package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcPickupNotice;

/** 可以取餐订阅登记 mapper（V009）。 */
@Mapper
public interface JxcPickupNoticeMapper {

    /** 唯一键 order_id 冲突抛 DuplicateKeyException，由调用方按「重复登记」处理。 */
    int insert(JxcPickupNotice notice);

    JxcPickupNotice selectByOrderId(@Param("orderId") Integer orderId);
}
