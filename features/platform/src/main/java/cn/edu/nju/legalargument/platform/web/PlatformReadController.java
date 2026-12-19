package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台读接口：工作项、教学练习发布、审计事件（只读资源，仅提供 GET，不提供修改/删除入口）。
 *
 * <p>可见性统一按 404 NOT_VISIBLE 拒绝，不区分「不存在」与「无权」（FR-F14-05，V-02）。
 */
@RestController
public class PlatformReadController {

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final ContractCatalog catalog;

  public PlatformReadController(
      PlatformKernel kernel, PlatformStore store, ContractCatalog catalog) {
    this.kernel = kernel;
    this.store = store;
    this.catalog = catalog;
  }

  @GetMapping("/api/v1/annotation/works/{workId}")
  public ResponseEntity<?> getWork(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("state", work.state);
    body.put("stateName", catalog.stateName(work.state));
    body.put("activePRev", work.activePRev);
    body.put("rRev", work.rRev);
    body.put("revision", work.revision);
    body.put("etag", work.etag());
    return kernel.jsonOk(body);
  }

  /** 教学侧练习发布（可见性 V-01：学生只能访问所在班级的练习）。 */
  @GetMapping("/api/v1/teaching/releases/{releaseId}")
  public ResponseEntity<?> getRelease(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release release = store.release(releaseId);
    boolean visible =
        release != null
            && (!actor.hasRole("STUDENT") || Objects.equals(actor.classId(), release.classId()));
    if (!visible) {
      throw new ApiException("NOT_VISIBLE");
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("releaseId", release.id());
    body.put("classId", release.classId());
    body.put("title", release.title());
    return kernel.jsonOk(body);
  }

  /**
   * 审计事件只读资源：仅 GET；PUT / PATCH / DELETE 由框架按 405 METHOD_NOT_ALLOWED 拒绝
   * （api-conventions.json readOnlyResources，FR-F16-03、IF-SW-05）。
   */
  @GetMapping("/api/v1/annotation/audit-events/{eventId}")
  public ResponseEntity<?> getAuditEvent(
      @PathVariable String eventId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    kernel.authenticate(actorHeader);
    var event =
        store.auditEvents().stream()
            .filter(e -> e.id().equals(eventId))
            .findFirst()
            .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("id", event.id());
    body.put("actor", event.actor());
    body.put("action", event.action());
    body.put("objectId", event.objectId());
    body.put("detail", event.detail());
    return kernel.jsonOk(body);
  }
}
