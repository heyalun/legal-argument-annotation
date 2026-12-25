package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.db.PlatformStatePersistence;
import cn.edu.nju.legalargument.platform.db.TeachingPracticeStatePersistence;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** 写请求成功后把平台运行态与教学练习运行态落库（未配置数据库时为 no-op）。 */
@Component
public class PlatformStatePersistenceFilter extends OncePerRequestFilter {

  private final PlatformStatePersistence persistence;
  private final TeachingPracticeStatePersistence teachingPracticePersistence;

  @Autowired
  public PlatformStatePersistenceFilter(
      PlatformStatePersistence persistence,
      TeachingPracticeStatePersistence teachingPracticePersistence) {
    this.persistence = persistence;
    this.teachingPracticePersistence = teachingPracticePersistence;
  }

  public PlatformStatePersistenceFilter(PlatformStatePersistence persistence) {
    this(persistence, null);
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    chain.doFilter(request, response);
    if (response.getStatus() >= 400) {
      return;
    }
    String method = request.getMethod();
    if ("GET".equalsIgnoreCase(method)
        || "HEAD".equalsIgnoreCase(method)
        || "OPTIONS".equalsIgnoreCase(method)) {
      return;
    }
    if (persistence.active()) {
      persistence.persist();
    }
    if (teachingPracticePersistence != null && teachingPracticePersistence.active()) {
      teachingPracticePersistence.persist();
    }
  }
}
