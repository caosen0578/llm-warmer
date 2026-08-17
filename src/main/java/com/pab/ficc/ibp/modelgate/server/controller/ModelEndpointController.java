package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.ibp.web.result.Result;
import com.pab.ficc.ibp.modelgate.server.domain.bo.CreateEndpointRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.bo.UpdateEndpointRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.vo.EndpointVO;
import com.pab.ficc.ibp.modelgate.server.service.ModelEndpointService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;
import java.util.List;

@Tag(name = "模型端点管理")
@RestController
@RequestMapping(UrlConstant.Endpoint.BASE)
@RequiredArgsConstructor
public class ModelEndpointController {

    private final ModelEndpointService endpointService;

    /** 新增模型端点 */
    @Operation(summary ="新增模型端点")
    @PostMapping(UrlConstant.Endpoint.CREATE)
    public Result<Long> create(@Valid @RequestBody CreateEndpointRequestBO req) {
        return Result.success(endpointService.create(req));
    }

    /** 更新模型端点（id 放在请求体中） */
    @Operation(summary ="更新模型端点（id 放在请求体中）")
    @PostMapping(UrlConstant.Endpoint.UPDATE)
    public Result<Void> update(@Valid @RequestBody UpdateEndpointRequestBO req) {
        endpointService.update(req);
        return Result.success(null);
    }

    /** 删除模型端点 */
    @Operation(summary ="删除模型端点")
    @PostMapping(UrlConstant.Endpoint.DELETE)
    public Result<Void> delete(@RequestParam(name = "id") Long id) {
        endpointService.delete(id);
        return Result.success(null);
    }

    /** 查询单个端点详情 */
    @Operation(summary ="查询单个端点")
    @GetMapping(UrlConstant.Endpoint.DETAIL)
    public Result<EndpointVO> detail(@RequestParam(name = "id") Long id) {
        return Result.success(endpointService.getById(id));
    }

    /** 查询所有端点列表 */
    @Operation(summary ="查询所有端点")
    @GetMapping(UrlConstant.Endpoint.LIST)
    public Result<List<EndpointVO>> list() {
        return Result.success(endpointService.listAll());
    }
}
