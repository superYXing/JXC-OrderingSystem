package org.linlinjava.litemall.admin.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 登录验证码配置。
 *
 * 依赖已从停止维护的 kaptcha 换成本地实现 {@link JxcCaptchaProducer}，
 * 保留原来的 bean 名称 kaptchaProducer，登录校验逻辑不变。
 */
@Configuration
public class KaptchaConfig {

    @Bean
    public JxcCaptchaProducer kaptchaProducer() {
        return new JxcCaptchaProducer();
    }

}
