package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcOutboxTask;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 履约 outbox 任务自定义 SQL（手写）。
 */
@Mapper
public interface JxcOutboxTaskMapper {

    /** 唯一业务键插入；冲突抛 DuplicateKeyException，由调用方忽略（任务已存在）。 */
    int insert(JxcOutboxTask task);

    JxcOutboxTask selectByBusinessKey(@Param("businessKey") String businessKey);

    List<JxcOutboxTask> selectPending(@Param("limit") int limit);

    JxcOutboxTask selectUnresolvedPrint(@Param("orderId") Integer orderId);

    JxcOutboxTask selectLatestPrint(@Param("orderId") Integer orderId);

    int markPrintSubmitted(@Param("id") int id, @Param("providerOrderId") String providerOrderId,
                           @Param("now") LocalDateTime now);

    List<JxcOutboxTask> selectPrintsToQuery(@Param("before") LocalDateTime before);

    int recordPrintQuery(@Param("id") int id, @Param("printed") boolean printed, @Param("now") LocalDateTime now);

    int expirePrintLeases(@Param("before") LocalDateTime before, @Param("now") LocalDateTime now);

    int resolveUnknownPrint(@Param("orderId") int orderId, @Param("id") int id, @Param("printed") boolean printed,
                            @Param("now") LocalDateTime now);

    /** 租约 CAS：仅 PENDING → PROCESSING，保证多 worker 只有一个消费。 */
    int lease(@Param("id") Integer id, @Param("leasedAt") LocalDateTime leasedAt);

    int markDone(@Param("id") Integer id, @Param("note") String note, @Param("updatedAt") LocalDateTime updatedAt);

    int markFailed(@Param("id") Integer id, @Param("note") String note, @Param("updatedAt") LocalDateTime updatedAt);

    /** 发送结果未知：保留现场供排查，不按失败盲目重发（NOTIFY 任务）。 */
    int markUnknown(@Param("id") Integer id, @Param("note") String note, @Param("updatedAt") LocalDateTime updatedAt);
}
