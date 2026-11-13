package org.linlinjava.litemall.wx;

import org.junit.jupiter.api.Test;
import org.linlinjava.litemall.core.jxc.MemberActivationCommand;
import org.linlinjava.litemall.wx.annotation.LoginUser;
import org.linlinjava.litemall.wx.web.WxMemberController;

import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 小程序会员接口的契约测试（纯反射，不启动 Spring 容器）。
 *
 * 目的：确保会员身份只能来自登录 token，客户端不能指定 userId、也不能传 isMember/userLevel 之类标志。
 */
public class JxcMemberApiContractTest {

    @Test
    public void activationBodyHasNoUserIdOrClientFlags() {
        assertFalse(Arrays.stream(MemberActivationCommand.class.getDeclaredFields())
                        .anyMatch(f -> f.getName().equalsIgnoreCase("userId")),
                "激活请求体不能包含 userId");
        assertFalse(Arrays.stream(MemberActivationCommand.class.getDeclaredFields())
                        .anyMatch(f -> {
                            String name = f.getName().toLowerCase();
                            return name.contains("ismember") || name.contains("userlevel") || name.contains("discount");
                        }),
                "激活请求体不能包含会员标志或折扣字段");
    }

    @Test
    public void controllerParametersComeFromTokenOrActivationCommandOnly() {
        Method[] methods = WxMemberController.class.getDeclaredMethods();
        assertTrue(methods.length >= 2, "至少应有 profile 与 activate 两个接口");
        for (Method method : methods) {
            for (Parameter parameter : method.getParameters()) {
                boolean fromToken = parameter.isAnnotationPresent(LoginUser.class);
                boolean isBody = parameter.getType().equals(MemberActivationCommand.class);
                assertTrue(fromToken || isBody,
                        "参数只能来自登录态或激活命令：" + method.getName() + "#" + parameter.getName());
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
