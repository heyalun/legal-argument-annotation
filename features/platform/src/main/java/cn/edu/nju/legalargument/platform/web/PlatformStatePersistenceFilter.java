package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.db.PlatformStatePersistence;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 写请求成功后把 PlatformStore 运行态落库（未配置数据库时为 no-op）。 */
@Component
public class PlatformStatePersistenceFilter extends OncePerRequestFilter {

  private final PlatformStatePersistence persistence;

  public PlatformStatePersistenceFilter(PlatformStatePersistence persistence) {
    this.persistence = persistence;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(request, response);
    if (!persistence.active() || response.getStatus() >= 400) {
      return;
    }
    String method = request.getMethod();
    if ("GET".equalsIgnoreCase(method)
        || "HEAD".equalsIgnoreCase(method)
        || "OPTIONS".equalsIgnoreCase(method)) {
      return;
    }
    persistence.persist();
  }
}
