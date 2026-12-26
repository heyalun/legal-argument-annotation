package cn.edu.nju.legalargument.platform.api;

import cn.edu.nju.legalargument.platform.db.PlatformDatabaseBootstrap;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 部署健康检查（设计 V5.0 §2.8.2：应分别反映认证、正式库、教学库和作业队列）。
 *
 * <p>认证已接入正式登录会话（v1.32：{@code POST /api/v1/auth/login} 签发 Bearer 会话令牌，
 * 健康检查返回 {@code authentication=SESSION}）；数据库按本侧配置与迁移结果返回
 * {@code CONNECTED} 或 {@code NOT_CONFIGURED}，
 * 另一侧始终 {@code NOT_CONFIGURED}（不暴露跨侧配置）；{@code isolation} 反映两库隔离启动自检通过与部署侧别
 * （FR-F16-06、ISO-02）。
 * 路径 {@code /api/v1/health} 为骨架约定，不在 {@code /annotation} 或 {@code /teaching} 业务前缀下。
 */
@RestController
public class HealthController {

  private final IsolationGuard isolationGuard;
  private final PlatformDatabaseBootstrap databaseBootstrap;

  public HealthController(
      IsolationGuard isolationGuard, PlatformDatabaseBootstrap databaseBootstrap) {
    this.isolationGuard = isolationGuard;
    this.databaseBootstrap = databaseBootstrap;
  }

  public record HealthResponse(String status, Map<String, String> components) {}

  @GetMapping(value = "/api/v1/health", produces = "application/json; charset=UTF-8")
  public HealthResponse health() {
    Map<String, String> components = new LinkedHashMap<>();
    components.put("authentication", "SESSION");
    components.put("formalDatabase", databaseBootstrap.formalDatabaseStatus());
    components.put("teachingDatabase", databaseBootstrap.teachingDatabaseStatus());
    components.put("jobQueue", "IN_PROCESS");
    components.put("isolation", "OK:" + isolationGuard.side());
    components.put("deploymentSide", isolationGuard.side());
    return new HealthResponse("UP", components);
  }
}
