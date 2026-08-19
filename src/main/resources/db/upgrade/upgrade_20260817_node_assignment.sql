-- =============================================================================
-- llm-warmer 增量升级脚本
-- 日期：2026-08-17
-- 关联提交：b9fa952（任务节点粘性分配与可视化）
-- 目的：支持多节点任务分配 —— 记录任务粘性绑定在哪个节点，以及每次执行实际跑在哪个节点
--
-- 幂等性说明：MySQL 8.0 不支持 ADD COLUMN IF NOT EXISTS。若列已存在，执行会报
--            "Duplicate column name"，属于安全的重复执行，忽略即可。
-- =============================================================================

-- 任务粘性绑定的节点 IP。为空表示待分配：首次触发、手动重置、或原绑定节点失联后，
-- 由调度器按「当前存活节点里已绑定任务数最少」原则重新认领。
ALTER TABLE llmw_warm_task
    ADD COLUMN assigned_node VARCHAR(64) DEFAULT NULL
        COMMENT '粘性绑定的节点IP，为空表示待分配（首次触发或手动重置后由调度器按负载最小原则重新分配）'
        AFTER status;

-- 本次执行实际跑在哪个节点。仅用于展示与排查，不参与任何判活逻辑
-- （判活见 upgrade_20260818，用执行记录心跳，与 IP 无关）。
ALTER TABLE llmw_task_execution
    ADD COLUMN node_ip VARCHAR(64) DEFAULT NULL
        COMMENT '实际执行本次任务的节点IP（仅展示用，不参与判活）'
        AFTER error_msg;
