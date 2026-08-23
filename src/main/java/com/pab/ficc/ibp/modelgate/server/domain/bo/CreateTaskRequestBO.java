package com.pab.ficc.ibp.modelgate.server.domain.bo;

import lombok.Data;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalTime;

@Data
public class CreateTaskRequestBO {

    @NotBlank(message = "任务名称不能为空")
    private String name;

    @NotNull(message = "端点 ID 不能为空")
    private Long endpointId;

    @NotBlank(message = "Cron 表达式不能为空")
    private String cronExpr;

    /** POINT=定时触发，WINDOW=时间窗口；默认 POINT。 */
    private String scheduleMode = "POINT";
    private LocalTime windowStart;
    private LocalTime windowEnd;
    private String windowFreq;

    @Min(value = 1, message = "TPS 最小为 1")
    private int tps = 1;

    @Min(value = 1, message = "并发线程数最小为 1")
    private int threadCount = 1;

    /**
     * 持续时长（秒），-1 表示长期运行直到手动停止。
     */
    @Min(value = -1, message = "持续时长最小为 -1，-1 代表长期运行")
    private int durationSeconds = 3600;

    @NotBlank(message = "请求体不能为空")
    private String requestBody;
}
