package cn.edu.nju.legalargument.platform.api;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 部署健康检查（设计 V5.0 §2.8.2：应分别反映认证、正式库、教学库和作业队列）。
 *
 * <p>骨架阶段各依赖尚未接入，返回 {@code NOT_IMPLEMENTED / NOT_CONFIGURED}；接入后按真实探测替换。
 * v1.16：{@code isolation} 反映两库隔离启动自检通过与部署侧别（FR-F16-06、ISO-02）。
 * 路径 {@code /api/v1/health} 为骨架约定，不在 {@code /annotation} 或 {@code /teaching} 业务前缀下。
 */
@RestController
public class HealthController {

  private final IsolationGuard isolationGuard;

  public HealthController(IsolationGuard isolationGuard) {
    this.isolationGuard = isolationGuard;
  }

  public record HealthResponse(String status, Map<String, String> components) {}

  @GetMapping(value = "/api/v1/health", produces = "application/json; charset=UTF-8")
  public HealthResponse health() {
    Map<String, String> components = new LinkedHashMap<>();
    components.put("authentication", "NOT_IMPLEMENTED");
    components.put("formalDatabase", "NOT_CONFIGURED");
    components.put("teachingDatabase", "NOT_CONFIGURED");
    components.put("jobQueue", "IN_PROCESS");
    components.put("isolation", "OK:" + isolationGuard.side());
    components.put("deploymentSide", isolationGuard.side());
    return new HealthResponse("UP", components);
  }
}
