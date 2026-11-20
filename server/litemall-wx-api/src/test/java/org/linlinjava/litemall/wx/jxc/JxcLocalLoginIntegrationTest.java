package org.linlinjava.litemall.wx.jxc;

import cn.binarywang.wx.miniapp.api.WxMaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcLocalLoginService;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.dto.UserInfo;
import org.linlinjava.litemall.wx.dto.WxLoginInfo;
import org.linlinjava.litemall.wx.web.WxAuthController;
import org.linlinjava.litemall.wx.service.UserTokenManager;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地开发登录兜底的接口级集成测试。
 *
 * 背景：`/wx/auth/login_by_weixin` 需要拿 code 调微信接口换 openid，必须有真实 AppSecret。
 * 没有凭据时，开发者工具里的模拟器永远拿不到 token，加购与下单无法联调。
 *
 * 做法：加一个**默认关闭**的开关，开启后跳过微信接口、用固定 openid 建/复用本地账号。
 * 因此这里必须验证：关闭时行为不变（失败且不建用户），开启时能拿到 token 且身份稳定。
 */
@ActiveProfiles({JxcLocalLoginService.REQUIRED_PROFILE, "core"}) // core 补 storage 配置（local profile 不含 storage 段）
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "litemall.storage.active=local"
})
public class JxcLocalLoginIntegrationTest {

    private static final String OPEN_ID = "jxc_local_login_test";
    private static final String ENABLED_KEY = "jxc.local-login.enabled";
    private static final String OPEN_ID_KEY = "jxc.local-login.open-id";

    @Autowired
    private WxAuthController authController;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserTokenManager tokens;

    @Autowired
    private ConfigurableEnvironment environment;

    /** 微信接口一律失败：模拟"没有 AppSecret"的真实情况。 */
    @MockitoBean
    private WxMaService wxMaService;

    private MockPropertySource source;

    @AfterEach
    public void cleanUp() {
        if (source != null) {
            environment.getPropertySources().remove(source.getName());
            source = null;
        }
        jdbcTemplate.update("delete s from jxc_wx_session s join litemall_user u on s.user_id = u.id where u.weixin_openid = ?", OPEN_ID);
        jdbcTemplate.update("delete from litemall_user where weixin_openid = ?", OPEN_ID);
    }

    private void switchLocalLogin(boolean enabled) {
        if (source == null) {
            source = new MockPropertySource("jxcLocalLoginTest");
            environment.getPropertySources().addFirst(source);
        }
        source.setProperty(ENABLED_KEY, String.valueOf(enabled));
        source.setProperty(OPEN_ID_KEY, OPEN_ID);

        // 微信接口不可用：任何调用都抛异常，走控制器的 catch 分支
        Mockito.when(wxMaService.getUserService())
                .thenThrow(new IllegalStateException("no app secret in local env"));
    }

    private static WxLoginInfo request(String code) {
        UserInfo userInfo = new UserInfo();
        userInfo.setNickName("本地调试");
        userInfo.setAvatarUrl("");
        userInfo.setGender((byte) 0);
        WxLoginInfo info = new WxLoginInfo();
        info.setCode(code);
        info.setUserInfo(userInfo);
        return info;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object body) {
        assertTrue(body instanceof Map, "统一响应必须是 Map");
        return (Map<String, Object>) body;
    }

    private int countLocalUsers() {
        return jdbcTemplate.queryForObject(
                "select count(*) from litemall_user where weixin_openid = ?", Integer.class, OPEN_ID);
    }

    @Test
    public void disabledSwitchKeepsWechatLoginStrict() {
        switchLocalLogin(false);

        Map<String, Object> body = asMap(authController.loginByWeixin(
                request("any-code"), new MockHttpServletRequest()));

        assertNotEquals(Integer.valueOf(0), Integer.valueOf(((Number) body.get("errno")).intValue()),
                "开关关闭时，微信接口失败必须登录失败");
        assertEquals(0, countLocalUsers(), "开关关闭时不允许建出本地账号");
    }

    @Test
    public void enabledSwitchIssuesToken() {
        switchLocalLogin(true);

        Map<String, Object> body = asMap(authController.loginByWeixin(
                request("code-first"), new MockHttpServletRequest()));

        assertEquals(Integer.valueOf(0), Integer.valueOf(((Number) body.get("errno")).intValue()),
                "开关打开时本地调试账号应能登录：" + body.get("errmsg"));
        Map<String, Object> data = asMap(body.get("data"));
        assertNotNull(data.get("token"), "必须返回 token，否则小程序无法带登录态");
        assertNotNull(data.get("userInfo"), "必须返回 userInfo");
        assertEquals(1, countLocalUsers(), "首次登录应建出本地账号");
    }

    @Test
    public void sameSwitchResolvesToSameUserAcrossLogins() {
        switchLocalLogin(true);

        // wx.login 每次给的 code 都不同，模拟器重启后也要落回同一个账号，否则购物车会丢
        asMap(authController.loginByWeixin(request("code-1"), new MockHttpServletRequest()));
        Integer firstId = jdbcTemplate.queryForObject(
                "select id from litemall_user where weixin_openid = ?", Integer.class, OPEN_ID);

        asMap(authController.loginByWeixin(request("code-2"), new MockHttpServletRequest()));
        Integer secondId = jdbcTemplate.queryForObject(
                "select id from litemall_user where weixin_openid = ?", Integer.class, OPEN_ID);

        assertEquals(firstId, secondId, "不同 code 必须复用同一本地账号");
        assertEquals(1, countLocalUsers(), "不允许每次登录新建一行");
    }

    @Test
    void logoutRevokesOnlyCurrentSessionAndDisabledAccountLosesAccess() {
        switchLocalLogin(true);
        String first = (String) asMap(asMap(authController.loginByWeixin(
                request("code-1"), new MockHttpServletRequest())).get("data")).get("token");
        String second = (String) asMap(asMap(authController.loginByWeixin(
                request("code-2"), new MockHttpServletRequest())).get("data")).get("token");
        Integer userId = tokens.getUserId(first);
        assertNotNull(userId);
        assertEquals(userId, tokens.getUserId(second));
        assertEquals(0, asMap(authController.logout(userId, first)).get("errno"));
        assertNull(tokens.getUserId(first));
        assertEquals(userId, tokens.getUserId(second));

        var cloud = new org.springframework.mock.env.MockEnvironment();
        cloud.setActiveProfiles("cloud", "local");
        assertThrows(IllegalStateException.class, () -> new UserTokenManager(jdbcTemplate, cloud, ""));
        byte[] newKey = new byte[32];
        new java.security.SecureRandom().nextBytes(newKey);
        var rotated = new UserTokenManager(jdbcTemplate, cloud, java.util.Base64.getEncoder().encodeToString(newKey));
        assertNull(rotated.getUserId(second));

        jdbcTemplate.update("update litemall_user set status = 1 where id = ?", userId);
        assertNull(tokens.getUserId(second));
        assertNotEquals(0, asMap(authController.loginByWeixin(
                request("code-disabled"), new MockHttpServletRequest())).get("errno"));
    }

    @Test
    public void missingUserInfoStillRejected() {
        switchLocalLogin(true);

        WxLoginInfo info = new WxLoginInfo();
        info.setCode("code-without-userinfo");
        Map<String, Object> body = asMap(authController.loginByWeixin(info, new MockHttpServletRequest()));

        assertNotEquals(Integer.valueOf(0), Integer.valueOf(((Number) body.get("errno")).intValue()),
                "缺 userInfo 仍是参数错误，兜底不应放宽入参校验");
        assertEquals(0, countLocalUsers());
    }
}
