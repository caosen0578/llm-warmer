package com.pab.ficc.ibp.modelgate.server.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("llmw_warm_task")
public class WarmTaskEntity extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    private Long endpointId;

    /** Cron 表达式（触发开始时间），如 "0 0 22 * * ?" */
    private String cronExpr;

    /** 每秒总请求数（所有线程合计） */
    private Integer tps;

    /** 并发线程数（最大同时在途请求数） */
    private Integer threadCount;

    /**
     * 每次触发后持续运行时长（秒）。
     * -1 表示长期运行，直到手动停止。
     */
    private Integer durationSeconds;

    /** 发送给模型的完整请求体（JSON 字符串） */
    private String requestBody;

    /** 0=禁用 1=启用 */
    private Integer enabled;

    /** IDLE / RUNNING / STOPPED */
    private String status;

    /** 粘性绑定的节点 IP，null 表示待分配（首次触发或手动重置后由调度器重新分配） */
    private String assignedNode;
}
