package com.pab.ficc.ibp.modelgate.server.domain.vo;

import lombok.Data;

/** 调度节点健康状态 */
@Data
public class NodeVO {

    /** 节点 IP（程序内自动探测，容器重建后会变） */
    private String ip;

    /** 是否本次请求所在的节点 */
    private boolean self;

    /** 心跳是否仍在存活窗口内 */
    private boolean healthy;

    /** 距最近一次心跳过去了多少秒 */
    private long lastHeartbeatSecondsAgo;

    /** 当前绑定在该节点上的任务数 */
    private long assignedTaskCount;
}
