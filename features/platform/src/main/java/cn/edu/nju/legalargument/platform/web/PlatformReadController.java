package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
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
    body.put("taskId", work.taskId);
    body.put("docId", work.docId);
    body.put("dRev", work.dRev);
    body.put("gRev", work.gRev);
    body.put("state", work.state);
    body.put("stateName", catalog.stateName(work.state));
    // v1.13（issue #15 意见 4）：现行子标记供页面显示（PENDING_RECHECK 仅提示，不作为独立门禁）
    body.put("subFlags", new ArrayList<>(work.subFlags));
    body.put("activePRev", work.activePRev);
    body.put("rRev", work.rRev);
    body.put("requiredProposition", kernel.effectiveRequired(work, true));
    body.put("submittedProposition", kernel.effectiveSubmitted(work, true));
    body.put("requiredRelation", kernel.effectiveRequired(work, false));
    body.put("submittedRelation", kernel.effectiveSubmitted(work, false));
    body.put("submissionDigest", kernel.submissionDigest(work));
    body.put("pRevHistory", new ArrayList<>(work.pRevHistory));
    body.put("revision", work.revision);
    body.put("etag", work.etag());
    return kernel.jsonOk(body);
  }

  /**
   * 读取个人草稿（v1.11；FR-F4-10、FR-F6-12、P-01）：仅所有者可见（他人与不存在同为 404 NOT_VISIBLE）。
   * 返回草稿修订、绑定 pRev、图示待刷新状态与已保存关系内容（含表达式与告警）。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/drafts/{draftId}")
  public ResponseEntity<?> getDraft(
      @PathVariable String workId,
      @PathVariable String draftId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("draftId", draft.id);
    body.put("workId", draft.workId);
    body.put("ownerId", draft.ownerId);
    body.put("kind", draft.kind);
    body.put("operation", draft.operation);
    body.put("revision", draft.revision);
    body.put("etag", draft.etag());
    body.put("submitted", draft.submitted);
    body.put("boundPRev", draft.boundPRev);
    body.put("graphRevision", draft.graphRevision);
    body.put("graphDirty", draft.graphDirty);
    body.put("content", draft.content == null ? "" : draft.content);
    List<Map<String, Object>> relations = new ArrayList<>();
    for (StoredRelation relation : draft.relations) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("relationId", relation.relationId);
      m.put("kind", relation.kind);
      m.put("pRev", relation.pRev);
      List<Map<String, Object>> operands = new ArrayList<>();
      for (StoredRelation.Operand o : relation.operands) {
        Map<String, Object> om = new LinkedHashMap<>();
        om.put("role", o.role());
        om.put("kind", o.kind());
        om.put("id", o.id());
        om.put("ordinal", o.ordinal());
        operands.add(om);
      }
      m.put("operands", operands);
      m.put("expression", relation.expression);
      List<Map<String, Object>> warnings = new ArrayList<>();
      for (StoredRelation.Warning w : relation.warnings) {
        Map<String, Object> wm = new LinkedHashMap<>();
        wm.put("code", w.code());
        wm.put("message", w.message());
        warnings.add(wm);
      }
      m.put("warnings", warnings);
      m.put("exceptionReason", relation.exceptionReason);
      m.put("confirmationReason", relation.confirmationReason);
      m.put("seq", relation.seq);
      relations.add(m);
    }
    body.put("relations", relations);
    return kernel.jsonOk(body);
  }

  /**
   * 读取任务摘要（v1.8）：仅任务创建者与已分配人员可见（其他人 404 NOT_VISIBLE）；
   * 返回配置摘要、任务状态、发布时间、阶段一配置锁、工作项列表与 ETag。
   */
  @GetMapping("/api/v1/annotation/tasks/{taskId}")
  public ResponseEntity<?> getTask(
      @PathVariable String taskId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    cn.edu.nju.legalargument.platform.kernel.Task task = kernel.visibleTask(actor, taskId);
    boolean creator = actor.id().equals(task.createdBy);
    // v1.13（issue #15 意见 1/2）：可见性与明细按当前有效工作项分配派生（已分配 ∩ 仍持对应角色）
    List<WorkItem> visibleWorks = new ArrayList<>();
    java.util.Set<String> visibleDocIds = new java.util.LinkedHashSet<>();
    for (String workId : task.workIds) {
      WorkItem w = store.work(workId);
      if (w == null) {
        continue;
      }
      if (!creator && !kernel.effectivelyVisibleTo(actor, w)) {
        continue;
      }
      visibleWorks.add(w);
      if (w.docId != null) {
        visibleDocIds.add(w.docId);
      }
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("taskId", task.id);
    body.put("name", task.name);
    body.put("description", task.description);
    body.put("course", task.course);
    body.put("guideRevisionId", task.guideRevisionId);
    List<Map<String, Object>> docs = new ArrayList<>();
    for (cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec.Doc d : task.documents) {
      // 非创建者：文书元数据只返回其可见工作项对应的文书，不得经任务读取绕过工作项可见性（V-01/V-02）
      if (!creator && !visibleDocIds.contains(d.docId())) {
        continue;
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("docId", d.docId());
      m.put("dRev", d.dRev());
      m.put("title", d.title());
      m.put("caseNo", d.caseNo());
      docs.add(m);
    }
    body.put("documents", docs);
    body.put("enabledLabelCodes", new ArrayList<>(task.enabledLabelCodes));
    body.put("cancelRequiredSubclassAcknowledged", task.cancelRequiredSubclassAcknowledged);
    body.put("diffThreshold", task.diffThreshold);
    body.put("cutToleranceChars", task.cutToleranceChars);
    body.put("advanceMode", task.advanceMode);
    body.put("rounds", Map.of("proposition", roundView(task.proposition), "relation", roundView(task.relation)));
    body.put("taskStatus", task.status);
    body.put("publishedAt", task.publishedAt);
    body.put("configLocked", task.configLocked);
    // v1.10：rounds 保留发布时配置快照；已发布任务的可见性与明细按当前有效工作项分配派生：
    // 非创建者只返回自己可见的工作项，每个工作项附 currentAssignments（逐案现行人员，含兼任标记）
    // v1.13：工作项视图附现行 subFlags（供页面显示，PENDING_RECHECK 仅作提示，不作为独立门禁）
    List<Map<String, Object>> works = new ArrayList<>();
    for (WorkItem w : visibleWorks) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("workId", w.id);
      m.put("taskId", w.taskId);
      m.put("docId", w.docId);
      m.put("dRev", w.dRev);
      m.put("state", w.state);
      m.put("subFlags", new ArrayList<>(w.subFlags));
      m.put("currentAssignments", currentAssignmentsView(w));
      works.add(m);
    }
    body.put("works", works);
    body.put("revision", task.revision);
    body.put("etag", task.etag());
    return kernel.jsonOk(body);
  }

  private static Map<String, Object> currentAssignmentsView(WorkItem w) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("proposition", currentRoundView(w, true));
    m.put("relation", currentRoundView(w, false));
    return m;
  }

  private static Map<String, Object> currentRoundView(WorkItem w, boolean propositionRound) {
    String annRole = PlatformKernel.annotatorRole(propositionRound);
    String adjRole = PlatformKernel.adjudicatorRole(propositionRound);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("annotatorIds", new ArrayList<>(w.assignedIds(annRole)));
    m.put(
        "adjudicatorId",
        w.assignedIds(adjRole).isEmpty() ? null : w.assignedIds(adjRole).iterator().next());
    m.put(
        "coAssignmentAcknowledged",
        w.roundCoAssignmentAck.getOrDefault(propositionRound ? "PROPOSITION" : "RELATION", false));
    return m;
  }

  private static Map<String, Object> roundView(
      cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec.Round round) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("annotatorIds", new ArrayList<>(round.annotatorIds()));
    m.put("adjudicatorId", round.adjudicatorId());
    m.put("coAssignmentAcknowledged", round.coAssignmentAcknowledged());
    return m;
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
   * 审计事件筛选查询（FR-F16-04）：按操作人、时间区间、对象、操作类型筛选；只读，不提供修改/删除。
   * 时间区间为 UTC ISO-8601（from 含、to 不含）。管理员/受信任管理人员的系统权限接入前，
   * 以已认证主体读取（P-01 暂定：管理员不入 7 类业务角色）。
   */
  @GetMapping("/api/v1/annotation/audit-events")
  public ResponseEntity<?> listAuditEvents(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "actor", required = false) String actor,
      @RequestParam(value = "objectId", required = false) String objectId,
      @RequestParam(value = "action", required = false) String action,
      @RequestParam(value = "category", required = false) String category,
      @RequestParam(value = "from", required = false) String from,
      @RequestParam(value = "to", required = false) String to) {
    kernel.authenticate(actorHeader);
    Instant fromInstant = parseInstant(from);
    Instant toInstant = parseInstant(to);
    List<Map<String, Object>> events = new ArrayList<>();
    for (AuditEvent event : store.auditEvents()) {
      if (actor != null && !actor.isBlank() && !event.actor().equals(actor)) {
        continue;
      }
      if (objectId != null && !objectId.isBlank() && !event.objectId().equals(objectId)) {
        continue;
      }
      if (action != null && !action.isBlank() && !event.action().equals(action)) {
        continue;
      }
      if (category != null && !category.isBlank() && !event.category().equals(category)) {
        continue;
      }
      Instant at = parseInstant(event.at());
      if (fromInstant != null && (at == null || at.isBefore(fromInstant))) {
        continue;
      }
      if (toInstant != null && (at == null || !at.isBefore(toInstant))) {
        continue;
      }
      events.add(toAuditView(event));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("events", events);
    body.put("total", events.size());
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
    AuditEvent event =
        store.auditEvents().stream()
            .filter(e -> e.id().equals(eventId))
            .findFirst()
            .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    return kernel.jsonOk(toAuditView(event));
  }

  private static Map<String, Object> toAuditView(AuditEvent event) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("id", event.id());
    body.put("actor", event.actor());
    body.put("action", event.action());
    body.put("category", event.category());
    body.put("objectId", event.objectId());
    body.put("detail", event.detail());
    body.put("at", event.at());
    body.put("before", event.before());
    body.put("after", event.after());
    return body;
  }

  private static Instant parseInstant(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return Instant.parse(value);
    } catch (Exception e) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new cn.edu.nju.legalargument.platform.api.ErrorResponse.Detail(
                  "time", null, "时间参数应为 UTC ISO-8601（如 2026-12-19T00:00:00Z）", value)));
    }
  }
}
