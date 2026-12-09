package com.pab.ficc.ibp.modelgate.server.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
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
import org.springframework.scheduling.support.CronExpression;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Tag(name = "预热任务管理")
@RestController
@RequestMapping(UrlConstant.Task.BASE)
@RequiredArgsConstructor
public class WarmTaskController {

    private static final DateTimeFormatter CRON_PREVIEW_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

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

    /** 执行历史只需任务 ID 和名称，历史查看角色不需要获得调度配置或模型请求正文。 */
    @Operation(summary = "查询执行历史的任务筛选项")
    @GetMapping(UrlConstant.Task.OPTIONS)
    public Result<List<TaskOption>> options() {
        var tasks = taskMapper.selectList(Wrappers.<WarmTaskEntity>lambdaQuery()
                .select(WarmTaskEntity::getId, WarmTaskEntity::getName)
                .orderByAsc(WarmTaskEntity::getName, WarmTaskEntity::getId));
        return Result.success(tasks.stream().map(task -> new TaskOption(task.getId(), task.getName())).toList());
    }

    /** 历史记录筛选下拉项。 */
    public record TaskOption(Long id, String name) {}

    /** 手动立即触发任务（不等 cron，但仍走统一 Redis 执行锁） */
    @Operation(summary ="手动立即触发任务")
    @PostMapping(UrlConstant.Task.TRIGGER)
    public Result<Void> trigger(@RequestParam(name = "id") Long id) {
        WarmTaskEntity task = taskMapper.selectById(id);
        if (task == null) throw new BizException(ResultCodes.NOT_FOUND, "任务不存在");
        if (task.getEnabled() != 1) throw new BizException(ResultCodes.BIZ_ERROR, "任务已禁用");
        if (!dynamicScheduler.triggerNow(task)) {
            throw new BizException(ResultCodes.BIZ_ERROR, "任务正在运行或正在由其他节点启动，请勿重复触发");
        }
        return Result.success(null);
    }

    /**
     * 手动停止运行中的任务。
     *
     * <p>先把停止意图落库（{@code stop_requested_at}），再尝试在本节点停止：
     * <ul>
     *   <li>任务跑在本节点 → 立即停止；</li>
     *   <li>任务跑在其他节点 → 那个节点会在下一次心跳（≤30s）时发现该标记并停止，
     *       不会出现"点了没反应"；</li>
     *   <li>恢复扫描也据此判定"这是人工叫停的"，本窗口内不再补跑。</li>
     * </ul>
     */
    @Operation(summary ="手动停止运行中的任务")
    @PostMapping(UrlConstant.Task.STOP)
    public Result<Void> stop(@RequestParam(name = "id") Long id) {
        taskService.requestStop(id);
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

    /**
     * 手动重置任务的节点绑定。仅清空 assigned_node，不影响当前正在运行的执行；
     * 下次 cron 触发（或再次手动触发）时由调度器按负载最小原则重新认领节点。
     */
    @Operation(summary ="手动重置任务的节点绑定")
    @PostMapping(UrlConstant.Task.RESET_NODE)
    public Result<Void> resetNode(@RequestParam(name = "id") Long id) {
        taskService.resetNode(id);
        return Result.success(null);
    }

    /**
     * 批量重置全部任务的节点绑定，用于节点扩缩容后让所有任务重新洗牌。
     * 同样不影响当前正在运行的执行。
     */
    @Operation(summary ="重置全部任务的节点绑定")
    @PostMapping(UrlConstant.Task.RESET_ALL_NODES)
    public Result<Integer> resetAllNodes() {
        return Result.success(taskService.resetAllNodes());
    }

    /**
     * 预览 Cron 表达式接下来的执行时间点。
     *
     * <p>刻意复用 {@link CronExpression}——{@code DynamicTaskScheduler} 注册调度用的
     * {@code CronTrigger} 内部就是它，因此预览结果与真实触发时间完全一致，
     * 不存在前端另写一套 cron 解析导致的偏差。
     */
    @Operation(summary ="预览 Cron 表达式接下来的执行时间点")
    @GetMapping(UrlConstant.Task.CRON_PREVIEW)
    public Result<List<String>> cronPreview(@RequestParam(name = "expr") String expr,
                                            @RequestParam(name = "count", defaultValue = "10") int count) {
        CronExpression cron;
        try {
            cron = CronExpression.parse(expr.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(ResultCodes.BIZ_ERROR, "Cron 表达式非法：" + e.getMessage());
        }
        int limit = Math.min(Math.max(count, 1), 50);
        List<String> times = new ArrayList<>(limit);
        LocalDateTime cursor = LocalDateTime.now();
        for (int i = 0; i < limit; i++) {
            cursor = cron.next(cursor);
            // 表达式在可预见的未来不再触发（如指定了已过去的具体年份组合），提前收尾
            if (cursor == null) break;
            times.add(cursor.format(CRON_PREVIEW_FMT));
        }
        return Result.success(times);
    }
}
