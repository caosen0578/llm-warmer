package com.pab.ficc.ibp.modelgate.server.domain.vo;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LiveStatsVOTest {

    @Test
    void redisSnapshotRoundTripsIncludingRecentCalls() throws Exception {
        LiveStatsVO source = new LiveStatsVO();
        source.setExecutionId(26L);
        source.setNodeIp("10.0.0.8");
        source.setRunning(true);
        source.setTotalRequests(12L);
        source.setRecentCalls(List.of(
                new LiveStatsVO.RecentCall("09:30:00.001", true, 25L, 8, null)));

        ObjectMapper mapper = new ObjectMapper();
        LiveStatsVO restored = mapper.readValue(mapper.writeValueAsString(source), LiveStatsVO.class);

        assertEquals(26L, restored.getExecutionId());
        assertEquals("10.0.0.8", restored.getNodeIp());
        assertTrue(restored.isRunning());
        assertEquals(12L, restored.getTotalRequests());
        assertEquals(1, restored.getRecentCalls().size());
        assertEquals(8, restored.getRecentCalls().get(0).getTokens());
    }
}
