package com.pab.ficc.ibp.modelgate.server.domain.vo;

import com.fasterxml.jackson.annotation.JsonFormat;
import lombok.Data;

import java.time.LocalDateTime;
import java.time.LocalTime;

@Data
public class WarmTaskVO {

    private Long id;
    private String name;
    private Long endpointId;
    private String endpointName;
    private String cronExpr;
    /** POINT=定时触发，WINDOW=时间窗口。 */
    private String scheduleMode;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime windowStart;
    @JsonFormat(pattern = "HH:mm")
    private LocalTime windowEnd;
    private String windowFreq;
    private Integer tps;
    private Integer threadCount;
    /** -1 表示长期运行 */
    private Integer durationSeconds;
    private String requestBody;
    private Integer enabled;
    private String status;
    /** 粘性绑定的节点 IP，null 表示待分配 */
    private String assignedNode;
    /** 当前正在执行本任务的节点 IP（取自进行中的执行记录），未运行时为 null */
    private String currentNodeIp;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

    @JsonFormat(pattern = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime updateTime;
}
