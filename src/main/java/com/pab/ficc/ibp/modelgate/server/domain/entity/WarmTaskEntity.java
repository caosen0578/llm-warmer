package com.pab.ficc.ibp.modelgate.server.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;
import java.time.LocalTime;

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

    /** 编辑器模式：POINT=定时触发，WINDOW=时间窗口。 */
    private String scheduleMode;

    /** 时间窗口开始时间，仅 scheduleMode=WINDOW 时有值。 */
    private LocalTime windowStart;

    /** 时间窗口结束时间，仅 scheduleMode=WINDOW 时有值。 */
    private LocalTime windowEnd;

    /** 时间窗口频率：daily / weekday / weekend。 */
    private String windowFreq;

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

    /**
     * 人工停止请求时间，null 表示没有人工叫停。两个用途：
     * <ol>
     *   <li><b>恢复判据</b>：恢复补跑只看"有没有人工叫停"，不看上次执行是怎么结束的
     *       （硬杀 / OOM / 驱逐根本不会留下任何终态，靠终态判断本身就不成立）；</li>
     *   <li><b>跨节点停止信号</b>：停止请求写在任务表上，真正在跑的那个节点会在心跳时发现并停止，
     *       解决"在 A 节点点停止、任务却跑在 B 节点上时按钮不生效"的问题。</li>
     * </ol>
     * 任务被重新启动（手动触发或恢复补跑）时清空——启动本身就代表"要跑"的新意图。
     */
    private LocalDateTime stopRequestedAt;
}
