package com.example.ylysh.common;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常处理：把参数校验、请求体错误和未捕获异常统一转换为 Result 返回体，
 * 避免前端收到无结构的 500 错误。
 * <p>
 * 一条重要边界：<b>HTTP 状态码必须如实表达错误类别</b>。
 * 之前所有异常都返回 200 + {@code code:1}，于是出现两个真实故障：
 * <ul>
 *   <li>登录过期时后端抛 401，前端只看到「服务暂时不可用」，不会清凭证跳登录页，
 *       用户被卡在原地反复点击；</li>
 *   <li>前端拼错路径（或前后端版本不一致）时后端 404，前端写好的
 *       「接口不存在，请确认前后端版本一致」永远不触发，同时 ERROR 日志被这类
 *       噪音刷满，真的 500 反而被淹没。</li>
 * </ul>
 * 因此这里对 404 与 {@link ResponseStatusException} 单独处理，保留真实状态码。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 表单 / JSON 参数校验失败。
     */
    @ExceptionHandler(BindException.class)
    public Result<Void> handleBindException(BindException exception) {
        FieldError fieldError = exception.getBindingResult().getFieldError();
        String message = fieldError == null ? "请求参数不合法" : fieldError.getDefaultMessage();
        return Result.fail(message);
    }

    /**
     * 方法参数上的约束校验失败。
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public Result<Void> handleConstraintViolation(ConstraintViolationException exception) {
        String message = exception.getConstraintViolations().stream()
                .findFirst()
                .map(violation -> violation.getMessage())
                .orElse("请求参数不合法");
        return Result.fail(message);
    }

    /**
     * {@code @RequestBody} + {@code @Valid} 校验失败（B-R1：请求体强类型化后统一走这里）。
     * <p>
     * 返回真实 400，并给出字段级提示；否则会落到兜底分支变成 200 + 「服务暂时不可用」，
     * 前端既拿不到具体原因，也会把参数错误误判成服务端故障。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleMethodArgumentNotValid(MethodArgumentNotValidException exception) {
        String message = exception.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(FieldError::getDefaultMessage)
                .orElse("请求参数不合法");
        log.warn("请求体校验失败：{}", message);
        return Result.fail(message);
    }

    /**
     * 缺少参数、参数类型错误、请求体无法解析等客户端错误。
     * <p>
     * 返回真实 400：这类错误是调用方造成的，若回 200 + {@code code:1}，
     * 监控与部署校验（V09 非法 JSON 必须被拒绝）只能看到「成功」，
     * 无法把参数错误与服务端故障区分开。
     */
    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleBadRequest(Exception exception) {
        log.warn("请求参数错误：{}", exception.getMessage());
        return Result.fail("请求参数格式不正确，请检查后重试");
    }

    /**
     * 请求路径没有对应的处理器（前后端版本不一致、路径拼错）。
     * <p>
     * 返回真实 404，而不是转成 200 + 「服务暂时不可用」：
     * 后者会让前端把「接口不存在」显示成「服务端挂了」，排查方向直接跑偏。
     * 同时降为 warn 级——这不是服务端故障，不该占用错误日志。
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Result<Void> handleNotFound(Exception exception) {
        log.warn("请求的接口不存在：{}", exception.getMessage());
        return Result.fail("接口不存在，请确认前后端版本一致");
    }

    /**
     * 主动抛出的带状态码异常（如未登录 401、越权 403）。
     * <p>
     * 保留原状态码：前端靠 401 判断是否需要清凭证跳登录页，靠 403 判断无权访问。
     * 4xx 属于调用方问题，记 warn；5xx 才是服务端故障，记 error 并带回堆栈。
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Result<Void>> handleResponseStatus(ResponseStatusException exception) {
        HttpStatus status = HttpStatus.resolve(exception.getStatusCode().value());
        if (status == null) {
            status = HttpStatus.INTERNAL_SERVER_ERROR;
        }
        String reason = exception.getReason() == null || exception.getReason().isBlank()
                ? defaultMessage(status) : exception.getReason();
        if (status.is5xxServerError()) {
            log.error("服务端异常（{}）：{}", status.value(), reason, exception);
        } else {
            log.warn("请求被拒绝（{}）：{}", status.value(), reason);
        }
        return ResponseEntity.status(status).body(Result.fail(reason));
    }

    /**
     * 兜底处理：记录完整堆栈，对外返回统一提示，避免暴露内部细节。
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnexpected(Exception exception) {
        log.error("未捕获的服务异常", exception);
        return Result.fail("服务暂时不可用，请稍后重试");
    }

    /** 只有异常里没写原因时才用的兜底文案，与前端 friendlyMessage 的措辞保持一致 */
    private static String defaultMessage(HttpStatus status) {
        return switch (status) {
            case UNAUTHORIZED -> "未登录，请先登录";
            case FORBIDDEN -> "没有访问权限";
            case NOT_FOUND -> "接口不存在，请确认前后端版本一致";
            case TOO_MANY_REQUESTS -> "请求过于频繁，请稍后再试";
            default -> status.is5xxServerError() ? "服务暂时不可用，请稍后重试" : "请求失败，请稍后重试";
        };
    }
}
