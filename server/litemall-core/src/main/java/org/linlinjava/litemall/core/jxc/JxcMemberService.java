package org.linlinjava.litemall.core.jxc;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.linlinjava.litemall.core.util.ResponseUtil;
import org.linlinjava.litemall.db.dao.JxcMemberMapper;
import org.linlinjava.litemall.db.domain.JxcMemberListRow;
import org.linlinjava.litemall.db.domain.JxcMemberRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import jakarta.annotation.Resource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会员资料与生命周期。
 *
 * 规则（业务确认 B01/B02/B05 与补充契约第 4 节）：
 * 1. 会员资格只按登录微信账号（litemall_user.id）判断，客户端传 isMember/userLevel 一律无效；
 * 2. 共享激活码只由服务端校验，配置值不经任何接口输出、也不写入审计；
 * 3. NORMAL + 正确码 → ACTIVE 长期；ACTIVE 重复激活幂等；DISABLED/EXPIRED 不能自助恢复（9001）；
 * 4. 到期由 expires_on 实时判断：到期当天仍是会员，次日 0 点起失效，不依赖定时任务改状态；
 * 5. 后台开通/停用/恢复/修改都要求已存在的用户，写审计并用版本号防止覆盖他人修改（9023）。
 */
@Service
public class JxcMemberService {
    private final Log logger = LogFactory.getLog(JxcMemberService.class);

    public static final String STATUS_NORMAL = "NORMAL";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISABLED = "DISABLED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    public static final String SOURCE_CODE = "CODE";
    public static final String SOURCE_ADMIN = "ADMIN";

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    @Resource
    private JxcMemberMapper memberMapper;

    // ------------------------------------------------------------------ 查询

    /**
     * 当前会员资料；没有资料或已到期都会返回计算后的状态。
     */
    public MemberProfile currentProfile(Integer userId, Clock clock) {
        if (userId == null) {
            return new MemberProfile(null, STATUS_NORMAL, null, null, null, null, 0);
        }
        JxcMemberRow row = memberMapper.selectProfile(userId);
        LocalDate today = LocalDate.now(clock);
        if (row == null) {
            return new MemberProfile(userId, STATUS_NORMAL, null, null, null, null, 0);
        }
        return new MemberProfile(userId, effectiveStatus(row.getStatus(), row.getExpiresOn(), today),
                row.getSource(), row.getActivatedAt(), row.getExpiresOn(), row.getNote(),
                row.getVersion() == null ? 0 : row.getVersion());
    }

    public Object profile(Integer userId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        return ResponseUtil.ok(currentProfile(userId, systemClock()));
    }

    // ------------------------------------------------------------------ 顾客自助激活

