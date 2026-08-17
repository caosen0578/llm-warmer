package com.pab.ficc.ibp.modelgate.server.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("llmw_model_endpoint")
public class ModelEndpointEntity extends BaseEntity {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String name;

    /** 完整请求地址，由调用方填写，不拼接任何路径 */
    private String baseUrl;

    /** 显示用的模型名称标签，可选 */
    private String modelName;

    private String apiKey;

    /** GET 或 POST */
    private String httpMethod;

    /** 自定义请求头，JSON 对象字符串，如 {"X-Api-Version":"2024-01"} */
    private String requestHeaders;

    private Integer enabled;
}
