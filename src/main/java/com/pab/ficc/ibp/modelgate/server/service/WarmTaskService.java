package com.pab.ficc.ibp.modelgate.server.service;

import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public interface WarmTaskService {

    Long create(CreateTaskRequestBO req);

    void update(UpdateTaskRequestBO req);

    void delete(Long id);

    WarmTaskVO getById(Long id);

    List<WarmTaskVO> listAll();

    List<WarmTaskEntity> listEnabledEntities();

    /** 按 status 查任务实体，供状态收敛使用（不限 enabled，禁用的任务也可能卡在 RUNNING） */
    List<WarmTaskEntity> listByStatus(String status);

    void updateStatus(Long id, String status);

    WarmTaskEntity getEntityById(Long id);

    /**
     * 条件认领节点绑定：仅当当前 assigned_node 等于 expectedOld（含 null）时才写入 newNode。
     * 用于多节点并发触发时的原子抢占，先到先得。
     * @return 是否认领成功
     */
    boolean claimNode(Long taskId, String expectedOld, String newNode);

    /** 统计各存活节点当前承载的已绑定任务数（仅统计 enabled=1），供负载最小分配使用 */
    Map<String, Long> countByAssignedNode();

    /** 手动重置节点绑定，仅清空 assigned_node，不影响当前正在运行的执行 */
    void resetNode(Long id);

    /**
     * 批量重置所有任务的节点绑定，用于节点扩缩容后让全部任务重新洗牌。
     * 同样只清空 assigned_node，不影响当前正在运行的执行。
     * @return 实际清空的任务数
     */
    int resetAllNodes();

    /** 该任务最近一次执行记录（按开始时间倒序取第一条），没有则返回 null */
    TaskExecutionEntity latestExecution(Long taskId);

    /**
     * 该任务在 {@code since} 之后是否已有"落定"的执行记录（SUCCESS=正常跑完 / STOPPED=人工停止）。
     * 恢复补跑用它判断当前窗口是否已经跑过或被人工叫停，避免推翻人工干预。
     */
    boolean hasSettledExecutionSince(Long taskId, LocalDateTime since);
}
