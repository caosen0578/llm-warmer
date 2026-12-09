package com.pab.ficc.ibp.modelgate.server.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pab.ficc.ibp.modelgate.server.controller.WarmTaskController;
import com.pab.ficc.ibp.modelgate.server.engine.WarmExecutionEngine;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import com.pab.ficc.ibp.modelgate.server.scheduler.DynamicTaskScheduler;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 用真实 MVC 映射和本地权限应答验证文根及授权边界。 */
@SpringJUnitWebConfig(WarmerApiAccessIntegrationTest.Config.class)
class WarmerApiAccessIntegrationTest {
    private static final String CONTEXT = "/api/llm-warmer";
    private static final String TOKEN = "llm-warmer-tests-only-service-token";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicReference<String> checked = new AtomicReference<>();
    private static HttpServer user;

    @Autowired
    WebApplicationContext context;

    @Autowired
    WarmTaskService tasks;

    private MockMvc mvc;

    @DynamicPropertySource
    static void startUserFixture(DynamicPropertyRegistry registry) throws IOException {
        user = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        user.createContext("/api/user/internal/llm-warmer/permit", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                String menu = request.path("menuCode").asText();
                String url = request.path("url").asText();
                checked.set(url);
                boolean permit = "c90051000".equals(menu) && (CONTEXT + "/tasks/list").equals(url)
                        && TOKEN.equals(exchange.getRequestHeaders().getFirst("X-Llm-Warmer-Service-Token"));
                byte[] body = Boolean.toString(permit).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        user.start();
        registry.add("llm-warmer.access.user-base-url", () -> "http://127.0.0.1:" + user.getAddress().getPort());
        registry.add("llm-warmer.access.service-token", () -> TOKEN);
    }

    @BeforeEach
    void prepare() {
        checked.set(null);
        org.mockito.Mockito.reset(tasks);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    @AfterAll
    static void stopUserFixture() {
        if (user != null) user.stop(0);
    }

    @Test
    void authorizesNewTaskPathThroughContextRoot() throws Exception {
        when(tasks.listAll()).thenReturn(List.of());
        mvc.perform(get(CONTEXT + "/tasks/list").contextPath(CONTEXT)
                        .header("Ibp-Dih-user", "test-identity").header("Authorization", "c90051000"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.resultCode").value("00000000"));
        assertEquals(CONTEXT + "/tasks/list", checked.get());
        verify(tasks).listAll();
    }

    @Test
    void enforcesPermissionBeforeControllerAndRetiresDoubleApiPath() throws Exception {
        mvc.perform(get(CONTEXT + "/tasks/list").contextPath(CONTEXT))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(CONTEXT + "/tasks/list").contextPath(CONTEXT)
                        .header("Ibp-Dih-user", "test-identity").header("Authorization", "c90052000"))
                .andExpect(status().isForbidden());
        mvc.perform(get(CONTEXT + "/api/tasks/list").contextPath(CONTEXT)
                        .header("Ibp-Dih-user", "test-identity").header("Authorization", "c90051000"))
                .andExpect(status().isNotFound());
        verifyNoInteractions(tasks);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @Import({WarmerApiAccessConfiguration.class, WarmTaskController.class})
    static class Config {
        @Bean ObjectMapper objectMapper() { return JSON; }
        @Bean WarmTaskService tasks() { return mock(WarmTaskService.class); }
        @Bean WarmTaskMapper mapper() { return mock(WarmTaskMapper.class); }
        @Bean DynamicTaskScheduler scheduler() { return mock(DynamicTaskScheduler.class); }
        @Bean WarmExecutionEngine engine() { return mock(WarmExecutionEngine.class); }
    }
}
