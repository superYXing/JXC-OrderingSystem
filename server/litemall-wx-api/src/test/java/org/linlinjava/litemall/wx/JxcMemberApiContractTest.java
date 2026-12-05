package org.linlinjava.litemall.wx;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.linlinjava.litemall.wx.web.WxMemberController;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 小程序会员接口的契约测试（纯反射，不启动 Spring 容器）。
 *
 * 目的：确保会员身份只能来自登录 token，客户端不能指定 userId、也不能传 isMember/userLevel 之类标志。
 */
public class JxcMemberApiContractTest {

    @Test
    public void controllerParametersComeFromTokenOnly() {
        Method[] methods = WxMemberController.class.getDeclaredMethods();
        assertTrue(methods.length >= 2, "至少应有 profile 与 activate 两个接口");
        for (Method method : methods) {
            for (Parameter parameter : method.getParameters()) {
                boolean fromToken = parameter.isAnnotationPresent(LoginUser.class);
                assertTrue(fromToken,
                        "参数只能来自登录态：" + method.getName() + "#" + parameter.getName());
            }
        }
    }

    @Test
    public void profileEndpointTakesTokenUserOnly() {
        Method profile = Arrays.stream(WxMemberController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals("profile"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("缺少 /wx/member/profile"));
        assertEqualsOne(profile);
    }

    private void assertEqualsOne(Method method) {
        assertTrue(method.getParameterCount() == 1, "profile 只接受登录用户一个参数");
        assertTrue(method.getParameters()[0].isAnnotationPresent(LoginUser.class),
                "profile 的 userId 必须由 @LoginUser 注入");
    }
}