    /**
     * 共享码激活。同一 (userId, requestId) 重放直接返回当前资料，不重复计时。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object activateByCode(Integer userId, String code, String requestId) {
        if (userId == null) {
            return ResponseUtil.unlogin();
        }
        if (!StringUtils.hasText(requestId)) {
            return ResponseUtil.badArgument();
        }
        if (memberMapper.countAuditByRequest(userId, requestId) > 0) {
            return ResponseUtil.ok(currentProfile(userId, systemClock()));
        }

        Clock clock = systemClock();
        LocalDate today = LocalDate.now(clock);
        JxcMemberRow row = memberMapper.selectProfile(userId);
        String status = row == null ? STATUS_NORMAL : effectiveStatus(row.getStatus(), row.getExpiresOn(), today);

        if (STATUS_ACTIVE.equals(status)) {
            audit(userId, "ACTIVATE", SOURCE_CODE, null, requestId, "IDEMPOTENT");
            return ResponseUtil.ok(currentProfile(userId, clock));
        }
        if (STATUS_DISABLED.equals(status) || STATUS_EXPIRED.equals(status)) {
            audit(userId, "ACTIVATE", SOURCE_CODE, null, requestId, "REJECTED");
            return ResponseUtil.fail(JxcMemberCode.MEMBER_CANNOT_SELF_ACTIVATE, "会员已停用或已到期，请联系商家恢复");
        }
        if (!matchesSharedCode(code)) {
            audit(userId, "ACTIVATE", SOURCE_CODE, null, requestId, "INVALID_CODE");
            return ResponseUtil.fail(JxcMemberCode.ACTIVATION_CODE_INVALID, "激活码不正确");
        }

        LocalDateTime now = LocalDateTime.now(clock);
        JxcMemberRow target = new JxcMemberRow();
        target.setUserId(userId);
        target.setStatus(STATUS_ACTIVE);
        target.setSource(SOURCE_CODE);
        target.setActivatedAt(now);
        target.setExpiresOn(null);
        target.setNote(row == null ? null : row.getNote());
        memberMapper.insertProfile(target);
        audit(userId, "ACTIVATE", SOURCE_CODE, null, requestId, "OK");
        logger.info("会员通过共享码激活 userId=" + userId);
        return ResponseUtil.ok(currentProfile(userId, clock));
    }

    // ------------------------------------------------------------------ 后台操作

    /**
     * 后台开通/续期：只允许对已存在的用户开通；expiresOn 为空表示长期。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object activateByAdmin(Integer userId, LocalDate expiresOn, String requestId, String operator, String note) {
        if (userId == null) {
            return ResponseUtil.badArgument();
        }
        if (!StringUtils.hasText(requestId)) {
            return ResponseUtil.badArgument();
        }
        if (memberMapper.countActiveUser(userId) == 0) {
            return ResponseUtil.badArgumentValue();
        }
        if (memberMapper.countAuditByRequest(userId, requestId) > 0) {
            return ResponseUtil.ok(currentProfile(userId, systemClock()));
        }

        Clock clock = systemClock();
        JxcMemberRow target = new JxcMemberRow();
        target.setUserId(userId);
        target.setStatus(STATUS_ACTIVE);
        target.setSource(SOURCE_ADMIN);
        target.setActivatedAt(LocalDateTime.now(clock));
        target.setExpiresOn(expiresOn);
        target.setNote(note);
        memberMapper.insertProfile(target);
        audit(userId, "ACTIVATE", SOURCE_ADMIN, operator, requestId, "OK");
        return ResponseUtil.ok(currentProfile(userId, clock));
    }

    @Transactional(rollbackFor = Exception.class)
    public Object disable(Integer userId, Integer version, String requestId, String operator, String note) {
        Object invalid = requireVersionedRequest(userId, version, requestId);
        if (invalid != null) {
            return invalid;
        }
        if (memberMapper.countAuditByRequest(userId, requestId) > 0) {
            return ResponseUtil.ok(currentProfile(userId, systemClock()));
        }
        JxcMemberRow row = memberMapper.selectProfile(userId);
        if (row == null) {
            return ResponseUtil.badArgumentValue();
        }
        int rows = memberMapper.updateProfileWithVersion(userId, version, STATUS_DISABLED, row.getSource(),
                row.getActivatedAt(), row.getExpiresOn(), note == null ? row.getNote() : note);
        if (rows == 0) {
            audit(userId, "DISABLE", SOURCE_ADMIN, operator, requestId, "VERSION_CONFLICT");
            return ResponseUtil.fail(JxcMemberCode.MEMBER_VERSION_CONFLICT, "会员资料已被修改，请刷新后重试");
        }
        audit(userId, "DISABLE", SOURCE_ADMIN, operator, requestId, "OK");
        return ResponseUtil.ok(currentProfile(userId, systemClock()));
    }

    /**
     * 恢复会员：默认长期，传入 expiresOn 则按该日期。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object restore(Integer userId, Integer version, LocalDate expiresOn, String requestId, String operator) {
        Object invalid = requireVersionedRequest(userId, version, requestId);
        if (invalid != null) {
            return invalid;
        }
        if (memberMapper.countAuditByRequest(userId, requestId) > 0) {
            return ResponseUtil.ok(currentProfile(userId, systemClock()));
        }
        JxcMemberRow row = memberMapper.selectProfile(userId);
        if (row == null) {
            return ResponseUtil.badArgumentValue();
        }
        int rows = memberMapper.updateProfileWithVersion(userId, version, STATUS_ACTIVE, row.getSource(),
                LocalDateTime.now(systemClock()), expiresOn, row.getNote());
        if (rows == 0) {
            audit(userId, "RESTORE", SOURCE_ADMIN, operator, requestId, "VERSION_CONFLICT");
            return ResponseUtil.fail(JxcMemberCode.MEMBER_VERSION_CONFLICT, "会员资料已被修改，请刷新后重试");
        }
        audit(userId, "RESTORE", SOURCE_ADMIN, operator, requestId, "OK");
        return ResponseUtil.ok(currentProfile(userId, systemClock()));
    }

    /**
     * 修改到期日与备注；状态保持不变（改期限不改变停用状态）。
     */
    @Transactional(rollbackFor = Exception.class)
    public Object update(Integer userId, Integer version, LocalDate expiresOn, String note,
                         String requestId, String operator) {
        Object invalid = requireVersionedRequest(userId, version, requestId);
        if (invalid != null) {
            return invalid;
        }
        if (memberMapper.countAuditByRequest(userId, requestId) > 0) {
            return ResponseUtil.ok(currentProfile(userId, systemClock()));
        }
        JxcMemberRow row = memberMapper.selectProfile(userId);
        if (row == null) {
            return ResponseUtil.badArgumentValue();
        }
        int rows = memberMapper.updateProfileWithVersion(userId, version, row.getStatus(), row.getSource(),
                row.getActivatedAt(), expiresOn, note);
        if (rows == 0) {
            audit(userId, "UPDATE", SOURCE_ADMIN, operator, requestId, "VERSION_CONFLICT");
            return ResponseUtil.fail(JxcMemberCode.MEMBER_VERSION_CONFLICT, "会员资料已被修改，请刷新后重试");
        }
        audit(userId, "UPDATE", SOURCE_ADMIN, operator, requestId, "OK");
        return ResponseUtil.ok(currentProfile(userId, systemClock()));
    }

