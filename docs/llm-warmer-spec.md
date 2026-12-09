# llm-warmer 需求规范与迁移指引

> 本文档记录 llm-warmer 的完整需求、接口规范、技术决策及合并到 modelgate 时的迁移要点。
> 供内部团队接手、扩展、合并使用。

---

## 一、项目背景

内部部署了多个大语言模型，白天正常业务调用时 GPU 利用率不足 40%，tokens 产出偏低，效能团队要求治理。

**解决思路：** 在夜间或低峰期通过定时调度，向模型端点发起批量 HTTP 调用，提高 GPU 利用率和 tokens 产出。

---

## 二、功能模块

### 2.1 模型端点管理（llmw_model_endpoint）

| 字段 | 说明 |
|---|---|
| `base_url` | 完整请求地址，由用户填写，**不自动拼接路径** |
| `http_method` | GET 或 POST，用户选择 |
| `api_key` | 自动添加 `Authorization: Bearer {key}` 请求头 |
| `request_headers` | 自定义请求头，JSON 对象字符串，支持动态增删 |
| `model_name` | 仅展示用标签，不参与请求构造 |
| `enabled` | 0=禁用 1=启用 |

> `api_key` 不通过 VO 返回给前端，避免敏感信息泄露。

### 2.2 预热任务管理（llmw_warm_task）

| 字段 | 说明 |
|---|---|
| `cron_expr` | Cron 表达式，支持前端时间窗口模式自动生成 |
| `schedule_mode` | Cron 编辑器模式：POINT / WINDOW，用于再次编辑时精确回显 |
| `window_start/window_end/window_freq` | 时间窗口编辑器原始值；仅 WINDOW 模式使用 |
| `tps` | 每秒请求数（所有线程合计），由调度器控制速率 |
| `thread_count` | 并发线程数（最大同时在途请求数），独立控制并发 |
| `duration_seconds` | 持续时长（秒）；**-1 表示长期运行，手动停止** |
| `request_body` | 完整请求体 JSON |
| `status` | IDLE / RUNNING / STOPPED |

**TPS 与并发的实现原理：**
- `ScheduledExecutorService`（单线程）按 `1_000_000_000 / tps` 纳秒间隔提交任务 → 控制速率
- `FixedThreadPool(threadCount)` 限制同时飞行的请求数 → 控制并发
- 两者独立：TPS 控制发送频率，threadCount 控制排队深度
- 最优配置参考 Little's Law：`threadCount ≈ tps × 平均响应时间(秒)`

**Cron 时间窗口模式（前端辅助生成）：**
- 用户选择开始/结束时间，自动生成 `0 {mm} {HH} ? * MON-FRI` 格式
- 跨天处理：`endTotal <= startTotal` 时 `durationSeconds += 1440 * 60`
- 保存时同时持久化编辑器模式、时间范围和周期；再次编辑先查详情接口，再按这些原值恢复。
  `cron_expr + duration_seconds` 可能对应多种编辑选择，不能作为无损反推依据。

### 2.3 执行历史（llmw_task_execution）

每次任务执行写入一条记录，字段：`total_requests`、`success_count`、`fail_count`、`total_tokens`、`status`（RUNNING / SUCCESS / STOPPED / INTERRUPTED / FAILED）。生成列 `running_task_id` 配合唯一索引保证同一 `task_id` 最多存在一条 RUNNING 记录。

### 2.4 测试请求

- 入口：新增/编辑预热任务弹窗内的「🧪 测试请求」按钮
- 接口：`POST /test/request`，body 含 `endpointId` + `requestBody`
- 页面可查看经当前端点调用得到的响应、耗时和 Token。常规运行日志只记录端点 ID、耗时、状态与 Token。
- 批量预热调用路径：**不记录请求体/响应体日志**（高频调用，无意义）

### 2.5 实时监控（Live Stats）

- 接口：`GET /tasks/live-stats?id={taskId}`
- 执行节点从内存 `AtomicLong` 取快照并每秒写入短 TTL Redis；接口落到执行 Pod 时直接读内存，
  落到其他 Pod 时读 Redis，因此 K8s Service 负载均衡不会再返回 `running=false` 和全 0
- 返回：总请求数、成功/失败数、成功率、当前 TPS、累计 tokens、已运行时长
- 最近 50 条调用明细（时间、延迟、tokens、错误信息），`ArrayDeque` 环形缓冲，最新在前
- 前端每秒轮询，任务停止后自动停止轮询

---

## 三、接口清单

接口表列出应用内路径。网关原样转发 /api/llm-warmer，后端 servlet context-path 同为 /api/llm-warmer。
例如任务列表请求为 /api/llm-warmer/tasks/list，同域代理另有 /backend 文根时，浏览器访问 /backend/api/llm-warmer/tasks/list。

### 统一前端发布

1. 在 user 服务部署跑批权限校验接口，并在用户权限库执行 51_dml_llm_warmer_perm_increment_20261209.sql。为对应角色授予二级菜单及其操作。
2. 给 user 与 llm-warmer 注入同一个 LLM_WARMER_USER_SERVICE_TOKEN（至少 32 个字符）。也可分别配置 user.llm-warmer.service-token、llm-warmer.access.service-token。此值仅用于服务调用。
3. 部署 llm-warmer。llm-warmer.access.user-base-url 填 user 的服务内网地址和端口，应用会追加 /api/user/internal/llm-warmer/permit。
4. 跑批管理 API 经可信网关进入，接收网关注入的 Ibp-Dih-user 和页面菜单码。服务间校验经内网直连，用户侧网关禁止访问 /internal/ 并覆盖浏览器提交的身份头。
5. 发布 static-framework，从「模型跑批」菜单进入。验收期间可经带会话鉴权的原服务路径打开 /api/llm-warmer/index.html 作为运维回退页。

跑批角色即时校验，用户服务不可达时管理请求返回权限服务暂不可用。定时调度和模型调用引擎不经过该权限检查。

### 模型端点（/endpoints）

| 方法 | 路径 | 说明 | 传参方式 |
|---|---|---|---|
| POST | `/endpoints/create` | 新增端点 | RequestBody |
| POST | `/endpoints/update` | 更新端点 | RequestBody（含 id） |
| POST | `/endpoints/delete` | 删除端点 | `?id=` |
| GET  | `/endpoints/detail` | 查询单个 | `?id=` |
| GET  | `/endpoints/list`   | 查询全部 | — |

### 预热任务（/tasks）

