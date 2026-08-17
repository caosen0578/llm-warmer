package com.pab.ficc.ibp.modelgate.server.domain.bo;

import lombok.Data;

import jakarta.validation.constraints.NotNull;

@Data
public class UpdateEndpointRequestBO {

    @NotNull(message = "端点 ID 不能为空")
    private Long id;

    private String name;
    private String baseUrl;
    private String modelName;
    private String apiKey;
    /** GET 或 POST */
    private String httpMethod;
    /** 自定义请求头，JSON 对象字符串 */
    private String requestHeaders;
    /** 0=禁用 1=启用 */
    private Integer enabled;
}
