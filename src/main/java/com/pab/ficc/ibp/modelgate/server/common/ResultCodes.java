package com.pab.ficc.ibp.modelgate.server.common;

/**
 * 业务返回码常量。
 *
 * <p>配合行内框架 {@code com.pab.ficc.ibp.web.result.Result} 使用：
 * resultCode 为 8 位字符串，{@code "00000000"} 表示成功（对应框架 BaseResultCode.BIZ_SUCCESS），
 * 其余为失败码。此处定义本应用自用的失败码；若行内有统一错误码目录（IResultCode 枚举），
 * 后续可替换为引用该目录。
 *
 * <p>用字符串常量而非实现框架 IResultCode 接口，是为了避免依赖该接口的具体包路径，
 * 仅通过 {@code Result.fail(String, String)} / {@code new BizException(String, String)} 使用。
 */
public final class ResultCodes {

    private ResultCodes() {}

    /** 成功 */
    public static final String SUCCESS = "00000000";

    /** 业务校验失败（参数错误、状态不允许等） */
    public static final String BIZ_ERROR = "00000400";

    /** 资源不存在 */
    public static final String NOT_FOUND = "00000404";

    /** 系统内部异常 */
    public static final String SYS_ERROR = "00000500";
}