| 方法 | 路径 | 说明 | 传参方式 |
|---|---|---|---|
| POST | `/tasks/create`     | 新增任务 | RequestBody |
| POST | `/tasks/update`     | 更新任务 | RequestBody（含 id） |
| POST | `/tasks/delete`     | 删除任务 | `?id=` |
| GET  | `/tasks/detail`     | 查询单个 | `?id=` |
| GET  | `/tasks/list`       | 查询全部 | — |
| POST | `/tasks/trigger`    | 手动触发 | `?id=` |
| POST | `/tasks/stop`       | 手动停止 | `?id=` |
| GET  | `/tasks/running`    | 是否运行中 | `?id=` |
| GET  | `/tasks/live-stats` | 实时统计 | `?id=` |
| POST | `/tasks/reset-node` | 重置单个任务的节点绑定 | `?id=` |
| POST | `/tasks/reset-all-nodes` | 重置全部任务的节点绑定 | — |
| GET  | `/tasks/cron-preview` | 预览 Cron 接下来的执行时间点 | `?expr=&count=`（count 默认 10，上限 50） |

> `cron-preview` 复用 Spring 的 `CronExpression`——`DynamicTaskScheduler` 注册调度用的 `CronTrigger`
> 内部就是它，因此预览时间与真实触发时间严格一致，前端不再自行解析 cron。非法表达式返回业务错误码，
> 错误信息即 Spring 的解析报错原文。

### 执行历史（/executions）

| 方法 | 路径 | 说明 | 传参方式 |
|---|---|---|---|
| GET | `/executions/list` | 查询历史 | `?taskId=&limit=` |

### 测试（/test）

| 方法 | 路径 | 说明 | 传参方式 |
|---|---|---|---|
| POST | `/test/request` | 单次测试调用 | RequestBody |

---

## 四、技术规范

### 4.1 技术栈

> 版本对齐内网 **framework-bom 2.0.0**（bom2.0.0-spring6），已升级到 Spring 6 / JDK 17。

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | 3.5.6 | 对应 Spring 6.2.11（framework-bom 2.0.0），服务端口 **18090** |
| Spring | 6.2.11 | Boot 3.5.6 传递引入 |
| Java | 17 | Boot 3 最低要求 |
| MyBatis Plus | 3.5.9 | 使用 **`mybatis-plus-spring-boot3-starter`**（Boot 3 专用坐标） |
| Apollo | 2.3.0 | 配置中心（2.x 支持 Boot 3 / jakarta），仅用于覆盖非连接类配置（如 `warm.scheduler.enabled`） |
| jedis | 3.1.0 | **显式锁定**，直连 Redis（见 4.1.1），非集群 SDK |
| OkHttp | 4.12.0（显式锁定） | LLM HTTP 调用，连接池 128，maxRequestsPerHost 512；Boot 3.4+ 不再托管此依赖 |
| springdoc-openapi-starter-webmvc-ui | 2.8.9 | Boot 3 版 SpringDoc（1.x 仅支持 Boot 2）；注解不变 `@Tag`/`@Operation`，访问 `/swagger-ui.html` |
| com.pab.ficc.ibp:ibp-domain/ibp-tool/ibp-mybatis/ibp-web | 1.0-SNAPSHOT | 内网行内基础组件（`Result`/`BizException`/`QueryInterceptor` 等），**替代了早期的 `com.pab.ficc.cus.*` 占位源码** |
| 数据源 | 标准 JDBC 直连 | 见 4.1.1，**已不用 Venus** |

> **命名空间迁移**：Boot 3 全面切换 `javax.*` → `jakarta.*`。本项目已迁移
> `jakarta.validation.*`（@Valid/@NotNull/@NotBlank/@Min）、`jakarta.annotation.PreDestroy`；
> `javax.sql.DataSource` 属 Java SE 标准库，**不迁移**，保持不变。

### 4.1.1 数据源 / Redis：统一直连（重要架构决策，不再按 Profile 分流）

**决策**：数据源与 Redis 均改为**全环境统一走标准直连**，不再依赖内网 Venus / Redis 集群 SDK，也不再用 Spring Profile 区分「本地」与「内网」两套装配。原因：简化部署，环境差异收敛为几个配置值，而非两套代码路径。

| 项 | 实现 | 配置位置 |
|---|---|---|
| 数据源 | `ServiceConfiguration` 用 `DriverManagerDataSource` 直连（非连接池，每次取新连接） | `application.yml` 的 `datasource.local.url/username/password` |
| Redis | `RedisConfig` 内部类 `JedisCacheProvider`，`JedisPool` 直连（连接池参数可配置） | `application.yml` 的 `redis.local.*` |

**多环境差异**：不再靠 `--spring.profiles.active=xxx` 切换整套 Bean 装配，而是让**部署环境的 profile 覆盖 `datasource.local.*` / `redis.local.*` 这几个值**（Spring 标准的 profile 属性覆盖机制，`application-{profile}.yml` 只需覆盖这几行，无需重复整份配置）。

> 已删除的旧方案痕迹：`ServiceConfiguration` 不再有 `@Profile("local"/"!local")` 双 Bean；`VenusDataSourceBean` 全部引用已清除；`LocalStubConfig`（CacheProvider 动态代理占位）、`application-local.yml` 均已删除——现在只有一份 `application.yml`，本地和部署环境共用同一套装配逻辑。
>
> 部署到内网和 K8s 时仍使用本项目的 `ServiceConfiguration` / `RedisConfig` 标准直连实现，
> 只通过部署配置覆盖连接地址和凭据；不切回 Venus 或内网 Redis 集群 SDK。

**`-parameters` 双重防护**：除 `pom.xml` 的 `maven-compiler-plugin` 显式声明 `<parameters>true</parameters>` + `-parameters` 编译参数外，所有 `@RequestParam` 均额外显式写了参数名（如 `@RequestParam("id")`），双重防止内网编译未带该参数时的 `IllegalArgumentException: Name for argument ... not specified`。

### 4.2 Controller 接口规范

> **禁止使用 `@PathVariable`**，原因：接口路径录入 RBAC 权限表，路径含变量无法精确匹配。

| 操作 | 正确写法 | 错误写法 |
|---|---|---|
| 查询单条 | `GET /api/xxx/detail?id=1` | `GET /api/xxx/{id}` |
| 更新 | `POST /api/xxx/update`（body 含 id） | `PUT /api/xxx/{id}` |
| 删除 | `POST /api/xxx/delete?id=1` | `DELETE /api/xxx/{id}` |
| 列表 | `GET /api/xxx/list` | `GET /api/xxx` |
| 创建 | `POST /api/xxx/create` | `POST /api/xxx` |
| 动作类 | `POST /api/xxx/trigger?id=1` | `POST /api/xxx/{id}/trigger` |

