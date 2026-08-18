package com.pab.ficc.ibp.modelgate.server.scheduler;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pab.framework.redis.CacheProvider;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 多节点存活注册表，供 {@link DynamicTaskScheduler} 做任务的节点分配。
 *
 * <p>实现方式：单个 Redis key 存一份 {@code {ip: 最近心跳时间戳}} 的 JSON，每个节点每 5s
 * 用 Lua 脚本原子地"读旧值→过滤失效条目→写入自己→SETEX 回写"，只依赖 {@link CacheProvider}
 * 已白名单的 {@code get}/{@code eval} 两个方法，不新增接口方法——避免合并到内网时因本地新增的
 * Java 方法在真实 {@code com.pab.framework:redis} SDK 里不存在同名方法而编译失败（见
 * {@code CacheProvider} 类注释：内网合并时该文件会被替换为真实 SDK 提供的完整接口）。
 *
 * <p>依赖 Redis 内置的 {@code cjson} 库（标准 Lua 沙箱自带，非插件），因此对本地 Jedis 直连和
 * 内网真实 Redis 集群同样有效——{@code eval} 只是把脚本转发给 Redis 服务端执行，与客户端 SDK
 * 无关。
 */
@Slf4j
@Component
public class NodeRegistry {

    private static final String REGISTRY_KEY = "warm:nodes:registry";

    /** 心跳间隔（毫秒） */
    private static final long HEARTBEAT_INTERVAL_MS = 5_000;

    /** 存活判定窗口：心跳间隔的 3 倍，容忍网络抖动/GC 停顿 */
    private static final long ALIVE_WINDOW_MS = HEARTBEAT_INTERVAL_MS * 3;

    /** 注册表 key 的 Redis TTL（秒）：所有节点都挂掉时整份数据自然过期，不留垃圾 */
    private static final int REGISTRY_TTL_SEC = 60;

    private static final String HEARTBEAT_LUA =
            "local raw = redis.call('GET', KEYS[1]) " +
            "local now = tonumber(ARGV[2]) " +
            "local window = tonumber(ARGV[4]) " +
            "local entries = {} " +
            "if raw then " +
            "  local ok, decoded = pcall(cjson.decode, raw) " +
            "  if ok and type(decoded) == 'table' then " +
            "    for ip, ts in pairs(decoded) do " +
            "      if now - tonumber(ts) <= window then entries[ip] = tonumber(ts) end " +
            "    end " +
            "  end " +
            "end " +
            "entries[ARGV[1]] = now " +
            "local json = cjson.encode(entries) " +
            "redis.call('SETEX', KEYS[1], ARGV[3], json) " +
            "return json";

    private final CacheProvider cacheProvider;
    private final ObjectMapper objectMapper;

    @Getter
    private final String selfIp;

    @Value("${warm.scheduler.enabled:false}")
    private boolean schedulerEnabled;

    public NodeRegistry(CacheProvider cacheProvider, ObjectMapper objectMapper) {
        this.cacheProvider = cacheProvider;
        this.objectMapper = objectMapper;
        this.selfIp = resolveSelfIp();
    }

    @Scheduled(fixedRate = HEARTBEAT_INTERVAL_MS)
    public void heartbeat() {
        if (!schedulerEnabled) return;
        try {
            cacheProvider.eval(HEARTBEAT_LUA, List.of(REGISTRY_KEY),
                    List.of(selfIp, String.valueOf(System.currentTimeMillis()),
                            String.valueOf(REGISTRY_TTL_SEC), String.valueOf(ALIVE_WINDOW_MS)));
        } catch (Exception e) {
            log.warn("[NodeRegistry] heartbeat failed: {}", e.getMessage());
        }
    }

    /**
     * 当前存活节点 IP 列表（心跳窗口内）。Redis 不可达或注册表为空时兜底返回仅含自身的列表，
     * 保证调度器在 Redis 抖动时至少能继续在本节点执行，不会因为读不到"存活列表"就整体停摆。
     */
    public List<String> aliveNodes() {
        try {
            String raw = cacheProvider.get(REGISTRY_KEY);
            if (raw == null || raw.isBlank()) return List.of(selfIp);
            Map<String, Long> registry = objectMapper.readValue(raw, new TypeReference<Map<String, Long>>() {});
            long now = System.currentTimeMillis();
            List<String> alive = registry.entrySet().stream()
                    .filter(e -> now - e.getValue() <= ALIVE_WINDOW_MS)
                    .map(Map.Entry::getKey)
                    .collect(Collectors.toList());
            return alive.isEmpty() ? List.of(selfIp) : alive;
        } catch (Exception e) {
            log.warn("[NodeRegistry] read registry failed: {}", e.getMessage());
            return List.of(selfIp);
        }
    }

    /** 优先取 K8s Downward API 注入的 POD_IP，取不到则回退本机网络接口地址 */
    private static String resolveSelfIp() {
        String podIp = System.getenv("POD_IP");
        if (podIp != null && !podIp.isBlank()) return podIp;
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
