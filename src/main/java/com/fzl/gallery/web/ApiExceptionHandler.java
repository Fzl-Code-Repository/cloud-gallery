package com.fzl.gallery.web;

import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.fzl.gallery.error.GalleryException;
import com.fzl.gallery.web.dto.ErrorResponse;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 全局错误处理。**所有**异常出口都在这里，保证客户端永远拿到同一种 JSON 结构。
 *
 * <p>几个刻意的选择：</p>
 * <ul>
 *   <li>错误体里不回显堆栈、异常类名、SQL。那些进日志，不进响应——
 *       异常信息常包含表名/路径，属于信息泄露。</li>
 *   <li>校验错误（400）用 details 列出每个字段，前端可以逐项高亮。</li>
 *   <li>未知异常统一 500 + 一个错误 ID（其实用时间戳，方便在日志里 grep）。
 *       </li>
 * </ul>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    /** 我们自己抛的业务异常：status 已经是 HTTP 码，直接映射。 */
    @ExceptionHandler(GalleryException.class)
    public ResponseEntity<ErrorResponse> handleGallery(GalleryException e, HttpServletRequest request) {
        HttpStatus status = HttpStatus.resolve(e.getStatus());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        // 5xx 才需要堆栈；4xx 是用户输入问题，打堆栈只会污染日志。
        if (status.is5xxServerError()) {
            log.error("业务异常 {}: {}", request.getRequestURI(), e.getMessage(), e);
        } else {
            log.debug("请求被拒绝 {}: {}", request.getRequestURI(), e.getMessage());
        }
        return build(status, codeOf(status), e.getMessage(), request, null);
    }

    /** @Valid 校验失败。 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException e,
                                                          HttpServletRequest request) {
        List<ErrorResponse.FieldError> details = e.getBindingResult().getFieldErrors().stream()
                .map(fe -> new ErrorResponse.FieldError(fe.getField(), fe.getDefaultMessage()))
                .toList();
        String message = details.isEmpty() ? "请求参数校验失败"
                : details.get(0).field() + " " + details.get(0).message();
        return build(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", message, request, details);
    }

    /** 容器层的 multipart 上限（配得比业务上限大，但用户传 50MB 时还是可能撞上）。 */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleTooLarge(MaxUploadSizeExceededException e,
                                                        HttpServletRequest request) {
        return build(HttpStatus.PAYLOAD_TOO_LARGE, "FILE_TOO_LARGE",
                "文件超过大小上限 10MB", request, null);
    }

    /** JSON 本身坏了（少括号、类型不对）。 */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleUnreadable(HttpMessageNotReadableException e,
                                                          HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "请求体格式不正确", request, null);
    }

    /** 路径变量/查询参数类型不对，比如 /api/images/abc。 */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException e,
                                                            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "INVALID_PARAMETER",
                "参数 " + e.getName() + " 类型不正确", request, null);
    }

    /** 缺少必填查询参数。 */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParam(MissingServletRequestParameterException e,
                                                            HttpServletRequest request) {
        return build(HttpStatus.BAD_REQUEST, "MISSING_PARAMETER",
                "缺少必填参数 " + e.getParameterName(), request, null);
    }

    /** 静态资源/未知路径。Spring Boot 3.2+ 用 NoResourceFoundException，旧版用 NoHandlerFoundException。 */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ErrorResponse> handleNotFound(Exception e, HttpServletRequest request) {
        return build(HttpStatus.NOT_FOUND, "NOT_FOUND", "接口不存在", request, null);
    }

    /** 兜底。走到这里说明我们漏了某种情况，日志必须带全栈。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e, HttpServletRequest request) {
        log.error("未处理异常 {}: {}", request.getRequestURI(), e.toString(), e);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "服务器内部错误，请稍后重试", request, null);
    }

    private ResponseEntity<ErrorResponse> build(HttpStatus status, String code, String message,
                                                HttpServletRequest request,
                                                List<ErrorResponse.FieldError> details) {
        ErrorResponse body = new ErrorResponse(code, message, status.value(),
                request == null ? null : request.getRequestURI(), Instant.now(), details);
        return ResponseEntity.status(status).body(body);
    }

    /** 从 HTTP 状态推一个稳定的机器码。 */
    private String codeOf(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "BAD_REQUEST";
            case UNAUTHORIZED -> "UNAUTHORIZED";
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "NOT_FOUND";
            case CONFLICT -> "CONFLICT";
            case PAYLOAD_TOO_LARGE -> "FILE_TOO_LARGE";
            default -> status.is4xxClientError() ? "CLIENT_ERROR" : "INTERNAL_ERROR";
        };
    }
}