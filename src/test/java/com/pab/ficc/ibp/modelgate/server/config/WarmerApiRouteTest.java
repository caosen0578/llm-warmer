package com.pab.ficc.ibp.modelgate.server.config;

import com.pab.ficc.ibp.modelgate.server.controller.WarmTaskController;
import com.pab.ficc.ibp.modelgate.server.engine.WarmExecutionEngine;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import com.pab.ficc.ibp.modelgate.server.scheduler.DynamicTaskScheduler;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 验证管理 API 在网关通过授权并转发后，仍能按原文根及响应格式调用。 */
class WarmerApiRouteTest {
    @Test
    void taskListUsesThePublishedContextPath() throws Exception {
        var tasks = mock(WarmTaskService.class);
        when(tasks.listAll()).thenReturn(List.of());
        var mvc = MockMvcBuilders.standaloneSetup(new WarmTaskController(tasks, mock(WarmTaskMapper.class),
                mock(DynamicTaskScheduler.class), mock(WarmExecutionEngine.class))).build();
        String context = "/api/llm-warmer";

        mvc.perform(get(context + "/tasks/list").contextPath(context))
                .andExpect(status().isOk()).andExpect(jsonPath("$.resultCode").value("00000000"));
        mvc.perform(get(context + "/api/tasks/list").contextPath(context)).andExpect(status().isNotFound());
        verify(tasks).listAll();
    }
}
