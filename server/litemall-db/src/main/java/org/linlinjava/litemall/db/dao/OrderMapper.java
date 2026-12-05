package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.LitemallOrder;
import org.linlinjava.litemall.db.domain.OrderVo;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public interface OrderMapper {
    int updateWithOptimisticLocker(@Param("lastUpdateTime") LocalDateTime lastUpdateTime, @Param("order") LitemallOrder order);
    List<Integer> getOrderIds(@Param("nickname") String nickname, @Param("consignee") String consignee,
                              @Param("orderSn") String orderSn, @Param("start") LocalDateTime start,
                              @Param("end") LocalDateTime end, @Param("statuses") List<Short> statuses,
                              @Param("refundReviewPending") boolean refundReviewPending,
                              @Param("sortById") boolean sortById, @Param("ascending") boolean ascending);

    Map<String, Long> workQueueCounts(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    List<OrderVo> getOrderList(@Param("ids") List<Integer> ids, @Param("sortById") boolean sortById,
                               @Param("ascending") boolean ascending);
}