Update 类 BO（`domain/bo/`，前端传值给后端用 `*BO` 后缀）必须包含 `@NotNull private Long id` 字段。

### 4.3 日志规范

- **批量预热调用**：不记录 request body / response body，仅记录统计数据（高频无意义）
- **测试请求**：按授权在页面展示模型调用结果，常规日志记录调用元数据
  ```
  [TestRequest] endpoint={}({}) url={} requestBody={}
  [TestRequest] SUCCESS latency={}ms tokens={} response={}
  [TestRequest] FAILED latency={}ms error={}
  ```
- **调度引擎日志前缀**

  | 前缀 | 来源 |
  |---|---|
  | `[Engine]` | WarmExecutionEngine（执行、停止、锁释放） |
  | `[Scheduler]` | DynamicTaskScheduler（cron 注册、锁竞争） |

### 4.4 返回值规范

统一使用行内框架 `com.pab.ficc.ibp.web.result.Result<T>` 包装：

```json
{
  "resultCode":    "00000000",
  "resultMessage": "操作成功",
  "data":          {},
  "requestId":     "abc123",
  "requestTime":   "2026-06-23 10:00:00.000",
  "logTraceId":    "xyz789"
}
```

**返回码约定**（见 `common/ResultCodes.java`）：

| 常量 | 值 | 含义 |
|---|---|---|
| `ResultCodes.SUCCESS` | `00000000` | 成功（框架 `BIZ_SUCCESS`） |
| `ResultCodes.BIZ_ERROR` | `00000400` | 业务校验失败（状态不允许、参数非法等） |
| `ResultCodes.NOT_FOUND` | `00000404` | 资源不存在 |
| `ResultCodes.SYS_ERROR` | `00000500` | 系统内部异常 |

**正确用法：**
```java
// Controller — 成功
return Result.success(data);
return Result.success(null);   // 写操作无数据返回

// Service — 业务异常（被 GlobalExceptionHandler 捕获后统一转 Result）
throw new BizException(ResultCodes.NOT_FOUND, "任务不存在: " + id);
throw new BizException(ResultCodes.BIZ_ERROR, "任务运行中，不可修改");
```

> `requestId` / `requestTime` / `logTraceId` 由框架从 MDC 自动填充，无需手动设置。
> 若行内有统一错误码目录（`IResultCode` 枚举），可替换 `ResultCodes` 字符串常量，
> 改用 `Result.fail(IResultCode)` / `new BizException(IResultCode)` 方式。

### 4.5 Spring Cloud Gateway 排除

内网框架传递依赖了 `spring-cloud-gateway-server`，其 `GrpcSslConfigurer` 在初始化时需要 `io.grpc.ForwardingChannelBuilder2`（gRPC 类不在 classpath），导致以下启动失败链：

```
GrpcSslConfigurer 加载失败
  → GatewayAutoConfiguration 失败
    → gatewayControllerEndpoint 失败
      → webEndpointServletHandlerMapping 失败
        → Spring Context 整体崩溃
```

llm-warmer 是纯 Spring MVC 应用，无需 Gateway，在 `application.yml` 显式排除：

```yaml
spring:
  autoconfigure:
    exclude:
      - org.springframework.cloud.gateway.config.GatewayAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayClassPathWarningAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayReactiveLoadBalancerClientAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayNoLoadBalancerClientAutoConfiguration
```

> 此配置作用于 Spring Boot 自动装配阶段，与 jar 的传递依赖来源无关，是最可靠的屏蔽手段。
> 合并到 modelgate 后，若 modelgate 本身也遇到此问题，同样在其 `application.yml` 添加即可。

### 4.6 编码规范

- 所有源文件统一 **UTF-8 无 BOM**（原已有乱码风险，已通过 `.editorconfig` + pom 编译配置固化）
- 项目根目录已有 `.editorconfig` 约束，IDEA / VSCode 均可自动生效
- `pom.xml` 已声明 `project.build.sourceEncoding=UTF-8`

---

## 五、多节点部署方案（K8s 双活）

### 5.1 Zone 级隔离（环境变量门控）

```yaml
# 跑批服务默认开启调度，无需注入开关
# 明确不参与跑批的 Deployment 才设置：
env:
  - name: WARM_SCHEDULER_ENABLED
    value: "false"
```

application.yml 对应配置：
```yaml
warm:
  scheduler:
    enabled: ${WARM_SCHEDULER_ENABLED:true}
```

### 5.2 同区多节点均分（粘性分配 + Redis SETNX 分布式锁兜底）

**背景**：最初版本纯靠"每个 Pod 都竞争 SETNX 锁，抢到的执行"来均分负载，问题是：均分效果依赖各 Pod
到 Redis 的网络延迟差异，延迟低的 Pod 长期占优，容易出现"总有几台机器承担大部分任务"的偏斜，且无法
知道某个任务当前具体跑在哪台机器上、也没有手动干预的手段。现改为**两层设计**：

1. **粘性分配层（新增，主要负责均分）**：`DynamicTaskScheduler.ensureNodeAssignment` 在每次 cron
   触发时先判断该任务的 `llmw_warm_task.assigned_node` 字段：
   - 已绑定且绑定节点仍存活（见 `NodeRegistry`）→ 只有绑定节点本身会继续往下走，其余节点直接跳过，
     不再参与该任务的锁竞争（减少无意义的 Redis 请求）。
   - 未绑定，或原绑定节点已从存活列表消失（心跳超时）→ 触发节点按"当前存活节点里已绑定任务数最少"
     原则选一个节点，用条件 `UPDATE ... WHERE assigned_node = 原值` 做原子抢占（先到先得，多节点
     并发判断"未绑定"时只会有一个写入成功，其余重新读库拿到实际值即可，分配收敛而非要求每次必中）。
   - 绑定关系**粘性持久化**，同一任务此后固定跑在同一节点，便于日志/监控对应排查；只有手动调用
     `POST /tasks/reset-node?id=`（单个）或 `POST /tasks/reset-all-nodes`（全部，用于节点扩缩容后
     整体重新洗牌）清空 `assigned_node` 后，下次触发才会重新分配（重置不影响当前正在运行的执行，
     仅影响下一轮触发）。
