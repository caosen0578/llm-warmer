-- llm-warmer 数据库初始化脚本

CREATE TABLE IF NOT EXISTS llmw_model_endpoint (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    name             VARCHAR(100) NOT NULL COMMENT '端点显示名称',
    base_url         VARCHAR(1000) NOT NULL COMMENT '完整请求地址（由调用方填写，不自动拼接路径）',
    model_name       VARCHAR(100)           COMMENT '模型名称标签（可选，仅用于展示）',
    api_key          VARCHAR(500)           COMMENT 'API Key（自动添加 Authorization: Bearer 头）',
    http_method      VARCHAR(10)  NOT NULL DEFAULT 'POST' COMMENT 'HTTP 方法：GET 或 POST',
    request_headers  TEXT                   COMMENT '自定义请求头，JSON 对象字符串',
    enabled          TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '0=禁用 1=启用',
    creater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    update_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
    is_del           VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um       VARCHAR(100)          DEFAULT NULL COMMENT '创建人um',
    updater_um       VARCHAR(100)          DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模型端点配置';


CREATE TABLE IF NOT EXISTS llmw_warm_task (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    name             VARCHAR(100) NOT NULL COMMENT '任务名称',
    endpoint_id      BIGINT       NOT NULL COMMENT '关联模型端点 ID',
    cron_expr        VARCHAR(100) NOT NULL COMMENT 'Cron 表达式（触发开始时间），如 0 0 22 * * ?',
    schedule_mode    VARCHAR(10)  NOT NULL DEFAULT 'POINT' COMMENT 'Cron 编辑器模式：POINT/WINDOW',
    window_start     TIME                  DEFAULT NULL COMMENT '时间窗口开始时间，仅 WINDOW 模式使用',
    window_end       TIME                  DEFAULT NULL COMMENT '时间窗口结束时间，仅 WINDOW 模式使用',
    window_freq      VARCHAR(20)           DEFAULT NULL COMMENT '时间窗口频率：daily/weekday/weekend',
    tps              INT          NOT NULL DEFAULT 1   COMMENT '每秒总请求数（所有线程合计）',
    thread_count     INT          NOT NULL DEFAULT 1   COMMENT '并发线程数（最大同时在途请求数）',
    duration_seconds INT          NOT NULL DEFAULT 3600 COMMENT '持续运行时长（秒），-1 表示长期运行直到手动停止',
    request_body     TEXT                  COMMENT '完整请求体 JSON 字符串',
    enabled          TINYINT(1)   NOT NULL DEFAULT 1   COMMENT '0=禁用 1=启用',
    status           VARCHAR(20)  NOT NULL DEFAULT 'IDLE' COMMENT 'IDLE/RUNNING/STOPPED',
    assigned_node    VARCHAR(64)           DEFAULT NULL COMMENT '粘性绑定的节点IP，为空表示待分配（首次触发或手动重置后由调度器按负载最小原则重新分配）',
    -- 恢复补跑只看这一列判断"是不是人工叫停的"，不看上次执行的终态：硬杀/OOM/驱逐根本不会留下
    -- 任何终态，靠终态判断本身就不成立。同时兼作跨节点停止信号（见 WarmTaskEntity 注释）
    stop_requested_at DATETIME             DEFAULT NULL COMMENT '人工停止请求时间；兼作跨节点停止信号，任务重新启动时清空',
    creater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater          VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    update_time      DATETIME              DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间',
    is_del           VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um       VARCHAR(100)          DEFAULT NULL COMMENT '创建人um',
    updater_um       VARCHAR(100)          DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id),
    INDEX idx_endpoint (endpoint_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='预热调度任务配置';


CREATE TABLE IF NOT EXISTS llmw_task_execution (
    id             BIGINT      NOT NULL AUTO_INCREMENT COMMENT '主键',
    task_id        BIGINT      NOT NULL COMMENT '关联任务 ID',
    start_time     DATETIME    NOT NULL COMMENT '执行开始时间',
    end_time       DATETIME             COMMENT '执行结束时间',
    total_requests BIGINT      NOT NULL DEFAULT 0 COMMENT '总请求次数',
    success_count  BIGINT      NOT NULL DEFAULT 0 COMMENT '成功次数',
    fail_count     BIGINT      NOT NULL DEFAULT 0 COMMENT '失败次数',
    total_tokens   BIGINT      NOT NULL DEFAULT 0 COMMENT '累计 token 产出量',
    -- STOPPED 与 INTERRUPTED 必须区分：前者是人工点停止（恢复扫描要尊重，本窗口不再补跑），
    -- 后者是进程优雅停机导致的中断（重启/K8s 滚动发布走这条，必须能被恢复扫描重新拉起来）
    status         VARCHAR(20) NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/SUCCESS/STOPPED(人工停止)/INTERRUPTED(停机中断)/FAILED',
    error_msg      VARCHAR(500)         COMMENT '异常信息',
    node_ip        VARCHAR(64)          COMMENT '实际执行本次任务的节点IP（仅展示用，不参与判活）',
    -- MySQL 唯一索引允许多个 NULL，但同一 task_id 在 status=RUNNING 时只能生成一个非 NULL 值，
    -- 因此从数据库层彻底禁止同一任务同时存在多条 RUNNING；终态记录不受影响。
    running_task_id BIGINT GENERATED ALWAYS AS (CASE WHEN status = 'RUNNING' THEN task_id ELSE NULL END) STORED COMMENT '运行中任务唯一约束辅助列',
    creater        VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '创建人',
    create_time    DATETIME             DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    updater        VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT '修改人',
    -- ⚠️ 本表的 update_time 兼作【执行心跳】：正在跑的节点每 30s 刷新一次，超过 90s 未刷新即判定
    -- 该执行的所属节点已失联，由 WarmExecutionEngine 收口为 FAILED。两条铁律，改动前务必看：
    --   1) 该值必须由【应用】显式写入（LocalDateTime.now()），绝不能依赖下面的 DEFAULT——
    --      DEFAULT 用的是数据库服务器时钟，而判活是拿它跟应用时钟比。实测本地 PDT 与云上 MySQL
    --      差 7 小时，导致该值永远"超前于现在"，僵尸记录一条都收不掉（页面显示运行中、数据全 0）。
    --   2) 【禁止】加 ON UPDATE CURRENT_TIMESTAMP，那会让每次 UPDATE 都用数据库时钟覆盖应用写入的
    --      心跳值，等于把上面那个坑重新挖开。
    update_time    DATETIME             DEFAULT CURRENT_TIMESTAMP COMMENT '修改时间；兼作执行心跳，由应用写入，勿加 ON UPDATE',
    is_del         VARCHAR(50)  CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '0' COMMENT '删除标志(1-已删除 0-未删除)',
    creater_um     VARCHAR(100)         DEFAULT NULL COMMENT '创建人um',
    updater_um     VARCHAR(100)         DEFAULT NULL COMMENT '更新人um',
    PRIMARY KEY (id),
    UNIQUE KEY uk_one_running_per_task (running_task_id),
    INDEX idx_task_id (task_id),
    INDEX idx_start_time (start_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='任务执行历史记录';
