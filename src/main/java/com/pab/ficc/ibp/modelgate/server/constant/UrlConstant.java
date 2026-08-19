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

    /** 预热任务管理 /api/tasks */
    interface Task {
        String BASE       = "/api/tasks";
        String CREATE     = "/create";
        String UPDATE     = "/update";
        String DELETE     = "/delete";
        String DETAIL     = "/detail";
        String LIST       = "/list";
        String TRIGGER    = "/trigger";
        String STOP       = "/stop";
        String RUNNING         = "/running";
        String LIVE_STATS      = "/live-stats";
        String RESET_NODE      = "/reset-node";
        String RESET_ALL_NODES = "/reset-all-nodes";
        String CRON_PREVIEW    = "/cron-preview";
    }

    /** 模型端点管理 /api/endpoints */
    interface Endpoint {
        String BASE   = "/api/endpoints";
        String CREATE = "/create";
        String UPDATE = "/update";
        String DELETE = "/delete";
        String DETAIL = "/detail";
        String LIST   = "/list";
    }

    /** 调度节点健康状态 /api/nodes */
    interface Node {
        String BASE = "/api/nodes";
        String LIST = "/list";
    }

    /** 执行历史 /api/executions */
    interface Execution {
        String BASE = "/api/executions";
        String LIST = "/list";
    }

    /** 测试接口 /api/test */
    interface Test {
        String BASE    = "/api/test";
        String REQUEST = "/request";
    }
}
