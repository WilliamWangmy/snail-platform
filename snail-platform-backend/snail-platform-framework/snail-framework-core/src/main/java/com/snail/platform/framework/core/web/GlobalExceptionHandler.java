package com.snail.platform.framework.core.web;

import com.snail.platform.framework.core.exception.BizException;
import com.snail.platform.framework.core.response.R;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * HTTP 边界异常到 R 的唯一翻译处。
 * 契约:业务拒绝回 HTTP 200 + 非 0 业务码;传输层与鉴权层的失败(404/405/500)回真实状态码;
 * 500 记 error 日志但响应体不暴露堆栈。前端用 HTTP 状态判断"接口是否挂上",用 code 判断"业务是否被拒"。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 兜底日志,含堆栈 */
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 业务文案回传前端的长度上限,超长截断,不信任上游自律 */
    private static final int MAX_BIZ_MESSAGE_LENGTH = 500;

    /**
     * 业务拒绝:业务码原样透传,HTTP 状态保持 200;code≥500 落 warn 便于观测尖刺,4xx 打 debug
     *
     * @param e 业务异常
     * @return 失败信封
     */
    @ExceptionHandler(BizException.class)
    public R<Void> handleBiz(BizException e) {
        if (e.getCode() >= 500) {
            log.warn("业务拒绝 code={}, message={}", e.getCode(), e.getMessage());
        } else {
            log.debug("业务拒绝 code={}, message={}", e.getCode(), e.getMessage());
        }
        return R.fail(e.getCode(), truncate(e.getMessage()));
    }

    /**
     * 截断超长文案,以省略号收尾
     *
     * @param message 原文案
     * @return 不超过上限的文案
     */
    private static String truncate(String message) {
        if (message == null || message.length() <= MAX_BIZ_MESSAGE_LENGTH) {
            return message;
        }
        return message.substring(0, MAX_BIZ_MESSAGE_LENGTH) + "…(已截断)";
    }

    /**
     * @Valid 请求体校验失败:取第一条字段错误,文案带字段名
     *
     * @param e 校验异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public R<Void> handleValidation(MethodArgumentNotValidException e) {
        FieldError first = e.getBindingResult().getFieldErrors().stream().findFirst().orElse(null);
        String message = first == null ? "参数不合法" : first.getField() + ": " + first.getDefaultMessage();
        return R.fail(400, message);
    }

    /**
     * 校验注解直接标在方法参数上(查询串、路径变量)时的拒绝:取第一条消息
     *
     * @param e 校验异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(HandlerMethodValidationException.class)
    public R<Void> handleMethodValidation(HandlerMethodValidationException e) {
        String message = e.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream())
                .map(MessageSourceResolvable::getDefaultMessage)
                .filter(Objects::nonNull)
                .findFirst()
                .orElse("参数不合法");
        return R.fail(400, message);
    }

    /**
     * @Validated 类上的单值校验:取第一条消息
     *
     * @param e 约束违反异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(ConstraintViolationException.class)
    public R<Void> handleConstraintViolation(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream()
                .map(ConstraintViolation::getMessage)
                .findFirst()
                .orElse("参数不合法");
        return R.fail(400, message);
    }

    /**
     * 请求体读不出(JSON 畸形、类型不符):归客户端错误,不进 500 兜底
     *
     * @param e 请求体不可读异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public R<Void> handleUnreadableBody(HttpMessageNotReadableException e) {
        return R.fail(400, "请求体格式不正确");
    }

    /**
     * 缺少必填查询参数
     *
     * @param e 缺参异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public R<Void> handleMissingParam(MissingServletRequestParameterException e) {
        return R.fail(400, "缺少参数 " + e.getParameterName());
    }

    /**
     * 路径变量或查询参数的类型转换失败
     *
     * @param e 类型不匹配异常
     * @return 业务码 400 的失败信封
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public R<Void> handleTypeMismatch(MethodArgumentTypeMismatchException e) {
        return R.fail(400, "参数 " + e.getName() + " 类型不正确");
    }

    /**
     * 上传超限:multipart 阈值先于业务存储配额生效;
     * 业务码用 413,网关与监控可按信封 code 区分"大文件攻击"与普通参数错误
     *
     * @param e 上传超限异常
     * @return 业务码 413 的失败信封
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public R<Void> handleUploadTooLarge(MaxUploadSizeExceededException e) {
        return R.fail(413, "文件超出单次上传大小限制");
    }

    /**
     * 请求方法不支持:传输层错误,回真实 405
     *
     * @param e 方法不支持异常
     * @return 真实 405 + 失败信封
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<R<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(R.fail(405, "请求方法不支持"));
    }

    /**
     * 静态资源/端点不存在:回真实 404
     *
     * @param e 资源不存在异常
     * @return 真实 404 + 失败信封
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<R<Void>> handleNotFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(R.fail(404, "接口不存在"));
    }

    /**
     * 未预期异常兜底:记 error 日志(含堆栈),响应体不暴露内部细节
     *
     * @param e 未预期异常
     * @return 真实 500 + 固定文案信封
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> handleUnknown(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(R.fail(500, "系统繁忙,请稍后再试"));
    }
}
