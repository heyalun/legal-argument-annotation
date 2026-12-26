package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.AuthSessionStore;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 会话认证解析（v1.32）：请求携带 {@code Authorization: Bearer <token>} 时校验会话令牌，
 * 有效则把会话主体 ID 作为已验证的 {@code X-Actor-Id} 注入后续控制器并写入请求属性；
 * 令牌无效或过期则清空该请求头，由内核按 401 UNAUTHENTICATED 拒绝。未携带 Authorization 时保持原请求不变。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AuthSessionFilter extends OncePerRequestFilter {

  private static final String ACTOR_HEADER = "X-Actor-Id";
  private static final String AUTHORIZATION = "Authorization";
  private static final String BEARER_PREFIX = "Bearer ";

  private final AuthSessionStore sessions;

  public AuthSessionFilter(AuthSessionStore sessions) {
    this.sessions = sessions;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String authorization = request.getHeader(AUTHORIZATION);
    if (authorization == null) {
      filterChain.doFilter(request, response);
      return;
    }
    String token = bearerToken(authorization);
    String actorId = token == null ? null : sessions.resolve(token).orElse(null);
    if (actorId != null) {
      request.setAttribute(AuthSessionStore.REQUEST_ATTRIBUTE, actorId);
    }
    filterChain.doFilter(new SessionAuthenticatedRequest(request, actorId), response);
  }

  /** 从 Authorization 头解析 Bearer 令牌；缺失、格式不符或空白返回 null。 */
  public static String bearerToken(String authorization) {
    if (authorization == null) {
      return null;
    }
    String value = authorization.trim();
    if (value.length() <= BEARER_PREFIX.length()
        || !value.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
      return null;
    }
    String token = value.substring(BEARER_PREFIX.length()).trim();
    return token.isEmpty() ? null : token;
  }

  private static final class SessionAuthenticatedRequest extends HttpServletRequestWrapper {

    private final String actorId;

    SessionAuthenticatedRequest(HttpServletRequest request, String actorId) {
      super(request);
      this.actorId = actorId;
    }

    @Override
    public String getHeader(String name) {
      if (ACTOR_HEADER.equalsIgnoreCase(name)) {
        return actorId;
      }
      return super.getHeader(name);
    }

    @Override
    public Enumeration<String> getHeaders(String name) {
      if (ACTOR_HEADER.equalsIgnoreCase(name)) {
        return actorId == null
            ? Collections.emptyEnumeration()
            : Collections.enumeration(java.util.List.of(actorId));
      }
      return super.getHeaders(name);
    }
  }
}
