package org.linlinjava.litemall.wx.config;

import io.swagger.v3.oas.models.info.Info;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 小程序端在线接口文档配置。
 *
 * 已从停止维护的 springfox + swagger-bootstrap-ui 迁移到 springdoc-openapi：
 * 启动后访问 /swagger-ui/index.html，OpenAPI JSON 在 /v3/api-docs/wx。
 */
@Configuration
public class WxSwagger2Configuration {

    @Bean
    public GroupedOpenApi wxOpenApiGroup() {
        return GroupedOpenApi.builder()
                .group("wx")
                .pathsToMatch("/wx/**")
                .addOpenApiCustomizer(openApi -> openApi.info(new Info()
                        .title("litemall-wx API")
                        .description("litemall小商场API")
                        .version("1.0")))
                .build();
    }
}
