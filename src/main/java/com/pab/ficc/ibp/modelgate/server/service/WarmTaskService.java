package com.pab.ficc.ibp.modelgate.server.service;

import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;

import java.util.List;
import java.util.Map;

public interface WarmTaskService {

    Long create(CreateTaskRequestBO req);

    void update(UpdateTaskRequestBO req);

    void delete(Long id);

    WarmTaskVO getById(Long id);

    List<WarmTaskVO> listAll();

    List<WarmTaskEntity> listEnabledEntities();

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
}
