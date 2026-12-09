package com.pab.ficc.ibp.modelgate.server.controller;

import com.pab.ficc.ibp.web.result.Result;
import com.pab.ficc.ibp.modelgate.server.domain.bo.TestRequestBO;
import com.pab.ficc.ibp.modelgate.server.domain.entity.ModelEndpointEntity;
import com.pab.ficc.ibp.modelgate.server.domain.vo.TestResponseVO;
import com.pab.ficc.ibp.modelgate.server.engine.CallResult;
import com.pab.ficc.ibp.modelgate.server.engine.LlmHttpClient;
import com.pab.ficc.ibp.modelgate.server.service.ModelEndpointService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.pab.ficc.ibp.modelgate.server.constant.UrlConstant;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;

@Slf4j
@Tag(name = "测试接口")
@RestController
@RequestMapping(UrlConstant.Test.BASE)
@RequiredArgsConstructor
public class TestController {

    private final LlmHttpClient llmHttpClient;
    private final ModelEndpointService endpointService;

    /** 发起单次测试请求，向获授权的操作人返回诊断结果。 */
    @Operation(summary = "发起单次模型测试请求")
    @PostMapping(UrlConstant.Test.REQUEST)
    public Result<TestResponseVO> testRequest(@Valid @RequestBody TestRequestBO req) {
        ModelEndpointEntity endpoint = endpointService.getEntityById(req.getEndpointId());

        CallResult result = llmHttpClient.call(endpoint, req.getRequestBody());

        // 对话正文仅随本次测试返回。常规日志保留端点、调用结果与耗时。
        if (result.success()) {
            log.info("[TestRequest] endpointId={} success=true latency={}ms tokens={}",
                    endpoint.getId(), result.latencyMs(), result.totalTokens());
        } else {
            log.warn("[TestRequest] endpointId={} success=false latency={}ms", endpoint.getId(), result.latencyMs());
        }

        TestResponseVO vo = new TestResponseVO();
        vo.setSuccess(result.success());
        vo.setTotalTokens(result.totalTokens());
        vo.setResponseBody(result.responseBody());
        vo.setLatencyMs(result.latencyMs());
        vo.setErrorMessage(result.errorMessage());
        return Result.success(vo);
    }
}
