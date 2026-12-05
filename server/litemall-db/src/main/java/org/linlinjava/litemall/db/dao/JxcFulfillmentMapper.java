package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcOrderFulfillment;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 订单履约状态自定义 SQL（手写，不改 MyBatis 生成文件）。
 * 表结构见 sql/jxc/V006__order_fulfillment_outbox.sql。
 */
@Mapper
public interface JxcFulfillmentMapper {

    int insert(JxcOrderFulfillment row);

    JxcOrderFulfillment selectByOrderId(@Param("orderId") Integer orderId);

    /**
     * 当前读（FOR UPDATE）：唯一键冲突/租约竞争后回查对方已提交的行；
     * 普通一致性读受本事务快照影响可能看不到刚提交的行（与 R01 同根因）。
     */
    JxcOrderFulfillment selectByOrderIdForUpdate(@Param("orderId") Integer orderId);

    List<Map<String, Object>> selectByOrderIds(@Param("ids") List<Integer> ids);

    /** 备好 CAS：仅 ACCEPTED → READY；version 乐观锁一并校验。 */
    int markReady(@Param("orderId") Integer orderId,
                  @Param("version") Integer version,
                  @Param("readyAt") LocalDateTime readyAt,
                  @Param("actor") String actor,
                  @Param("requestId") String requestId);

    /** 取餐 CAS：仅 READY → PICKED_UP。 */
    int markAutoCompleted(@Param("orderId") Integer orderId, @Param("now") LocalDateTime now);

    int markPicked(@Param("orderId") Integer orderId,
                   @Param("pickedAt") LocalDateTime pickedAt,
                   @Param("actor") String actor);

    /** 取消/拒单 CAS：仅 ACCEPTED 或 READY → CANCELLED（退款到账后调用）。 */
    int markCancelled(@Param("orderId") Integer orderId,
                      @Param("cancelledAt") LocalDateTime cancelledAt);

    /** 转自取：DELIVERY → PICKUP 模式修正。 */
    int markModePickup(@Param("orderId") Integer orderId,
                       @Param("pickupCode") String pickupCode,
                       @Param("updatedAt") LocalDateTime updatedAt);
}
