package com.example.ylysh.common;

import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/**
 * 全局异常处理：把参数校验、请求体错误和未捕获异常统一转换为 Result 返回体，
 * 避免前端收到无结构的 500 错误。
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
     * 缺少参数、参数类型错误、请求体无法解析等客户端错误。
     */
    @ExceptionHandler({
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class
    })
    public Result<Void> handleBadRequest(Exception exception) {
        log.warn("请求参数错误：{}", exception.getMessage());
        return Result.fail("请求参数格式不正确，请检查后重试");
    }

    /**
     * 兜底处理：记录完整堆栈，对外返回统一提示，避免暴露内部细节。
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleUnexpected(Exception exception) {
        log.error("未捕获的服务异常", exception);
        return Result.fail("服务暂时不可用，请稍后重试");
    }
}
