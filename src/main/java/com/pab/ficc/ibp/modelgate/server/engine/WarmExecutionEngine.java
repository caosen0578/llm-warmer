package com.pab.ficc.ibp.modelgate.server.engine;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.TaskExecutionEntity;
import com.pab.ficc.ibp.modelgate.server.domain.entity.WarmTaskEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.LiveStatsVO;
import com.pab.ficc.ibp.modelgate.server.mapper.ModelEndpointMapper;
import com.pab.ficc.ibp.modelgate.server.mapper.TaskExecutionMapper;
import com.pab.ficc.ibp.modelgate.server.scheduler.DynamicTaskScheduler;
import com.pab.ficc.ibp.modelgate.server.scheduler.NodeRegistry;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import com.pab.framework.redis.CacheProvider;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 预热任务执行引擎。
 *
 * <p>核心设计：两层独立控制
 * <ul>
 *   <li><b>速率层</b>：单线程 ScheduledExecutor，按 1_000_000_000/tps 纳秒间隔向工作池提交任务，
 *       保证每秒精确发出 tps 个请求。</li>
 *   <li><b>并发层</b>：FixedThreadPool(threadCount) 控制同时在途（飞行中）的 HTTP 请求数，
 *       超出上限的任务在队列中等待，防止连接数爆炸。</li>
 * </ul>
 *
 * <p>最优配置参考 Little's Law：threadCount ≈ tps × 平均响应时间(s)
 *
 * <p>线程安全：每个任务的统计计数器使用 AtomicLong，recentCalls 队列使用 synchronized 块，
 * runningMap 使用 ConcurrentHashMap。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WarmExecutionEngine {

    private final LlmHttpClient llmHttpClient;
    private final WarmTaskService warmTaskService;
    private final ModelEndpointMapper endpointMapper;
    private final TaskExecutionMapper executionMapper;
    private final CacheProvider cacheProvider;
    private final NodeRegistry nodeRegistry;
    private final ObjectMapper objectMapper;

    /** 内存中保留的最近调用明细条数，用于实时监控面板展示 */
    private static final int RECENT_CALL_LIMIT = 50;

    /** 跨 Pod 实时统计快照：执行节点每秒刷新，任意 Pod 的 live-stats 接口都可读取。 */
    private static final String LIVE_STATS_EXEC_PREFIX = "warm:execution:stats:";
    private static final String LIVE_STATS_TASK_POINTER_PREFIX = "warm:task:stats-execution:";
    private static final int LIVE_STATS_TTL_SEC = 5;
    private static final int LIVE_STATS_PUBLISH_INTERVAL_SEC = 1;

    /** 只删除仍指向本 executionId 的 task 指针，避免误删刚接管的新执行。 */
    private static final String DELETE_STATS_POINTER_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end";

    /**
     * 执行记录心跳间隔（秒）。运行中的节点每隔这么久把自己那几条 RUNNING 记录的
     * {@code update_time} 刷新一次，作为"我还活着且还在跑这条执行"的证明。
     */
    private static final int EXECUTION_HEARTBEAT_SEC = 30;

    /**
     * 超过这么久没有心跳的 RUNNING 记录判定为孤儿（取心跳间隔的 3 倍，容忍 GC 停顿与库抖动）。
     *
     * <p><b>为什么不用 node_ip 判活</b>：早期实现靠"记录里的 node_ip 是否等于本机 IP / 是否还在
     * 节点心跳列表里"来判定孤儿，在容器环境下有两个都踩过的坑——
     * ① Pod 重建后 IP 会变，旧记录带的是老 IP，新进程按"自己的 IP"去匹配根本匹配不上，
     *    这条记录就永远停在 RUNNING（本地换了个 WiFi 网段也会复现）；
     * ② 反过来容器原地重启时 IP 又不变，旧记录看起来永远"存活"。
     * 改用记录自身的心跳时间戳后，判活与 IP 无关，上面两种情况以及手动触发（不走 Redis 锁）、
     * 业务区节点（不注册心跳）全部统一覆盖。{@code node_ip} 从此只用于展示。
     */
    private static final int EXECUTION_STALE_SEC = EXECUTION_HEARTBEAT_SEC * 3;

    /**
     * <b>时钟纪律（踩过的坑，改动前务必读）</b>：{@code update_time} 被当作心跳时间戳使用，
     * 它必须<b>始终由应用显式写入</b>，绝不能落到 DDL 的 {@code DEFAULT CURRENT_TIMESTAMP} 上。
     *
     * <p>原因：DDL 默认值用的是<b>数据库服务器时钟</b>，而判活是拿它跟<b>应用时钟</b>
     * （{@code LocalDateTime.now()}）比。两者不同机器、不同时区时会直接失效——实测本地开发机
     * 在 PDT、云上 MySQL 差 7 小时，导致 {@code update_time} 看起来永远"超前于现在"，
     * {@code update_time < now-90s} 恒为假，僵尸记录一条都收不掉。
     *
     * <p>因此判活用<b>区间</b>而不是单边比较：只有落在 {@code [now-90s, now+90s]} 内的心跳才算
     * 有效。太旧说明节点死了；离谱地"超前"说明这个值根本不是本系统按应用时钟写的
     * （历史脏数据或时钟异常），同样不能采信为"活着"。
     */
    private static final int HEARTBEAT_FUTURE_TOLERANCE_SEC = EXECUTION_STALE_SEC;

    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * Lua 原子释放锁脚本。
     * 仅当 key 的值等于持锁方 UUID 时才执行删除，防止以下场景中的误删：
     * 本节点锁 TTL 已过期 → 其他节点重新加锁 → 本节点事后执行 del 误删新锁。
     * 返回 1=成功释放，0=锁不属于本节点。
     */
    private static final String RELEASE_LOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] " +
            "then return redis.call('del', KEYS[1]) " +
            "else return 0 end";

    /**
     * Lua 原子续租脚本：仅当锁仍属于本节点时才续 TTL。
     * 若锁已因本节点卡死/网络分区被别人接管，返回 0，此时本节点不应再续（否则会踩掉新持有者）。
     */
    private static final String RENEW_LOCK_LUA =
            "if redis.call('get', KEYS[1]) == ARGV[1] " +
            "then return redis.call('expire', KEYS[1], ARGV[2]) " +
            "else return 0 end";

    /**
     * 锁续租间隔（秒）。取 TTL 的 1/3，允许连续丢失两次续租仍不失锁，
     * 容忍 GC 停顿与 Redis 短暂抖动。
     */
    private static final int LOCK_RENEW_INTERVAL_SEC = DynamicTaskScheduler.LOCK_TTL_SEC / 3;

    /**
     * 当前节点正在运行的任务映射。
     * key=taskId，value=运行上下文（含线程池、计数器、锁信息等）。
     * 用于幂等检查、stop 操作、live-stats 查询和优雅停机。
     */
    private final ConcurrentHashMap<Long, RunningExecution> runningMap = new ConcurrentHashMap<>();

    /** 同一 JVM 内按 taskId 串行化“检查 → 建执行记录 → 放入 runningMap”的整个启动过程。 */
    private final ConcurrentHashMap<Long, Object> startGuards = new ConcurrentHashMap<>();

    // =========================================================================
    // 公开接口
    // =========================================================================

    /**
     * 定时调度入口（来自 DynamicTaskScheduler）。
     *
     * @param task      要执行的预热任务
     * @param lockKey   Redis 分布式锁 key（如 warm:task:lock:1）
     * @param lockOwner 当前节点的 UUID，用于 Lua 原子释放
     */
    public boolean execute(WarmTaskEntity task, String lockKey, String lockOwner) {
        Object guard = startGuards.computeIfAbsent(task.getId(), ignored -> new Object());
        synchronized (guard) {
            return executeGuarded(task, lockKey, lockOwner);
        }
    }

    private boolean executeGuarded(WarmTaskEntity task, String lockKey, String lockOwner) {
        // 幂等检查：同一节点不重复运行同一任务
        if (runningMap.containsKey(task.getId())) {
            log.warn("[Engine] task={} already running on this node, skip", task.getId());
            // 本次竞争到了锁但任务已在跑，立即释放锁，让其他节点有机会接管
            if (lockKey != null) releaseLock(lockKey, lockOwner);
            return false;
        }

        // 校验端点可用性（被禁用的端点不执行）
        ModelEndpointEntity endpoint = endpointMapper.selectById(task.getEndpointId());
        if (endpoint == null || endpoint.getEnabled() != 1) {
            log.warn("[Engine] task={} endpoint={} unavailable, skip", task.getId(), task.getEndpointId());
            if (lockKey != null) releaseLock(lockKey, lockOwner);
            return false;
        }

        // 写入执行历史记录，status=RUNNING
        TaskExecutionEntity execution = buildExecution(task.getId());
        try {
            executionMapper.insert(execution);
        } catch (DuplicateKeyException e) {
            // 数据库唯一运行约束是最后一道防线：即便跨节点锁配置异常，也不能产生第二条 RUNNING。
            log.warn("[Engine] task={} already has a RUNNING execution, reject duplicate start", task.getId());
            if (lockKey != null) releaseLock(lockKey, lockOwner);
            return false;
        }
        warmTaskService.updateStatus(task.getId(), "RUNNING");
        // 启动本身就是"要跑"的新意图，作废掉之前的人工停止请求，否则下一轮恢复扫描会把它当成
        // "已被人工叫停"而拒绝补跑
        warmTaskService.clearStopRequest(task.getId());

        // -----------------------------------------------------------------------
        // 统计计数器：全部使用 AtomicLong，无锁高性能，多个 worker 线程并发累加
        // -----------------------------------------------------------------------
        AtomicLong totalRequests = new AtomicLong();
        AtomicLong successCount  = new AtomicLong();
        AtomicLong failCount     = new AtomicLong();
        AtomicLong totalTokens   = new AtomicLong();
        AtomicBoolean stopped    = new AtomicBoolean(false);
        long startTimeMs         = System.currentTimeMillis();

        // 最近 N 条调用明细，新记录 addFirst，超限时 removeLast，始终最新在前
        Deque<LiveStatsVO.RecentCall> recentCalls = new ArrayDeque<>(RECENT_CALL_LIMIT + 1);

        // -----------------------------------------------------------------------
        // 并发层：FixedThreadPool 限制同时飞行的 HTTP 请求数
        // threadCount 过小 → 队列积压，实际 TPS 打不满
        // threadCount 过大 → 线程栈内存浪费（每线程默认 ~1MB）
        // -----------------------------------------------------------------------
        ExecutorService workers = Executors.newFixedThreadPool(
                task.getThreadCount(),
                r -> new Thread(r, "warm-worker-" + task.getId() + "-" + System.nanoTime()));

        // -----------------------------------------------------------------------
        // 速率层：单线程 ScheduledExecutor 以纳秒精度定时向 workers 提交任务
        // periodNanos = 1s / tps，例如 tps=10 → 每 100ms 提交一次
        // -----------------------------------------------------------------------
        boolean indefinite = task.getDurationSeconds() == null || task.getDurationSeconds() == -1;
        long endTimeMs   = indefinite ? Long.MAX_VALUE
                                      : System.currentTimeMillis() + task.getDurationSeconds() * 1000L;
        long periodNanos = TimeUnit.MILLISECONDS.toNanos(1000) / task.getTps();

        ScheduledExecutorService rateScheduler = Executors.newSingleThreadScheduledExecutor(
                r -> new Thread(r, "warm-rate-" + task.getId()));
        // Redis 快照、锁续租和到期收尾可能发生网络/数据库阻塞，必须与请求发射时钟隔离，
        // 否则每秒发布实时统计会直接造成压测 TPS 抖动。
        ScheduledExecutorService controlScheduler = Executors.newSingleThreadScheduledExecutor(
                r -> new Thread(r, "warm-control-" + task.getId()));

        ScheduledFuture<?> rateFuture = rateScheduler.scheduleAtFixedRate(() -> {
            // 时间到或已被 stop，不再提交新任务（已提交的继续跑完）
            if (stopped.get() || System.currentTimeMillis() >= endTimeMs) return;

            workers.submit(() -> {
                totalRequests.incrementAndGet();
                CallResult result = llmHttpClient.call(endpoint, task.getRequestBody());

                if (result.success()) {
                    successCount.incrementAndGet();
                    totalTokens.addAndGet(result.totalTokens());
                } else {
                    failCount.incrementAndGet();
                }

                // 写入调用明细环形缓冲（最多保留 RECENT_CALL_LIMIT 条）
                LiveStatsVO.RecentCall entry = new LiveStatsVO.RecentCall(
                        LocalDateTime.now().format(TIME_FMT),
                        result.success(), result.latencyMs(),
                        result.totalTokens(), result.errorMessage());
                synchronized (recentCalls) {
                    recentCalls.addFirst(entry);
                    if (recentCalls.size() > RECENT_CALL_LIMIT) recentCalls.removeLast();
                }
            });
        }, 0, periodNanos, TimeUnit.NANOSECONDS);

        // 保存运行上下文，供 stop/live-stats/优雅停机使用
        runningMap.put(task.getId(), new RunningExecution(
                rateFuture, rateScheduler, controlScheduler, workers, execution.getId(),
                totalRequests, successCount, failCount, totalTokens, stopped,
                startTimeMs, recentCalls, lockKey, lockOwner));

        // 实时统计不再局限于本 JVM：写入短 TTL Redis 快照，前端请求落到任意 Pod 都能读到。
        controlScheduler.scheduleAtFixedRate(() -> publishLiveStats(task.getId()),
                0, LIVE_STATS_PUBLISH_INTERVAL_SEC, TimeUnit.SECONDS);

        // 执行锁是短租约（见 DynamicTaskScheduler.LOCK_TTL_SEC），运行期必须持续续租；
        // 本节点一旦崩溃就不再续租，锁很快自然过期，别的节点才能接管这个窗口。
        if (lockKey != null) {
            controlScheduler.scheduleAtFixedRate(() -> renewLock(lockKey, lockOwner),
                    LOCK_RENEW_INTERVAL_SEC, LOCK_RENEW_INTERVAL_SEC, TimeUnit.SECONDS);
        }

        // 固定时长任务：到期后由 rateScheduler 自动触发收尾
        if (!indefinite) {
            controlScheduler.schedule(
                    () -> finishExecution(task.getId(), execution.getId(), "SUCCESS",
                            totalRequests, successCount, failCount, totalTokens),
                    task.getDurationSeconds() * 1000L, TimeUnit.MILLISECONDS);
        }
        // durationSeconds=-1 的长期任务：只能通过 stop() 或优雅停机结束
        return true;
    }

    /**
     * 手动停止运行中的任务（人工意图）。收口状态为 {@code STOPPED}，
     * 恢复补跑会据此判定"这是人工叫停的，本窗口内不要再拉起来"。
     */
    public void stop(Long taskId) {
        stopInternal(taskId, "STOPPED");
    }

    /**
     * 因进程停机而中断任务（非人工意图）。收口状态为 {@code INTERRUPTED}。
     *
     * <p><b>必须与 {@link #stop} 区分开</b>：两者都是"任务不跑了"，但语义完全相反——
     * 人工停止要被尊重（本窗口不再补跑），停机中断则必须能被恢复扫描重新拉起来。
     * 早期实现里优雅停机也写 {@code STOPPED}，导致<b>每次正常重启/滚动发布</b>都会被恢复逻辑
     * 误判成"用户主动停的"而拒绝补跑，任务在整个窗口内再也起不来——这正是 K8s 滚动发布的常态路径。
     */
    private void interrupt(Long taskId) {
        stopInternal(taskId, "INTERRUPTED");
    }

    private void stopInternal(Long taskId, String finalStatus) {
        RunningExecution running = runningMap.get(taskId);
        if (running == null) {
            // 本节点内存里没有它。可能是①跑在别的节点上（由那个节点的 stop 处理，这里不越权），
            // 或②进程猝死留下的僵尸记录——后者必须能被"停止"按钮清掉，否则任务状态会一直卡在
            // RUNNING、前端连「触发」按钮都不显示，等于这个任务被永久锁死。
            int closed = reconcileOrphans(taskId);
            if (closed > 0) {
                log.warn("[Engine] task={} not running here; closed {} zombie execution record(s)", taskId, closed);
            } else if (!hasLiveExecution(taskId)) {
                // 没有任何存活执行，但任务状态可能还卡着，顺手复位
                warmTaskService.updateStatus(taskId, "IDLE");
            }
            return;
        }
        // 先标记停止，防止 rateScheduler 在 finishExecution 执行期间继续提交任务
        running.stopped().set(true);
        finishExecution(taskId, running.executionId(),
                finalStatus, running.totalRequests(), running.successCount(),
                running.failCount(), running.totalTokens());
    }

    /**
     * 查询任务是否在本节点运行中（仅本节点视角，不跨节点）。
     */
    public boolean isRunning(Long taskId) {
        return runningMap.containsKey(taskId);
    }

    /**
     * 获取运行中任务的实时统计数据，供前端轮询展示。
     * 直接读取内存中的 AtomicLong，零 DB 开销。
     */
    public LiveStatsVO getLiveStats(Long taskId) {
        RunningExecution running = runningMap.get(taskId);
        if (running != null) {
            return snapshot(running);
        }

        // 请求可能被 K8s Service 转到非执行 Pod，从 Redis 读取执行节点发布的快照。
        try {
            String executionId = cacheProvider.get(LIVE_STATS_TASK_POINTER_PREFIX + taskId);
            if (executionId != null) {
                String json = cacheProvider.get(LIVE_STATS_EXEC_PREFIX + executionId);
                if (json != null) return objectMapper.readValue(json, LiveStatsVO.class);
            }
        } catch (Exception e) {
            log.warn("[Engine] task={} read remote live stats failed: {}", taskId, e.getMessage());
        }

        LiveStatsVO vo = new LiveStatsVO();
        vo.setRunning(false);
        return vo;
    }

    private LiveStatsVO snapshot(RunningExecution running) {
        LiveStatsVO vo = new LiveStatsVO();
        long total   = running.totalRequests().get();
        long success = running.successCount().get();
        long fail    = running.failCount().get();
        long tokens  = running.totalTokens().get();
        long elapsed = System.currentTimeMillis() - running.startTimeMs();

        vo.setExecutionId(running.executionId());
        vo.setNodeIp(nodeRegistry.getSelfIp());
        vo.setRunning(true);
        vo.setTotalRequests(total);
        vo.setSuccessCount(success);
        vo.setFailCount(fail);
        // 成功率：保留一位小数，如 98.3%
        vo.setSuccessRate(total == 0 ? 0.0 : Math.round(success * 1000.0 / total) / 10.0);
        vo.setTotalTokens(tokens);
        vo.setElapsedMs(elapsed);
        // 当前 TPS：总请求数 / 已运行秒数，保留一位小数
        vo.setCurrentTps(elapsed == 0 ? 0.0 : Math.round(total * 10.0 / (elapsed / 1000.0)) / 10.0);

        // 拷贝快照，避免调用方持有对 recentCalls 的引用
        List<LiveStatsVO.RecentCall> snapshot;
        synchronized (running.recentCalls()) {
            snapshot = new ArrayList<>(running.recentCalls());
        }
        vo.setRecentCalls(snapshot);
        return vo;
    }

    private void publishLiveStats(Long taskId) {
        RunningExecution running = runningMap.get(taskId);
        if (running == null) return;
        try {
            LiveStatsVO stats = snapshot(running);
            String executionId = String.valueOf(running.executionId());
            cacheProvider.setex(LIVE_STATS_EXEC_PREFIX + executionId,
                    LIVE_STATS_TTL_SEC, objectMapper.writeValueAsString(stats));
            cacheProvider.setex(LIVE_STATS_TASK_POINTER_PREFIX + taskId,
                    LIVE_STATS_TTL_SEC, executionId);
        } catch (Exception e) {
            // Redis 快照失败不影响压测本身，本节点仍可直接读取内存统计。
            log.warn("[Engine] task={} publish live stats failed: {}", taskId, e.getMessage());
        }
    }

    private void clearLiveStats(Long taskId, Long executionId) {
        try {
            cacheProvider.del(LIVE_STATS_EXEC_PREFIX + executionId);
            cacheProvider.eval(DELETE_STATS_POINTER_LUA,
                    Collections.singletonList(LIVE_STATS_TASK_POINTER_PREFIX + taskId),
                    Collections.singletonList(String.valueOf(executionId)));
        } catch (Exception e) {
            log.warn("[Engine] task={} clear live stats failed: {}", taskId, e.getMessage());
        }
    }

    // =========================================================================
    // 内部方法
    // =========================================================================

    /**
     * 任务收尾：关闭线程池、更新 DB 执行记录、释放 Redis 锁、恢复任务状态为 IDLE。
     * 由三个入口调用：到期自动结束、手动 stop、优雅停机。
     */
    private void finishExecution(Long taskId, Long executionId, String finalStatus,
                                  AtomicLong totalRequests, AtomicLong successCount,
                                  AtomicLong failCount, AtomicLong totalTokens) {
        RunningExecution running = runningMap.get(taskId);
        boolean removedCurrent = running != null
                && Objects.equals(running.executionId(), executionId)
                && runningMap.remove(taskId, running);
        if (removedCurrent) {
            running.stopped().set(true);
            // cancel(false)：不中断正在执行的调度任务，但不再触发新的
            running.rateFuture().cancel(false);
            // shutdownNow：向线程发送中断信号，等待线程响应（HTTP 阻塞线程可能不会立即停止）
            running.rateScheduler().shutdownNow();
            running.controlScheduler().shutdownNow();
            running.workers().shutdownNow();

            // 释放分布式锁
            if (running.lockKey() != null) {
                releaseLock(running.lockKey(), running.lockOwner());
            }
        }

        // 将最终统计写回 DB
        int updated = executionMapper.update(null, new LambdaUpdateWrapper<TaskExecutionEntity>()
                .eq(TaskExecutionEntity::getId, executionId)
                .eq(TaskExecutionEntity::getStatus, "RUNNING")
                .set(TaskExecutionEntity::getEndTime, LocalDateTime.now())
                .set(TaskExecutionEntity::getTotalRequests, totalRequests.get())
                .set(TaskExecutionEntity::getSuccessCount, successCount.get())
                .set(TaskExecutionEntity::getFailCount, failCount.get())
                .set(TaskExecutionEntity::getTotalTokens, totalTokens.get())
                .set(TaskExecutionEntity::getStatus, finalStatus));

        clearLiveStats(taskId, executionId);

        // stop 与到期回调可能在同一瞬间竞争，只有第一个终态更新生效；若已有新执行接管，不能复位为 IDLE。
        if (updated > 0 && !hasLiveExecution(taskId)) {
            warmTaskService.updateStatus(taskId, "IDLE");
        }
        log.info("[Engine] task={} finished status={} requests={} tokens={}",
                taskId, finalStatus, totalRequests.get(), totalTokens.get());
    }

    /** 续租执行锁；锁已不属于本节点时静默放弃（说明本节点被判定失联、任务已被接管） */
    private void renewLock(String lockKey, String lockOwner) {
        try {
            Object result = cacheProvider.eval(
                    RENEW_LOCK_LUA,
                    Collections.singletonList(lockKey),
                    Arrays.asList(lockOwner, String.valueOf(DynamicTaskScheduler.LOCK_TTL_SEC)));
            if (!Long.valueOf(1L).equals(result)) {
                log.warn("[Engine] lock key={} no longer owned by this node, renew skipped", lockKey);
            }
        } catch (Exception e) {
            // 续租失败不中断任务：Redis 抖动是常态，还有两次重试机会（TTL = 3 倍续租间隔）
            log.warn("[Engine] failed to renew lock key={}: {}", lockKey, e.getMessage());
        }
    }

    /**
     * 通过 Lua 脚本原子释放 Redis 锁。
     * 原子性保证：get + del 在同一 Lua 调用中执行，不存在 TOCTOU 竞争。
     */
    private void releaseLock(String lockKey, String lockOwner) {
        try {
            Object result = cacheProvider.eval(
                    RELEASE_LOCK_LUA,
                    Collections.singletonList(lockKey),
                    Collections.singletonList(lockOwner));
            if (Long.valueOf(1L).equals(result)) {
                log.info("[Engine] released lock key={}", lockKey);
            } else {
                log.warn("[Engine] lock key={} not owned by this node or already expired", lockKey);
            }
        } catch (Exception e) {
            log.error("[Engine] failed to release lock key={}: {}", lockKey, e.getMessage());
        }
    }

    // =========================================================================
    // 执行记录心跳与状态收敛
    //
    // 设计前提：真正知道"任务在不在跑"的只有各 JVM 内存里的 runningMap，进程一死就没了。
    // 库里的 llmw_task_execution.status 和 llmw_warm_task.status 都只是它的投影，
    // 必须有机制把投影拉回真相，否则就会出现"页面显示运行中、live-stats 却全 0"的僵尸态。
    //
    // 判活方式的演进（三次踩坑后的结论）：拿"节点身份"当判活信号在容器环境下根本不成立——
    // Pod 重建后 IP 会变（旧记录带老 IP，新进程按自己的 IP 匹配不上）、原地重启 IP 又不变
    // （旧记录看起来永远存活）、手动触发不走 Redis 锁（锁判活不可用）、业务区节点不注册心跳
    // （存活列表里根本没有它）。每补一个特例就多一个漏洞。
    //
    // 现在改为【执行记录自证存活】：正在跑的节点每 EXECUTION_HEARTBEAT_SEC 秒刷新自己那几条
    // RUNNING 记录的 update_time；超过 EXECUTION_STALE_SEC 没刷新的就是孤儿。这个判定与 IP、
    // Redis 锁、节点注册表全部无关，因此上面四种情况以及 Redis 故障时的误杀风险一并消除。
    // =========================================================================

    /**
     * 执行记录心跳：把本节点正在跑的执行记录的 {@code update_time} 刷新为当前时间。
     *
     * <p>故意<b>不</b>受 {@code warm.scheduler.enabled} 门控——它只证明"我还在跑"，
     * 与要不要调度无关；业务区节点、本地开发环境同样需要，手动触发的任务也要靠它。
     */
    @Scheduled(fixedRate = EXECUTION_HEARTBEAT_SEC * 1000L)
    public void heartbeatRunningExecutions() {
        if (runningMap.isEmpty()) return;
        LocalDateTime now = LocalDateTime.now();
        for (RunningExecution running : runningMap.values()) {
            try {
                executionMapper.update(null, new LambdaUpdateWrapper<TaskExecutionEntity>()
                        .eq(TaskExecutionEntity::getId, running.executionId())
                        .eq(TaskExecutionEntity::getStatus, "RUNNING")
                        .set(TaskExecutionEntity::getUpdateTime, now));
            } catch (Exception e) {
                // 心跳失败不影响任务本身，还有两次重试机会（超时阈值 = 3 倍心跳间隔）
                log.warn("[Engine] execution={} heartbeat failed: {}", running.executionId(), e.getMessage());
            }
        }
        enforceStopRequests();
    }

    /**
     * 执行跨节点停止：停止请求由接到 HTTP 请求的那个节点写在任务表上，
     * 真正在跑这个任务的节点（可能是另一个 Pod）在心跳时发现并停止。
     *
     * <p>没有这一步的话，用户在 A 节点点「停止」、任务却跑在 B 节点上时，按钮是完全不生效的。
     */
    private void enforceStopRequests() {
        for (Long taskId : new ArrayList<>(runningMap.keySet())) {
            try {
                RunningExecution running = runningMap.get(taskId);
                if (running == null) continue;
                WarmTaskEntity task = warmTaskService.getEntityById(taskId);
                if (task == null || task.getStopRequestedAt() == null) continue;
                long requestedMs = task.getStopRequestedAt()
                        .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
                // 只响应"本次执行启动之后"发出的停止请求，避免被历史遗留的旧请求误停
                if (requestedMs >= running.startTimeMs()) {
                    log.info("[Engine] task={} stop requested (possibly from another node), stopping here", taskId);
                    stop(taskId);
                }
            } catch (Exception e) {
                log.warn("[Engine] task={} enforce stop request failed: {}", taskId, e.getMessage());
            }
        }
    }

    /**
     * 状态收敛：把库里的僵尸状态拉回与内存一致。启动时立即执行一次，此后周期性兜底。
     *
     * <p>同样<b>不</b>受 {@code warm.scheduler.enabled} 门控：它只做数据收口、绝不启动任何任务，
     * 在哪个节点上跑都是安全的。之前挂在 {@code recoverySweep} 里导致业务区与本地开发环境
     * （两者 scheduler 都是关的）永远不会收口，僵尸记录能一直挂着。
     */
    @PostConstruct
    @Scheduled(fixedRate = EXECUTION_HEARTBEAT_SEC * 1000L, initialDelay = EXECUTION_HEARTBEAT_SEC * 1000L)
    public void reconcileState() {
        try {
            int closed = reconcileOrphans(null);
            int reset = resetStaleTaskStatus();
            if (closed > 0 || reset > 0) {
                log.warn("[Engine] reconciled {} orphaned execution(s), reset {} stale task status", closed, reset);
            }
        } catch (Exception e) {
            log.error("[Engine] state reconcile failed: {}", e.getMessage(), e);
        }
    }

    /**
     * 把心跳已过期的 RUNNING 执行记录收口为 FAILED，并将对应任务状态复位为 IDLE。
     *
     * <p>多副本安全性：别的节点正在跑的记录心跳是新鲜的，天然不会落入筛选范围，
     * 不需要（也不应该）再去看它的 IP 或节点存活列表。
     *
     * @param taskId 只处理该任务；传 {@code null} 表示全表扫描
     * @return 实际收口的执行记录条数
     */
    public int reconcileOrphans(Long taskId) {
        LambdaQueryWrapper<TaskExecutionEntity> wrapper = new LambdaQueryWrapper<TaskExecutionEntity>()
                .eq(TaskExecutionEntity::getStatus, "RUNNING")
                // 心跳不在有效区间内即视为孤儿：为空（机制上线前的历史记录）、太旧（节点已死）、
                // 或离谱地超前（不是按应用时钟写的脏数据，不能采信）
                .and(w -> w.isNull(TaskExecutionEntity::getUpdateTime)
                           .or().lt(TaskExecutionEntity::getUpdateTime, heartbeatFloor())
                           .or().gt(TaskExecutionEntity::getUpdateTime, heartbeatCeiling()));
        if (taskId != null) wrapper.eq(TaskExecutionEntity::getTaskId, taskId);

        List<TaskExecutionEntity> candidates = executionMapper.selectList(wrapper);
        if (candidates.isEmpty()) return 0;

        List<TaskExecutionEntity> orphans = candidates.stream()
                // 只能保护 runningMap 里【同一个 executionId】。旧代码按 taskId 整体跳过，导致同一任务
                // 并发启动产生的另外两条 RUNNING 永远无法收口（本轮线上正好复现为 24/25/26 三条）。
                .filter(e -> {
                    RunningExecution local = runningMap.get(e.getTaskId());
                    return local == null || !Objects.equals(local.executionId(), e.getId());
                })
                .collect(Collectors.toList());
        return closeAll(orphans, "节点失联或服务重启，执行被中断");
    }

    /** 心跳有效区间下界：早于它说明节点已失联 */
    private static LocalDateTime heartbeatFloor() {
        return LocalDateTime.now().minusSeconds(EXECUTION_STALE_SEC);
    }

    /** 心跳有效区间上界：晚于它说明这个值不是按应用时钟写的（见 {@link #HEARTBEAT_FUTURE_TOLERANCE_SEC}） */
    private static LocalDateTime heartbeatCeiling() {
        return LocalDateTime.now().plusSeconds(HEARTBEAT_FUTURE_TOLERANCE_SEC);
    }

    /**
     * 复位"任务表说自己 RUNNING、但已经没有任何存活执行记录"的僵尸状态。
     *
     * <p>{@code llmw_warm_task.status} 是执行状态的冗余投影，除了随执行开始/结束更新外，
     * 还可能因为进程猝死停在 RUNNING。它一旦卡住，前端会一直显示"运行中"、隐藏「触发」按钮，
     * 任务再也没法手动拉起。这里做最终兜底。
     *
     * @return 被复位的任务数
     */
    private int resetStaleTaskStatus() {
        List<WarmTaskEntity> claimingRunning = warmTaskService.listByStatus("RUNNING");
        if (claimingRunning.isEmpty()) return 0;

        int reset = 0;
        for (WarmTaskEntity task : claimingRunning) {
            if (runningMap.containsKey(task.getId())) continue;          // 本节点确实在跑
            if (hasLiveExecution(task.getId())) continue;                // 别的节点在跑
            warmTaskService.updateStatus(task.getId(), "IDLE");
            log.warn("[Engine] task={}[{}] status stuck at RUNNING with no live execution, reset to IDLE",
                    task.getId(), task.getName());
            reset++;
        }
        return reset;
    }

    /** 是否存在心跳仍在有效区间内的 RUNNING 执行记录（即确有某个节点在跑，不限于本节点） */
    private boolean hasLiveExecution(Long taskId) {
        return executionMapper.selectCount(new LambdaQueryWrapper<TaskExecutionEntity>()
                .eq(TaskExecutionEntity::getTaskId, taskId)
                .eq(TaskExecutionEntity::getStatus, "RUNNING")
                .between(TaskExecutionEntity::getUpdateTime, heartbeatFloor(), heartbeatCeiling())) > 0;
    }

    /** 把这些执行记录收口为 FAILED 并把对应任务复位为 IDLE，返回实际写成功的条数 */
    private int closeAll(List<TaskExecutionEntity> executions, String errorMsg) {
        LocalDateTime now = LocalDateTime.now();
        int closed = 0;
        for (TaskExecutionEntity execution : executions) {
            int rows = executionMapper.update(null, new LambdaUpdateWrapper<TaskExecutionEntity>()
                    .eq(TaskExecutionEntity::getId, execution.getId())
                    .eq(TaskExecutionEntity::getStatus, "RUNNING")   // 乐观校验，避免与并发收尾互相覆盖
                    .set(TaskExecutionEntity::getEndTime, now)
                    .set(TaskExecutionEntity::getStatus, "FAILED")
                    .set(TaskExecutionEntity::getErrorMsg, errorMsg));
            if (rows > 0) {
                // 同一任务若还有另一条真正存活的执行（例如升级前并发启动留下的重复行），
                // 这里只关闭重复记录，不能把任务主状态错误复位成 IDLE。
                if (!hasLiveExecution(execution.getTaskId())) {
                    warmTaskService.updateStatus(execution.getTaskId(), "IDLE");
                }
                closed++;
            }
        }
        return closed;
    }

    /**
     * 该任务是否正在某个节点上执行（跨节点视角，与 {@link #isRunning} 的本节点视角不同）。
     * 判据同样是执行记录的心跳新鲜度，与节点 IP 无关。
     */
    public boolean isRunningOnAliveNode(Long taskId) {
        return runningMap.containsKey(taskId) || hasLiveExecution(taskId);
    }

    /**
     * 优雅停机：Spring 容器关闭时调用，确保所有运行中任务正常收尾。
     * 防止 Pod 重启后 task_execution 状态长期停留在 RUNNING。
     */
    @PreDestroy
    public void onShutdown() {
        if (runningMap.isEmpty()) return;
        log.info("[Engine] shutdown — interrupting {} running task(s)", runningMap.size());
        // 用 interrupt 而非 stop：这是进程要走了，不是人工叫停，重启后必须能被恢复扫描接着拉起来
        new ArrayList<>(runningMap.keySet()).forEach(taskId -> {
            if (runningMap.containsKey(taskId)) interrupt(taskId);
        });
    }

    /** 构建初始执行记录（status=RUNNING） */
    private TaskExecutionEntity buildExecution(Long taskId) {
        LocalDateTime now = LocalDateTime.now();
        TaskExecutionEntity execution = new TaskExecutionEntity();
        execution.setTaskId(taskId);
        execution.setStartTime(now);
        // 必须显式写：update_time 是心跳时间戳，不能落到 DDL 的 DEFAULT CURRENT_TIMESTAMP
        // （那是数据库时钟，与判活用的应用时钟可能差好几个时区）。见 HEARTBEAT_FUTURE_TOLERANCE_SEC
        execution.setUpdateTime(now);
        execution.setTotalRequests(0L);
        execution.setSuccessCount(0L);
        execution.setFailCount(0L);
        execution.setTotalTokens(0L);
        execution.setStatus("RUNNING");
        execution.setNodeIp(nodeRegistry.getSelfIp());
        execution.setIsDel("0");
        execution.setCreateTime(LocalDateTime.now());
        return execution;
    }

    // =========================================================================
    // 运行上下文（不可变记录，存储单次任务执行的所有运行时状态）
    // =========================================================================

    /**
     * 单次任务执行的运行时上下文，存储于 runningMap。
     *
     * @param rateFuture    速率调度器的 Future，用于取消定时提交
     * @param rateScheduler 速率调度器本体，用于关闭
     * @param controlScheduler Redis 快照、锁续租和到期收尾调度器，与请求发射隔离
     * @param workers       工作线程池，真正执行 HTTP 调用
     * @param executionId   task_execution 表的主键，收尾时更新该行
     * @param totalRequests 累计提交请求数
     * @param successCount  成功次数
     * @param failCount     失败次数
     * @param totalTokens   累计 token 数
     * @param stopped       停止信号，速率调度器检测到后不再提交新任务
     * @param startTimeMs   启动时间戳，用于计算已运行时长和当前 TPS
     * @param recentCalls   最近 N 条调用明细（最新在前），synchronized 保护
     * @param lockKey       Redis 锁 key
     * @param lockOwner     持锁节点 UUID，Lua 脚本释放时用于验证归属
     */
    private record RunningExecution(
            ScheduledFuture<?> rateFuture,
            ScheduledExecutorService rateScheduler,
            ScheduledExecutorService controlScheduler,
            ExecutorService workers,
            Long executionId,
            AtomicLong totalRequests,
            AtomicLong successCount,
            AtomicLong failCount,
            AtomicLong totalTokens,
            AtomicBoolean stopped,
            long startTimeMs,
            Deque<LiveStatsVO.RecentCall> recentCalls,
            String lockKey,
            String lockOwner)
    {}
}
