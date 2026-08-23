package com.pab.ficc.ibp.modelgate.server.scheduler;

import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.engine.WarmExecutionEngine;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import com.pab.framework.redis.CacheProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import redis.clients.jedis.params.SetParams;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;

/**
 * 动态 Cron 调度器。
 *
 * <p>职责：
 * <ol>
 *   <li>启动时加载所有已启用任务，注册 cron 触发器。</li>
 *   <li>任务新增/更新/删除时动态调整调度（cancel + re-schedule）。</li>
 *   <li>cron 触发时先由 {@link #ensureNodeAssignment} 判断本节点是否是该任务的粘性绑定节点，
 *       只有绑定节点才会继续走 Redis SETNX 竞争锁执行，其余节点直接跳过。</li>
 * </ol>
 *
 * <p>多节点设计（粘性分配 + 负载最小）：
 * <ul>
 *   <li>每个 Pod 启动时生成唯一 UUID（{@link #NODE_ID}），仅用作 Redis 锁的持有者标识
 *       （校验释放锁时的归属），不依赖 IP，重启后自然变更。</li>
 *   <li>任务级别的节点归属用 IP（{@link NodeRegistry#getSelfIp()}）持久化在
 *       {@code llmw_warm_task.assigned_node}：首次触发或手动重置后为空，由触发节点按
 *       "当前存活节点里已绑定任务数最少" 原则认领，此后固定绑定在该节点，直到手动重置或
 *       该节点从存活列表消失（{@link NodeRegistry} 心跳超时）才会被重新分配。</li>
 *   <li>粘性绑定的好处是问题排查可预期（同一任务稳定跑在同一节点，日志/监控好对应），
 *       代价是节点数量变化后旧任务不会自动重新洗牌，需要手动重置才会迁移。</li>
 *   <li>节点崩溃后：心跳过期 → 不在存活列表 → 下次 cron 触发时任意存活节点会检测到绑定节点
 *       已失效并重新认领；Redis 执行锁 TTL 到期这道兜底不变。</li>
 * </ul>
 *
 * <p>Zone 隔离：
 * 业务区 Pod 设置 {@code WARM_SCHEDULER_ENABLED=false}（默认），完全不注册 cron，
 * 不参与 Redis 锁竞争，对业务流量零影响。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DynamicTaskScheduler {

    /**
     * 本 Pod 的唯一身份标识，JVM 启动时生成一次。
     * 用作 Redis 锁的 value，释放时验证归属，防止误删其他节点的锁。
     */
    static final String NODE_ID = UUID.randomUUID().toString();

    /** Redis 锁 key 前缀，方便在 Redis 管理台统一查看和清理 */
    private static final String LOCK_PREFIX = "warm:task:lock:";

    /**
     * 执行锁 TTL（秒）——<b>租约式</b>，与任务时长无关。
     *
     * <p>早期实现用「TTL = 任务时长 + 60s」，节点崩溃时会造成致命后果：崩溃进程没机会执行
     * {@code releaseLock}，锁要等到整个任务时长走完才过期，于是这一整个运行窗口内谁都抢不到锁、
     * 谁都无法接管——恰好把"重启后要能继续跑"这件事堵死（长期任务更是要堵 24h）。
     *
     * <p>改为短租约 + 运行期续租（{@code WarmExecutionEngine} 每
     * {@code LOCK_RENEW_INTERVAL_SEC} 秒 EXPIRE 一次）：节点活着锁就一直有效；节点一死，
     * 最多 {@code LOCK_TTL_SEC} 秒后锁自动过期，其他节点的恢复扫描即可接管。
     */
    public static final int LOCK_TTL_SEC = 90;

    /** 恢复扫描间隔（毫秒）。窗口内最坏空档 = 本间隔，取 60s 兼顾及时性与数据库压力 */
    private static final long RECOVERY_SWEEP_INTERVAL_MS = 60_000;

    /**
     * 首次恢复扫描的延迟（毫秒）。要大于 {@link NodeRegistry} 的存活窗口，
     * 否则刚重启时被替换掉的旧 Pod IP 可能还没掉出心跳列表，会被误判为"仍有节点在跑"而不补跑。
     */
    private static final long RECOVERY_INITIAL_DELAY_MS = 30_000;

    /** 窗口剩余不足该秒数就不补跑了，避免刚起来就到点结束 */
    private static final long MIN_RESUME_SECONDS = 60;

    /** 反推窗口起点时的迭代上限，纯防御（正常 cron 在一个 duration 内的触发次数远小于此） */
    private static final int MAX_CRON_SCAN = 10_000;


    private final ThreadPoolTaskScheduler taskScheduler;
    private final WarmTaskService warmTaskService;
    private final WarmExecutionEngine executionEngine;
    private final CacheProvider cacheProvider;
    private final NodeRegistry nodeRegistry;

    /**
     * Zone 级调度开关。
     * 跑批区 Pod 通过 K8s env {@code WARM_SCHEDULER_ENABLED=true} 注入；
     * 业务区 Pod 不设置该变量，默认 false，不注册任何 cron。
     */
    @Value("${warm.scheduler.enabled:false}")
    private boolean schedulerEnabled;

    /**
     * 已注册的 cron Future 映射，key=taskId。
     * 用于 cancel（任务更新/删除时取消旧的调度）和 isScheduled 查询。
     */
    private final ConcurrentHashMap<Long, ScheduledFuture<?>> scheduledFutures = new ConcurrentHashMap<>();

    // =========================================================================
    // 生命周期
    // =========================================================================

    /**
     * 应用就绪后加载所有启用的任务并注册 cron。
     * 使用 ApplicationReadyEvent 而非 @PostConstruct，确保 Spring 容器完全初始化后再执行。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void loadOnStartup() {
        if (!schedulerEnabled) {
            log.info("[Scheduler] disabled on this node (warm.scheduler.enabled=false), skip cron registration");
            return;
        }
        log.info("[Scheduler] node={} starting", NODE_ID);
        List<WarmTaskEntity> enabledTasks = warmTaskService.listEnabledEntities();
        log.info("[Scheduler] loading {} enabled tasks", enabledTasks.size());
        enabledTasks.forEach(this::schedule);
    }

    // =========================================================================
    // 调度管理（供 Controller 调用）
    // =========================================================================

    /**
     * 注册或重新注册任务的 cron 调度。
     * 若任务已有旧的调度（更新场景），先 cancel 再重新注册。
     *
     * @param task 任务实体（需含有效的 cronExpr）
     */
    public void schedule(WarmTaskEntity task) {
        if (!schedulerEnabled) return;
        cancel(task.getId());   // 幂等：更新时先取消旧调度
        try {
            ScheduledFuture<?> future = taskScheduler.schedule(
                    () -> tryAcquireAndExecute(task),
                    new CronTrigger(task.getCronExpr())
            );
            scheduledFutures.put(task.getId(), future);
            log.info("[Scheduler] registered task={}[{}] cron={}", task.getId(), task.getName(), task.getCronExpr());
        } catch (Exception e) {
            log.error("[Scheduler] failed to schedule task={}: {}", task.getId(), e.getMessage());
        }
    }

    /**
     * 取消任务的 cron 调度（不中断正在运行的执行）。
     * 任务删除/禁用/更新时调用。
     */
    public void cancel(Long taskId) {
        ScheduledFuture<?> future = scheduledFutures.remove(taskId);
        if (future != null) {
            future.cancel(false);   // false=不中断正在执行的触发
            log.info("[Scheduler] cancelled task={}", taskId);
        }
    }

    /**
     * 查询任务是否有有效的 cron 调度（仅检查本节点，与是否运行中无关）。
     */
    public boolean isScheduled(Long taskId) {
        ScheduledFuture<?> future = scheduledFutures.get(taskId);
        return future != null && !future.isCancelled() && !future.isDone();
    }

    /**
     * 手动触发也必须走与 cron / recovery 相同的 Redis 执行锁。旧实现直接调用引擎，
     * 与 cron、恢复扫描或另一个 Pod 的手动请求重合时会为同一任务创建多条 RUNNING 记录。
     *
     * @return true=本次已取得锁并启动；false=任务已在运行或正由其他节点启动
     */
    public boolean triggerNow(WarmTaskEntity task) {
        if (executionEngine.isRunningOnAliveNode(task.getId())) return false;
        return acquireLockAndExecute(task, "manual");
    }

    // =========================================================================
    // 核心：分布式锁竞争
    // =========================================================================

    /**
     * cron 触发时的入口。多个节点同时触发，通过 Redis SET NX EX 原子命令竞争锁，
     * 成功的节点执行任务，失败的节点静默跳过。
     *
     * <p>SET NX EX = SET key value NX（不存在才设置）EX seconds（设置 TTL），原子操作，
     * 等价于 SETNX + EXPIRE 的线程安全版本。
     */
    private void tryAcquireAndExecute(WarmTaskEntity task) {
        if (!ensureNodeAssignment(task)) {
            log.debug("[Scheduler] task={} bound to another node, skip", task.getId());
            return;
        }
        acquireLockAndExecute(task, "cron");
    }

    /**
     * 抢 Redis 执行锁，成功则交给引擎执行。cron 触发与恢复补跑共用。
     *
     * @param task   要执行的任务（补跑场景里 durationSeconds 已被改写为窗口剩余时间）
     * @param reason 仅用于日志，区分是 cron 正常触发还是 recovery 补跑
     */
    private boolean acquireLockAndExecute(WarmTaskEntity task, String reason) {
        String lockKey = LOCK_PREFIX + task.getId();

        // SET key nodeId NX EX ttl — 原子 SETNX+TTL，返回 "OK" 表示加锁成功
        String result = cacheProvider.set(lockKey, NODE_ID,
                SetParams.setParams().nx().ex(LOCK_TTL_SEC));

        if (!"OK".equals(result)) {
            // 其他节点持有锁，本节点本次跳过
            log.debug("[Scheduler] task={} lock held by another node, skip", task.getId());
            return false;
        }

        log.info("[Scheduler] node={}({}) acquired lock for task={}[{}] via {}",
                NODE_ID, nodeRegistry.getSelfIp(), task.getId(), task.getName(), reason);
        // 将锁信息传入引擎，运行期由引擎续租，结束时由引擎释放
        return executionEngine.execute(task, lockKey, NODE_ID);
    }

    // =========================================================================
    // 恢复补跑：让任务"在规定的时间窗口内一定在跑"
    // =========================================================================

    /**
     * 周期性恢复扫描。cron 只在"那一瞬间"触发一次，一旦触发时刻所有 Pod 都不在（滚动重启、
     * 扩缩容、驱逐），或者跑到一半 Pod 被重建，这一整个时间窗口就再也没人跑了——而配置 cron +
     * 时长的本意恰恰是「这段时间必须有预热流量」。本扫描把语义从"到点触发一次"补成
     * <b>"窗口内应当始终有人在跑"</b>。
     *
     * <p>每轮对每个启用任务判断：
     * <ol>
     *   <li>已经在某个<b>存活</b>节点上跑 → 什么都不做（存活判定见 {@link NodeRegistry}，
     *       K8s 里 Pod 重建后 IP 全变，旧 IP 会在心跳窗口内自动掉出存活列表）；</li>
     *   <li>否则先把失联节点留下的 RUNNING 孤儿记录收口为 FAILED；</li>
     *   <li>再按 cron + durationSeconds 反推此刻是否落在某个运行窗口内，是则以
     *       <b>窗口剩余时间</b>补跑（不是重新跑满一整个 duration，避免越过窗口尾巴）；</li>
     *   <li>补跑同样要走节点分配 + Redis 锁，所以多副本同时扫描也只会有一个 Pod 真正跑起来，
     *       且会自动重新编排到当前存活的新 IP 上。</li>
     * </ol>
     *
     * <p>不补跑的两种情况：窗口内已经正常跑完（SUCCESS）、或被人工点过停止（STOPPED）——
     * 后者是尊重人工干预，否则"停止"按钮在窗口期内会被下一轮扫描立刻推翻。
     */
    @Scheduled(fixedDelay = RECOVERY_SWEEP_INTERVAL_MS, initialDelay = RECOVERY_INITIAL_DELAY_MS)
    public void recoverySweep() {
        if (!schedulerEnabled) return;

        // 节点健康检查：先把指向已失联节点的绑定清掉。Pod 重建后 IP 全变，旧绑定会一直挂着死 IP，
        // 既让页面显示错误的执行机，也会让 pickLeastLoadedNode 的负载统计失真。
        purgeDeadNodeAssignments();

        LocalDateTime now = LocalDateTime.now();
        for (WarmTaskEntity task : warmTaskService.listEnabledEntities()) {
            try {
                recoverTask(task, now);
            } catch (Exception e) {
                log.error("[Recovery] task={} sweep failed: {}", task.getId(), e.getMessage(), e);
            }
        }
    }

    /** 清理指向失联节点的 assigned_node，让它们回到"待分配"，下轮按存活节点重新编排 */
    private void purgeDeadNodeAssignments() {
        try {
            List<String> alive = nodeRegistry.aliveNodes();
            int cleared = warmTaskService.clearAssignmentsNotIn(alive);
            if (cleared > 0) {
                log.warn("[Recovery] cleared {} task assignment(s) pointing at dead node(s); alive={}", cleared, alive);
            }
        } catch (Exception e) {
            log.error("[Recovery] purge dead node assignments failed: {}", e.getMessage());
        }
    }

    private void recoverTask(WarmTaskEntity task, LocalDateTime now) {
        // 已经在存活节点上跑着（可能就是本节点）→ 正常状态，不干预
        if (executionEngine.isRunningOnAliveNode(task.getId())) return;

        // 走到这里说明没人在跑：先给失联节点遗留的 RUNNING 记录收尸
        int closed = executionEngine.reconcileOrphans(task.getId());
        if (closed > 0) {
            log.warn("[Recovery] task={}[{}] closed {} orphaned execution(s) from dead node(s)",
                    task.getId(), task.getName(), closed);
        }

        Integer resumeSeconds = planResume(task, now);
        if (resumeSeconds == null) return;

        if (!ensureNodeAssignment(task)) return;   // 该由别的节点补跑

        // 用窗口剩余时长跑完这一轮，锁 TTL 也随之收窄
        WarmTaskEntity resumeTask = new WarmTaskEntity();
        BeanUtils.copyProperties(task, resumeTask);
        resumeTask.setDurationSeconds(resumeSeconds);

        if (acquireLockAndExecute(resumeTask, "recovery")) {
            log.warn("[Recovery] task={}[{}] resumed on node={} for remaining {}s",
                    task.getId(), task.getName(), nodeRegistry.getSelfIp(), resumeSeconds);
        }
    }

    /**
     * 判断任务此刻是否应当处于运行状态。
     *
     * @return 本次应补跑的秒数（{@code -1} 表示长期任务、无限运行）；{@code null} 表示不该补跑
     */
    private Integer planResume(WarmTaskEntity task, LocalDateTime now) {
        Integer duration = task.getDurationSeconds();
        LocalDateTime stopRequested = task.getStopRequestedAt();

        // 长期任务（-1）没有"窗口"概念：跑起来过、且之后没有被人工叫停，就应该一直在跑。
        if (duration == null || duration <= 0) {
            TaskExecutionEntity last = warmTaskService.latestExecution(task.getId());
            if (last == null) return null;                        // 从没跑过，等 cron 首次触发
            // 停止请求发生在最近一次启动之后 → 是人工叫停的，不补跑；
            // 早于最近一次启动 → 说明停完又被重新拉起过，那次的意图已经作废
            if (stopRequested != null && !stopRequested.isBefore(last.getStartTime())) return null;
            return -1;
        }

        LocalDateTime windowStart = windowStartAt(task.getCronExpr(), now, duration);
        if (windowStart == null) return null;                     // 此刻不在任何运行窗口内

        long remaining = Duration.between(now, windowStart.plusSeconds(duration)).getSeconds();
        if (remaining < MIN_RESUME_SECONDS) return null;          // 只剩个尾巴，补跑没意义

        // 本窗口内被人工叫停过 → 尊重人工意图
        if (stopRequested != null && !stopRequested.isBefore(windowStart)) return null;
        // 本窗口内已经正常跑完 → 不重复跑
        if (warmTaskService.hasSuccessSince(task.getId(), windowStart)) return null;

        return (int) remaining;
    }

    /**
     * 反推 {@code now} 所处运行窗口的起点：从 {@code now - duration} 开始沿 cron 向后遍历触发点，
     * 取最后一个 ≤ now 的。返回 null 表示此刻不在任何窗口内。
     *
     * <p>Spring 的 {@code CronExpression} 只提供 {@code next()}，没有 {@code previous()}，
     * 所以用"从窗口最早可能起点向前推进"的方式反推；因为起点固定在 {@code now - duration}，
     * 迭代次数 = 该时长内的触发次数，日级/小时级 cron 都只有个位数到几十次。
     */
    private LocalDateTime windowStartAt(String cronExpr, LocalDateTime now, int durationSeconds) {
        CronExpression cron;
        try {
            cron = CronExpression.parse(cronExpr);
        } catch (IllegalArgumentException e) {
            log.error("[Recovery] invalid cron '{}': {}", cronExpr, e.getMessage());
            return null;
        }
        LocalDateTime cursor = now.minusSeconds(durationSeconds);
        LocalDateTime lastFire = null;
        for (int i = 0; i < MAX_CRON_SCAN; i++) {
            LocalDateTime next = cron.next(cursor);
            if (next == null || next.isAfter(now)) break;
            lastFire = next;
            cursor = next;
        }
        return lastFire;
    }

    // =========================================================================
    // 节点粘性分配
    // =========================================================================

    /**
     * 判断本节点是否为该任务当前绑定的节点；未绑定或原绑定节点已掉线时，尝试认领。
     *
     * <p>认领用条件 UPDATE（{@code WHERE assigned_node = 原值}）做原子抢占，多个节点同一
     * cron 周期同时判断"未绑定"时只有一个会写入成功，其余节点重新读取实际落库值即可，
     * 不要求每个周期都分配到本节点——分配收敛即可，执行互斥始终由下面的 Redis SETNX 锁兜底。
     *
     * @return true 表示本节点是（或刚认领成为）该任务负责节点，可以继续往下抢执行锁
     */
    private boolean ensureNodeAssignment(WarmTaskEntity task) {
        List<String> alive = nodeRegistry.aliveNodes();
        String assigned = task.getAssignedNode();
        if (assigned != null && alive.contains(assigned)) {
            return nodeRegistry.getSelfIp().equals(assigned);
        }

        String candidate = pickLeastLoadedNode(alive);
        boolean claimed = warmTaskService.claimNode(task.getId(), assigned, candidate);
        String finalAssigned;
        if (claimed) {
            finalAssigned = candidate;
        } else {
            // 抢占失败：以数据库里的实际值为准，可能是别的节点刚认领的结果
            WarmTaskEntity fresh = warmTaskService.getEntityById(task.getId());
            finalAssigned = fresh == null ? null : fresh.getAssignedNode();
        }
        return nodeRegistry.getSelfIp().equals(finalAssigned);
    }

    /**
     * 从存活节点中选出当前已绑定任务数最少的一个；计数相同的节点先随机打散再取最小值，
     * 避免"数组第一个节点"被固定偏向。
     */
    private String pickLeastLoadedNode(List<String> alive) {
        Map<String, Long> counts = warmTaskService.countByAssignedNode();
        List<String> shuffled = new ArrayList<>(alive);
        Collections.shuffle(shuffled);
        return shuffled.stream()
                .min(Comparator.comparingLong(ip -> counts.getOrDefault(ip, 0L)))
                .orElse(nodeRegistry.getSelfIp());
    }

}