    // ------------------------------------------------------------------ 后台查询

    /**
     * 会员列表：以用户为主，返回会员资料而不是历史订单。
     */
    public Object list(String query, String status, Integer page, Integer limit) {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = limit == null || limit < 1 ? 10 : Math.min(limit, 100);
        String statusFilter = normalizeStatus(status);

        List<JxcMemberListRow> rows = memberMapper.selectMemberList(query, statusFilter,
                (pageNo - 1) * pageSize, pageSize);
        int total = memberMapper.countMemberList(query, statusFilter);

        List<Map<String, Object>> list = new ArrayList<>(rows.size());
        LocalDate today = LocalDate.now(systemClock());
        for (JxcMemberListRow row : rows) {
            list.add(toMap(row, today));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("list", list);
        data.put("total", total);
        data.put("page", pageNo);
        data.put("limit", pageSize);
        return ResponseUtil.ok(data);
    }

    /**
     * 会员资料详情：用户资料 + 会员资料，不含订单。
     */
    public Object detail(Integer userId) {
        if (userId == null) {
            return ResponseUtil.badArgument();
        }
        JxcMemberListRow row = memberMapper.selectMemberDetail(userId);
        if (row == null) {
            return ResponseUtil.badArgumentValue();
        }
        return ResponseUtil.ok(toMap(row, LocalDate.now(systemClock())));
    }

    // ------------------------------------------------------------------ 内部

    private Map<String, Object> toMap(JxcMemberListRow row, LocalDate today) {
        String status = effectiveStatus(row.getStatus(), row.getExpiresOn(), today);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("userId", row.getUserId());
        map.put("nickname", row.getNickname());
        map.put("avatar", row.getAvatar());
        map.put("mobile", row.getMobile());
        map.put("status", status);
        map.put("source", row.getSource());
        map.put("activatedAt", row.getActivatedAt());
        map.put("expiresOn", row.getExpiresOn());
        map.put("note", row.getNote());
        map.put("version", row.getVersion());
        map.put("member", STATUS_ACTIVE.equals(status));
        map.put("discountRate", STATUS_ACTIVE.equals(status) ? MemberProfile.DISCOUNT_RATE : null);
        return map;
    }

    /**
     * 到期实时判断：到期当天仍有效，次日起失效。
     */
    private String effectiveStatus(String stored, LocalDate expiresOn, LocalDate today) {
        if (stored == null) {
            return STATUS_NORMAL;
        }
        if (STATUS_ACTIVE.equals(stored) && expiresOn != null && expiresOn.isBefore(today)) {
            return STATUS_EXPIRED;
        }
        return stored;
    }

    private Object requireVersionedRequest(Integer userId, Integer version, String requestId) {
        if (userId == null || version == null) {
            return ResponseUtil.badArgument();
        }
        if (!StringUtils.hasText(requestId)) {
            return ResponseUtil.badArgument();
        }
        return null;
    }

    private String normalizeStatus(String status) {
        if (!StringUtils.hasText(status)) {
            return null;
        }
        String upper = status.trim().toUpperCase();
        if (STATUS_NORMAL.equals(upper) || STATUS_ACTIVE.equals(upper)
                || STATUS_DISABLED.equals(upper) || STATUS_EXPIRED.equals(upper)) {
            return upper;
        }
        return null;
    }

    /**
     * 共享码比对用定长比较，避免按前缀提前返回带来的时序差异。
     */
    private boolean matchesSharedCode(String code) {
        if (!StringUtils.hasText(code)) {
            return false;
        }
        String configured = memberMapper.selectSharedCode();
        if (!StringUtils.hasText(configured)) {
            logger.error("未配置会员共享激活码，激活功能不可用");
            return false;
        }
        return MessageDigest.isEqual(
                configured.trim().getBytes(StandardCharsets.UTF_8),
                code.trim().getBytes(StandardCharsets.UTF_8));
    }

    private void audit(Integer userId, String action, String source, String operator,
                       String requestId, String result) {
        memberMapper.insertAudit(userId, action, source, operator, requestId, result);
    }

    private Clock systemClock() {
        return Clock.system(ZONE);
    }
}
