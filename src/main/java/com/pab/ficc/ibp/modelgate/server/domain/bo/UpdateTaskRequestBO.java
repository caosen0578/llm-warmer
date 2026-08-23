package com.pab.ficc.ibp.modelgate.server.domain.bo;

import lombok.Data;

import jakarta.validation.constraints.NotNull;
import java.time.LocalTime;

@Data
public class UpdateTaskRequestBO {

    @NotNull(message = "任务 ID 不能为空")
    private Long id;

    private String name;
    private Long endpointId;
    private String cronExpr;
    private String scheduleMode;
    private LocalTime windowStart;
    private LocalTime windowEnd;
    private String windowFreq;
    private Integer tps;
    private Integer threadCount;
    /** -1 表示长期运行直到手动停止 */
    private Integer durationSeconds;
    private String requestBody;
    /** 0=禁用 1=启用 */
    private Integer enabled;
}
