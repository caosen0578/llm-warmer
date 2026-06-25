package com.pab.ficc.ibp.modelgate.server.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * SpringDoc OpenAPI 文档配置（对应 Spring Boot 2.x 使用 springdoc-openapi-ui 1.7.0）。
 *
 * <p>SpringDoc 无需 {@code @EnableSwagger2} 或 Docket，自动扫描 controller 包生成文档。
 * 此处仅声明 {@link OpenAPI} Bean 以定制标题、描述、版本等基础信息。
 *
 * <p>访问地址：{@code /swagger-ui.html}（重定向至 /swagger-ui/index.html）。
 *
 * <p>注解体系使用 OpenAPI 3 的 {@code io.swagger.v3.oas.annotations.*}：
 * {@code @Tag}（类级别，替代 Springfox 的 @Api）、
 * {@code @Operation}（方法级别，替代 @ApiOperation）。
 */
@Configuration
public class SwaggerConfig {

    @Bean
    public OpenAPI warmerOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("LLM Warmer API")
                        .description("GPU 利用率治理工具 - 模型预热调度接口")
                        .version("1.0.0"));
    }
}
