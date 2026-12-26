package cn.edu.nju.legalargument.platform.api;

import cn.edu.nju.legalargument.platform.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局错误出口：一律按 {@code contracts/platform/errors.json} 的外壳与错误码返回。
 *
 * <p>骨架已覆盖：业务异常（ApiException）、405 方法不允许、422 载荷字段非法、404 不可见（统一隐藏，
 * 不区分「不存在」与「无权」）、500 内部错误。幂等键 / If-Match / 门禁判定顺序等按
 * {@code contracts/platform/gates.json} 在后续迭代补齐。
 */
@RestControllerAdvice
public class ApiExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

  private final ErrorCatalog catalog;

  public ApiExceptionHandler(ErrorCatalog catalog) {
    this.catalog = catalog;
  }

  @ExceptionHandler(ApiException.class)
  public ResponseEntity<ErrorResponse> handleApi(ApiException ex, HttpServletRequest request) {
    return build(ex.code(), ex.messageOverride(), ex.details(), request);
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  public ResponseEntity<ErrorResponse> handleMethodNotAllowed(HttpServletRequest request) {
    return build("METHOD_NOT_ALLOWED", null, List.of(), request);
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  public ResponseEntity<ErrorResponse> handleInvalidPayload(
      MethodArgumentNotValidException ex, HttpServletRequest request) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    ex.getBindingResult()
        .getFieldErrors()
        .forEach(
            fe ->
                details.add(
                    new ErrorResponse.Detail(fe.getField(), null, fe.getDefaultMessage(), null)));
    return build("INVALID_OPERAND", null, details, request);
  }

  @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
  public ResponseEntity<ErrorResponse> handleNotFound(HttpServletRequest request) {
    return build("NOT_VISIBLE", null, List.of(), request);
  }

  @ExceptionHandler(Exception.class)
  public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
    log.error("未处理异常", ex);
    return build("INTERNAL_ERROR", null, List.of(), request);
  }

  private ResponseEntity<ErrorResponse> build(
      String code,
      String messageOverride,
      List<ErrorResponse.Detail> details,
      HttpServletRequest request) {
    ErrorCatalog.Code spec = catalog.code(code);
    String correlationId = CorrelationIdFilter.currentCorrelationId(request);
    String message =
        (messageOverride == null || messageOverride.isBlank()) ? spec.message() : messageOverride;
    ErrorResponse body =
        new ErrorResponse(new ErrorResponse.ApiError(spec.code(), message, correlationId, details));
    // 契约 envelope.contentType = application/json; charset=utf-8；X-Correlation-Id 由过滤器统一设置，此处不再重复加头
    ResponseEntity.BodyBuilder builder =
        ResponseEntity.status(spec.httpStatus())
            .contentType(MediaType.parseMediaType("application/json; charset=UTF-8"));
    if (request != null
        && request.getRequestURI() != null
        && request.getRequestURI().startsWith("/api/v1/teaching/learning")) {
      builder.cacheControl(CacheControl.noStore());
    }
    return builder.body(body);
  }
}
