package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.ibp.tool.exception.BizException;
import com.pab.ficc.ibp.web.result.Result;
import com.pab.ficc.ibp.modelgate.server.common.ResultCodes;
import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateTaskRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.LiveStatsVO;
import com.pab.ficc.ibp.modelgate.server.domain.vo.WarmTaskVO;
import com.pab.ficc.ibp.modelgate.server.engine.WarmExecutionEngine;
import com.pab.ficc.ibp.modelgate.server.mapper.WarmTaskMapper;
import com.pab.ficc.ibp.modelgate.server.scheduler.DynamicTaskScheduler;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import java.util.List;

@Tag(name = "预热任务管理")
@RestController
@RequestMapping(UrlConstant.Task.BASE)
@RequiredArgsConstructor
public class WarmTaskController {

    private final WarmTaskService taskService;
    private final WarmTaskMapper taskMapper;
    private final DynamicTaskScheduler dynamicScheduler;
    private final WarmExecutionEngine executionEngine;

    /** 新增预热任务，创建后若 enabled=1 立即注册调度 */
    @Operation(summary ="新增预热任务")
    @PostMapping(UrlConstant.Task.CREATE)
    public Result<Long> create(@Valid @RequestBody CreateTaskRequestBO req) {
        Long id = taskService.create(req);
        WarmTaskEntity task = taskMapper.selectById(id);
        if (task.getEnabled() == 1) {
            dynamicScheduler.schedule(task);
        }
        return Result.success(id);
    }

    /** 更新预热任务（id 放在请求体中），自动取消旧调度并按新配置重新注册 */
    @Operation(summary ="更新预热任务（id 放在请求体中，自动重新调度）")
    @PostMapping(UrlConstant.Task.UPDATE)
    public Result<Void> update(@Valid @RequestBody UpdateTaskRequestBO req) {
        taskService.update(req);
        WarmTaskEntity task = taskMapper.selectById(req.getId());
        dynamicScheduler.cancel(req.getId());
        if (task.getEnabled() == 1) {
            dynamicScheduler.schedule(task);
        }
        return Result.success(null);
    }

    /** 删除预热任务，先取消调度再删除记录 */
    @Operation(summary ="删除预热任务")
    @PostMapping(UrlConstant.Task.DELETE)
    public Result<Void> delete(@RequestParam(name = "id") Long id) {
        dynamicScheduler.cancel(id);
        taskService.delete(id);
        return Result.success(null);
    }

    /** 查询单个任务详情 */
    @Operation(summary ="查询单个任务")
    @GetMapping(UrlConstant.Task.DETAIL)
    public Result<WarmTaskVO> detail(@RequestParam(name = "id") Long id) {
        return Result.success(taskService.getById(id));
    }

    /** 查询所有任务列表 */
    @Operation(summary ="查询所有任务")
    @GetMapping(UrlConstant.Task.LIST)
    public Result<List<WarmTaskVO>> list() {
        return Result.success(taskService.listAll());
    }

    /** 手动立即触发任务（绕过 cron，直接执行一次） */
    @Operation(summary ="手动立即触发任务")
    @PostMapping(UrlConstant.Task.TRIGGER)
    public Result<Void> trigger(@RequestParam(name = "id") Long id) {
        WarmTaskEntity task = taskMapper.selectById(id);
        if (task == null) throw new BizException(ResultCodes.NOT_FOUND, "任务不存在");
        if (task.getEnabled() != 1) throw new BizException(ResultCodes.BIZ_ERROR, "任务已禁用");
        executionEngine.execute(task);
        return Result.success(null);
    }

    /** 手动停止运行中的任务 */
    @Operation(summary ="手动停止运行中的任务")
    @PostMapping(UrlConstant.Task.STOP)
    public Result<Void> stop(@RequestParam(name = "id") Long id) {
        executionEngine.stop(id);
        return Result.success(null);
    }

    /** 查询任务当前是否在运行 */
    @Operation(summary ="查询任务当前运行状态")
    @GetMapping(UrlConstant.Task.RUNNING)
    public Result<Boolean> running(@RequestParam(name = "id") Long id) {
        return Result.success(executionEngine.isRunning(id));
    }

    /** 查询运行中任务的实时统计数据（前端轮询用） */
    @Operation(summary ="查询运行中任务的实时统计数据")
    @GetMapping(UrlConstant.Task.LIVE_STATS)
    public Result<LiveStatsVO> liveStats(@RequestParam(name = "id") Long id) {
        return Result.success(executionEngine.getLiveStats(id));
    }
}
