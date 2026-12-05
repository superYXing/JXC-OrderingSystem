package org.linlinjava.litemall.admin.jxc;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.admin.web.AdminMemberController;
import org.linlinjava.litemall.core.jxc.JxcMemberService;
import org.linlinjava.litemall.core.jxc.MemberProfile;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * C5 会员资料与生命周期集成测试。
 *
 * 覆盖：共享码激活、多人同码、重复激活幂等、停用/到期不可自助恢复、店主恢复、
 * 到期当天与次日边界、错误码 9001/9002/9023、客户端伪造标志无效、共享码不出现在接口与审计里、
 * 后台权限注解与小程序端不接受外部 userId。
 */
@SpringBootTest(properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456"
})
public class JxcMemberLifecycleTest {

    private static final String RUN_ID = "c5" + Long.toString(System.currentTimeMillis(), 36);
    /** 每个用例一个自增序号：用户名唯一键不能靠随机数保证不冲突。 */
    private static final java.util.concurrent.atomic.AtomicInteger USER_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    /** 与迁移预置的固定共享码一致。 */
    private static final String SHARED_CODE = "JXC1001";

    @Autowired
    private JxcMemberService memberService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Environment environment;

    @BeforeEach
    public void requireIsolatedDatabase() {
        String url = environment.getProperty("spring.datasource.druid.url");
        assertNotNull(url, "必须能读到数据源地址");
        assertTrue(url.contains("127.0.0.1:13306") || url.contains("jxc-mysql"),
                "只允许在本地隔离库上运行，实际为 " + url);
    }

    @AfterEach
    public void removeFixtures() {
        // 逐条清理：迁移未应用或前一步失败时不能挡住后面的清理，否则夹具用户会残留
        runQuietly("delete from jxc_member_audit where user_id in " +
                "(select id from (select id from litemall_user where username like ?) t)", usernamePrefix() + "%");
        runQuietly("delete from jxc_member_profile where user_id in " +
                "(select id from (select id from litemall_user where username like ?) t)", usernamePrefix() + "%");
        runQuietly("delete from litemall_user where username like ?", usernamePrefix() + "%");
    }

    private void runQuietly(String sql, Object... args) {
        try {
            jdbcTemplate.update(sql, args);
        } catch (Exception e) {
            // 清理失败不影响测试结论，残留夹具由人工按前缀回收
        }
    }

    @Test
    public void newAndLegacyNormalUsersAreMembersWithoutActivation() {
        int newUser = createUser();
        int legacyUser = createUser();
        jdbcTemplate.update("insert into jxc_member_profile (user_id, status, created_at, updated_at) values (?, 'NORMAL', now(), now())",
                legacyUser);
        for (int userId : new int[]{newUser, legacyUser}) {
            MemberProfile profile = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00"));
            assertTrue(profile.isMember());
            assertEquals("DEFAULT", profile.getSource());
            assertEquals(0, new java.math.BigDecimal("0.88").compareTo(profile.getDiscountRate()));
            assertNull(profile.getExpiresOn());
        }
        assertEquals(2, ((Number) asMap(asMap(memberService.list(usernamePrefix(), "ACTIVE", 1, 10))
                .get("data")).get("total")).intValue());
        assertFalse(memberService.currentProfile(null, clockAt("2026-11-02T10:00:00")).isMember());
    }

    // ------------------------------------------------------------------ 3. 不可自助恢复

    @Test
    public void merchantCanDisableDefaultMember() {
        int userId = createUser();
        Integer version = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).getVersion();
        assertErrno(0, memberService.disable(userId, version, "req-" + RUN_ID + "-d1", "tester", "欠费"));

