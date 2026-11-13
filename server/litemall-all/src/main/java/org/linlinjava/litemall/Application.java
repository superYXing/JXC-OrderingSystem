package org.linlinjava.litemall;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.annotation.EnableTransactionManagement;

/**
 * 一体部署入口。
 *
 * 扫描 org.linlinjava.litemall 下全部业务包，但排除 wx/admin 两个模块自带的独立启动类：
 * 它们各自也是 @SpringBootApplication，默认 bean 名都是 application，
 * 与这里的启动类同名冲突（Spring Framework 7 直接抛 ConflictingBeanDefinitionException）。
 * 两个模块的独立启动类保留给自己单独调试使用。
 *
 * 这里用 @SpringBootConfiguration + @EnableAutoConfiguration + @ComponentScan 的组合替代 @SpringBootApplication，
 * 因为后者不提供 excludeFilters 属性（Boot 4 中仍如此）。
 */
@SpringBootConfiguration
@EnableAutoConfiguration
@ComponentScan(
        basePackages = {"org.linlinjava.litemall"},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {org.linlinjava.litemall.wx.Application.class,
                        org.linlinjava.litemall.admin.Application.class}))
@MapperScan("org.linlinjava.litemall.db.dao")
@EnableTransactionManagement
@EnableScheduling
public class Application {

    public static void main(String[] args) throws Exception {
        SpringApplication.run(Application.class, args);
    }

}
