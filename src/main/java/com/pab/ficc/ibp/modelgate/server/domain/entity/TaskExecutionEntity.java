package com.pab.ficc.ibp.modelgate.server.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("llmw_task_execution")
public class TaskExecutionEntity extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long taskId;

    private LocalDateTime startTime;

    private LocalDateTime endTime;

    private Long totalRequests;

    private Long successCount;

    private Long failCount;

    private Long totalTokens;

    /** RUNNING / SUCCESS / STOPPED / FAILED */
    private String status;

    private String errorMsg;

    /** 实际执行本次任务的节点 IP */
    private String nodeIp;
}