2. **执行互斥层（作为最终正确性保障）**：即便分配逻辑出现极端竞态（例如两个节点在同一
   cron 周期都误以为自己是绑定节点），下面这一层 SETNX 锁仍能保证同一时刻只有一个节点真正执行：
   - 每个 Pod 启动时生成 UUID（`DynamicTaskScheduler.NODE_ID`，与上面的分配用 IP 是两个独立概念），
     仅用作锁归属校验，不依赖 IP，重启后自然变更。
   - 通过绑定校验的节点竞争 `SETNX warm:task:lock:{taskId}`，抢到锁才真正执行。
   - 任务结束时用 Lua 脚本原子释放（仅删除属于自己的 key，防误删）。
   - Pod 崩溃时，key 依靠 TTL 自动过期，下次 cron 由（重新分配后的）负责节点接管。

**锁 TTL：租约式，固定 90s，与任务时长无关（`DynamicTaskScheduler.LOCK_TTL_SEC`）**

> ⚠️ 早期实现是「TTL = 任务时长 + 60s」，这在节点崩溃时会造成致命后果，实测已复现：崩溃进程没机会
> 执行 `releaseLock`，锁要等整个任务时长走完才过期，于是**这一整个运行窗口内谁都抢不到锁、谁都无法
> 接管**——恰好把"重启后要能继续跑"这件事堵死；长期任务（`-1`，TTL 24h）更是要堵一整天。
>
> 现改为**短租约 + 运行期续租**：`WarmExecutionEngine` 在任务运行期间每 30s（TTL 的 1/3，容忍连续
> 丢两次续租）用 Lua 脚本 `EXPIRE` 一次。节点活着锁就一直有效；节点一死不再续租，最多 90s 后锁自动
> 过期，其他节点的恢复扫描即可接管。

**Lua 原子脚本（均为"仅当锁属于本节点"才操作，防止踩掉新持有者）：**
```lua
-- 释放
if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end
-- 续租
if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('expire', KEYS[1], ARGV[2]) else return 0 end
```

**所有启动入口共用一把锁**：Cron、恢复补跑和手动 trigger 都通过
`SET NX EX warm:task:lock:{taskId}` 后才能进入执行引擎。引擎还按 taskId 做 JVM 内启动串行化，数据库的
`uk_one_running_per_task` 是最终防线。三层共同避免手动触发、Cron 和恢复扫描重叠时产生多条 RUNNING。

### 5.2.2 恢复补跑扫描（保证"窗口内一定有人在跑"）

cron 只在**那一瞬间**触发一次。一旦触发时刻所有 Pod 都不在（滚动发布、扩缩容、驱逐、崩溃），
或者跑到一半 Pod 被重建，这一整个时间窗口就再也没人跑了——而"配 cron + 时长"的本意恰恰是
**这段时间必须有预热流量**。为此 `DynamicTaskScheduler.recoverySweep()`（`@Scheduled`，每 60s，
首次延迟 30s 以等旧 Pod 心跳过期）把语义从"到点触发一次"补成**"窗口内应当始终有人在跑"**。

每轮对每个启用任务判断：

1. 已在某个**存活**节点上跑 → 不干预；
2. 否则先把失联节点遗留的 `RUNNING` 孤儿记录收口为 `FAILED`；
3. 按 cron + `durationSeconds` **反推**此刻是否落在某个运行窗口内
   （Spring 的 `CronExpression` 只有 `next()` 没有 `previous()`，所以从 `now - duration` 起沿
   cron 向后推进，取最后一个 ≤ now 的触发点作为窗口起点）；
4. 在窗口内则以**窗口剩余时间**补跑（不是重新跑满一整个 duration，避免越过窗口尾巴）；
5. 补跑同样要过节点分配 + Redis 锁，多副本同时扫描也只有一个 Pod 真正跑起来，
   且会自动重新编排到**当前存活的新 IP** 上。

**判据只有三样：任务启用 + 当前时刻符合运行条件 + 没有人工叫停。与进程是怎么终止的完全无关。**

> ⚠️ 这一条是踩坑换来的。早期版本用"上一次执行的终态"来判断该不该补跑（`STOPPED` 视为人工叫停
> 所以不补），有两个致命问题：
> ① **优雅停机也写 `STOPPED`**，于是每次正常重启 / K8s 滚动发布都被误判成"用户主动停的"而拒绝补跑，
>    任务在整个窗口内再也起不来——而滚动发布恰恰是最常见的路径；
> ② 更根本的是，**不能假设所有环境都会优雅停机**。硬杀（`kill -9`）、OOM、节点驱逐根本来不及写任何
>    终态，靠终态判断这套思路本身就不成立。
>
> 现在人工停止由 `llmw_warm_task.stop_requested_at` 这个**显式字段**表达，终态只用于展示。

不补跑的情况：
- 窗口剩余不足 60s（`MIN_RESUME_SECONDS`，起来就到点，没意义）；
- 本窗口内已有 `SUCCESS`（正常跑完）；
- `stop_requested_at` 落在本窗口内 → 人工叫停过，尊重人工干预；
- 长期任务（`-1`）没有窗口概念：跑起来过、且 `stop_requested_at` 不晚于最近一次启动，就该一直在跑。

任务被重新启动（手动触发或恢复补跑）时会清空 `stop_requested_at`——启动本身就是"要跑"的新意图。

### 5.2.3 跨节点停止

`stop_requested_at` 同时是**跨节点停止信号**。「停止」接口先把意图落库、再尝试在本节点停止：

- 任务跑在本节点 → 立即停止；
- 任务跑在其他节点 → 那个节点在下一次执行心跳（≤30s）时读到该标记并停止自己。

没有这一步的话，用户在 A 节点点「停止」、任务却跑在 B 节点上时，按钮是**完全不生效**的——
`stop()` 发现本节点内存里没有这个任务就直接返回了。

**故障恢复时延**：锁过期（≤90s）+ 扫描间隔（≤60s），最坏约 2.5 分钟，相对小时级窗口可忽略。

### 5.2.1 节点存活注册（NodeRegistry）

`NodeRegistry` 维护"当前哪些节点还活着"，供上面的粘性分配判断"原绑定节点是否已失效"、"存活节点里谁负载最小"。

- **自身 IP**：程序内自动探测，**部署侧零配置**，不需要注入 `POD_IP` 之类的环境变量。
  先试 `InetAddress.getLocalHost()`（含 K8s Pod 在内绝大多数情况直接命中 Pod IP）；
  少数容器镜像的 `/etc/hosts` 会把主机名映射到回环地址，导致它返回 `127.0.0.1`，
  这种"所有副本同名"的结果会让分配与存活判断全部失准，因此加了一层校验——结果不可用时
  遍历网卡，取第一块「已启用、非回环、非子接口」网卡上的 IPv4 地址。
