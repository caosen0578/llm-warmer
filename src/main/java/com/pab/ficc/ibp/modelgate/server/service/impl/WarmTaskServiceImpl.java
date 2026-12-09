package com.pab.ficc.ibp.modelgate.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pab.ficc.ibp.tool.exception.BizException;
import com.pab.ficc.ibp.modelgate.server.common.ResultCodes;
import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;
import com.pab.ficc.ibp.modelgate.server.mapper.ModelEndpointMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.TaskExecutionMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class WarmTaskServiceImpl implements WarmTaskService {

    private static final String SCHEDULE_MODE_POINT = "POINT";
    private static final String SCHEDULE_MODE_WINDOW = "WINDOW";
    private static final List<String> WINDOW_FREQS = List.of("daily", "weekday", "weekend");

    private final WarmTaskMapper taskMapper;
    private final ModelEndpointMapper endpointMapper;
    private final TaskExecutionMapper executionMapper;

    @Override
    public Long create(CreateTaskRequestBO req) {
        // 创建前校验端点是否存在
        if (endpointMapper.selectById(req.getEndpointId()) == null) {
            throw new BizException(ResultCodes.NOT_FOUND, "端点不存在: " + req.getEndpointId());
        }
        WarmTaskEntity task = new WarmTaskEntity();
        task.setName(req.getName());
        task.setEndpointId(req.getEndpointId());
        task.setCronExpr(req.getCronExpr());
        applyScheduleEditor(task, req.getScheduleMode(), req.getWindowStart(),
                req.getWindowEnd(), req.getWindowFreq());
        task.setTps(req.getTps());
        task.setThreadCount(req.getThreadCount());
        task.setDurationSeconds(req.getDurationSeconds());
        task.setRequestBody(req.getRequestBody());
        task.setEnabled(1);      // 新建任务默认启用
        task.setStatus("IDLE");  // 初始状态为空闲
        task.setIsDel("0");      // 未删除
        task.setCreateTime(LocalDateTime.now());
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.insert(task);
        return task.getId();
    }

    @Override
    public void update(UpdateTaskRequestBO req) {
        WarmTaskEntity task = requireTask(req.getId());
        // 运行中的任务禁止修改，防止配置与实际执行不一致
        if ("RUNNING".equals(task.getStatus())) {
            throw new BizException(ResultCodes.BIZ_ERROR, "任务运行中，不可修改");
        }
        // 只更新请求中非 null 的字段（局部更新语义）
        if (req.getName() != null)            task.setName(req.getName());
        if (req.getEndpointId() != null)      task.setEndpointId(req.getEndpointId());
        if (req.getCronExpr() != null)        task.setCronExpr(req.getCronExpr());
        if (req.getScheduleMode() != null) {
            applyScheduleEditor(task, req.getScheduleMode(), req.getWindowStart(),
                    req.getWindowEnd(), req.getWindowFreq());
        }
        if (req.getTps() != null)             task.setTps(req.getTps());
        if (req.getThreadCount() != null)     task.setThreadCount(req.getThreadCount());
        if (req.getDurationSeconds() != null) task.setDurationSeconds(req.getDurationSeconds());
        if (req.getRequestBody() != null)     task.setRequestBody(req.getRequestBody());
        if (req.getEnabled() != null)         task.setEnabled(req.getEnabled());
        task.setUpdateTime(LocalDateTime.now());
        taskMapper.updateById(task);
    }

    @Override
    public void delete(Long id) {
        WarmTaskEntity task = requireTask(id);
        // 运行中的任务禁止删除，需先手动停止
        if ("RUNNING".equals(task.getStatus())) {
            throw new BizException(ResultCodes.BIZ_ERROR, "任务运行中，请先停止后再删除");
        }
        taskMapper.deleteById(id);
    }

    @Override
    public WarmTaskVO getById(Long id) {
        WarmTaskEntity task = requireTask(id);
        ModelEndpointEntity endpoint = endpointMapper.selectById(task.getEndpointId());
        WarmTaskVO detail = toVO(task, endpoint, runningNodeIps(List.of(id)).get(id));
        // 正文只随详情返回，查看列表的角色无需获得模型请求内容。
        detail.setRequestBody(task.getRequestBody());
        return detail;
    }

    @Override
    public List<WarmTaskVO> listAll() {
        List<WarmTaskEntity> tasks = taskMapper.selectList(null);
        if (tasks.isEmpty()) return List.of();

        // 批量查询关联端点，避免 N+1 查询
        List<Long> endpointIds = tasks.stream()
                .map(WarmTaskEntity::getEndpointId).distinct().collect(Collectors.toList());
        Map<Long, ModelEndpointEntity> endpointMap = endpointMapper.selectBatchIds(endpointIds)
                .stream().collect(Collectors.toMap(ModelEndpointEntity::getId, Function.identity()));

        // 同样批量查询进行中的执行记录，一次拿到"当前跑在哪个节点"
        Map<Long, String> nodeIpMap = runningNodeIps(
                tasks.stream().map(WarmTaskEntity::getId).collect(Collectors.toList()));

        return tasks.stream()
                .map(t -> toVO(t, endpointMap.get(t.getEndpointId()), nodeIpMap.get(t.getId())))
                .collect(Collectors.toList());
    }

    /**
     * 批量查询这些任务当前进行中执行记录所在的节点 IP（taskId → nodeIp）。
     * 同一任务理论上最多一条 RUNNING 记录，出现多条时取最后一条（保留冲突合并函数避免抛异常）。
     */
    private Map<Long, String> runningNodeIps(List<Long> taskIds) {
        if (taskIds.isEmpty()) return Map.of();
        return executionMapper.selectList(new LambdaQueryWrapper<TaskExecutionEntity>()
                        .eq(TaskExecutionEntity::getStatus, "RUNNING")
                        .in(TaskExecutionEntity::getTaskId, taskIds))
                .stream()
                .filter(e -> e.getNodeIp() != null)
                .collect(Collectors.toMap(TaskExecutionEntity::getTaskId,
                        TaskExecutionEntity::getNodeIp, (a, b) -> b));
    }

    @Override
    public List<WarmTaskEntity> listEnabledEntities() {
        // 仅查询 enabled=1 的任务，用于启动时加载调度
        return taskMapper.selectList(
                new LambdaQueryWrapper<WarmTaskEntity>().eq(WarmTaskEntity::getEnabled, 1));
    }

    @Override
    public List<WarmTaskEntity> listByStatus(String status) {
        return taskMapper.selectList(
                new LambdaQueryWrapper<WarmTaskEntity>().eq(WarmTaskEntity::getStatus, status));
    }

    @Override
    public void updateStatus(Long id, String status) {
        // 仅更新状态字段，使用条件更新避免影响其他字段
        taskMapper.update(null,
                new LambdaUpdateWrapper<WarmTaskEntity>()
                        .eq(WarmTaskEntity::getId, id)
                        .set(WarmTaskEntity::getStatus, status)
                        .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    @Override
    public WarmTaskEntity getEntityById(Long id) {
        return taskMapper.selectById(id);
    }

    @Override
    public boolean claimNode(Long taskId, String expectedOld, String newNode) {
        LambdaUpdateWrapper<WarmTaskEntity> wrapper = new LambdaUpdateWrapper<WarmTaskEntity>()
                .eq(WarmTaskEntity::getId, taskId)
                .set(WarmTaskEntity::getAssignedNode, newNode)
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now());
        if (expectedOld == null) {
            wrapper.isNull(WarmTaskEntity::getAssignedNode);
        } else {
            wrapper.eq(WarmTaskEntity::getAssignedNode, expectedOld);
        }
        // 条件 UPDATE 天然做到了原子抢占：多节点并发调用时只有一个会命中并影响 1 行
        return taskMapper.update(null, wrapper) > 0;
    }

    @Override
    public Map<String, Long> countByAssignedNode() {
        return taskMapper.selectList(new LambdaQueryWrapper<WarmTaskEntity>()
                        .eq(WarmTaskEntity::getEnabled, 1)
                        .isNotNull(WarmTaskEntity::getAssignedNode))
                .stream()
                .collect(Collectors.groupingBy(WarmTaskEntity::getAssignedNode, Collectors.counting()));
    }

    @Override
    public void resetNode(Long id) {
        taskMapper.update(null, new LambdaUpdateWrapper<WarmTaskEntity>()
                .eq(WarmTaskEntity::getId, id)
                .set(WarmTaskEntity::getAssignedNode, null)
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    @Override
    public TaskExecutionEntity latestExecution(Long taskId) {
        List<TaskExecutionEntity> rows = executionMapper.selectList(
                new LambdaQueryWrapper<TaskExecutionEntity>()
                        .eq(TaskExecutionEntity::getTaskId, taskId)
                        .orderByDesc(TaskExecutionEntity::getStartTime)
                        .last("LIMIT 1"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public boolean hasSuccessSince(Long taskId, LocalDateTime since) {
        return executionMapper.selectCount(new LambdaQueryWrapper<TaskExecutionEntity>()
                .eq(TaskExecutionEntity::getTaskId, taskId)
                .ge(TaskExecutionEntity::getStartTime, since)
                .eq(TaskExecutionEntity::getStatus, "SUCCESS")) > 0;
    }

    @Override
    public void requestStop(Long id) {
        taskMapper.update(null, new LambdaUpdateWrapper<WarmTaskEntity>()
                .eq(WarmTaskEntity::getId, id)
                .set(WarmTaskEntity::getStopRequestedAt, LocalDateTime.now())
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    @Override
    public void clearStopRequest(Long id) {
        taskMapper.update(null, new LambdaUpdateWrapper<WarmTaskEntity>()
                .eq(WarmTaskEntity::getId, id)
                .set(WarmTaskEntity::getStopRequestedAt, null)
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    @Override
    public int clearAssignmentsNotIn(Collection<String> aliveNodes) {
        if (aliveNodes == null || aliveNodes.isEmpty()) return 0;   // 拿不到存活列表时宁可不动
        return taskMapper.update(null, new LambdaUpdateWrapper<WarmTaskEntity>()
                .isNotNull(WarmTaskEntity::getAssignedNode)
                .notIn(WarmTaskEntity::getAssignedNode, aliveNodes)
                .set(WarmTaskEntity::getAssignedNode, null)
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    @Override
    public int resetAllNodes() {
        // 只更新确实有绑定的行，返回值即真实清空数量（未绑定的任务不计入）
        return taskMapper.update(null, new LambdaUpdateWrapper<WarmTaskEntity>()
                .isNotNull(WarmTaskEntity::getAssignedNode)
                .set(WarmTaskEntity::getAssignedNode, null)
                .set(WarmTaskEntity::getUpdateTime, LocalDateTime.now()));
    }

    /** 查询任务，不存在则抛 404 业务异常 */
    private WarmTaskEntity requireTask(Long id) {
        WarmTaskEntity task = taskMapper.selectById(id);
        if (task == null) throw new BizException(ResultCodes.NOT_FOUND, "任务不存在: " + id);
        return task;
    }

    /** 将实体转换为 VO（含端点名称、当前执行节点等冗余字段，避免前端二次查询） */
    private WarmTaskVO toVO(WarmTaskEntity t, ModelEndpointEntity endpoint, String currentNodeIp) {
        WarmTaskVO vo = new WarmTaskVO();
        vo.setId(t.getId());
        vo.setName(t.getName());
        vo.setEndpointId(t.getEndpointId());
        vo.setEndpointName(endpoint != null ? endpoint.getName() : null);
        vo.setCronExpr(t.getCronExpr());
        vo.setScheduleMode(t.getScheduleMode());
        vo.setWindowStart(t.getWindowStart());
        vo.setWindowEnd(t.getWindowEnd());
        vo.setWindowFreq(t.getWindowFreq());
        vo.setTps(t.getTps());
        vo.setThreadCount(t.getThreadCount());
        vo.setDurationSeconds(t.getDurationSeconds());
        vo.setEnabled(t.getEnabled());
        vo.setStatus(t.getStatus());
        vo.setAssignedNode(t.getAssignedNode());
        vo.setCurrentNodeIp(currentNodeIp);
        vo.setCreateTime(t.getCreateTime());
        vo.setUpdateTime(t.getUpdateTime());
        return vo;
    }

    /**
     * 保存 Cron 编辑器本身的状态。cron_expr 负责执行，下面四个字段只负责“再次编辑时原样回显”。
     * 不能再靠 cron + duration 反推：POINT 与 WINDOW 可能生成同一条 cron，切换长期运行后窗口结束
     * 时间也会丢失，反推天然不可靠。
     */
    private void applyScheduleEditor(WarmTaskEntity task, String mode,
                                     java.time.LocalTime windowStart,
                                     java.time.LocalTime windowEnd,
                                     String windowFreq) {
        String normalized = mode == null ? SCHEDULE_MODE_POINT : mode.trim().toUpperCase();
        if (!SCHEDULE_MODE_POINT.equals(normalized) && !SCHEDULE_MODE_WINDOW.equals(normalized)) {
            throw new BizException(ResultCodes.BIZ_ERROR, "调度模式只支持 POINT 或 WINDOW");
        }
        task.setScheduleMode(normalized);
        if (SCHEDULE_MODE_WINDOW.equals(normalized)) {
            if (windowStart == null || windowEnd == null || !WINDOW_FREQS.contains(windowFreq)) {
                throw new BizException(ResultCodes.BIZ_ERROR, "时间窗口模式必须提供开始时间、结束时间和执行周期");
            }
            task.setWindowStart(windowStart);
            task.setWindowEnd(windowEnd);
            task.setWindowFreq(windowFreq);
        } else {
            task.setWindowStart(null);
            task.setWindowEnd(null);
            task.setWindowFreq(null);
        }
    }
}
