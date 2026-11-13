package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcCancelConfirmation;

/** 取消费确认 mapper（O4）。 */
@Mapper
public interface JxcCancelConfirmationMapper {

    int insert(JxcCancelConfirmation confirmation);

    JxcCancelConfirmation findById(@Param("id") Integer id);

    JxcCancelConfirmation selectWaitCustomerByOrder(@Param("orderId") Integer orderId);

    /** 将某订单旧的 WAIT_CUSTOMER 确认全部置 STALE（费用/任务变化后旧确认失效）。 */
    int staleWaiting(@Param("orderId") Integer orderId,
                     @Param("updatedAt") java.time.LocalDateTime updatedAt);

    int markConfirmed(@Param("id") Integer id,
                      @Param("confirmedAt") java.time.LocalDateTime confirmedAt,
                      @Param("updatedAt") java.time.LocalDateTime updatedAt);
}
