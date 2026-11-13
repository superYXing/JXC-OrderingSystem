package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcDeliveryTask;

import java.time.LocalDateTime;

/** 配送任务 mapper（O4/O5）。 */
@Mapper
public interface JxcDeliveryTaskMapper {

    int insert(JxcDeliveryTask task);

    JxcDeliveryTask selectByOrderId(@Param("orderId") Integer orderId);

    /** 当前读：取消/转自取竞争时使用。 */
    JxcDeliveryTask selectByOrderIdForUpdate(@Param("orderId") Integer orderId);

    int markStatus(@Param("id") Integer id, @Param("status") String status,
                   @Param("externalOrderNo") String externalOrderNo,
                   @Param("updatedAt") LocalDateTime updatedAt);

    int markCancelled(@Param("id") Integer id, @Param("cancelFeeFen") Integer cancelFeeFen,
                      @Param("updatedAt") LocalDateTime updatedAt);
}
