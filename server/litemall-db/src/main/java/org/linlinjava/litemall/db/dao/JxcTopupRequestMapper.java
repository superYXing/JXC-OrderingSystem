package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcTopupRequest;

/** 补款请求 mapper（O4）。 */
@Mapper
public interface JxcTopupRequestMapper {

    int insert(JxcTopupRequest request);

    JxcTopupRequest findById(@Param("id") String id);

    JxcTopupRequest selectWaitPayByOrder(@Param("orderId") Integer orderId);

    int markStatus(@Param("id") String id, @Param("status") String status,
                   @Param("paymentId") Integer paymentId,
                   @Param("updatedAt") java.time.LocalDateTime updatedAt);
}
