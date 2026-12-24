package com.pab.ficc.ibp.modelgate.server.common;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.pab.ficc.ibp.tool.exception.BaseBizException;
import com.pab.ficc.ibp.web.result.Result;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.server.ResponseStatusException;

import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** 模型跑批服务的应用异常响应。保留业务原因和 HTTP 语义，以同一请求编号关联后端日志。 */
@Slf4j
@Order(0)
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {
    private static final String REQUEST_ID_HEADER = "X-Request-Id";

    /** 既有业务异常继续使用 Result 业务码，供浏览器和行内调用方识别。 */
    @ExceptionHandler(BaseBizException.class)
    public Result<Void> handleBizException(BaseBizException error, HttpServletResponse response) {
        return correlate(Result.fail(error.getResultCode(), error.getResultMessage()), response);
    }

    /** 统一处理 MVC 参数绑定、请求体解码、上传大小和明确声明的 HTTP 状态。 */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception error, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        var servlet = (ServletWebRequest) request;
        var result = correlate(Result.fail(status.is5xxServerError() ? ResultCodes.SYS_ERROR : ResultCodes.BIZ_ERROR,
                message(error, status)), servlet.getResponse());
        HttpServletRequest inbound = servlet.getRequest();
        if (status.is5xxServerError()) {
            log.error("[模型跑批服务] 请求失败 requestId={} method={} path={} status={}",
                    result.getRequestId(), inbound.getMethod(), inbound.getRequestURI(), status.value(), error);
        } else if (status.value() != 404) {
            log.warn("[模型跑批服务] 请求被拒绝 requestId={} method={} path={} status={} reason={}",
                    result.getRequestId(), inbound.getMethod(), inbound.getRequestURI(), status.value(), result.getResultMessage());
        }
        HttpHeaders outbound = new HttpHeaders();
        outbound.putAll(headers);
        outbound.set(REQUEST_ID_HEADER, result.getRequestId());
        outbound.setCacheControl("no-store");
        outbound.setContentType(MediaType.APPLICATION_JSON);
        return super.handleExceptionInternal(error, result, outbound, status, request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handleUnexpected(Exception error, WebRequest request) {
        HttpStatus status = HttpStatus.INTERNAL_SERVER_ERROR;
        if (error instanceof BindException) status = HttpStatus.BAD_REQUEST;
        if (error instanceof DuplicateKeyException) status = HttpStatus.CONFLICT;
        if (error instanceof QueryTimeoutException || error instanceof DataAccessResourceFailureException) {
            status = HttpStatus.SERVICE_UNAVAILABLE;
        }
        return handleExceptionInternal(error, null, HttpHeaders.EMPTY, status, request);
    }

    private static String message(Exception error, HttpStatusCode status) {
        if (error instanceof ResponseStatusException explicit && StringUtils.hasText(explicit.getReason())) {
            return explicit.getReason();
        }
        if (error instanceof BindException binding) {
            String fields = binding.getFieldErrors().stream().limit(3)
                    .map(field -> "参数 " + field.getField() + " " + (field.isBindingFailure()
                            ? "格式不正确" : Objects.toString(field.getDefaultMessage(), "未通过校验")))
                    .collect(Collectors.joining("，"));
            return StringUtils.hasText(fields) ? fields : "请求参数校验失败";
        }
        if (error instanceof MissingServletRequestParameterException missing) return "参数 " + missing.getParameterName() + " 不能为空";
        if (error instanceof MethodArgumentTypeMismatchException mismatch) return "参数 " + mismatch.getName() + " 格式不正确";
        if (error instanceof TypeMismatchException) return "请求参数格式不正确";
        if (error instanceof HttpMessageNotReadableException unreadable) {
            var cause = unreadable.getMostSpecificCause();
            var mapping = unreadable.getCause() instanceof JsonMappingException value ? value
                    : cause instanceof JsonMappingException value ? value : null;
            if (mapping != null && !mapping.getPath().isEmpty()) {
                String field = mapping.getPath().get(mapping.getPath().size() - 1).getFieldName();
                if (field != null && field.matches("[A-Za-z0-9_]{1,80}")) return "请求体字段 " + field + " 格式不正确";
            }
            return "请求体格式错误，请检查 JSON 和字段类型";
        }
        if (error instanceof DuplicateKeyException) return "相同记录已存在，请刷新列表后重试";
        if (error instanceof QueryTimeoutException) return "模型跑批服务数据查询超时，请缩小查询范围后重试";
        if (error instanceof DataAccessResourceFailureException) return "模型跑批服务数据库暂不可用，请稍后重试";
        return switch (status.value()) {
            case 400 -> "请求参数有误，请检查后重试";
            case 401 -> "请求未通过认证，请重新登录";
            case 403 -> "当前账号无权限访问";
            case 404 -> "接口或资源不存在";
            case 405 -> "请求方式不受支持";
            case 413 -> "上传文件超过服务允许的大小";
            case 415 -> "请求内容格式不受支持";
            case 503 -> "模型跑批服务暂不可用，请稍后重试";
            default -> status.is5xxServerError() ? "模型跑批服务处理失败，请提供排查编号联系管理员" : "请求无法处理，请检查后重试";
        };
    }

    private static Result<Void> correlate(Result<Void> result, HttpServletResponse response) {
        String requestId = result.getRequestId();
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,100}")) {
            requestId = UUID.randomUUID().toString();
            result.setRequestId(requestId);
        }
        if (response != null && !response.isCommitted()) response.setHeader(REQUEST_ID_HEADER, requestId);
        return result;
    }
}
