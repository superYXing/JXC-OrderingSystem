package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcRefundRecord;

import java.util.List;

/** 退款流水 mapper（O4）。 */
@Mapper
public interface JxcRefundRecordMapper {

    int insert(JxcRefundRecord record);

    JxcRefundRecord findById(@Param("id") String id);

    JxcRefundRecord findByOutRefundNo(@Param("refundNo") String refundNo);

    List<JxcRefundRecord> pendingWechat(@Param("before") java.time.LocalDateTime before);

    JxcRefundRecord findByRequestId(@Param("requestId") String requestId);

    List<JxcRefundRecord> selectByOrder(@Param("orderId") Integer orderId);

    List<JxcRefundRecord> selectByOrderIds(@Param("orderIds") List<Integer> orderIds);

    int markStatus(@Param("id") String id, @Param("status") String status,
                   @Param("updatedAt") java.time.LocalDateTime updatedAt);
}
