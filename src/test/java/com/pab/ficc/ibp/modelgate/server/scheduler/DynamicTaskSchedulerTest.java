package com.pab.ficc.ibp.modelgate.server.scheduler;

import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.engine.WarmExecutionEngine;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import com.pab.framework.redis.CacheProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.util.ReflectionTestUtils;
import redis.clients.jedis.params.SetParams;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DynamicTaskSchedulerTest {

    @Mock
    private ThreadPoolTaskScheduler taskScheduler;
    @Mock
    private WarmTaskService warmTaskService;
    @Mock
    private WarmExecutionEngine executionEngine;
    @Mock
    private CacheProvider cacheProvider;
    @Mock
    private NodeRegistry nodeRegistry;

    private DynamicTaskScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new DynamicTaskScheduler(
                taskScheduler, warmTaskService, executionEngine, cacheProvider, nodeRegistry);
    }

    @Test
    void manualTriggerUsesTheSameRedisLockAsCronAndRecovery() {
        WarmTaskEntity task = new WarmTaskEntity();
        task.setId(3L);
        task.setName("task");
        when(executionEngine.isRunningOnAliveNode(3L)).thenReturn(false);
        when(cacheProvider.set(eq("warm:task:lock:3"), anyString(), any(SetParams.class)))
                .thenReturn("OK");
        when(executionEngine.execute(eq(task), eq("warm:task:lock:3"), anyString())).thenReturn(true);

        assertTrue(scheduler.triggerNow(task));

        verify(executionEngine).execute(eq(task), eq("warm:task:lock:3"), anyString());
    }

    @Test
    void indefiniteTaskIsPlannedForResumeAfterRestart() {
        WarmTaskEntity task = new WarmTaskEntity();
        task.setId(3L);
        task.setDurationSeconds(-1);
        TaskExecutionEntity previous = new TaskExecutionEntity();
        previous.setStartTime(LocalDateTime.now().minusHours(1));
        previous.setStatus("INTERRUPTED");
        when(warmTaskService.latestExecution(3L)).thenReturn(previous);

        Integer resumeSeconds = ReflectionTestUtils.invokeMethod(
                scheduler, "planResume", task, LocalDateTime.now());

        assertEquals(-1, resumeSeconds);
    }
}
