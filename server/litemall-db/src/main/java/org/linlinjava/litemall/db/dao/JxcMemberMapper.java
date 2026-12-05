package org.linlinjava.litemall.db.dao;

import org.apache.ibatis.annotations.Param;
import org.linlinjava.litemall.db.domain.JxcMemberListRow;
import org.linlinjava.litemall.db.domain.JxcMemberRow;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 会员资料、共享激活码与审计的自定义 SQL。
 *
 * 说明：不复用生成 mapper，避免把会员字段写进 MyBatis 生成物；版本推进与到期时间都在这里维护。
 */
public interface JxcMemberMapper {

    /** 读取会员资料；没有资料返回 null。 */
    JxcMemberRow selectProfile(@Param("userId") Integer userId);

    JxcMemberRow selectProfileForUpdate(@Param("userId") Integer userId);

    int ensureDefaultProfile(@Param("userId") Integer userId);

    /** 首次开通时插入资料，version 从 0 开始。 */
    int insertProfile(JxcMemberRow row);

    /**
     * 按版本更新资料并 version+1。
     *
     * @return 受影响行数；0 表示版本已变化（返回 9023 让前端刷新）
     */
    int updateProfileWithVersion(@Param("userId") Integer userId,
                                 @Param("expectedVersion") Integer expectedVersion,
                                 @Param("status") String status,
                                 @Param("source") String source,
                                 @Param("activatedAt") LocalDateTime activatedAt,
                                 @Param("expiresOn") LocalDate expiresOn,
                                 @Param("note") String note);

    /**
     * 不校验版本的更新：仅用于后台“开通/续期”这类不需要页面版本的开放操作。
     */
    int updateProfileOpen(@Param("userId") Integer userId,
                          @Param("status") String status,
                          @Param("source") String source,
                          @Param("activatedAt") LocalDateTime activatedAt,
                          @Param("expiresOn") LocalDate expiresOn,
                          @Param("note") String note);

    /** 读取启用中的共享激活码；没有配置返回 null。 */
    String selectSharedCode();

    /** 该用户下 requestId 是否已处理过（幂等判断）。 */
    int countAuditByRequest(@Param("userId") Integer userId, @Param("requestId") String requestId);

    /** 写一条审计（不记录激活码明文）。 */
    int insertAudit(@Param("userId") Integer userId,
                    @Param("action") String action,
                    @Param("source") String source,
                    @Param("operator") String operator,
                    @Param("requestId") String requestId,
                    @Param("result") String result);

    /** 用户是否存在于 litemall_user（未删除）。 */
    int countActiveUser(@Param("userId") Integer userId);

    /** 后台会员列表：用户资料 + 会员资料，按用户过滤（昵称/手机号模糊）。 */
    List<JxcMemberListRow> selectMemberList(@Param("query") String query,
                                            @Param("status") String status,
                                            @Param("offset") Integer offset,
                                            @Param("limit") Integer limit);

    /** 与列表同条件的总数。 */
    int countMemberList(@Param("query") String query, @Param("status") String status);

    /** 单个用户的后台会员资料（含用户资料）。 */
    JxcMemberListRow selectMemberDetail(@Param("userId") Integer userId);
}
