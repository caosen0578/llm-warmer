package com.pab.ficc.ibp.modelgate.server.service.impl;

import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;
import com.pab.ficc.ibp.modelgate.server.mapper.ModelEndpointMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.TaskExecutionMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WarmTaskServiceImplTest {

    @Mock
    private WarmTaskMapper taskMapper;
    @Mock
    private ModelEndpointMapper endpointMapper;
    @Mock
    private TaskExecutionMapper executionMapper;
    @InjectMocks
    private WarmTaskServiceImpl service;

    @Test
    void windowEditorStateIsPersistedAndReturnedByDetail() {
        ModelEndpointEntity endpoint = new ModelEndpointEntity();
        endpoint.setId(7L);
        endpoint.setName("endpoint");
        when(endpointMapper.selectById(7L)).thenReturn(endpoint);

        CreateTaskRequestBO request = new CreateTaskRequestBO();
        request.setName("task");
        request.setEndpointId(7L);
        request.setCronExpr("0 30 22 ? * MON-FRI");
        request.setScheduleMode("WINDOW");
        request.setWindowStart(LocalTime.of(22, 30));
        request.setWindowEnd(LocalTime.of(6, 15));
        request.setWindowFreq("weekday");
        request.setDurationSeconds(27_900);
        request.setRequestBody("{}");

        service.create(request);

        ArgumentCaptor<WarmTaskEntity> captor = ArgumentCaptor.forClass(WarmTaskEntity.class);
        verify(taskMapper).insert(captor.capture());
        WarmTaskEntity saved = captor.getValue();
        assertEquals("WINDOW", saved.getScheduleMode());
        assertEquals(LocalTime.of(22, 30), saved.getWindowStart());
        assertEquals(LocalTime.of(6, 15), saved.getWindowEnd());
        assertEquals("weekday", saved.getWindowFreq());

        saved.setId(11L);
        when(taskMapper.selectById(11L)).thenReturn(saved);
        when(executionMapper.selectList(any())).thenReturn(List.of());
        WarmTaskVO detail = service.getById(11L);

        assertEquals("WINDOW", detail.getScheduleMode());
        assertEquals(LocalTime.of(22, 30), detail.getWindowStart());
        assertEquals(LocalTime.of(6, 15), detail.getWindowEnd());
        assertEquals("weekday", detail.getWindowFreq());
        assertEquals("{}", detail.getRequestBody());

        when(taskMapper.selectList(null)).thenReturn(List.of(saved));
        assertNull(service.listAll().get(0).getRequestBody(), "列表权限只允许读取任务摘要");
    }
}
