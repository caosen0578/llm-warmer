package com.pab.ficc.ibp.modelgate.server.constant;

/**
 * 接口路径常量。
 *
 * <p>所有 Controller 的请求路径统一在此集中定义，各 Controller 通过引用常量声明
 * {@code @RequestMapping} / {@code @GetMapping} / {@code @PostMapping}，
 * 便于统一维护、录入 RBAC 权限表、避免散落的魔法字符串。
 *
 * <p>接口内字段隐式为 {@code public static final}，且均为编译期常量，可直接用于注解。
 *
 * <p>路径规范（与 RBAC 约束一致）：固定路径、无 {@code @PathVariable}，
 * id 通过 {@code @RequestParam} 或 {@code @RequestBody} 传递。
 */
public interface UrlConstant {

    /** 预热任务接口，所有路径相对于服务文根 /api/llm-warmer。 */
    interface Task {
        /** 预热任务资源路径。 */
        String BASE       = "/tasks";
        /** 新增任务。 */
        String CREATE     = "/create";
        /** 更新任务配置。 */
        String UPDATE     = "/update";
        /** 删除任务。 */
        String DELETE     = "/delete";
        /** 查询任务的完整配置。 */
        String DETAIL     = "/detail";
        /** 查询任务摘要列表。 */
        String LIST       = "/list";
        /** 查询执行历史的任务筛选项。 */
        String OPTIONS    = "/options";
        /** 手动启动一次任务。 */
        String TRIGGER    = "/trigger";
        /** 提交任务停止意图。 */
        String STOP       = "/stop";
        /** 查询本节点的运行状态。 */
        String RUNNING         = "/running";
        /** 查询当前执行的实时统计。 */
        String LIVE_STATS      = "/live-stats";
        /** 清理单个任务的节点绑定。 */
        String RESET_NODE      = "/reset-node";
        /** 清理全部任务的节点绑定。 */
        String RESET_ALL_NODES = "/reset-all-nodes";
        /** 预览 Cron 未来触发时间。 */
        String CRON_PREVIEW    = "/cron-preview";
    }

    /** 模型端点管理。 */
    interface Endpoint {
        /** 端点资源路径。 */
        String BASE   = "/endpoints";
        /** 新增调用端点。 */
        String CREATE = "/create";
        /** 编辑端点资料或启用状态。 */
        String UPDATE = "/update";
        /** 删除端点。 */
        String DELETE = "/delete";
        /** 查询一个端点的非敏感资料。 */
        String DETAIL = "/detail";
        /** 查询端点列表。 */
        String LIST   = "/list";
    }

    /** 调度节点健康状态。 */
    interface Node {
        /** 节点资源路径。 */
        String BASE = "/nodes";
        /** 查询节点心跳和绑定任务数。 */
        String LIST = "/list";
    }

    /** 执行历史。 */
    interface Execution {
        /** 执行历史资源路径。 */
        String BASE = "/executions";
        /** 按任务查询最近的执行记录。 */
        String LIST = "/list";
    }

    /** 模型单次调用测试。 */
    interface Test {
        /** 联调测试资源路径。 */
        String BASE    = "/test";
        /** 使用已登记端点发起一次测试请求。 */
        String REQUEST = "/request";
    }
}
