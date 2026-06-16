package com.pab.ficc.ibp.modelgate.server.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import springfox.documentation.builders.ApiInfoBuilder;
import springfox.documentation.builders.PathSelectors;
import springfox.documentation.builders.RequestHandlerSelectors;
import springfox.documentation.service.ApiInfo;
import springfox.documentation.spi.DocumentationType;
import springfox.documentation.spring.web.plugins.Docket;

/**
 * Springfox 3.0.0 Swagger 配置。
 *
 * <p>springfox-boot-starter 已自动启用文档功能，此处提供自定义 Docket：
 * <ul>
 *   <li>仅扫描本项目 controller 包，避免把内网框架的内置接口混入文档；</li>
 *   <li>设置 ApiInfo 基本信息。</li>
 * </ul>
 *
 * <p>访问地址：{@code /swagger-ui/index.html}（Springfox 3.x 路径，区别于 2.x 的 /swagger-ui.html）。
 *
 * <p>注意：Springfox 3.0.0 在 Spring Boot 2.6+ 下需配合
 * {@code spring.mvc.pathmatch.matching-strategy=ANT_PATH_MATCHER}（见 application.yml）。
 */
@Configuration
public class SwaggerConfig {

    @Bean
    public Docket warmerApiDocket() {
        return new Docket(DocumentationType.OAS_30)
                .apiInfo(apiInfo())
                .select()
                // 只扫描本项目 controller 包，排除框架内置端点
                .apis(RequestHandlerSelectors.basePackage(
                        "com.pab.ficc.ibp.modelgate.server.controller"))
                .paths(PathSelectors.any())
                .build();
    }

    private ApiInfo apiInfo() {
        return new ApiInfoBuilder()
                .title("LLM Warmer API")
                .description("GPU 利用率治理工具 - 模型预热调度接口")
                .version("1.0.0")
                .build();
    }
}
