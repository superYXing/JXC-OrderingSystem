package org.linlinjava.litemall.allinone;

import org.apache.shiro.authz.annotation.RequiresPermissions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.web.WebAppConfiguration;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@WebAppConfiguration
@SpringBootTest(properties = {"jxc.pay.expiry-worker=false", "jxc.outbox-worker=false"})
public class AllinoneConfigTest {
    @Autowired
    private Environment environment;

    @Test
    public void test() {
        // 测试获取application-core.yml配置信息
        System.out.println(environment.getProperty("litemall.express.appId"));
        // 测试获取application-db.yml配置信息
        System.out.println(environment.getProperty("spring.datasource.druid.url"));
        // 测试获取application-wx.yml配置信息
        System.out.println(environment.getProperty("litemall.wx.app-id"));
        // 测试获取application-admin.yml配置信息
//        System.out.println(environment.getProperty(""));
        // 测试获取application.yml配置信息
        System.out.println(environment.getProperty("logging.level.org.linlinjava.litemall.wx"));
        System.out.println(environment.getProperty("logging.level.org.linlinjava.litemall.admin"));
        System.out.println(environment.getProperty("logging.level.org.linlinjava.litemall"));
    }

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping routes;

    @Test
    void retiredCustomerAndMerchantRoutesAreUnmapped() {
        var mappings = routes.getHandlerMethods().entrySet();
        var paths = mappings.stream()
                .flatMap(entry -> entry.getKey().getPatternValues().stream())
                .collect(Collectors.toSet());
        for (String path : List.of("/wx/storage/upload", "/admin/user/list", "/admin/user/detail",
                "/admin/user/update", "/wx/auth/login", "/wx/auth/register", "/wx/auth/regCaptcha",
                "/wx/auth/captcha", "/wx/auth/reset", "/wx/auth/resetPhone")) {
            assertFalse(paths.contains(path), path);
        }
        assertTrue(paths.contains("/wx/storage/fetch/{key:.+}"));
        assertTrue(paths.contains("/wx/auth/login_by_weixin"));
        var upload = mappings.stream()
                .filter(entry -> entry.getKey().getPatternValues().contains("/admin/storage/create"))
                .findFirst().orElseThrow().getValue();
        assertArrayEquals(new String[]{"admin:storage:create"},
                upload.getMethodAnnotation(RequiresPermissions.class).value());
    }

}
