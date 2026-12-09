package com.pab.ficc.ibp.modelgate.server.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;

/** 读取网关透传的登录身份，交由用户服务核验菜单和接口授权。 */
@Configuration(proxyBeanMethods = false)
public class WarmerApiAccessConfiguration implements WebMvcConfigurer {
    private static final String IDENTITY_HEADER = "Ibp-Dih-user";
    private static final String SERVICE_HEADER = "X-Llm-Warmer-Service-Token";
    private static final String CHECK_PATH = "/api/user/internal/llm-warmer/permit";
    private final ObjectMapper json;
    private final RestClient user;
    private final String serviceToken;

    public WarmerApiAccessConfiguration(ObjectMapper json,
            @Value("${llm-warmer.access.user-base-url:http://127.0.0.1:18089}") String userBaseUrl,
            @Value("${llm-warmer.access.service-token:${LLM_WARMER_USER_SERVICE_TOKEN:}}") String serviceToken) {
        this.json = json;
        this.serviceToken = serviceToken;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1500);
        factory.setReadTimeout(3000);
        this.user = RestClient.builder().requestFactory(factory).baseUrl(userBaseUrl.strip().replaceAll("/+$", "")).build();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
                return authorize(request, response);
            }
        }).addPathPatterns(UrlConstant.Task.BASE + "/**", UrlConstant.Endpoint.BASE + "/**",
                UrlConstant.Node.BASE + "/**", UrlConstant.Execution.BASE + "/**", UrlConstant.Test.BASE + "/**");
    }

    private boolean authorize(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var identity = Collections.list(request.getHeaders(IDENTITY_HEADER));
        if (identity.size() != 1 || identity.get(0).isBlank() || identity.get(0).length() > 32768) {
            return reject(response, 401, "缺少有效的网关登录身份");
        }
        var menuCodes = Collections.list(request.getHeaders(HttpHeaders.AUTHORIZATION));
        if (menuCodes.size() != 1 || !menuCodes.get(0).matches("c[0-9]{8}")) {
            return reject(response, 403, "缺少有效的模型跑批菜单权限");
        }
        var mapping = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (serviceToken.isBlank() || serviceToken.length() < 32 || mapping == null) {
            return reject(response, 503, "模型跑批权限校验暂不可用");
        }
        // 使用匹配到的 MVC 路径，避免把查询参数或代理文根带进权限匹配。
        String url = request.getContextPath() + mapping;
        try {
            var permit = user.post().uri(CHECK_PATH)
                    .header(IDENTITY_HEADER, identity.get(0))
                    .header(SERVICE_HEADER, serviceToken)
                    .body(Map.of("menuCode", menuCodes.get(0), "url", url))
                    .retrieve().body(Boolean.class);
            return Boolean.TRUE.equals(permit) || reject(response, 403, "当前账号没有该项模型跑批权限");
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 403) return reject(response, 403, "当前账号没有该项模型跑批权限");
            return reject(response, 503, "模型跑批权限校验暂不可用");
        } catch (RestClientException ex) {
            // 授权端不可用时拒绝本次管理操作，后台计划继续由调度器管理。
            return reject(response, 503, "模型跑批权限校验暂不可用");
        }
    }

    private boolean reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.setHeader("Cache-Control", "no-store");
        json.writeValue(response.getOutputStream(), Map.of("resultCode", String.valueOf(status), "resultMessage", message));
        return false;
    }
}