- **心跳**：`@Scheduled(fixedRate = 5000)`，每 5s 用 Lua 脚本把自身 IP + 时间戳原子合并进
  `warm:nodes:registry`（单个 Redis key 存 `{ip: 最近心跳时间戳}` 的 JSON），同时清理过期条目、
  `SETEX` 回写（60s TTL，全部节点都挂时整份数据自然过期）。
- **存活判定**：读取时按"当前时间 - 心跳时间 ≤ 15s（心跳间隔的 3 倍，容忍抖动）"过滤。
- **失联节点的绑定清理**：恢复扫描每轮先调用 `purgeDeadNodeAssignments()`，把 `assigned_node`
  指向已失联节点的任务重置为"待分配"。Pod 重建后 IP 全变，不清理的话页面会一直显示已经不存在的
  执行机，`pickLeastLoadedNode` 的负载统计也会被死 IP 污染。
- **健康状态可见**：`GET /nodes/list` 返回每个注册节点的 IP、是否本机、是否健康、
  距上次心跳秒数、承载任务数；「预热任务」页顶部有对应的节点状态条，用于确认"当前到底哪些节点在线"。
- **为什么用 Lua 脚本而不是新增 Java 方法**：`CacheProvider` 是刻意精简到只保留本项目已验证在内网
  真实 SDK 里存在的 5 个方法（`get`/`setex`/`del`/`set`/`eval`，见 8.5 节），新增 Java 方法名有真实
  SDK 不存在同名方法、合并后编译失败的风险。`eval` 执行的 Lua 脚本直接发给 Redis 服务端解释执行，
  与客户端 SDK 无关（`cjson` 是 Redis 内置 Lua 库，非插件），所以心跳/存活发现完全通过 `eval` + `get`
  实现，不需要在 `CacheProvider` 接口上新增任何方法。

### 5.3 Redis Key 规范

```
warm:task:lock:{taskId}    分布式执行锁（租约式）
                           TTL = 90s 固定，运行期每 30s 由引擎续租；节点崩溃后 ≤90s 自动过期
                           Value = Pod 启动时生成的 UUID

warm:nodes:registry        节点存活注册表（单 key，JSON: {ip: 最近心跳时间戳}）
                           TTL = 60s（滚动续期，全部节点失联时自然过期）

warm:execution:stats:{executionId}
                           运行统计 JSON 快照，TTL = 5s，由执行节点每秒刷新
warm:task:stats-execution:{taskId}
                           taskId 到当前 executionId 的指针，TTL = 5s
```

Redis 连接由 `RedisConfig`（`JedisPool` 直连）管理，配置在 `application.yml` 的 `redis.local.host/port/password`（见 4.1.1）。

---

## 六、数据库表结构

> ⚠️ **投产须手动建表**：Spring Boot 默认只对内嵌数据库自动执行 `schema.sql`，MySQL 等外部库不会自动执行
> （除非显式设置 `spring.sql.init.mode=always`，本项目未设置），因此 `src/main/resources/db/schema.sql`
> **不会自动执行**，仅作参考 DDL。上线前需在目标库手动创建 `llmw_model_endpoint`、`llmw_warm_task`、`llmw_task_execution` 三张表。
> **表名统一 `llmw_` 前缀**，便于与共享库其他业务区分。

```sql
-- 模型端点
CREATE TABLE IF NOT EXISTS llmw_model_endpoint (
    id               BIGINT        NOT NULL AUTO_INCREMENT COMMENT '主键',
    name             VARCHAR(100)  NOT NULL COMMENT '端点显示名称',
    base_url         VARCHAR(1000) NOT NULL COMMENT '完整请求地址（不自动拼接路径）',
    model_name       VARCHAR(100)           COMMENT '模型名称标签（仅展示）',
    api_key          VARCHAR(500)           COMMENT 'API Key（自动添加 Authorization: Bearer 头）',
    http_method      VARCHAR(10)   NOT NULL DEFAULT 'POST' COMMENT 'GET 或 POST',
    request_headers  TEXT                   COMMENT '自定义请求头，JSON 对象字符串',
    enabled          TINYINT(1)    NOT NULL DEFAULT 1 COMMENT '0=禁用 1=启用',
    -- 内部规范基础字段（见本节末尾 6.1，所有表统一附加）
    creater          VARCHAR(50)   CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time      DATETIME               DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater          VARCHAR(50)   CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    update_time      DATETIME               DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
    is_del           VARCHAR(50)   CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um       VARCHAR(100)           DEFAULT NULL COMMENT '创建人um',
    updater_um       VARCHAR(100)           DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 预热任务
CREATE TABLE IF NOT EXISTS llmw_warm_task (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    name             VARCHAR(100) NOT NULL COMMENT '任务名称',
    endpoint_id      BIGINT       NOT NULL COMMENT '关联模型端点 ID',
    cron_expr        VARCHAR(100) NOT NULL COMMENT 'Cron 表达式',
    schedule_mode    VARCHAR(10)  NOT NULL DEFAULT 'POINT' COMMENT 'Cron 编辑器模式：POINT/WINDOW',
    window_start     TIME                  DEFAULT NULL COMMENT '窗口开始时间',
    window_end       TIME                  DEFAULT NULL COMMENT '窗口结束时间',
    window_freq      VARCHAR(20)           DEFAULT NULL COMMENT 'daily/weekday/weekend',
    tps              INT          NOT NULL DEFAULT 1   COMMENT '每秒总请求数',
    thread_count     INT          NOT NULL DEFAULT 1   COMMENT '并发线程数',
    duration_seconds INT          NOT NULL DEFAULT 3600 COMMENT '持续时长（秒），-1=长期运行',
    request_body     TEXT                  COMMENT '完整请求体 JSON',
    enabled          TINYINT(1)   NOT NULL DEFAULT 1   COMMENT '0=禁用 1=启用',
    status           VARCHAR(20)  NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE/RUNNING/STOPPED',
    assigned_node    VARCHAR(64)           DEFAULT NULL COMMENT '粘性绑定的节点IP，为空=待分配',
    stop_requested_at DATETIME             DEFAULT NULL COMMENT '最近一次人工停止请求时间',
    -- 内部规范基础字段（见本节末尾 6.1）
    creater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    update_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
    is_del           VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um       VARCHAR(100)          DEFAULT NULL COMMENT '创建人um',
    updater_um       VARCHAR(100)          DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id),
    INDEX idx_endpoint (endpoint_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- 执行历史
CREATE TABLE IF NOT EXISTS llmw_task_execution (
    id             BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_id        BIGINT      NOT NULL COMMENT '关联任务 ID',
    start_time     DATETIME    NOT NULL COMMENT '执行开始时间',
    end_time       DATETIME             COMMENT '执行结束时间',
    total_requests BIGINT      NOT NULL DEFAULT 0 COMMENT '总请求次数',
    success_count  BIGINT      NOT NULL DEFAULT 0 COMMENT '成功次数',
    fail_count     BIGINT      NOT NULL DEFAULT 0 COMMENT '失败次数',
    total_tokens   BIGINT      NOT NULL DEFAULT 0 COMMENT '累计 token 产出量',
    status         VARCHAR(20) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCESS/STOPPED/INTERRUPTED/FAILED',
    error_msg      VARCHAR(500)         COMMENT '异常信息',
    node_ip        VARCHAR(64)          COMMENT '实际执行本次任务的节点IP',
    running_task_id BIGINT GENERATED ALWAYS AS
        (CASE WHEN status = 'RUNNING' THEN task_id ELSE NULL END) STORED,
    -- 内部规范基础字段（见本节末尾 6.1）
    creater        VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time    DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater        VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    update_time    DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
    is_del         VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um     VARCHAR(100)          DEFAULT NULL COMMENT '创建人um',
    updater_um     VARCHAR(100)          DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id),
    UNIQUE KEY uk_one_running_per_task (running_task_id),
    INDEX idx_task_id (task_id),
    INDEX idx_start_time (start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
```

