# 数据库脚本说明

## 目录约定

| 文件 | 作用 |
|---|---|
| `schema.sql` | **全量建表脚本，始终保持最新态**。新库直接跑这一个文件即可，不需要再叠加任何增量脚本 |
| `upgrade/upgrade_YYYYMMDD_*.sql` | **增量升级脚本**，给已经建好表的存量库用。按文件名日期顺序执行 |

> ⚠️ **两边都要改**：任何 DDL 变更都必须同时做两件事——新建一个 `upgrade/` 增量脚本，
> 并把同样的改动合进 `schema.sql`。只改其中一个会导致新库和存量库的表结构分叉。

## 执行方式

**Spring Boot 不会自动执行这些脚本**（未设置 `spring.sql.init.mode=always`，且默认只对内嵌数据库
生效）。全部需要在目标库手动执行。

- 新环境：只跑 `schema.sql`
- 存量环境：按日期顺序跑 `upgrade/` 下尚未执行过的脚本
- `upgrade_20260823_task_schedule_and_single_running.sql` 执行前必须停止所有服务实例；它会将存量
  RUNNING 收口为 INTERRUPTED，服务重启后由恢复扫描重新编排并补跑。

## 增量脚本清单

| 脚本 | 日期 | 内容 | 关联提交 |
|---|---|---|---|
| `upgrade_20260817_node_assignment.sql` | 2026-08-17 | `llmw_warm_task.assigned_node`、`llmw_task_execution.node_ip` | b9fa952 |
| `upgrade_20260818_stop_request.sql` | 2026-08-18 | `llmw_warm_task.stop_requested_at` | 278a5de |
| `upgrade_20260823_task_schedule_and_single_running.sql` | 2026-08-23 | 保存 Cron 编辑态；清理重复 RUNNING；增加单任务唯一 RUNNING 约束 | 本轮提交 |

## 幂等性

MySQL 8.0 不支持 `ADD COLUMN IF NOT EXISTS`，脚本里都是裸 `ALTER`。重复执行会报
`Duplicate column name`，属于安全的重复执行，忽略即可——不会改动已有数据。

## 表结构要点（改动前请先看）

- **`llmw_task_execution.update_time` 兼作执行心跳**：必须由应用显式写入，
  **禁止**加 `ON UPDATE CURRENT_TIMESTAMP`。原因见 `schema.sql` 中该列上方的注释，
  以及 `docs/llm-warmer-spec.md` §8.1.2「时钟纪律」。
- **`llmw_task_execution.node_ip` 只用于展示**，不参与判活；判活一律走心跳。
- **`llmw_warm_task.stop_requested_at` 是恢复补跑的唯一人工干预依据**，
  执行终态（SUCCESS/STOPPED/INTERRUPTED/FAILED）只用于展示。
- **`llmw_warm_task.schedule_mode/window_*` 只保存前端 Cron 编辑器状态**，实际调度仍以
  `cron_expr + duration_seconds` 为准。不能删除后再靠 Cron 反推，否则编辑窗口会丢失用户原始选择。
- **`llmw_task_execution.running_task_id` 是生成列**，仅在 `status='RUNNING'` 时等于 `task_id`；
  唯一索引 `uk_one_running_per_task` 从数据库层保证同一任务最多一条运行中记录。
