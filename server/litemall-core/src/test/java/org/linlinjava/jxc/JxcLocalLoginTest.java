package org.linlinjava.jxc;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.JxcLocalLoginService;
import org.springframework.mock.env.MockEnvironment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本地开发登录兜底的纯单测。
 *
 * 这个开关的作用只有一个：没有 AppSecret 时，让开发者工具里的模拟器能拿到 token 去联调加购与下单。
 * 因此必须验证两件事——**默认关闭**、**打开后身份稳定**（每次 wx.login 的 code 都不同，
 * 不能用 code 派生 openid，否则每次登录都会新建一个用户）。
 */
public class JxcLocalLoginTest {

    private static JxcLocalLoginService service(MockEnvironment env) {
        return new JxcLocalLoginService(env);
    }

    /** 开启类用例的统一前置：显式打开开关 + 激活 local profile。 */
    private static MockEnvironment enabledEnv() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("jxc.local-login.enabled", "true");
        env.setActiveProfiles(JxcLocalLoginService.REQUIRED_PROFILE);
        return env;
    }

    @Test
    public void disabledByDefault() {
        JxcLocalLoginService service = service(new MockEnvironment());
        assertFalse(service.isEnabled(), "未显式开启时必须关闭：生产不可能靠默认值绕开微信登录");
        assertNull(service.resolvedOpenId(), "关闭时不提供任何 openid");
    }

    @Test
    public void explicitFalseKeepsItOff() {
        MockEnvironment env = enabledEnv();
        env.setProperty("jxc.local-login.enabled", "false");
        assertFalse(service(env).isEnabled());
        assertNull(service(env).resolvedOpenId());
    }

    @Test
    public void enabledButWrongProfileStaysOff() {
        // 最危险的误用：配置被抄到生产，但生产跑的是 cloud profile
        MockEnvironment env = new MockEnvironment();
        env.setProperty("jxc.local-login.enabled", "true");
        env.setActiveProfiles("cloud");
        assertFalse(service(env).isEnabled(), "非 local profile 下即使配置为 true 也必须关闭");
        assertNull(service(env).resolvedOpenId());
    }

    @Test
    public void enabledWithoutAnyProfileStaysOff() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("jxc.local-login.enabled", "true");
        assertFalse(service(env).isEnabled(), "没有激活 local profile 就不该生效");
    }

    @Test
    public void enabledReturnsStableDefaultOpenId() {
        MockEnvironment env = enabledEnv();
        JxcLocalLoginService service = service(env);

        assertTrue(service.isEnabled());
        String first = service.resolvedOpenId();
        String second = service.resolvedOpenId();
        assertEquals("local_dev_openid", first);
        assertEquals(first, second, "多次登录必须落到同一个用户，否则购物车与订单会散落在不同账号");
    }

    @Test
    public void openIdCanBeCustomizedButMustFitColumn() {
        MockEnvironment env = enabledEnv();
        env.setProperty("jxc.local-login.open-id", "  local_shop_a  ");
        assertEquals("local_shop_a", service(env).resolvedOpenId(), "自定义值应去掉首尾空格");

        // litemall_user.username / weixin_openid 都是 varchar(63)
        env.setProperty("jxc.local-login.open-id", "x".repeat(80));
        assertEquals(63, service(env).resolvedOpenId().length(), "超长 openid 必须截断，否则插库报错");
    }

    @Test
    public void blankOpenIdFallsBackToDefault() {
        MockEnvironment env = enabledEnv();
        env.setProperty("jxc.local-login.open-id", "   ");
        assertEquals("local_dev_openid", service(env).resolvedOpenId());
    }

    // ---------------------------------------------- 生产环境一票否决（登录隔离）

    @Test
    public void cloudProfileRejectsEvenWhenSwitchOn() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("jxc.local-login.enabled", "true");
        env.setActiveProfiles("cloud");
        assertFalse(service(env).isEnabled(), "cloud 环境即使误开开关也必须拒绝兜底身份");
        assertNull(service(env).resolvedOpenId());
    }

    @Test
    public void mixedLocalAndCloudProfilesRejected() {
        MockEnvironment env = enabledEnv(); // local + 开关开
        env.setActiveProfiles("local", "cloud");
        assertFalse(service(env).isEnabled(), "local 与 cloud 混合激活同样拒绝");
        assertNull(service(env).resolvedOpenId());
    }

    @Test
    public void prodProfilesRejectedEvenWhenSwitchOn() {
        for (String profile : new String[]{"prod", "production"}) {
            MockEnvironment env = new MockEnvironment();
            env.setProperty("jxc.local-login.enabled", "true");
            env.setActiveProfiles(profile);
            assertFalse(service(env).isEnabled(), profile + " 环境必须拒绝兜底身份");
            assertNull(service(env).resolvedOpenId());
        }
    }

    @Test
    public void productionProfileVetoBeatsLocalProfile() {
        // 生产否决优先于开关与 local：三种条件同时满足仍必须拒绝
        MockEnvironment env = new MockEnvironment();
        env.setProperty("jxc.local-login.enabled", "true");
        env.setActiveProfiles("local", "prod", "production");
        assertFalse(service(env).isEnabled());
        assertNull(service(env).resolvedOpenId());
    }
}
