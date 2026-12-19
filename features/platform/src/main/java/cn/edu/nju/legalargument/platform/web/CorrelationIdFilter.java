package cn.edu.nju.legalargument.platform.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 调用链关联号：响应头 {@code X-Correlation-Id} 必有；沿用上游值或由服务端生成。
 *
 * <p>契约 {@code contracts/platform/api-conventions.json} → {@code headers[X-Correlation-Id]}：
 * 只用于定位，不参与幂等判定；错误响应体 {@code error.correlationId} 必须与响应头一致。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";
  public static final String REQUEST_ATTRIBUTE = CorrelationIdFilter.class.getName() + ".correlationId";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String correlationId = request.getHeader(HEADER);
    if (correlationId == null || correlationId.isBlank()) {
      correlationId = UUID.randomUUID().toString();
    }
    request.setAttribute(REQUEST_ATTRIBUTE, correlationId);
    response.setHeader(HEADER, correlationId);
    filterChain.doFilter(request, response);
  }

  /** 供错误处理器读取当前请求的关联号。 */
  public static String currentCorrelationId(HttpServletRequest request) {
    Object value = request.getAttribute(REQUEST_ATTRIBUTE);
    if (value instanceof String s && !s.isBlank()) {
      return s;
    }
    return UUID.randomUUID().toString();
  }
}
