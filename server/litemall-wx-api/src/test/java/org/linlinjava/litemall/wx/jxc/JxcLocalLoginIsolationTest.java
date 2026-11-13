package org.linlinjava.litemall.wx.jxc;

import cn.binarywang.wx.miniapp.api.WxMaService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcLocalLoginService;
import org.linlinjava.litemall.wx.Application;
import org.linlinjava.litemall.wx.dto.UserInfo;
import org.linlinjava.litemall.wx.dto.WxLoginInfo;
import org.linlinjava.litemall.wx.web.WxAuthController;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockPropertySource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地模拟登录的生产隔离验收（登录隔离章节）。
 *
 * 场景：cloud（生产/预发）与 local 混合激活，且配置开关被误开（如 local 配置被整份抄进生产）。
 * 契约：cloud 或生产环境即使误开开关也必须拒绝兜底身份；混合激活同样拒绝。
 * 只连本地隔离库 127.0.0.1:13306（数据源由测试属性显式覆盖，不依赖 JXC_DB_URL）。
 */
@ActiveProfiles({JxcLocalLoginService.REQUIRED_PROFILE, "core", "cloud"})
@SpringBootTest(classes = Application.class, properties = {
        "spring.datasource.druid.url=jdbc:mysql://127.0.0.1:13306/litemall?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&verifyServerCertificate=false&useSSL=false",
        "spring.datasource.druid.username=litemall",
        "spring.datasource.druid.password=litemall123456",
        "litemall.storage.active=local"
})
public class JxcLocalLoginIsolationTest {

    private static final String OPEN_ID = "jxc_local_login_test";
    private static final String ENABLED_KEY = "jxc.local-login.enabled";
    private static final String OPEN_ID_KEY = "jxc.local-login.open-id";

    @Autowired
    private WxAuthController authController;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private org.springframework.core.env.ConfigurableEnvironment environment;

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
        jdbcTemplate.update("delete from litemall_user where weixin_openid = ?", OPEN_ID);
    }

    private void misconfigureSwitchOn() {
        if (source == null) {
            source = new MockPropertySource("jxcLocalLoginIsolationTest");
            environment.getPropertySources().addFirst(source);
        }
        source.setProperty(ENABLED_KEY, "true");
        source.setProperty(OPEN_ID_KEY, OPEN_ID);

        Mockito.when(wxMaService.getUserService())
                .thenThrow(new IllegalStateException("no app secret in production env"));
    }

    private static WxLoginInfo request(String code) {
        UserInfo userInfo = new UserInfo();
        userInfo.setNickName("隔离测试");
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
    public void mixedLocalCloudProfilesRejectFallbackEvenWhenSwitchOn() {
        misconfigureSwitchOn();

        // 服务层先给出确定性断言：混合激活下一票否决
        org.linlinjava.litemall.core.jxc.JxcLocalLoginService service =
                new org.linlinjava.litemall.core.jxc.JxcLocalLoginService(environment);
        assertFalse(service.isEnabled(), "cloud+local 混合激活必须拒绝兜底登录");

        // 接口层：开关误开 + 微信接口失败 → 必须走失败分支，不得建出本地账号
        Map<String, Object> body = asMap(authController.loginByWeixin(
                request("any-code"), new MockHttpServletRequest()));

        assertNotEquals(Integer.valueOf(0), Integer.valueOf(((Number) body.get("errno")).intValue()),
                "cloud/混合激活下即使误开开关也必须登录失败");
        assertEquals(0, countLocalUsers(), "生产环境不允许建出本地兜底账号");
    }
}
