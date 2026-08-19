package com.pab.ficc.ibp.modelgate.server.scheduler;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pab.framework.redis.CacheProvider;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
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

    /**
     * 全部注册在案的节点及其最近心跳时间戳（含已失联的），供健康检查页面展示。
     * 与 {@link #aliveNodes()} 的区别：这里不过滤，调用方自行按 {@link #aliveWindowMs()} 判断健康与否。
     */
    public Map<String, Long> registrySnapshot() {
        try {
            String raw = cacheProvider.get(REGISTRY_KEY);
            if (raw == null || raw.isBlank()) return Map.of();
            return objectMapper.readValue(raw, new TypeReference<Map<String, Long>>() {});
        } catch (Exception e) {
            log.warn("[NodeRegistry] read registry failed: {}", e.getMessage());
            return Map.of();
        }
    }

    /** 存活判定窗口（毫秒），供展示层标注"健康 / 失联" */
    public static long aliveWindowMs() {
        return ALIVE_WINDOW_MS;
    }

    /**
     * 探测本机 IP，全程在程序内完成，不依赖 K8s Downward API 之类的环境变量注入，
     * 部署侧零配置。
     *
     * <p>先试 {@link InetAddress#getLocalHost()}，绝大多数情况（含 K8s Pod）直接命中 Pod IP。
     * 少数容器镜像的 {@code /etc/hosts} 会把主机名映射到回环地址，这时它返回 127.0.0.1，
     * 拿来当节点身份会导致所有副本"同名"、分配与存活判断全部失准，因此加一层校验：
     * 结果不可用时遍历网卡，取第一块「已启用、非回环、非子接口」网卡上的 IPv4 地址。
     */
    private static String resolveSelfIp() {
        try {
            InetAddress local = InetAddress.getLocalHost();
            if (isUsable(local)) return local.getHostAddress();
        } catch (Exception e) {
            log.debug("[NodeRegistry] getLocalHost failed, fall back to NIC scan: {}", e.getMessage());
        }
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback() || nic.isVirtual()) continue;
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    if (isUsable(addr)) return addr.getHostAddress();
                }
            }
        } catch (Exception e) {
            log.error("[NodeRegistry] failed to resolve local ip from NICs: {}", e.getMessage());
        }
        // 兜底：宁可用固定占位串也不要抛异常导致启动失败，日志里能看出来是探测失败
        log.error("[NodeRegistry] cannot determine local ip, node identity degraded to 'unknown'");
        return "unknown";
    }

    /** IPv4 且非回环 / 非 0.0.0.0 / 非 169.254.x.x 链路本地地址，才可用作节点身份 */
    private static boolean isUsable(InetAddress addr) {
        return addr instanceof Inet4Address
                && !addr.isLoopbackAddress()
                && !addr.isAnyLocalAddress()
                && !addr.isLinkLocalAddress();
    }
}
