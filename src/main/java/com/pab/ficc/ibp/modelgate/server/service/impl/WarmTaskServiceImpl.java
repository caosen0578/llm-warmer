package com.pab.ficc.ibp.modelgate.server.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pab.ficc.ibp.tool.exception.BizException;
import com.pab.ficc.ibp.modelgate.server.common.ResultCodes;
import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;
import com.pab.ficc.ibp.modelgate.server.mapper.ModelEndpointMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class WarmTaskServiceImpl implements WarmTaskService {

    private final WarmTaskMapper taskMapper;
    private final ModelEndpointMapper endpointMapper;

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
        return toVO(task, endpoint);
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

        return tasks.stream()
                .map(t -> toVO(t, endpointMap.get(t.getEndpointId())))
                .collect(Collectors.toList());
    }

    @Override
    public List<WarmTaskEntity> listEnabledEntities() {
        // 仅查询 enabled=1 的任务，用于启动时加载调度
        return taskMapper.selectList(
                new LambdaQueryWrapper<WarmTaskEntity>().eq(WarmTaskEntity::getEnabled, 1));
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

    /** 查询任务，不存在则抛 404 业务异常 */
    private WarmTaskEntity requireTask(Long id) {
        WarmTaskEntity task = taskMapper.selectById(id);
        if (task == null) throw new BizException(ResultCodes.NOT_FOUND, "任务不存在: " + id);
        return task;
    }

    /** 将实体转换为 VO（含端点名称冗余字段，避免前端二次查询） */
    private WarmTaskVO toVO(WarmTaskEntity t, ModelEndpointEntity endpoint) {
        WarmTaskVO vo = new WarmTaskVO();
        vo.setId(t.getId());
        vo.setName(t.getName());
        vo.setEndpointId(t.getEndpointId());
        vo.setEndpointName(endpoint != null ? endpoint.getName() : null);
        vo.setCronExpr(t.getCronExpr());
        vo.setTps(t.getTps());
        vo.setThreadCount(t.getThreadCount());
        vo.setDurationSeconds(t.getDurationSeconds());
        vo.setRequestBody(t.getRequestBody());
        vo.setEnabled(t.getEnabled());
        vo.setStatus(t.getStatus());
        vo.setCreateTime(t.getCreateTime());
        vo.setUpdateTime(t.getUpdateTime());
        return vo;
    }
}
