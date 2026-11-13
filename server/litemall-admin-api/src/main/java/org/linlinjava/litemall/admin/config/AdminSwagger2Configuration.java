package org.linlinjava.litemall.admin.config;

import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 后台在线接口文档配置。
 *
 * 已从停止维护的 springfox + swagger-bootstrap-ui 迁移到 springdoc-openapi：
 * 启动后访问 /swagger-ui/index.html，OpenAPI JSON 在 /v3/api-docs/admin。
 */
@Configuration
public class AdminSwagger2Configuration {

    @Bean
    public GroupedOpenApi adminOpenApiGroup() {
        return GroupedOpenApi.builder()
                .group("admin")
                .pathsToMatch("/admin/**")
                .addOpenApiCustomizer(openApi -> openApi.info(new Info()
                        .title("litemall-admin API")
                        .description("litemall管理后台API")
                        .version("1.0")))
                .build();
    }
}
