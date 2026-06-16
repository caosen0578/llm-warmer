package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.ibp.modelgate.server.common.Result;
import com.pab.ficc.ibp.modelgate.server.domain.dto.CreateEndpointRequest;
import com.pab.ficc.ibp.modelgate.server.domain.dto.UpdateEndpointRequest;
import com.pab.ficc.ibp.modelgate.server.domain.vo.EndpointVO;
import com.pab.ficc.ibp.modelgate.server.service.ModelEndpointService;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import javax.validation.Valid;
import java.util.List;

@Api(tags = "模型端点管理")
@RestController
@RequestMapping("/api/endpoints")
@RequiredArgsConstructor
public class ModelEndpointController {

    private final ModelEndpointService endpointService;

    /** 新增模型端点 */
    @ApiOperation("新增模型端点")
    @PostMapping("/create")
    public Result<Long> create(@Valid @RequestBody CreateEndpointRequest req) {
        return Result.ok(endpointService.create(req));
    }

    /** 更新模型端点（id 放在请求体中） */
    @ApiOperation("更新模型端点（id 放在请求体中）")
    @PostMapping("/update")
    public Result<Void> update(@Valid @RequestBody UpdateEndpointRequest req) {
        endpointService.update(req);
        return Result.ok();
    }

    /** 删除模型端点 */
    @ApiOperation("删除模型端点")
    @PostMapping("/delete")
    public Result<Void> delete(@RequestParam Long id) {
        endpointService.delete(id);
        return Result.ok();
    }

    /** 查询单个端点详情 */
    @ApiOperation("查询单个端点")
    @GetMapping("/detail")
    public Result<EndpointVO> detail(@RequestParam Long id) {
        return Result.ok(endpointService.getById(id));
    }

    /** 查询所有端点列表 */
    @ApiOperation("查询所有端点")
    @GetMapping("/list")
    public Result<List<EndpointVO>> list() {
        return Result.ok(endpointService.listAll());
    }
}
