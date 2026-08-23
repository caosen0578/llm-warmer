package com.pab.ficc.ibp.modelgate.server.domain.vo;

import lombok.Data;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
public class LiveStatsVO {

    private Long executionId;
    private String nodeIp;
    private boolean running;
    private long totalRequests;
    private long successCount;
    private long failCount;
    private double successRate;
    private long totalTokens;
    private long elapsedMs;
    private double currentTps;
    private List<RecentCall> recentCalls;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RecentCall {
        private String time;
        private boolean success;
        private long latencyMs;
        private int tokens;
        private String error;

    }
}