### 6.1 内部规范基础字段

所有业务表统一附加以下 7 个内部规范字段，Java 侧由 `domain/entity/BaseEntity` 基类承载，三个实体均继承之：

| 列 | Java 字段 | 说明 |
|---|---|---|
| `creater` | `creater` | 创建人 |
| `create_time` | `createTime` | 创建时间（service 层 insert 时显式设置） |
| `updater` | `updater` | 修改人 |
| `update_time` | `updateTime` | 修改时间（DDL 无 ON UPDATE，**须 service 层 update 时显式设置**） |
| `is_del` | `isDel` | 删除标志 0=未删除 1=已删除 |
| `creater_um` | `createrUm` | 创建人 um 账号 |
| `updater_um` | `updaterUm` | 更新人 um 账号 |

**逻辑删除**：`isDel` 标注 MyBatis-Plus `@TableLogic(value="0", delval="1")`，`deleteById` 自动转为
`UPDATE ... SET is_del='1'`，且所有查询自动追加 `WHERE is_del='0'`。任务/端点删除均为软删除。

**审计人字段**：`creater`/`updater`/`*_um` 需由当前登录用户上下文填充。本服务暂无鉴权上下文，
当前默认留空；合并到 modelgate 后建议统一通过 `MetaObjectHandler` 或拦截器自动注入。

---

## 七、合并到 modelgate 指引

### 7.1 当前包结构

代码已使用 `com.pab.ficc.ibp.modelgate.server` 作为根包，按层平铺：

```
com.pab.ficc.ibp.modelgate.server
├── controller/          WarmTaskController, ExecutionController, TestController, ModelEndpointController
├── service/             WarmTaskService, ModelEndpointService（接口）
│   └── impl/            WarmTaskServiceImpl, ModelEndpointServiceImpl
├── domain/
│   ├── entity/          BaseEntity, WarmTaskEntity, TaskExecutionEntity, ModelEndpointEntity
│   ├── bo/              CreateTaskRequestBO, UpdateTaskRequestBO, CreateEndpointRequestBO, UpdateEndpointRequestBO, TestRequestBO
│   └── vo/              WarmTaskVO, TaskExecutionVO, EndpointVO, LiveStatsVO, TestResponseVO
├── constant/           UrlConstant（所有接口路径常量）
├── mapper/              WarmTaskMapper, TaskExecutionMapper, ModelEndpointMapper
├── engine/              WarmExecutionEngine, LlmHttpClient, CallResult
├── scheduler/           DynamicTaskScheduler
├── config/              SchedulerConfig, HttpClientConfig, TdsqlMybatisPlusConfig, ServiceConfiguration
└── common/              ResultCodes, GlobalExceptionHandler（Result/BizException 用行内框架）
```

**命名规范**：domain 层各类按用途统一后缀，便于识别——
实体 `*Entity`（继承 `BaseEntity`）、**前端传值给后端的入参用 `*BO`**（内网规范，置于 `domain/bo/`）、
出参 `*VO`。

**接口路径常量**：所有 Controller 的请求路径统一定义在 `constant/UrlConstant`（`public interface`，
按模块分 `Task`/`Endpoint`/`Execution`/`Test` 嵌套接口），各 Controller 通过
`@RequestMapping(UrlConstant.Xxx.BASE)`、`@PostMapping(UrlConstant.Xxx.CREATE)` 等引用，
避免散落的魔法字符串，也便于统一录入 RBAC 权限表。

### 7.2 ModelEndpointEntity 实体合并

llm-warmer 的 `model_endpoint` 与 modelgate 的端点概念高度重合，合并时以 modelgate 的实体为基准：

```sql
-- 若 modelgate 的 model_endpoint 缺少以下字段，执行补充 DDL
ALTER TABLE model_endpoint
    ADD COLUMN http_method     VARCHAR(10) NOT NULL DEFAULT 'POST' COMMENT 'GET 或 POST',
    ADD COLUMN request_headers TEXT COMMENT '自定义请求头，JSON 对象字符串';
```

`WarmTaskService` / `WarmExecutionEngine` 直接引用 modelgate 的 `ModelEndpointMapper`，不新增 mapper。

### 7.3 新增 Bean 清单

合并时 modelgate 需注册以下 Bean：

```java
// SchedulerConfig.java — cron 调度线程池
@Bean
public ThreadPoolTaskScheduler taskScheduler() {
    ThreadPoolTaskScheduler s = new ThreadPoolTaskScheduler();
    s.setPoolSize(20);
    s.setThreadNamePrefix("warm-cron-");
    s.setWaitForTasksToCompleteOnShutdown(false);
    s.setAwaitTerminationSeconds(5);
    return s;
}

// HttpClientConfig.java — OkHttp（高并发，连接池需放开）
@Bean
public OkHttpClient okHttpClient() {
    Dispatcher dispatcher = new Dispatcher();
    dispatcher.setMaxRequests(512);
    dispatcher.setMaxRequestsPerHost(512);
    return new OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(new ConnectionPool(128, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build();
}
```

