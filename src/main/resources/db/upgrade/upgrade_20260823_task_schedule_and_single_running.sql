-- llm-warmer 增量升级：Cron 编辑态持久化 + 单任务唯一 RUNNING 约束
-- 日期：2026-08-23
-- 关联提交：本轮修复提交
--
-- 执行对象：已存在 llmw_warm_task / llmw_task_execution 的存量库。
-- 新库不要执行本文件，直接执行 ../schema.sql。
-- 【必须】先停止所有 llm-warmer 实例再执行，避免迁移过程中仍有线程写 RUNNING；执行后再启动服务。
-- 执行前建议备份；本脚本不是重复执行脚本。

-- 1. 持久化 Cron 编辑器状态，保证再次编辑时按数据库原值回显，不再从 cron_expr 猜测。
ALTER TABLE llmw_warm_task
    ADD COLUMN schedule_mode VARCHAR(10) DEFAULT NULL COMMENT 'Cron 编辑器模式：POINT/WINDOW' AFTER cron_expr,
    ADD COLUMN window_start TIME DEFAULT NULL COMMENT '时间窗口开始时间，仅 WINDOW 模式使用' AFTER schedule_mode,
    ADD COLUMN window_end TIME DEFAULT NULL COMMENT '时间窗口结束时间，仅 WINDOW 模式使用' AFTER window_start,
    ADD COLUMN window_freq VARCHAR(20) DEFAULT NULL COMMENT '时间窗口频率：daily/weekday/weekend' AFTER window_end;

-- 对升级前的旧数据做尽力迁移：固定时长且符合旧版窗口生成格式的记录按 WINDOW 回填；
-- POINT 与 WINDOW 可能生成相同 cron，因此这是兼容推断，不可能还原已经丢失的编辑器选择。
UPDATE llmw_warm_task
SET schedule_mode = CASE
        WHEN duration_seconds > 0
         AND cron_expr REGEXP '^0 [0-9]{1,2} [0-9]{1,2} \\? \\* (\\*|MON-FRI|SAT,SUN)$'
            THEN 'WINDOW'
        ELSE 'POINT'
    END
WHERE schedule_mode IS NULL;

UPDATE llmw_warm_task
SET window_start = MAKETIME(
        CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(cron_expr, ' ', 3), ' ', -1) AS UNSIGNED),
        CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(cron_expr, ' ', 2), ' ', -1) AS UNSIGNED), 0),
    window_end = SEC_TO_TIME(MOD(
        CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(cron_expr, ' ', 3), ' ', -1) AS UNSIGNED) * 3600
        + CAST(SUBSTRING_INDEX(SUBSTRING_INDEX(cron_expr, ' ', 2), ' ', -1) AS UNSIGNED) * 60
        + duration_seconds, 86400)),
    window_freq = CASE SUBSTRING_INDEX(cron_expr, ' ', -1)
        WHEN 'MON-FRI' THEN 'weekday'
        WHEN 'SAT,SUN' THEN 'weekend'
        ELSE 'daily'
    END
WHERE schedule_mode = 'WINDOW';

ALTER TABLE llmw_warm_task
    MODIFY COLUMN schedule_mode VARCHAR(10) NOT NULL DEFAULT 'POINT' COMMENT 'Cron 编辑器模式：POINT/WINDOW';

-- 2. 服务已全部停止，此时所有 RUNNING 都不可能仍在执行，统一收口为 INTERRUPTED。
-- 重启后恢复扫描会按 cron 窗口/长期任务规则重新编排到当前存活 Pod；这一步也会清掉已有重复行。
UPDATE llmw_task_execution
SET status = 'INTERRUPTED',
    end_time = COALESCE(update_time, start_time),
    error_msg = '结构升级期间服务停机，等待重启恢复'
WHERE status = 'RUNNING' AND is_del = '0';

-- 3. 数据库最终防线：同一 task_id 同时只能有一条 RUNNING；历史终态行生成 NULL，不受唯一索引限制。
ALTER TABLE llmw_task_execution
    ADD COLUMN running_task_id BIGINT
        GENERATED ALWAYS AS (CASE WHEN status = 'RUNNING' THEN task_id ELSE NULL END) STORED
        COMMENT '运行中任务唯一约束辅助列' AFTER node_ip,
    ADD UNIQUE KEY uk_one_running_per_task (running_task_id);
