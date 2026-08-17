# 本地运行方案（内网勿合并）

无内网 Maven 仓库的本机跑 llm-warmer 的配方，参照 user-behavior-track。**内网构建用真实内网依赖，本目录及本地专用源码不要合并到内网。**

## 架构现状（重要）：数据源与 Redis 已统一直连，不再分 Profile

当前 `ServiceConfiguration`（数据源）/ `RedisConfig`（Redis）**全环境统一走标准直连**，不再有
`@Profile("local"/"!local")` 两套装配，也不再依赖 Venus / 内网 Redis 集群 SDK。详见 `docs/llm-warmer-spec.md` §4.1.1。
因此本项目**没有** `application-local.yml`、`LocalStubConfig` 这类本地专用分支——只有一份 `application.yml`，
本地和部署环境用同一套装配逻辑，靠 `datasource.local.*` / `redis.local.*` 几个配置值区分环境。

## 内网依赖如何满足

| 内网类 | 本地来源 |
|---|---|
| `com.pab.ficc.ibp.web.result.Result` / `tool.exception.BizException` / `tool.exception.BaseBizException` / `IResultCode` | 内网真实 jar `com.pab.ficc.ibp:ibp-web` / `ibp-tool`（1.0-SNAPSHOT，需已装入本地 .m2） |
| `ibp-domain` / `ibp-mybatis`（含 `QueryInterceptor`） | 内网真实 jar `com.pab.ficc.ibp:ibp-domain` / `ibp-mybatis` |
| `com.pab.framework.redis.CacheProvider` | `src/main/java/com/pab/framework/redis/CacheProvider.java` **本地精简接口**（get/setex/del/set/eval 共 5 方法），真实实现见下 |
| Redis 实际连接 | `config/RedisConfig.java` 的 `JedisCacheProvider`（`JedisPool` 直连），**不是占位桩，本地会真实读写 Redis** |
| `MybatisSQLInterceptor`（`com.pab.middleware.venuscommon.filter`）/ `HystrixBadRequestException` / `ApiModel(Property)` | 复用 user-behavior-track 装入本地 .m2 的 `com.pab.framework:redis:local-stub` jar |

> `ibp-*` 系列为内网真实构件（非桩），需先在本地 .m2 具备（通常来自 user-behavior-track 的本地安装）。
> `redis:local-stub` jar 由 user-behavior-track/local-stub 构建安装；本项目直接复用，无需重建。
> 若本地 m2 丢失，用 `mvn install:install-file` 从 `user-behavior-track/local-stub/pab-redis-local-stub.jar`
> 以 `com.pab.framework:redis:local-stub` 重装（注意在无 pom 的目录执行，避免误读其他工程 pom）。
> 该 stub jar 里的 `VenusDataSourceBean` / `QueryInterceptor`（cus 包）现已**不再被引用**（数据源已改直连、
> QueryInterceptor 已改用 ibp-mybatis 真实版），是历史遗留，留着无害。

## 本地专用配置

- `pom.xml`：`com.pab.framework:redis` 用 `<version>local-stub</version>`（仅为满足上表最后一行的类）；
  framework-bom 导入已注释；显式加 `jedis:3.1.0`、`mybatis-plus-jsqlparser`、`okhttp:4.12.0` 版本。
- `application.yml`：`datasource.local.*` / `redis.local.*` 直连本地测试库和 Redis；服务端口 **18090**。

## 构建与运行

```bash
cd /d/code/llm-warmer
export JAVA_HOME="C:\Program Files\JetBrains\IntelliJ IDEA 2022.2\jbr"   # JBR 17
MVN="/c/Program Files/JetBrains/IntelliJ IDEA 2022.2/plugins/maven/lib/maven3/bin/mvn"
"$MVN" package -Dmaven.test.skip=true
"$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -Dapp.id=llm-warmer \
  -jar target/llm-warmer-1.0.0-SNAPSHOT.jar
# 面板：http://localhost:18090/index.html   Swagger：http://localhost:18090/swagger-ui.html
# Apollo 连不上仅告警，不影响启动（Apollo 现只用于覆盖非连接类配置）
```

也可用 IDEA 的 `.run/LlmWarmer-本地local.run.xml` 一键启动（其中 `-Dspring.profiles.active=local` 参数
现已不影响装配逻辑，因为不再有 Profile 分流；保留不影响运行，可按需去掉）。

## 首次建表（测试库尚无 3 张表时）

```bash
export JAVA_HOME="C:\Program Files\JetBrains\IntelliJ IDEA 2022.2\jbr"
MYSQLJAR="C:\Users\caose\.m2\repository\mysql\mysql-connector-java\8.0.30\mysql-connector-java-8.0.30.jar"
"$JAVA_HOME/bin/java" -cp "$MYSQLJAR" local-stub/DbInit.java   # 幂等，读 db/schema.sql 建表（表名已带 llmw_ 前缀）
```

## 合并内网时的还原清单

1. 删除 `src/main/java/com/pab/framework/redis/CacheProvider.java`（本地接口）与 `config/RedisConfig.java`
   （本地 `JedisCacheProvider` 实现），改用内网 `com.pab.framework:redis` 真实依赖自动装配的 `CacheProvider`；
2. **决定是否恢复 Venus 数据源**：当前 `ServiceConfiguration` 是简化版标准 JDBC 直连，若内网要求走 Venus，
   需重新引入 `@Profile` 分流或直接改回 `VenusDataSourceBean`；
3. `pom.xml`：`com.pab.framework:redis` 删除 `<version>local-stub</version>`；取消注释恢复 framework-bom 导入；
   `jedis` 显式版本视内网 BOM 去留；`ibp-*` 依赖版本视内网 BOM 托管；
4. `.run/`、本 `local-stub/` 目录均为本地专用，按需移除；
5. `mybatis-plus-jsqlparser` 视内网 mybatis-plus 版本决定去留（3.5.9+ 分页拦截器在该构件里）。
