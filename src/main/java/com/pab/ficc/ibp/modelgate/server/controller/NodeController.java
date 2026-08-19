package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import com.pab.ficc.ibp.modelgate.server.domain.vo.NodeVO;
import com.pab.ficc.ibp.modelgate.server.scheduler.NodeRegistry;
import com.pab.ficc.ibp.modelgate.server.service.WarmTaskService;
import com.pab.ficc.ibp.web.result.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 调度节点健康状态查询。
 *
 * <p>容器环境下 Pod 重建后 IP 全变，光看任务上绑定的 IP 无法判断那台机器还在不在。
 * 这个接口把节点注册表摊开给页面，用于确认"当前到底哪些节点是健康在线的"。
 */
@Tag(name = "调度节点")
@RestController
@RequestMapping(UrlConstant.Node.BASE)
@RequiredArgsConstructor
public class NodeController {

    private final NodeRegistry nodeRegistry;
    private final WarmTaskService warmTaskService;

    @Operation(summary = "查询调度节点健康状态")
    @GetMapping(UrlConstant.Node.LIST)
    public Result<List<NodeVO>> list() {
        Map<String, Long> registry = nodeRegistry.registrySnapshot();
        Map<String, Long> loadByNode = warmTaskService.countByAssignedNode();
        String selfIp = nodeRegistry.getSelfIp();
        long now = System.currentTimeMillis();
        long aliveWindow = NodeRegistry.aliveWindowMs();

        List<NodeVO> nodes = new ArrayList<>();
        registry.forEach((ip, lastBeat) -> {
            NodeVO vo = new NodeVO();
            vo.setIp(ip);
            vo.setSelf(ip.equals(selfIp));
            vo.setLastHeartbeatSecondsAgo(Math.max(0, (now - lastBeat) / 1000));
            vo.setHealthy(now - lastBeat <= aliveWindow);
            vo.setAssignedTaskCount(loadByNode.getOrDefault(ip, 0L));
            nodes.add(vo);
        });

        // 本节点排最前，其余按 IP 排序，保证页面顺序稳定
        nodes.sort(Comparator.comparing(NodeVO::isSelf).reversed().thenComparing(NodeVO::getIp));
        return Result.success(nodes);
    }
}
