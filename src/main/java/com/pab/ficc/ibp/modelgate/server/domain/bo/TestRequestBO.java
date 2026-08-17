package com.pab.ficc.ibp.modelgate.server.domain.bo;

import lombok.Data;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@Data
public class TestRequestBO {

    @NotNull(message = "端点 ID 不能为空")
    private Long endpointId;

    @NotBlank(message = "请求体不能为空")
    private String requestBody;
}
