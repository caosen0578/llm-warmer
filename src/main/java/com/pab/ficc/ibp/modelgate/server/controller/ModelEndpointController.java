package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.cus.web.result.Result;
import com.pab.ficc.ibp.modelgate.server.domain.dto.CreateEndpointRequest;
import com.pab.ficc.ibp.modelgate.server.domain.dto.UpdateEndpointRequest;
import com.pab.ficc.ibp.modelgate.server.domain.vo.EndpointVO;
import com.pab.ficc.ibp.modelgate.server.service.ModelEndpointService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;
import java.util.List;

@Tag(name = "模型端点管理")
@RestController
@RequestMapping("/api/endpoints")
@RequiredArgsConstructor
public class ModelEndpointController {

    private final ModelEndpointService endpointService;

    /** 新增模型端点 */
    @Operation(summary ="新增模型端点")
    @PostMapping("/create")
    public Result<Long> create(@Valid @RequestBody CreateEndpointRequest req) {
        return Result.success(endpointService.create(req));
    }

    /** 更新模型端点（id 放在请求体中） */
    @Operation(summary ="更新模型端点（id 放在请求体中）")
    @PostMapping("/update")
    public Result<Void> update(@Valid @RequestBody UpdateEndpointRequest req) {
        endpointService.update(req);
        return Result.success(null);
    }

    /** 删除模型端点 */
    @Operation(summary ="删除模型端点")
    @PostMapping("/delete")
    public Result<Void> delete(@RequestParam Long id) {
        endpointService.delete(id);
        return Result.success(null);
    }

    /** 查询单个端点详情 */
    @Operation(summary ="查询单个端点")
    @GetMapping("/detail")
    public Result<EndpointVO> detail(@RequestParam Long id) {
        return Result.success(endpointService.getById(id));
    }

    /** 查询所有端点列表 */
    @Operation(summary ="查询所有端点")
    @GetMapping("/list")
    public Result<List<EndpointVO>> list() {
        return Result.success(endpointService.listAll());
    }
}