> 若 modelgate 已有 OkHttpClient Bean，确认连接池配置能满足预热高并发，或单独注册一个 `@Bean("warmHttpClient")` 并在 `LlmHttpClient` 中用 `@Qualifier` 区分。

### 7.4 SpringDoc 分组（可选）

合并后可用 SpringDoc 的 `GroupedOpenApi` 为 llm-warmer 单独建一个分组，避免与 modelgate 原有接口混在一起：

```java
@Bean
public GroupedOpenApi warmerApiGroup() {
    return GroupedOpenApi.builder()
            .group("llm-warmer")
            .packagesToScan("com.pab.ficc.ibp.modelgate.server.controller")
            .build();
}
```

访问路径：`/swagger-ui.html`（页面左上角下拉可切换分组）。

> SpringDoc 无需 `Docket`、无需 `@EnableSwagger2`、无需 `ANT_PATH_MATCHER`，
> 自动扫描 classpath 上的 `@Tag` / `@Operation` 注解生成文档。
> 本项目已用 `springdoc-openapi-starter-webmvc-ui` 2.8.9（Spring Boot 3 版）；
> 合并目标 modelgate 需同为 Boot 3，使用同一 2.x 坐标。

### 7.5 application.yml 新增配置

```yaml
spring:
  # 排除内网框架传递引入的 spring-cloud-gateway 自动配置（见 4.5 节说明）
  autoconfigure:
    exclude:
      - org.springframework.cloud.gateway.config.GatewayAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayClassPathWarningAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayReactiveLoadBalancerClientAutoConfiguration
      - org.springframework.cloud.gateway.config.GatewayNoLoadBalancerClientAutoConfiguration

warm:
  scheduler:
    enabled: ${WARM_SCHEDULER_ENABLED:true}
```

Redis / 数据源连接信息统一配置在 `application.yml` 的 `datasource.local.*` / `redis.local.*`
（见 4.1.1）；部署环境用配置覆盖真实地址和凭据，代码装配保持不变。

### 7.6 主类注解检查

```java
@SpringBootApplication       // 扫描根包，engine/ scheduler/ 自动覆盖
@EnableApolloConfig          // modelgate 已有，无需重复
@EnableScheduling            // 必须添加，DynamicTaskScheduler 依赖
@EnableAsync                 // 按需
public class ModelGateApplication { ... }
```

### 7.7 迁移检查清单

**数据库**
- [ ] 执行 `llmw_warm_task`、`llmw_task_execution` 表 DDL（统一 `llmw_` 前缀），含 `assigned_node`/`node_ip` 两个节点分配相关字段
- [ ] 检查 `llmw_model_endpoint` 是否需要补充 `http_method`、`request_headers` 字段

**中间件**
- [ ] 内网与 K8s 继续使用标准 JDBC / Jedis 直连，覆盖 `datasource.local.*` / `redis.local.*` 配置
- [ ] 所有跑批 Pod 指向同一个 Redis，保证锁、节点注册和实时统计快照跨节点可见

**代码**
- [ ] `SchedulerConfig` Bean 注册（`ThreadPoolTaskScheduler`）
- [ ] `HttpClientConfig` Bean 注册或复用（注意连接池上限）
- [ ] 主类添加 `@EnableScheduling`
- [ ] `@MapperScan` 覆盖新增的 mapper 包路径

**运维**
- [ ] 跑批服务无需注入调度开关，默认启用
- [ ] 明确不参与跑批的 Deployment 显式设置 `WARM_SCHEDULER_ENABLED=false`
- [ ] 确认跑批区与业务区共用同一个 Redis 集群（锁需要跨节点可见）
- [ ] 确认恢复扫描（5.2.2）只在跑批区生效——它与 cron 注册共用 `warm.scheduler.enabled` 开关
- [ ] 上线后核对一遍任务列表的「节点」列 / 执行历史的 `node_ip`：应为各 Pod 的真实 IP。
      节点 IP 由程序自动探测（见 5.2.1），无需任何部署配置；若这里显示 `127.0.0.1` 或
      `unknown`，说明该镜像的网卡/hosts 环境特殊，需要排查（此时分配与存活判断会失准）

**Swagger**
- [ ] 确认 modelgate 已有 `springdoc-openapi-starter-webmvc-ui 2.8.9` 依赖（Boot 3）
- [ ] `application.yml` 添加 spring-cloud-gateway `autoconfigure.exclude`（见 4.5 节）
- [ ] （可选）注册 `GroupedOpenApi` Bean 分组（见 7.4）

**Spring 6 / JDK 17（framework-bom 2.0.0）**
- [ ] 父 POM 与 modelgate 对齐（Boot 3.5.6，或内网 super-pom）
- [ ] `javax.*` → `jakarta.*` 命名空间迁移（validation、annotation；`javax.sql` 除外）
- [ ] MyBatis-Plus 改用 `mybatis-plus-spring-boot3-starter`
- [ ] 显式锁定 `jedis 3.1.0`，覆盖 Boot 3.5.6 默认的 jedis 5.x

---

## 八、运维注意事项

### 8.1 优雅停机

`WarmExecutionEngine` 实现了 `@PreDestroy`：Pod 停机时会中断本节点所有运行中任务，将
`task_execution.status` 更新为 `INTERRUPTED` 并释放 Redis 锁。`INTERRUPTED` 明确表示进程停机，
不能与人工停止的 `STOPPED` 混为一谈。

无需额外配置，确保 K8s `terminationGracePeriodSeconds` ≥ 30s 即可。

**重启语义：单次执行不"断点续传"，但任务会在窗口内被重新拉起**

执行是纯内存态（线程池 + `AtomicLong` 计数器都在 `runningMap` 里），进程一退就没了，被中断的那条
执行记录不会接着累加。但**任务本身会由恢复扫描（5.2.2）在窗口内重新跑起来**，开一条新的执行记录，
跑完窗口剩余时间——这正是"配了 cron 时间范围就要保证这段时间有流量"的诉求。

三种收尾路径：

| 场景 | 执行记录 | 任务是否重新跑起来 |
|---|---|---|
| 正常停机（`@PreDestroy`） | `INTERRUPTED` | **会**在窗口内补跑；长期任务会重新启动 |
| 人工点停止 | `STOPPED` | 本窗口内**不**补跑（尊重人工干预） |
| 异常退出（`kill -9`、OOM、Pod 驱逐） | 心跳过期后收口为 `FAILED` | **会**在窗口内补跑，剩余时间 |

### 8.1.1 状态收敛：执行记录自证存活（踩了三次坑后的最终方案）