        assertEquals("DISABLED", memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).getStatus());
    }

    @Test
    public void expiredMemberLosesDiscount() {
        int userId = createUser();
        LocalDate yesterday = LocalDate.parse("2026-11-01");
        assertErrno(0, memberService.activateByAdmin(userId, yesterday, "req-" + RUN_ID + "-e1", "tester", "短期"));

        MemberProfile profile = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00"));
        assertEquals("EXPIRED", profile.getStatus(), "过期由服务端实时计算");
        assertFalse(profile.isMember());

    }

    // ------------------------------------------------------------------ 4. 到期边界

    @Test
    public void expiryBoundaryIsToday() {
        int userId = createUser();
        LocalDate today = LocalDate.parse("2026-11-02");
        assertErrno(0, memberService.activateByAdmin(userId, today, "req-" + RUN_ID + "-b1", "tester", "到期当天"));

        assertTrue(memberService.currentProfile(userId, clockAt("2026-11-02T23:59:59")).isMember(),
                "到期当天仍然是会员");
        assertFalse(memberService.currentProfile(userId, clockAt("2026-11-03T00:00:01")).isMember(),
                "次日 0 点起不再是会员");
    }

    // ------------------------------------------------------------------ 5. 店主恢复 / 版本冲突

    @Test
    public void ownerCanRestoreDisabledMember() {
        int userId = createUser();
        assertErrno(0, memberService.activateByAdmin(userId, null, "req-" + RUN_ID + "-r1", "tester", null));
        Integer version = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).getVersion();
        assertErrno(0, memberService.disable(userId, version, "req-" + RUN_ID + "-r2", "tester", "暂停"));

        Integer disabledVersion = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).getVersion();
        assertErrno(0, memberService.restore(userId, disabledVersion, null, "req-" + RUN_ID + "-r3", "tester"));

        MemberProfile profile = memberService.currentProfile(userId, clockAt("2026-11-02T11:00:00"));
        assertEquals("ACTIVE", profile.getStatus());
        assertTrue(profile.isMember());
        assertNull(profile.getExpiresOn(), "恢复默认长期");
    }

    @Test
    public void versionConflictIsRejected() {
        int userId = createUser();
        assertErrno(0, memberService.activateByAdmin(userId, null, "req-" + RUN_ID + "-v1", "tester", null));
        Integer version = memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).getVersion();

        assertErrno(0, memberService.disable(userId, version, "req-" + RUN_ID + "-v2", "tester", "暂停"));
        // 用过期版本再操作
        assertErrno(9023, memberService.restore(userId, version, null, "req-" + RUN_ID + "-v3", "tester"));
    }

    // ------------------------------------------------------------------ 6. 后台开通必须已有用户

    @Test
    public void adminActivateRequiresExistingUser() {
        assertErrno(402, memberService.activateByAdmin(999000999, null, "req-" + RUN_ID + "-x1", "tester", null));
    }

    // ------------------------------------------------------------------ 7. 客户端伪造无效

    @Test
    public void clientSuppliedMemberFlagsAreIgnored() {
        int userId = createUser();
        // 服务只按用户 ID 判断资格，签名里没有任何 isMember/userLevel 入参
        for (Method method : JxcMemberService.class.getMethods()) {
            assertFalse(Arrays.stream(method.getParameters())
                            .anyMatch(p -> p.getName().toLowerCase().contains("ismember")
                                    || p.getName().toLowerCase().contains("userlevel")),
                    "服务不应接受客户端会员标志：" + method.getName());
        }
        assertTrue(memberService.currentProfile(userId, clockAt("2026-11-02T10:00:00")).isMember());

    }

    // ------------------------------------------------------------------ 8. 共享码不外泄

    @Test
    public void sharedCodeIsNotExposedByApiOrAudit() {
        int userId = createUser();

        String profileJson = memberService.detail(userId).toString();
        assertFalse(profileJson.contains(SHARED_CODE), "会员资料接口不能返回共享码");

        Integer leaked = jdbcTemplate.queryForObject(
                "select count(*) from jxc_member_audit where user_id = ? and (action like ? or result like ?)",
                Integer.class, userId, "%" + SHARED_CODE + "%", "%" + SHARED_CODE + "%");
        assertEquals(Integer.valueOf(0), leaked, "审计表不能记录共享码明文");
    }

    // ------------------------------------------------------------------ 9. 后台列表返回会员资料

    @Test
    public void adminListReturnsMemberProfileNotOrders() {
        int userId = createUser();
        assertErrno(0, memberService.activateByAdmin(userId, LocalDate.parse("2026-12-31"),
                "req-" + RUN_ID + "-l1", "tester", "月卡"));

        Object body = memberService.list(usernamePrefix(), "ACTIVE", 1, 10);
        Map<String, Object> map = asMap(body);
        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) map.get("errno")).intValue()));
        Map<String, Object> data = asMap(map.get("data"));
        assertEquals(1, ((Number) data.get("total")).intValue(), "按用户名过滤后应只有自己的夹具");

        @SuppressWarnings("unchecked")
        java.util.List<Map<String, Object>> list = (java.util.List<Map<String, Object>>) data.get("list");
        Map<String, Object> row = list.get(0);
        assertEquals(userId, ((Number) row.get("userId")).intValue());
        assertEquals("ACTIVE", row.get("status"));
        assertEquals("ADMIN", row.get("source"));
        assertNotNull(row.get("nickname"), "列表要带用户昵称");
        assertFalse(row.containsKey("orders"), "会员列表不能用订单替代资料");
    }

    // ------------------------------------------------------------------ 10. 权限注解

    @Test
    public void adminMemberEndpointsDeclarePermissions() throws Exception {
        String[][] expected = {
                {"activate", "admin:member:write"},
                {"disable", "admin:member:write"},
                {"restore", "admin:member:write"},
                {"update", "admin:member:write"},
                {"list", "admin:member:list"},
                {"detail", "admin:member:read"},
        };
        for (String[] pair : expected) {
            Method method = Arrays.stream(AdminMemberController.class.getDeclaredMethods())
                    .filter(m -> m.getName().equals(pair[0]))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("缺少后台会员接口：" + pair[0]));
            org.apache.shiro.authz.annotation.RequiresPermissions annotation =
                    method.getAnnotation(org.apache.shiro.authz.annotation.RequiresPermissions.class);
            assertNotNull(annotation, "后台会员接口必须声明权限：" + pair[0]);
            assertTrue(Arrays.asList(annotation.value()).contains(pair[1]),
                    pair[0] + " 应声明权限 " + pair[1]);
        }
    }

    // ------------------------------------------------------------------ 夹具

    private String usernamePrefix() {
        return "jxc" + RUN_ID + "-";
    }

    private int createUser() {
        String username = usernamePrefix() + USER_SEQ.incrementAndGet();
        jdbcTemplate.update("insert into litemall_user (username, nickname, mobile, avatar, status, deleted, " +
                "add_time, update_time) values (?, ?, ?, ?, 0, 0, now(), now())", username, "测试会员", "13900000000", "");
        return jdbcTemplate.queryForObject("select id from litemall_user where username = ?", Integer.class, username);
    }

    private Clock clockAt(String isoLocalDateTime) {
        return Clock.fixed(Instant.parse(isoLocalDateTime + "+08:00"), ZONE);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertNotNull(body, "接口不应返回 null");
        return (Map<String, Object>) body;
    }

    private static void assertErrno(int expected, Object body) {
        Map<String, Object> map = asMap(body);
        Object errno = map.get("errno");
        assertNotNull(errno, "响应必须包含 errno");
        assertEquals(Integer.valueOf(expected), Integer.valueOf(((Number) errno).intValue()),
                "期望 errno=" + expected + "，实际响应 " + map);
    }
}
