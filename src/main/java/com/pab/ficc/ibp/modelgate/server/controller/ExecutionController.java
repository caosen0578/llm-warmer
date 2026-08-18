package com.pab.ficc.ibp.modelgate.server.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pab.ficc.ibp.web.result.Result;
import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.TaskExecutionVO;
import com.pab.ficc.ibp.modelgate.server.mapper.TaskExecutionMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Tag(name = "执行历史")
@RestController
@RequestMapping(UrlConstant.Execution.BASE)
@RequiredArgsConstructor
public class ExecutionController {

    private final TaskExecutionMapper executionMapper;
    private final WarmTaskMapper taskMapper;

    /**
     * 查询任务执行历史。
     * taskId 可选，不传则返回全局最近记录；limit 最大 500，防止大量数据打满内存。
     */
    @Operation(summary = "查询任务执行历史（按任务 ID 筛选）")
    @GetMapping(UrlConstant.Execution.LIST)
    public Result<List<TaskExecutionVO>> list(@RequestParam(name = "taskId", required = false) Long taskId,
                                              @RequestParam(name = "limit", defaultValue = "50") int limit) {
        LambdaQueryWrapper<TaskExecutionEntity> wrapper = new LambdaQueryWrapper<TaskExecutionEntity>()
                .orderByDesc(TaskExecutionEntity::getStartTime)
                .last("LIMIT " + Math.min(limit, 500));
        if (taskId != null) {
            wrapper.eq(TaskExecutionEntity::getTaskId, taskId);
        }
        List<TaskExecutionEntity> executions = executionMapper.selectList(wrapper);
        if (executions.isEmpty()) return Result.success(List.of());

        // 批量查询关联任务名称，避免 N+1
        List<Long> taskIds = executions.stream().map(TaskExecutionEntity::getTaskId).distinct().collect(Collectors.toList());
        Map<Long, WarmTaskEntity> taskMap = taskMapper.selectBatchIds(taskIds)
                .stream().collect(Collectors.toMap(WarmTaskEntity::getId, Function.identity()));

        List<TaskExecutionVO> vos = executions.stream().map(e -> {
            TaskExecutionVO vo = new TaskExecutionVO();
            vo.setId(e.getId());
            vo.setTaskId(e.getTaskId());
            WarmTaskEntity task = taskMap.get(e.getTaskId());
            vo.setTaskName(task != null ? task.getName() : null);
            vo.setStartTime(e.getStartTime());
            vo.setEndTime(e.getEndTime());
            vo.setTotalRequests(e.getTotalRequests());
            vo.setSuccessCount(e.getSuccessCount());
            vo.setFailCount(e.getFailCount());
            vo.setTotalTokens(e.getTotalTokens());
            vo.setStatus(e.getStatus());
            vo.setErrorMsg(e.getErrorMsg());
            vo.setNodeIp(e.getNodeIp());
            return vo;
        }).collect(Collectors.toList());

        return Result.success(vos);
    }
}