**问题的本质**：真正知道"任务在不在跑"的只有各 JVM 内存里的 `runningMap`，进程一死就没了。
库里的 `llmw_task_execution.status` 与 `llmw_warm_task.status` 都只是它的投影，必须有机制把投影
拉回真相，否则就是"页面显示运行中、`live-stats` 却全 0"的僵尸态。

**曾经错误的做法：拿「节点身份」当判活信号。** 同一类 bug 因此复发了三次，每次打的补丁又引入
下一个漏洞：

| 判活方式 | 被什么场景打破 |
|---|---|
| 启动时关掉所有 `RUNNING` | 多副本下会把别的 Pod 正在跑的记录改坏 |
| `node_ip` 是否还在心跳列表里 | 容器**原地重启** Pod IP 不变，旧记录看起来永远"存活" |
| `node_ip` 是否等于本机 IP | Pod 重建后 **IP 会变**，旧记录带老 IP，新进程匹配不上 |

还有两个这套思路根本覆盖不到的场景：业务区节点不注册节点心跳（存活列表里没有它）、Redis 故障时
存活列表降级成"只有我"（会误杀其他节点正在写的记录）。手动触发现已统一走 Redis 执行锁。

**最终方案：判活与节点身份彻底解耦，由执行记录自己证明存活。**

- 正在跑的节点每 30s 把自己那几条 `RUNNING` 记录的 `update_time` 刷新一次（`heartbeatRunningExecutions`）；
- 心跳不在 `[now-90s, now+90s]` 区间内的 `RUNNING` 记录即判定为孤儿，收口为 `FAILED`；
- `node_ip` 从此**只用于展示**，不参与任何判定。

多副本天然安全：别的节点正在跑的记录心跳是新鲜的，不会落入筛选范围，无需再看 IP 或存活列表。

**两个收敛动作都不受 `warm.scheduler.enabled` 门控**（`@PostConstruct` + `@Scheduled` 每 30s）：
它们只做数据收口、绝不启动任何任务，在哪个节点跑都安全。之前挂在 `recoverySweep` 里，导致业务区
与本地开发环境（两者 scheduler 都是关的）**永远不会收口**，僵尸记录能一直挂着——这也是漏洞之一。

1. `reconcileOrphans(taskId)`：收口心跳过期的执行记录；
2. `resetStaleTaskStatus()`：复位"任务表说自己 `RUNNING`、但已无任何存活执行记录"的僵尸状态
   （它一旦卡住，前端会一直显示"运行中"并隐藏「触发」按钮，任务被永久锁死）。

`stop()` 在本节点内存里找不到该任务时，也会走一遍收口，保证「停止」按钮能清掉僵尸记录。

### 8.1.2 ⚠️ 时钟纪律（这是上面那个 bug 的最深一层根因）

**协调用的时间戳必须由应用显式写入，绝不能依赖数据库的 `DEFAULT CURRENT_TIMESTAMP`。**

心跳存在 `llmw_task_execution.update_time`。该列 DDL 上有 `DEFAULT CURRENT_TIMESTAMP`，
若应用不显式写，值就来自**数据库服务器时钟**，而判活是拿它跟**应用时钟**（`LocalDateTime.now()`）比。
实测本地开发机在 PDT、云上 MySQL 相差 **7 小时**，导致 `update_time` 永远"超前于现在"，
`update_time < now-90s` 恒为假，僵尸记录一条都收不掉。

因此：

- `buildExecution()` 插入时**显式** `setUpdateTime(now)`，不留给 DEFAULT；
- 判活用**区间**而非单边比较——太旧说明节点死了，离谱地"超前"说明该值根本不是按应用时钟写的
  （历史脏数据或时钟异常），同样不能采信为"活着"。这一条顺带让存量脏数据也能被正确收口；
- schema.sql 里该列**禁止**加 `ON UPDATE CURRENT_TIMESTAMP`，那会让每次 UPDATE 都用数据库时钟
  覆盖应用写入的心跳值，等于把坑重新挖开。

反过来，`start_time` / `end_time` 必须继续用**应用时钟**：恢复补跑要拿它们跟 cron 窗口
（在 JVM 里算出来的）比较，换成数据库时钟同样会因时区不一致而失效。

### 8.2 长期任务的 Redis 锁

`durationSeconds=-1` 的任务与固定时长任务用同一套 90s 租约锁（见 5.2）：运行期每 30s 续租，
节点异常未触发 `@PreDestroy` 时最多 90s 后锁自动过期，恢复扫描随即接管——不再像早期实现那样
要等 24h。长期任务没有窗口概念：只要曾经启动过、仍启用且最近一次启动之后没有人工停止请求，
恢复扫描就会在当前存活节点中重新编排并补跑，不依赖上一条执行记录的终态。

### 8.3 TPS 与线程数配置建议

| 模型响应时间 | 建议 threadCount |
|---|---|
| 1s | = tps |
| 2s | = tps × 2 |
| 5s | = tps × 5 |

`threadCount` 过小会导致队列积压，实际 TPS 低于配置值；过大浪费内存（JVM 默认每线程 ~1MB 栈）。

### 8.4 OkHttp 连接池

已配置 `maxRequestsPerHost=512`，连接池 128 个连接。若单个模型端点 TPS 很高，可适当调大 `ConnectionPool` 第一个参数（最大空闲连接数）。

### 8.5 CacheProvider 直连实现

`src/main/java/com/pab/framework/redis/CacheProvider.java` 是本项目使用的精简接口，仅声明
`get`/`setex`/`del`/`set`/`eval` 五个方法。`RedisConfig.JedisCacheProvider` 是所有环境统一使用的
真实实现，通过 `JedisPool` 直连 Redis，并读取 `redis.local.pool.*` 连接池参数。

K8s 所有副本必须配置同一个 Redis 地址；连接池默认值与 `application.yml` 一致，可按压测结果覆盖。

---

## 九、前端 UI 规范

- 风格：深靛蓝侧边栏（`#1e1b4b → #312e81`），主色 `#6366f1`，与 modelgate 一致
- **直连后端**：页面初始化时 API Base 默认取 `location.origin`（同源），无模拟数据回退；服务不可达时顶部状态显示「未连接」并弹错误提示，列表置空
- API tooltip：所有调用后端的按钮加 `data-api="METHOD /path"` 属性，hover 展示接口路径
- 实时监控面板：1 秒轮询 `live-stats` 接口，运行快照通过 Redis 跨 Pod 共享；任务停止后自动停止轮询，
  面板显示最近 50 条请求明细
