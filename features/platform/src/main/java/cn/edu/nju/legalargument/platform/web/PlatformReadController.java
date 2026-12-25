package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportBridge;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.GraphBridge;
import cn.edu.nju.legalargument.platform.kernel.Notification;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.PropositionSnapshotGuard;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
  private final TeachingPracticeFacade teachingPractice;

  public PlatformReadController(
      PlatformKernel kernel,
      PlatformStore store,
      ContractCatalog catalog,
      TeachingPracticeFacade teachingPractice) {
    this.kernel = kernel;
    this.store = store;
    this.catalog = catalog;
    this.teachingPractice = teachingPractice;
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
    body.put("finalId", work.finalId);
    body.put("requiredProposition", kernel.effectiveRequired(work, true));
    body.put("submittedProposition", kernel.effectiveSubmitted(work, true));
    body.put("requiredRelation", kernel.effectiveRequired(work, false));
    body.put("submittedRelation", kernel.effectiveSubmitted(work, false));
    body.put("submissionDigest", kernel.submissionDigest(work));
    // v1.17（设计 §3.5.2 / FR-F7-08）：定稿提交集合摘要（随当前活跃 pRev 的有效关系提交与草稿变化）
    body.put("relationSubmissionDigest", kernel.relationSubmissionDigest(work));
    body.put("pRevHistory", new ArrayList<>(work.pRevHistory));
    body.put("revision", work.revision);
    body.put("etag", work.etag());
    return kernel.jsonOk(body);
  }

  /**
   * 读取个人草稿（v1.11；FR-F4-10、FR-F6-12、P-01）：仅所有者可见（他人与不存在同为 404 NOT_VISIBLE）。
   * 返回草稿修订、绑定 pRev、图示待刷新状态与已保存关系内容（含表达式与告警）。
   */
  /**
   * 按结构版本读取图示（FR-F8-01 / NC-R-15）：仅支持 {@code rev=formal}；须已定稿（G2 前置），
   * 未定稿 → 409 STAGE_CLOSED「尚未定稿，暂无法生成正式图示」；只读派生，不写任何状态与审计。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/graph")
  public ResponseEntity<?> getGraph(
      @PathVariable String workId,
      @RequestParam(value = "rev", required = false) String rev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    kernel.requireWriteScope(actor, work, "VIEW_GRAPH");
    boolean formal = "formal".equals(rev);
    if (formal && (!"FINALIZED".equals(work.state) || work.rRev == null || work.finalId == null)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "state", work.id, "工作项尚未定稿，不能生成正式图示", "FINALIZED")),
          "尚未定稿，暂无法生成正式图示");
    }
    if (!formal) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "rev", work.id, "仅支持 rev=formal（按定稿结构版本读图）", "formal")),
          "图示版本参数不合法（仅支持 rev=formal）");
    }
    return kernel.jsonOk(GraphBridge.formalGraph(kernel, store, work));
  }

  /**
   * 下载导出分卷（FR-F8-12、UC11、EX-A4、设计 §8.5.2 / §8.6.2）：按作业归属工作项重新复验可见性与
   * EXPORT 资格；分卷内容先按清单 sha256 核验再交付，支持 HTTP Range 续传（同一作业/分卷 ID，
   * 权限有效且哈希一致），下载事件写 EXPORT 审计。
   */
  @GetMapping("/api/v1/annotation/exports/{jobId}/files/{part}")
  public ResponseEntity<?> downloadExport(
      @PathVariable String jobId,
      @PathVariable String part,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Range", required = false) String rangeHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    ExportJob job = store.exportJob(jobId);
    if (job == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    WorkItem work = kernel.visibleWork(actor, job.workId);
    kernel.requireWriteScope(actor, work, "EXPORT");
    ExportJob.FilePart file = job.file(part);
    if (file == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    byte[] content = file.content();
    String actualSha = ExportBridge.sha256Hex(content);
    if (!file.sha256().equals(actualSha)) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "sha256", job.jobId, "导出分卷内容哈希与清单不一致", file.sha256())),
          "导出分卷完整性校验失败");
    }
    ContentDisposition disposition =
        ContentDisposition.attachment()
            .filename(file.filename(), StandardCharsets.UTF_8)
            .build();
    if (rangeHeader != null && !rangeHeader.isBlank()) {
      long[] span = parseRange(rangeHeader, content.length);
      if (span == null) {
        return ResponseEntity.status(416)
            .header("Accept-Ranges", "bytes")
            .header("Content-Range", "bytes */" + content.length)
            .header("X-Export-File-Sha256", file.sha256())
            .build();
      }
      int start = (int) span[0];
      int end = (int) span[1];
      byte[] slice = Arrays.copyOfRange(content, start, end + 1);
      Map<String, Object> after = exportDownloadAudit(job, file);
      after.put("range", rangeHeader);
      kernel.recordAudit(
          actor,
          "EXPORT",
          work.id,
          "续传下载导出分卷（作业 " + job.jobId + "）",
          "EXPORT",
          null,
          after);
      return ResponseEntity.status(206)
          .contentType(MediaType.parseMediaType(file.contentType()))
          .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
          .header("Accept-Ranges", "bytes")
          .header("Content-Range", "bytes " + start + "-" + end + "/" + content.length)
          .header("X-Export-File-Sha256", file.sha256())
          .contentLength(slice.length)
          .body(slice);
    }
    kernel.recordAudit(
        actor,
        "EXPORT",
        work.id,
        "下载导出分卷（作业 " + job.jobId + "）",
        "EXPORT",
        null,
        exportDownloadAudit(job, file));
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(file.contentType()))
        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
        .header("Accept-Ranges", "bytes")
        .header("X-Export-File-Sha256", file.sha256())
        .body(content);
  }

  private Map<String, Object> exportDownloadAudit(ExportJob job, ExportJob.FilePart file) {
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("jobId", job.jobId);
    after.put("part", file.part());
    after.put("filename", file.filename());
    after.put("sha256", file.sha256());
    return after;
  }

  private static long[] parseRange(String header, long total) {
    if (header == null || total <= 0) {
      return null;
    }
    String value = header.trim();
    if (!value.startsWith("bytes=") || value.indexOf(',') >= 0) {
      return null;
    }
    String spec = value.substring(6).trim();
    int dash = spec.indexOf('-');
    if (dash < 0) {
      return null;
    }
    String left = spec.substring(0, dash).trim();
    String right = spec.substring(dash + 1).trim();
    try {
      long start;
      long end;
      if (left.isEmpty()) {
        if (right.isEmpty()) {
          return null;
        }
        long suffix = Long.parseLong(right);
        if (suffix <= 0) {
          return null;
        }
        start = Math.max(0, total - suffix);
        end = total - 1;
      } else {
        start = Long.parseLong(left);
        if (start < 0 || start >= total) {
          return null;
        }
        if (right.isEmpty()) {
          end = total - 1;
        } else {
          end = Long.parseLong(right);
          if (end < start) {
            return null;
          }
          end = Math.min(end, total - 1);
        }
      }
      return new long[] {start, end};
    } catch (NumberFormatException e) {
      return null;
    }
  }

  /**
   * 列出当前主体在本工作项的个人草稿（v1.22，issue #66 / UC06 入口）：仅返回当前 actor 自己的草稿，
   * 同轮标注员互不可见；只读、不写审计；按草稿 ID 降序（新→旧）。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/drafts")
  public ResponseEntity<?> listDrafts(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    List<Draft> own = new ArrayList<>();
    for (Draft draft : store.drafts().values()) {
      if (draft.workId.equals(work.id) && draft.ownerId.equals(actor.id())) {
        own.add(draft);
      }
    }
    own.sort((a, b) -> b.id.compareTo(a.id));
    List<Map<String, Object>> items = new ArrayList<>();
    for (Draft draft : own) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("draftId", draft.id);
      m.put("workId", draft.workId);
      m.put("ownerId", draft.ownerId);
      m.put("kind", draft.kind);
      m.put("operation", draft.operation);
      m.put("revision", draft.revision);
      m.put("etag", draft.etag());
      m.put("submitted", draft.submitted);
      m.put("boundPRev", draft.boundPRev);
      m.put("graphRevision", draft.graphRevision);
      m.put("graphDirty", draft.graphDirty);
      m.put("graphRefreshedRevision", draft.graphRefreshedRevision);
      m.put("graphReviewedRevision", draft.graphReviewedRevision);
      m.put("graphReviewedBy", draft.graphReviewedBy);
      m.put("graphReviewedAt", draft.graphReviewedAt);
      m.put("relationCount", draft.relations.size());
      items.add(m);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("actorId", actor.id());
    body.put("drafts", items);
    return kernel.jsonOk(body);
  }

  /**
   * 读取当前 ACTIVE 冻结命题快照的元素（v1.22，issue #66 / UC06 关系编辑器依赖）：只读、不写审计；
   * 仅允许读取本工作项当前活跃 pRev 且状态 ACTIVE 的冻结版本；坐标基准与命题域一致（UTF-16 相对
   * 裁判理由局部文本 [start16, end16)）。版本不一致或非 ACTIVE 拒绝，不回退其他版本。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/frozen-propositions")
  public ResponseEntity<?> frozenPropositions(
      @PathVariable String workId,
      @RequestParam(value = "rev", required = false) String rev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    kernel.requireWriteScope(actor, work, "VIEW_GRAPH");
    if (rev == null || rev.isBlank()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "rev", work.id, "须携带当前活跃冻结命题版本 pRev", work.activePRev)),
          "缺少冻结命题版本参数 rev");
    }
    if (work.activePRev == null || !work.activePRev.equals(rev)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "pRev", work.id, "指定 pRev 不是本工作项当前活跃冻结命题版本", work.activePRev)),
          "冻结命题版本与当前活跃 pRev 不一致");
    }
    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "读取冻结命题", "完成上游命题工作区绑定后再读取冻结命题");
    PropositionWorkspace.FrozenVersion frozen =
        PropositionSnapshotGuard.requireActiveFrozen(work, binding);
    List<PropositionElement> ordered = new ArrayList<>(frozen.elements());
    ordered.sort(
        java.util.Comparator.comparingInt(PropositionElement::displayNo)
            .thenComparing(PropositionElement::elementId));
    List<Map<String, Object>> elements = new ArrayList<>();
    for (PropositionElement e : ordered) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("elementId", e.elementId());
      m.put("displayNo", e.displayNo());
      m.put("start16", e.start16());
      m.put("end16", e.end16());
      m.put("typeCode", e.typeCode());
      m.put("quoteHash", e.quoteHash());
      m.put("flags", new ArrayList<>(e.flags()));
      m.put("sourceSubmissionIds", new ArrayList<>(e.sourceSubmissionIds()));
      elements.add(m);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("pRev", frozen.pRev());
    body.put("status", frozen.status());
    body.put("docId", binding.docId);
    body.put("dRev", frozen.dRev());
    body.put("gRev", frozen.gRev());
    body.put("cRev", frozen.cRev());
    body.put("frozenAt", frozen.frozenAt());
    body.put("coordinateBasis", "REASONING_LOCAL");
    body.put("elements", elements);
    return kernel.jsonOk(body);
  }

  /**
   * 读取当前主体经授权的同版理由绑定上下文（v1.23，issue #75 / 丙命题写入联调）：只读派生、零副作用；
   * 判定顺序 认证 401 → 可见性 404 → VIEW_GRAPH 权限 403 → 命题绑定校验（未绑定 409 STAGE_CLOSED、
   * 绑定与工作项失配 409 BASE_CHANGED）→ 200；命题、关系与图示页面共用同一理由原文切片。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/reasoning-context")
  public ResponseEntity<?> reasoningContext(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    kernel.requireWriteScope(actor, work, "VIEW_GRAPH");
    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "读取理由绑定上下文", "完成统一切割版与命题工作区绑定后再读取");
    if (work.activePRev != null) {
      PropositionSnapshotGuard.requireActiveFrozen(work, binding);
    }
    Task task = store.task(work.taskId);
    List<Map<String, Object>> cutUnits = new ArrayList<>();
    int ordinal = 1;
    for (TextInterval interval :
        binding.cutUnits.stream()
            .sorted(
                java.util.Comparator.comparingInt(TextInterval::start16)
                    .thenComparingInt(TextInterval::end16))
            .toList()) {
      Map<String, Object> unit = new LinkedHashMap<>();
      unit.put("unitId", "cu_" + ordinal++);
      unit.put("start16", interval.start16());
      unit.put("end16", interval.end16());
      cutUnits.add(unit);
    }
    Map<String, Object> permissions = new LinkedHashMap<>();
    permissions.put(
        "annotateProposition",
        kernel.hasEffectiveOperation(actor, work, "ANNOTATE_PROPOSITION"));
    permissions.put(
        "adjudicateProposition",
        kernel.hasEffectiveOperation(actor, work, "ADJUDICATE_PROPOSITION"));
    permissions.put(
        "annotateRelation", kernel.hasEffectiveOperation(actor, work, "ANNOTATE_RELATION"));
    permissions.put(
        "adjudicateRelation", kernel.hasEffectiveOperation(actor, work, "ADJUDICATE_RELATION"));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("taskId", work.taskId);
    body.put("docId", binding.docId);
    body.put("dRev", binding.dRev);
    body.put("gRev", binding.gRev);
    body.put("cRev", binding.cRev);
    body.put("state", work.state);
    body.put("archived", task != null && task.archived);
    body.put("coordinateBasis", "REASONING_LOCAL");
    body.put("reasoningText", binding.text);
    body.put("cutUnits", cutUnits);
    body.put("enabledLabelCodes", binding.enabledLabelCodes.stream().sorted().toList());
    body.put("permissions", permissions);
    return kernel.jsonOk(body);
  }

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
    body.put("graphRefreshedRevision", draft.graphRefreshedRevision);
    body.put("graphReviewedRevision", draft.graphReviewedRevision);
    body.put("graphReviewedBy", draft.graphReviewedBy);
    body.put("graphReviewedAt", draft.graphReviewedAt);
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
   * 当前主体可见任务摘要列表（v1.20；FR-F2-10、FR-F14-05）：只读，不写审计、不改状态；
   * 可见性与 GET /tasks/{id} 同口径；按任务 ID 数字后缀降序（新→旧）。
   */
  @GetMapping("/api/v1/annotation/tasks")
  public ResponseEntity<?> listTasks(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    List<Task> visible = new ArrayList<>();
    for (Task task : store.tasks().values()) {
      if (kernel.taskVisibleTo(actor, task)) {
        visible.add(task);
      }
    }
    visible.sort((a, b) -> compareTaskIdDesc(a.id, b.id));
    List<Map<String, Object>> items = new ArrayList<>();
    for (Task task : visible) {
      boolean creator = actor.id().equals(task.createdBy);
      int workCount = 0;
      java.util.Set<String> visibleDocIds = new java.util.LinkedHashSet<>();
      for (String workId : task.workIds) {
        WorkItem w = store.work(workId);
        if (w == null) {
          continue;
        }
        if (!creator && !kernel.effectivelyVisibleTo(actor, w)) {
          continue;
        }
        workCount++;
        if (w.docId != null) {
          visibleDocIds.add(w.docId);
        }
      }
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("taskId", task.id);
      m.put("name", task.name);
      m.put("description", task.description);
      m.put("course", task.course);
      m.put("guideRevisionId", task.guideRevisionId);
      m.put("taskStatus", task.status);
      m.put("publishedAt", task.publishedAt);
      m.put("configLocked", task.configLocked);
      m.put("archived", task.archived);
      m.put("archivedAt", task.archivedAt);
      m.put("archivedBy", task.archivedBy);
      m.put("deadlineAt", task.deadlineAt);
      m.put("createdBy", task.createdBy);
      m.put(
          "documentCount",
          creator ? (task.documents == null ? 0 : task.documents.size()) : visibleDocIds.size());
      m.put("workCount", workCount);
      m.put(
          "missingForPublish",
          "DRAFT".equals(task.status) ? TaskConfigCodec.missingForPublish(task) : List.of());
      m.put("revision", task.revision);
      m.put("etag", task.etag());
      items.add(m);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("tasks", items);
    body.put("total", items.size());
    return kernel.jsonOk(body);
  }

  private static int compareTaskIdDesc(String a, String b) {
    long sa = taskIdSuffix(a);
    long sb = taskIdSuffix(b);
    boolean na = sa >= 0;
    boolean nb = sb >= 0;
    if (na && nb && sa != sb) {
      return Long.compare(sb, sa);
    }
    if (na != nb) {
      return na ? -1 : 1;
    }
    return b.compareTo(a);
  }

  private static long taskIdSuffix(String id) {
    if (id == null) {
      return -1;
    }
    int i = id.lastIndexOf('_');
    if (i < 0 || i == id.length() - 1) {
      return -1;
    }
    String suffix = id.substring(i + 1);
    for (int j = 0; j < suffix.length(); j++) {
      if (!Character.isDigit(suffix.charAt(j))) {
        return -1;
      }
    }
    try {
      return Long.parseLong(suffix);
    } catch (NumberFormatException e) {
      return -1;
    }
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
    body.put("deadlineAt", task.deadlineAt);
    body.put("rounds", Map.of("proposition", roundView(task.proposition), "relation", roundView(task.relation)));
    body.put("taskStatus", task.status);
    body.put("publishedAt", task.publishedAt);
    body.put("configLocked", task.configLocked);
    body.put("archived", task.archived);
    body.put("archivedAt", task.archivedAt);
    body.put("archivedBy", task.archivedBy);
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

  /** 教学侧练习发布（V-01/V-02：学生仅限本班有效成员，教师仅限本人任课班级；F10 只追加标准集与公开标识）。 */
  @GetMapping("/api/v1/teaching/releases/{releaseId}")
  public ResponseEntity<?> getRelease(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release release = kernel.visibleTeachingRelease(actor, releaseId);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("releaseId", release.id());
    body.put("classId", release.classId());
    body.put("title", release.title());
    TeachingPracticeFacade.PracticeReleaseRecord detail =
        teachingPractice.findRelease(release.id()).orElse(null);
    if (detail != null) {
      TeachingPracticeFacade.StandardSetRecord stdSet =
          detail.standardSetId() == null
              ? null
              : teachingPractice.findStandardSet(detail.standardSetId()).orElse(null);
      body.put("standardSetId", detail.standardSetId());
      body.put(
          "sRevs",
          stdSet == null
              ? List.of()
              : stdSet.standards().stream().map(TeachingPracticeFacade.StandardEntry::sRev).toList());
      body.put("standardPublic", stdSet != null && stdSet.published());
      body.put("assignedCount", detail.audienceStudentIds() == null ? 0 : detail.audienceStudentIds().size());
      body.put("coordinateBasis", detail.coordinateBasis());
      var params = detail.comparisonParameters();
      Map<String, Object> paramsView = new LinkedHashMap<>();
      paramsView.put("weights", Map.of(
          "element", params.elementWeight(), "relation", params.relationWeight()));
      paramsView.put("alignmentScoreThreshold", params.alignmentScoreThreshold());
      paramsView.put("boundaryToleranceChars", params.boundaryToleranceChars());
      paramsView.put("countingGranularity", params.countingGranularity());
      body.put("comparisonParameters", paramsView);
    }
    return kernel.jsonOk(body);
  }

  /**
   * 站内通知列表（v1.15；FR-F16-05、SR-F16-03、IF-CM-04、FR-F15-11）：只读，只返回当前认证主体本人通知；
   * 可选 kind ∈ TASK_ASSIGNED|STAGE_ADVANCED|DEADLINE_APPROACHING（非法 422 INVALID_OPERAND）；
   * 本人查询时若处于临近截止窗口则幂等补投本人 DEADLINE_APPROACHING（每任务每人至多 1 条）。
   */
  @GetMapping("/api/v1/annotation/notifications")
  public ResponseEntity<?> listNotifications(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "kind", required = false) String kind) {
    Actor actor = kernel.authenticate(actorHeader);
    String k = null;
    if (kind != null && !kind.isBlank()) {
      k = kind.trim();
      if (!kernel.isValidNotificationKind(k)) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new cn.edu.nju.legalargument.platform.api.ErrorResponse.Detail(
                    "kind",
                    null,
                    "通知类型仅支持 TASK_ASSIGNED、STAGE_ADVANCED 或 DEADLINE_APPROACHING",
                    kind)));
      }
    }
    kernel.materializeDeadlineReminders(actor);
    List<Notification> list = kernel.notificationsOf(actor.id(), k);
    List<Map<String, Object>> views = new ArrayList<>();
    for (Notification n : list) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("notificationId", n.id());
      m.put("recipientId", n.recipientId());
      m.put("kind", n.kind());
      m.put("taskId", n.taskId());
      m.put("workId", n.workId());
      m.put("transitionId", n.transitionId());
      m.put("message", n.message());
      m.put("createdAt", n.createdAt());
      views.add(m);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("notifications", views);
    body.put("total", views.size());
    return kernel.jsonOk(body);
  }

  /**
   * 审计事件筛选查询（FR-F16-04）：按操作人、时间区间、对象、操作类型筛选；只读，不提供修改/删除。
   * 时间区间为 UTC ISO-8601（from 含、to 不含）。
   * v1.16（issue #24 第 2 项）：须持系统权限 AUDIT_READ（未认证 401；缺权限 403 SCOPE_DENIED、零副作用，
   * 权限校验先于筛选/格式参数 422），业务角色不自动获得；见 roles.json R-ROLE-07、permissions V-08。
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
    Actor caller = kernel.authenticate(actorHeader);
    kernel.requireAuditRead(caller);
    List<AuditEvent> events =
        filterAuditEvents(actor, objectId, action, category, parseInstant(from), parseInstant(to));
    List<Map<String, Object>> views = new ArrayList<>();
    for (AuditEvent event : events) {
      views.add(toAuditView(event));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("events", views);
    body.put("total", views.size());
    return kernel.jsonOk(body);
  }

  /**
   * 审计日志导出（FR-F16-04 后半，v1.14）：筛选参数与 GET /audit-events 相同，format ∈ json|csv（默认 json）；
   * 只读、无副作用（导出不追加审计事件，不改业务或版本记录）；csv 为 UTF-8 BOM + RFC 4180 转义。
   * v1.16（issue #24 第 2 项）：须持系统权限 AUDIT_READ（401 / 403 先于 format、时间参数 422）。
   */
  @GetMapping("/api/v1/annotation/audit-events/export")
  public ResponseEntity<?> exportAuditEvents(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "actor", required = false) String actor,
      @RequestParam(value = "objectId", required = false) String objectId,
      @RequestParam(value = "action", required = false) String action,
      @RequestParam(value = "category", required = false) String category,
      @RequestParam(value = "from", required = false) String from,
      @RequestParam(value = "to", required = false) String to,
      @RequestParam(value = "format", required = false) String format) {
    Actor caller = kernel.authenticate(actorHeader);
    kernel.requireAuditRead(caller);
    String fmt = parseFormat(format);
    List<AuditEvent> events =
        filterAuditEvents(actor, objectId, action, category, parseInstant(from), parseInstant(to));
    if ("csv".equals(fmt)) {
      StringBuilder sb = new StringBuilder("\uFEFF");
      sb.append("id,actor,action,category,objectId,detail,at,before,after\n");
      for (AuditEvent e : events) {
        sb.append(csvCell(e.id())).append(',')
            .append(csvCell(e.actor())).append(',')
            .append(csvCell(e.action())).append(',')
            .append(csvCell(e.category())).append(',')
            .append(csvCell(e.objectId())).append(',')
            .append(csvCell(e.detail())).append(',')
            .append(csvCell(e.at())).append(',')
            .append(csvCell(e.before() == null ? "" : kernel.toJson(e.before()))).append(',')
            .append(csvCell(e.after() == null ? "" : kernel.toJson(e.after())))
            .append('\n');
      }
      String ts =
          java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
              .withZone(java.time.ZoneOffset.UTC)
              .format(Instant.now());
      return ResponseEntity.ok()
          .contentType(
              org.springframework.http.MediaType.parseMediaType("text/csv; charset=UTF-8"))
          .header(
              org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
              "attachment; filename=\"audit-events-" + ts + ".csv\"")
          .body(sb.toString());
    }
    List<Map<String, Object>> views = new ArrayList<>();
    for (AuditEvent e : events) {
      views.add(toAuditView(e));
    }
    Map<String, Object> filter = new LinkedHashMap<>();
    filter.put("actor", actor);
    filter.put("objectId", objectId);
    filter.put("action", action);
    filter.put("category", category);
    filter.put("from", from);
    filter.put("to", to);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("exportedAt", Instant.now().toString());
    body.put("format", "json");
    body.put("filter", filter);
    body.put("total", views.size());
    body.put("events", views);
    return kernel.jsonOk(body);
  }

  /**
   * 按文书导出历史版本清单（FR-F16-09，v1.14）：只读；仅工作项可见者（当前有效分配，否则 404 NOT_VISIBLE）。
   * 返回命题版本（pRev 历史：状态 ACTIVITY/ARCHIVED/SUPERSEDED、冻结时间与裁定依据）、关系版本（rRev）
   * 与该工作项相关审计留痕；format ∈ json|csv（默认 json）；归档任务的工作项同样可读。
   */
  @GetMapping("/api/v1/annotation/works/{workId}/history")
  public ResponseEntity<?> getWorkHistory(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "format", required = false) String format) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String fmt = parseFormat(format);
    cn.edu.nju.legalargument.platform.kernel.Task task =
        work.taskId == null ? null : store.task(work.taskId);
    boolean taskArchived = task != null && task.archived;

    cn.edu.nju.legalargument.platform.kernel.PropositionBinding binding =
        store.propositionBinding(work.id);
    Map<String, cn.edu.nju.legalargument.proposition.PropositionWorkspace.FrozenVersion> frozenByPRev =
        new LinkedHashMap<>();
    if (binding != null && binding.versions != null) {
      for (var fv : binding.versions) {
        frozenByPRev.put(fv.pRev(), fv);
      }
    }
    java.util.Set<String> pRevs = new java.util.LinkedHashSet<>(work.pRevHistory);
    if (work.activePRev != null) {
      pRevs.add(work.activePRev);
    }
    if (work.archivedPRev != null) {
      pRevs.add(work.archivedPRev);
    }
    List<Map<String, Object>> pRevHistory = new ArrayList<>();
    List<Map<String, Object>> relationHistory = new ArrayList<>();
    int seq = 0;
    for (String pRev : pRevs) {
      seq++;
      var fv = frozenByPRev.get(pRev);
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("pRev", pRev);
      m.put("sequence", fv != null ? fv.sequence() : seq);
      m.put(
          "status",
          pRev.equals(work.activePRev)
              ? "ACTIVE"
              : (pRev.equals(work.archivedPRev) ? "ARCHIVED" : "SUPERSEDED"));
      m.put("frozenAt", fv != null ? fv.frozenAt() : null);
      m.put("decisionId", fv != null ? fv.decisionId() : null);
      pRevHistory.add(m);
    }
    if (work.rRev != null) {
      Map<String, Object> rm = new LinkedHashMap<>();
      rm.put("rRev", work.rRev);
      rm.put("status", "ACTIVE");
      relationHistory.add(rm);
    }
    List<AuditEvent> relatedAudits = new ArrayList<>();
    // v1.16（issue #24 第 2 项）：附带审计按审计读取范围裁剪——持 AUDIT_READ 见该工作项全部事件，
    // 否则仅见本人操作事件（不借历史清单泄露他人留痕）；工作项不可见 404 已在 visibleWork 先于此处返回。
    boolean fullAudit = kernel.canReadAllAudit(actor);
    for (AuditEvent e : store.auditEvents()) {
      if (work.id.equals(e.objectId()) && (fullAudit || actor.id().equals(e.actor()))) {
        relatedAudits.add(e);
      }
    }

    if ("csv".equals(fmt)) {
      StringBuilder sb = new StringBuilder("\uFEFF");
      sb.append("versionType,versionId,sequence,status,recordedAt,detail\n");
      for (Map<String, Object> m : pRevHistory) {
        sb.append("PROPOSITION,")
            .append(csvCell(String.valueOf(m.get("pRev"))))
            .append(',')
            .append(csvCell(String.valueOf(m.get("sequence"))))
            .append(',')
            .append(csvCell(String.valueOf(m.get("status"))))
            .append(',')
            .append(csvCell(m.get("frozenAt") == null ? "" : String.valueOf(m.get("frozenAt"))))
            .append(',')
            .append(csvCell(m.get("decisionId") == null ? "" : String.valueOf(m.get("decisionId"))))
            .append('\n');
      }
      for (Map<String, Object> m : relationHistory) {
        sb.append("RELATION,")
            .append(csvCell(String.valueOf(m.get("rRev"))))
            .append(",1,")
            .append(csvCell(String.valueOf(m.get("status"))))
            .append(",,\n");
      }
      for (AuditEvent e : relatedAudits) {
        sb.append("AUDIT,")
            .append(csvCell(e.id()))
            .append(",,")
            .append(csvCell(e.category()))
            .append(',')
            .append(csvCell(e.at()))
            .append(',')
            .append(csvCell(e.action() + " " + (e.detail() == null ? "" : e.detail())))
            .append('\n');
      }
      return ResponseEntity.ok()
          .contentType(
              org.springframework.http.MediaType.parseMediaType("text/csv; charset=UTF-8"))
          .header(
              org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
              "attachment; filename=\"work-history-" + work.id + ".csv\"")
          .body(sb.toString());
    }

    List<Map<String, Object>> auditViews = new ArrayList<>();
    for (AuditEvent e : relatedAudits) {
      auditViews.add(toAuditView(e));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("taskId", work.taskId);
    body.put("docId", work.docId);
    body.put("dRev", work.dRev);
    body.put("gRev", work.gRev);
    body.put("state", work.state);
    body.put("stateName", catalog.stateName(work.state));
    body.put("revision", work.revision);
    body.put("taskArchived", taskArchived);
    body.put("activePRev", work.activePRev);
    body.put("archivedPRev", work.archivedPRev);
    body.put("rRev", work.rRev);
    body.put("pRevSequence", work.pRevSequence);
    body.put("pRevHistory", pRevHistory);
    body.put("rRevHistory", relationHistory);
    body.put("auditEvents", auditViews);
    return kernel.jsonOk(body);
  }

  private List<AuditEvent> filterAuditEvents(
      String actor,
      String objectId,
      String action,
      String category,
      Instant fromInstant,
      Instant toInstant) {
    List<AuditEvent> events = new ArrayList<>();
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
      events.add(event);
    }
    return events;
  }

  private static String parseFormat(String format) {
    if (format == null || format.isBlank()) {
      return "json";
    }
    String f = format.trim().toLowerCase(java.util.Locale.ROOT);
    if (!"json".equals(f) && !"csv".equals(f)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new cn.edu.nju.legalargument.platform.api.ErrorResponse.Detail(
                  "format", null, "导出格式仅支持 json 或 csv", format)));
    }
    return f;
  }

  private static String csvCell(String raw) {
    if (raw == null) {
      return "";
    }
    boolean needQuote =
        raw.indexOf(',') >= 0
            || raw.indexOf('"') >= 0
            || raw.indexOf('\n') >= 0
            || raw.indexOf('\r') >= 0;
    if (!needQuote) {
      return raw;
    }
    return "\"" + raw.replace("\"", "\"\"") + "\"";
  }

  /**
   * 审计事件只读资源：仅 GET；PUT / PATCH / DELETE 由框架按 405 METHOD_NOT_ALLOWED 拒绝
   * （api-conventions.json readOnlyResources，FR-F16-03、IF-SW-05）。
   */
  /**
   * 审计事件详情（v1.16 / issue #24 第 2 项）：须系统权限 AUDIT_READ（先认证 401，再权限 403 SCOPE_DENIED、
   * 不泄露事件是否存在）；持权限但事件不存在 → 404 NOT_VISIBLE。
   */
  @GetMapping("/api/v1/annotation/audit-events/{eventId}")
  public ResponseEntity<?> getAuditEvent(
      @PathVariable String eventId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor caller = kernel.authenticate(actorHeader);
    kernel.requireAuditRead(caller);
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
