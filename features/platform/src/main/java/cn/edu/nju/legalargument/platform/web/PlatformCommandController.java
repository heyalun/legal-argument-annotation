package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.CutContext;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportBridge;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.FinalSnapshot;
import cn.edu.nju.legalargument.platform.kernel.GraphBridge;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PersonnelChange;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.PropositionBindingAdapter;
import cn.edu.nju.legalargument.platform.kernel.PropositionBridge;
import cn.edu.nju.legalargument.platform.kernel.PropositionSnapshotGuard;
import cn.edu.nju.legalargument.platform.kernel.PropositionWriteBridge;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RelationBridge;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck;
import cn.edu.nju.legalargument.relationrender.RelationSignatures;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 标注域写命令入口（/api/v1/annotation）。
 *
 * <p>每个命令严格按 gates.json 的 7 步判定顺序执行：认证 → 可见性 → 幂等回执 → 写权限 → 状态门禁 →
 * 版本 → 载荷；任一步失败即拒绝且不产生持久化副作用（fail closed）。成功时写回执、审计与版本记录。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformCommandController {

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final ObjectMapper mapper;
  private final Environment environment;
  private final ObjectProvider<InputPlatformFacade> inputFacadeProvider;

  public PlatformCommandController(
      PlatformKernel kernel,
      PlatformStore store,
      ObjectMapper mapper,
      Environment environment,
      ObjectProvider<InputPlatformFacade> inputFacadeProvider) {
    this.kernel = kernel;
    this.store = store;
    this.mapper = mapper;
    this.environment = environment;
    this.inputFacadeProvider = inputFacadeProvider;
  }

  /**
   * 开通或复用当前主体在本工作项当前轮次的个人草稿（v1.22，issue #66）：
   * 复用当前有效未提交草稿（关系草稿须已绑定当前活跃 pRev），不存在则新建并绑定当前 pRev；
   * 已提交草稿与旧 pRev 绑定草稿保留为历史与提交记录，不回退复用（PR #68 复核）。
   */
  @PostMapping("/works/{workId}/drafts")
  public ResponseEntity<?> openDraft(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "OPEN_DRAFT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    String kind =
        payload != null && payload.hasNonNull("kind") ? payload.get("kind").asText() : null;
    if (!"PROPOSITION".equals(kind) && !"RELATION".equals(kind)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "kind", work.id, "草稿类型只允许 PROPOSITION 或 RELATION", "PROPOSITION|RELATION")));
    }
    boolean relationDraft = "RELATION".equals(kind);
    String operation =
        payload.hasNonNull("operation") ? payload.get("operation").asText() : null;
    Set<String> allowedOperations =
        relationDraft
            ? Set.of("ANNOTATE_RELATION", "ADJUDICATE_RELATION")
            : Set.of("ANNOTATE_PROPOSITION", "ADJUDICATE_PROPOSITION");
    if (operation == null || operation.isBlank()) {
      String adjudicatorRole =
          relationDraft
              ? PlatformKernel.RELATION_ADJUDICATOR_ROLE
              : PlatformKernel.PROPOSITION_ADJUDICATOR_ROLE;
      String annotatorRole =
          relationDraft
              ? PlatformKernel.RELATION_ANNOTATOR_ROLE
              : PlatformKernel.PROPOSITION_ANNOTATOR_ROLE;
      operation =
          kernel.effectiveAssigned(work, adjudicatorRole).contains(actor.id())
              ? (relationDraft ? "ADJUDICATE_RELATION" : "ADJUDICATE_PROPOSITION")
              : (relationDraft ? "ANNOTATE_RELATION" : "ANNOTATE_PROPOSITION");
      if (!kernel.effectiveAssigned(work, annotatorRole).contains(actor.id())
          && !kernel.effectiveAssigned(work, adjudicatorRole).contains(actor.id())) {
        operation = relationDraft ? "ANNOTATE_RELATION" : "ANNOTATE_PROPOSITION";
      }
    }
    if (!allowedOperations.contains(operation)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "operation",
                  work.id,
                  "草稿操作与类型不匹配",
                  relationDraft ? "ANNOTATE_RELATION|ADJUDICATE_RELATION" : "ANNOTATE_PROPOSITION|ADJUDICATE_PROPOSITION")));
    }
    kernel.requireWriteScope(actor, work, operation);
    kernel.requireNotArchived(work);
    if (relationDraft) {
      kernel.requireRelationOpen(work);
      kernel.requireRelationEditable(work);
    } else {
      kernel.requirePropositionEditable(work);
    }

    Draft existing = null;
    for (Draft candidate : store.drafts().values()) {
      if (work.id.equals(candidate.workId)
          && actor.id().equals(candidate.ownerId)
          && kind.equals(candidate.kind)
          && operation.equals(candidate.operation)
          && !candidate.submitted
          && (!relationDraft || Objects.equals(work.activePRev, candidate.boundPRev))) {
        if (existing == null || candidate.id.compareTo(existing.id) > 0) {
          existing = candidate;
        }
      }
    }
    boolean created = false;
    Draft draft = existing;
    if (draft == null) {
      draft =
          new Draft(
              kernel.nextId(relationDraft ? "d_rel" : "d_prop"),
              work.id,
              actor.id(),
              kind,
              operation);
      if (relationDraft) {
        draft.boundPRev = work.activePRev;
        draft.graphDirty = true;
      } else {
        draft.formalContext = true;
      }
      store.putDraft(draft);
      created = true;
      kernel.recordAudit(actor, action, draft.id, "开通个人草稿（" + kind + "/" + operation + "）");
    }
    Map<String, Object> resp = draftView(draft);
    resp.put("created", created);
    resp.put("reused", !created);
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  private static Map<String, Object> draftView(Draft draft) {
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("draftId", draft.id);
    resp.put("workId", draft.workId);
    resp.put("ownerId", draft.ownerId);
    resp.put("kind", draft.kind);
    resp.put("operation", draft.operation);
    resp.put("revision", draft.revision);
    resp.put("etag", draft.etag());
    resp.put("submitted", draft.submitted);
    resp.put("boundPRev", draft.boundPRev);
    resp.put("graphRevision", draft.graphRevision);
    resp.put("graphDirty", draft.graphDirty);
    resp.put("graphRefreshedRevision", draft.graphRefreshedRevision);
    resp.put("graphReviewedRevision", draft.graphReviewedRevision);
    resp.put("graphReviewedBy", draft.graphReviewedBy);
    resp.put("graphReviewedAt", draft.graphReviewedAt);
    resp.put("relationCount", draft.relations.size());
    return resp;
  }

  /** 保存个人草稿（命题轮或关系轮）：步骤 4 写权限 → 步骤 5 门禁/只读锁 → 步骤 6 If-Match → 步骤 7 载荷。 */
  @PutMapping("/works/{workId}/drafts/{draftId}")
  public ResponseEntity<?> saveDraft(
      @PathVariable String workId,
      @PathVariable String draftId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "SAVE_DRAFT";
    String requestHash = RequestHasher.hash("PUT", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    if ("PROPOSITION".equals(draft.kind)) {
      kernel.requirePropositionEditable(work);
    } else {
      kernel.requireRelationOpen(work);
      kernel.requireRelationEditable(work);
    }
    if (draft.submitted) {
      throw kernel.rejectStage(
          work, "草稿处于未提交状态", "已提交的草稿只读，如需修改请重新起草或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    boolean bindRelationDraft = kernel.relationDraftNeedsBinding(work, draft);

    if ("PROPOSITION".equals(draft.kind) && draft.formalContext) {
      try {
        PropositionWriteBridge.DraftPayload command =
            PropositionWriteBridge.parse(payload, work.id);
        if (command != null) {
          PropositionBinding binding =
              PropositionSnapshotGuard.requireBinding(
                  kernel, work, "保存命题草稿", "待统一切割版与命题草稿接入后再保存");
          PropositionWriteBridge.saveDraft(
              binding,
              work,
              actor,
              draft,
              command,
              kernel.propositionPrerequisites(work, false),
              Clock.systemUTC());
        }
      } catch (PropositionViolation ex) {
        throw PropositionBridge.toApiException(ex);
      }
    }

    if (bindRelationDraft) {
      draft.boundPRev = work.activePRev;
    }
    draft.content = rawBody == null ? "" : rawBody;
    draft.revision++;
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("draftId", draft.id);
    resp.put("revision", draft.revision);
    resp.put("etag", draft.etag());
    kernel.recordAudit(actor, action, draft.id, "保存草稿修订");
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 新增关系（关系草稿写接口，v1.11 / issue #12）：未冻结命中 G1；权限/幂等/门禁/If-Match 之后、
   * 首次绑定与任何写入之前，按当前 ACTIVE 冻结快照调用 {@link RelationValidator#validateCreate}；
   * 仅在 Accepted 且需确认告警已附确认理由后，同一事务持久化关系内容、表达式、修订与图版本。
   */
  @PostMapping("/works/{workId}/drafts/{draftId}/relations")
  public ResponseEntity<?> addRelation(
      @PathVariable String workId,
      @PathVariable String draftId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "ADD_RELATION";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    kernel.requireRelationOpen(work);
    kernel.requireRelationEditable(work);
    if (draft.submitted) {
      throw kernel.rejectStage(
          work, "草稿处于未提交状态", "已提交的关系草稿只读，如需修改请重新起草或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    boolean bindRelationDraft = kernel.relationDraftNeedsBinding(work, draft);

    // ---- 领域校验阶段：先装配冻结命题与草稿已有关系，调用 RelationValidator；任何拒绝均不落库 ----
    RelationRequest relationRequest = parseRelationRequest(payload, work, draft);
    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "新增关系", "待统一切割版与命题草稿接入后再执行");
    PropositionWorkspace.FrozenVersion frozen =
        PropositionSnapshotGuard.requireActiveFrozen(work, binding);

    RelationValidator.Scope scope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    Map<String, Integer> displayNos = new LinkedHashMap<>();
    for (PropositionElement e : frozen.elements()) {
      propositions.add(
          new RelationValidator.Proposition(e.elementId(), scope, e.typeCode(), e.displayNo()));
      displayNos.put(e.elementId(), e.displayNo());
    }
    List<RelationValidator.Relation> existing = new ArrayList<>();
    Map<String, String> expressions = new LinkedHashMap<>();
    for (StoredRelation stored : draft.relations) {
      existing.add(RelationBridge.toValidatorRelation(stored, scope));
      expressions.put(stored.relationId, stored.expression);
    }
    String relationId =
        relationRequest.relationId() != null ? relationRequest.relationId() : nextRelationId(draft);
    List<RelationValidator.Operand> validatorOperands = new ArrayList<>();
    List<StoredRelation.Operand> storedOperands = new ArrayList<>();
    for (int i = 0; i < relationRequest.operands().size(); i++) {
      OperandSpec op = relationRequest.operands().get(i);
      validatorOperands.add(
          new RelationValidator.Operand(
              RelationValidator.Role.valueOf(op.role()),
              RelationValidator.OperandKind.valueOf(op.kind()),
              op.id(),
              i + 1));
      storedOperands.add(new StoredRelation.Operand(op.role(), op.kind(), op.id(), i + 1));
    }
    RelationValidator.Relation candidate =
        new RelationValidator.Relation(
            relationId,
            scope,
            RelationValidator.RelationKind.valueOf(relationRequest.kind()),
            validatorOperands,
            relationRequest.exceptionReason());
    RelationValidator.Result verdict =
        RelationValidator.validateCreate(
            new RelationValidator.Context(scope, propositions, existing), candidate);
    List<StoredRelation.Warning> warnings = new ArrayList<>();
    if (verdict instanceof RelationValidator.Rejected rejected) {
      throw relationRejected(rejected);
    } else if (!(verdict instanceof RelationValidator.Accepted accepted)) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "relation", relationId, "关系结构校验尚未完成，不能保存", null)),
          "关系结构校验尚未完成，不能保存");
    } else {
      List<String> confirmCodes = new ArrayList<>();
      for (RelationValidator.Warning warning : accepted.warnings()) {
        warnings.add(new StoredRelation.Warning(warning.name(), warning.message()));
        if (warning == RelationValidator.Warning.CROSS_TYPE_ATTACK
            || warning == RelationValidator.Warning.UNUSUAL_SUPPORT) {
          confirmCodes.add(warning.name());
        }
      }
      if (!confirmCodes.isEmpty()
          && (relationRequest.confirmationReason() == null
              || relationRequest.confirmationReason().isBlank())) {
        throw new ApiException(
            "VALIDATION_FAILED",
            List.of(
                new ErrorResponse.Detail(
                    "confirmationReason",
                    relationId,
                    "告警项 " + confirmCodes + " 须随确认理由提交后保存（设计表 4-4 步骤 4）",
                    "非空 confirmationReason")),
            "需确认项（" + String.join("/", confirmCodes) + "）须随确认理由提交");
      }
    }

    // ---- 事务提交：Accepted 且确认完成，才首次绑定并写入关系内容/修订/图版本/回执/审计 ----
    // v1.12：J/I 成功保存前按规范顺序重排并自 1 重编号（命题按显示序号升序在前、关系引用在后）；
    // 校验失败时 details 的 operands[i] 保留请求当时的规范位次（members 简写同序映射为 1 起）。
    List<StoredRelation.Operand> canonicalOperands =
        canonicalizeOperands(relationRequest.kind(), storedOperands, displayNos);
    String expression =
        buildExpression(relationRequest.kind(), canonicalOperands, displayNos, expressions);
    if (bindRelationDraft) {
      draft.boundPRev = work.activePRev;
    }
    StoredRelation stored =
        new StoredRelation(
            relationId,
            relationRequest.kind(),
            work.activePRev,
            canonicalOperands,
            expression,
            warnings,
            relationRequest.exceptionReason(),
            relationRequest.confirmationReason(),
            draft.relations.size() + 1);
    draft.relations.add(stored);
    draft.revision++;
    draft.graphRevision++;
    draft.graphDirty = true;
    draft.graphRefreshedRevision = null;
    clearGraphReview(draft);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("draftId", draft.id);
    resp.put("relationId", relationId);
    resp.put("kind", relationRequest.kind());
    resp.put("pRev", work.activePRev);
    resp.put("boundPRev", draft.boundPRev);
    List<Map<String, Object>> operandsView = new ArrayList<>();
    for (StoredRelation.Operand o : stored.operands) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("role", o.role());
      m.put("kind", o.kind());
      m.put("id", o.id());
      m.put("ordinal", o.ordinal());
      operandsView.add(m);
    }
    resp.put("operands", operandsView);
    resp.put("expression", expression);
    List<Map<String, Object>> warningsView = new ArrayList<>();
    for (StoredRelation.Warning w : warnings) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("code", w.code());
      m.put("message", w.message());
      warningsView.add(m);
    }
    resp.put("warnings", warningsView);
    if (relationRequest.exceptionReason() != null) {
      resp.put("exceptionReason", relationRequest.exceptionReason());
    }
    if (relationRequest.confirmationReason() != null) {
      resp.put("confirmationReason", relationRequest.confirmationReason());
    }
    resp.put("draftRevision", draft.revision);
    resp.put("revision", draft.revision);
    resp.put("etag", draft.etag());
    resp.put("graphRevision", draft.graphRevision);
    resp.put("graphDirty", draft.graphDirty);
    kernel.recordAudit(actor, action, draftId, "新增关系 " + relationId + " " + expression);
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 刷新关系草稿预览图示（v1.22，issue #66 / UC06 步骤 4 / P-01）：仅关系草稿所有者本人；请求体
   * {graphRevision} 须与当前草稿 graphRevision 一致（否则 409 REV_CONFLICT）；以当前 ACTIVE 冻结命题快照
   * 与本人草稿 relations[] 重建预览（meta.preview=true），成功后清理 graphDirty 并清空旧核查状态。
   * 布局由服务端按确定性算法派生随响应回显，不单独持久化；正式图接口不参与预览。
   */
  @PostMapping("/works/{workId}/drafts/{draftId}/graph-refresh")
  public ResponseEntity<?> refreshDraftGraph(
      @PathVariable String workId,
      @PathVariable String draftId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "REFRESH_DRAFT_GRAPH";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    if (!"RELATION".equals(draft.kind)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "draftId", draft.id, "仅关系草稿支持预览图示刷新", "RELATION")));
    }
    kernel.requireRelationOpen(work);
    kernel.requireRelationEditable(work);
    if (draft.submitted) {
      throw kernel.rejectStage(
          work, "草稿处于未提交状态", "已提交的关系草稿只读，如需修改请重新起草或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    requireCurrentGraphRevision(payload, draft);
    boolean bindRelationDraft = kernel.relationDraftNeedsBinding(work, draft);
    Map<String, Object> preview = GraphBridge.previewGraph(kernel, store, work, draft);

    if (bindRelationDraft) {
      draft.boundPRev = work.activePRev;
    }
    draft.graphDirty = false;
    draft.graphRefreshedRevision = draft.graphRevision;
    clearGraphReview(draft);
    draft.revision++;
    Map<String, Object> resp = draftView(draft);
    resp.put("draftRevision", draft.revision);
    resp.putAll(preview);
    kernel.recordAudit(
        actor,
        action,
        draft.id,
        "刷新关系草稿预览图示（graphRevision=" + draft.graphRevision + "）");
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 保存当前 graphRevision 的图示人工核查状态（v1.22，issue #66 / UC06 步骤 5 / UC18 步骤 2）：
   * 须显式 reviewed=true、graphRevision 与当前一致、graphDirty=false、当前修订已成功刷新
   * （graphRefreshedRevision=graphRevision，不得以默认 false 代替刷新证据）且预览可投影；
   * 成功后记录核查人/时间。
   */
  @PostMapping("/works/{workId}/drafts/{draftId}/graph-review")
  public ResponseEntity<?> reviewDraftGraph(
      @PathVariable String workId,
      @PathVariable String draftId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "REVIEW_DRAFT_GRAPH";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    if (!"RELATION".equals(draft.kind)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "draftId", draft.id, "仅关系草稿支持图示核查", "RELATION")));
    }
    kernel.requireRelationOpen(work);
    kernel.requireRelationEditable(work);
    if (draft.submitted) {
      throw kernel.rejectStage(
          work, "草稿处于未提交状态", "已提交的关系草稿只读，如需修改请重新起草或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    requireCurrentGraphRevision(payload, draft);
    requireReviewedFlag(payload);
    boolean bindRelationDraft = kernel.relationDraftNeedsBinding(work, draft);
    if (draft.graphDirty) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "graphDirty",
                  draft.id,
                  "图示待刷新，须先刷新预览图示再确认核查（graphDirty=true）",
                  "false")),
          "当前状态：关系草稿图示待刷新（graphDirty=true）；缺失的前置条件：已完成预览刷新（graphDirty=false）；可执行的下一步：先刷新预览图示再确认核查。");
    }
    if (draft.graphRefreshedRevision == null
        || !draft.graphRefreshedRevision.equals(draft.graphRevision)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "graphRefreshedRevision",
                  draft.id,
                  "当前 graphRevision="
                      + draft.graphRevision
                      + " 尚无成功刷新预览图示的证据，须先刷新再确认核查",
                  String.valueOf(draft.graphRevision))),
          "当前状态：关系草稿当前修订的图示尚未成功刷新；缺失的前置条件：已成功刷新预览图示（graphRefreshedRevision 等于当前 graphRevision）；可执行的下一步：先刷新预览图示再确认核查。");
    }
    GraphBridge.previewGraph(kernel, store, work, draft);

    if (bindRelationDraft) {
      draft.boundPRev = work.activePRev;
    }
    draft.graphReviewedRevision = draft.graphRevision;
    draft.graphReviewedBy = actor.id();
    draft.graphReviewedAt = Instant.now().toString();
    draft.revision++;
    Map<String, Object> resp = draftView(draft);
    resp.put("draftRevision", draft.revision);
    resp.put("graphReviewed", true);
    kernel.recordAudit(
        actor,
        action,
        draft.id,
        "确认核查关系草稿预览图示（graphRevision=" + draft.graphRevision + "）");
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 删除关系草稿中的关系（v1.22，issue #66 / UC06 分支 3b / N-08）：仅无其他关系直接或传递引用的
   * 关系允许删除并重建；存在直接/传递依赖时 422 VALIDATION_FAILED 列出依赖路径且零写入，须先处理外层。
   */
  @DeleteMapping("/works/{workId}/drafts/{draftId}/relations/{relationId}")
  public ResponseEntity<?> deleteRelation(
      @PathVariable String workId,
      @PathVariable String draftId,
      @PathVariable String relationId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "DELETE_RELATION";
    String requestHash = RequestHasher.hash("DELETE", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    if (!"RELATION".equals(draft.kind)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "draftId", draft.id, "仅关系草稿支持删除关系", "RELATION")));
    }
    kernel.requireRelationOpen(work);
    kernel.requireRelationEditable(work);
    if (draft.submitted) {
      throw kernel.rejectStage(
          work, "草稿处于未提交状态", "已提交的关系草稿只读，如需修改请重新起草或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    kernel.relationDraftNeedsBinding(work, draft);

    StoredRelation target = null;
    for (StoredRelation relation : draft.relations) {
      if (relationId.equals(relation.relationId)) {
        target = relation;
        break;
      }
    }
    if (target == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    List<Dependent> dependents = dependentsOf(draft.relations, relationId);
    if (!dependents.isEmpty()) {
      List<ErrorResponse.Detail> details = new ArrayList<>();
      for (Dependent dep : dependents) {
        details.add(
            new ErrorResponse.Detail(
                "relations[" + dep.seq + "]",
                dep.relationId,
                "N-08 被删除关系 "
                    + relationId
                    + " 被该关系"
                    + (dep.direct ? "直接" : "传递")
                    + "引用（路径："
                    + String.join(" -> ", dep.path)
                    + "）；请先删除或替换外层关系",
                relationId));
      }
      throw new ApiException(
          "VALIDATION_FAILED",
          details,
          "被引用关系不能直接删除（N-08）：请先处理外层关系");
    }
    draft.relations.remove(target);
    List<StoredRelation> renumbered = new ArrayList<>();
    for (int i = 0; i < draft.relations.size(); i++) {
      StoredRelation old = draft.relations.get(i);
      renumbered.add(
          new StoredRelation(
              old.relationId,
              old.kind,
              old.pRev,
              old.operands,
              old.expression,
              old.warnings,
              old.exceptionReason,
              old.confirmationReason,
              i + 1));
    }
    draft.relations.clear();
    draft.relations.addAll(renumbered);
    draft.revision++;
    draft.graphRevision++;
    draft.graphDirty = true;
    draft.graphRefreshedRevision = null;
    clearGraphReview(draft);
    Map<String, Object> resp = draftView(draft);
    resp.put("deletedRelationId", relationId);
    resp.put("remainingRelations", draft.relations.size());
    resp.put("draftRevision", draft.revision);
    kernel.recordAudit(actor, action, draft.id, "删除关系 " + relationId + "（无依赖误录纠错）");
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  private record Dependent(String relationId, int seq, boolean direct, List<String> path) {}

  private static List<Dependent> dependentsOf(List<StoredRelation> relations, String targetId) {
    Map<String, List<StoredRelation>> parentsByChild = new LinkedHashMap<>();
    for (StoredRelation relation : relations) {
      for (StoredRelation.Operand operand : relation.operands) {
        if ("RELATION".equals(operand.kind())) {
          parentsByChild
              .computeIfAbsent(operand.id(), key -> new ArrayList<>())
              .add(relation);
        }
      }
    }
    List<Dependent> out = new ArrayList<>();
    Set<String> visited = new java.util.LinkedHashSet<>();
    visited.add(targetId);
    List<List<String>> queue = new ArrayList<>();
    queue.add(List.of(targetId));
    int head = 0;
    while (head < queue.size()) {
      List<String> path = queue.get(head++);
      String child = path.get(path.size() - 1);
      for (StoredRelation parent : parentsByChild.getOrDefault(child, List.of())) {
        if (!visited.add(parent.relationId)) {
          continue;
        }
        List<String> nextPath = new ArrayList<>(path);
        nextPath.add(parent.relationId);
        out.add(
            new Dependent(parent.relationId, parent.seq, path.size() == 1, List.copyOf(nextPath)));
        queue.add(nextPath);
      }
    }
    out.sort(
        java.util.Comparator.comparingInt(Dependent::seq).thenComparing(Dependent::relationId));
    return out;
  }

  private static void clearGraphReview(Draft draft) {
    draft.graphReviewedRevision = null;
    draft.graphReviewedBy = null;
    draft.graphReviewedAt = null;
  }

  private static void requireCurrentGraphRevision(JsonNode payload, Draft draft) {
    if (payload == null
        || !payload.isObject()
        || !payload.has("graphRevision")
        || !payload.get("graphRevision").isIntegralNumber()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "graphRevision",
                  draft.id,
                  "须携带整数 graphRevision（当前草稿图示修订号）",
                  String.valueOf(draft.graphRevision))));
    }
    long requested = payload.get("graphRevision").asLong();
    if (requested < 0) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "graphRevision",
                  draft.id,
                  "graphRevision 不能为负数",
                  String.valueOf(draft.graphRevision))));
    }
    if (requested != draft.graphRevision) {
      throw new ApiException(
          "REV_CONFLICT",
          List.of(
              new ErrorResponse.Detail(
                  "graphRevision",
                  draft.id,
                  "请求 graphRevision 已过期，当前草稿图示修订号为 " + draft.graphRevision,
                  String.valueOf(draft.graphRevision))),
          "图示修订号已过期，请按最新 graphRevision 重新刷新");
    }
  }

  private static void requireReviewedFlag(JsonNode payload) {
    if (payload == null
        || !payload.isObject()
        || !payload.has("reviewed")
        || !payload.get("reviewed").isBoolean()
        || !payload.get("reviewed").asBoolean()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "reviewed", null, "须显式人工确认核查（reviewed=true）", "true")),
          "须显式人工确认核查图示（reviewed=true）");
    }
  }

  /**
   * UC18 关系草稿提交前置校验（v1.22，issue #66）：服务端复验 ACTIVE 冻结命题快照与当前 pRev、
   * 关系结构完整性（FN-03~08）、无关系时显式 noRelationConfirmed=true、图示无待刷新且已对当前
   * graphRevision 完成人工核查；可选请求字段 graphRevision 与当前不一致时 409 REV_CONFLICT。
   * 全部在任何状态写入之前执行，拒绝零写入。
   */
  private void requireRelationSubmissionReady(WorkItem work, Draft draft, JsonNode payload) {
    if (payload != null && payload.isObject()) {
      if (payload.has("noRelationConfirmed")
          && !payload.get("noRelationConfirmed").isBoolean()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "noRelationConfirmed",
                    draft.id,
                    "noRelationConfirmed 须为布尔值",
                    "true|false")));
      }
      if (payload.has("graphRevision") && !payload.get("graphRevision").isIntegralNumber()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "graphRevision",
                    draft.id,
                    "graphRevision 须为整数",
                    String.valueOf(draft.graphRevision))));
      }
      if (payload.has("graphRevision")) {
        long requested = payload.get("graphRevision").asLong();
        if (requested != draft.graphRevision) {
          throw new ApiException(
              "REV_CONFLICT",
              List.of(
                  new ErrorResponse.Detail(
                      "graphRevision",
                      draft.id,
                      "请求 graphRevision 与当前草稿不一致（当前 " + draft.graphRevision + "）",
                      String.valueOf(draft.graphRevision))),
              "图示修订号已过期，请刷新并重新核查后再提交");
        }
      }
    }

    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "提交关系草稿", "待统一切割版与命题草稿接入后再执行");
    PropositionWorkspace.FrozenVersion frozen =
        PropositionSnapshotGuard.requireActiveFrozen(work, binding);
    RelationValidator.Scope scope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    for (PropositionElement e : frozen.elements()) {
      propositions.add(
          new RelationValidator.Proposition(e.elementId(), scope, e.typeCode(), e.displayNo()));
    }
    List<RelationFinalizeCheck.Entry> entries =
        RelationBridge.entries(draft.relations, work.docId, work.activePRev);
    RelationFinalizeCheck.Numbering numbering = RelationBridge.numbering(draft.relations);
    RelationFinalizeCheck.Result check =
        RelationFinalizeCheck.check(scope, propositions, entries, numbering);
    if (!check.passed()) {
      throw RelationBridge.structureRejected(check);
    }
    boolean noRelationConfirmed =
        payload != null
            && payload.isObject()
            && payload.has("noRelationConfirmed")
            && payload.get("noRelationConfirmed").isBoolean()
            && payload.get("noRelationConfirmed").asBoolean();
    if (draft.relations.isEmpty() && !noRelationConfirmed) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "noRelationConfirmed",
                  draft.id,
                  "关系集为空时须人工明确确认无关系（noRelationConfirmed=true）",
                  "true")),
          "关系集为空时须人工确认确实无关系（noRelationConfirmed=true）");
    }
    if (draft.graphDirty) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "graphDirty",
                  draft.id,
                  "图示待刷新（graphDirty=true），须刷新预览图示并人工核查",
                  "false")),
          "当前状态：关系草稿图示待刷新（graphDirty=true）；缺失的前置条件：图示已刷新（graphDirty=false）并完成人工核查；可执行的下一步：先刷新预览图示并确认核查后再提交。");
    }
    if (draft.graphRefreshedRevision == null
        || !draft.graphRefreshedRevision.equals(draft.graphRevision)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "graphRefreshedRevision",
                  draft.id,
                  "当前 graphRevision="
                      + draft.graphRevision
                      + " 的图示尚未成功刷新（缺少刷新证据），须刷新预览图示并人工核查",
                  String.valueOf(draft.graphRevision))),
          "当前状态：当前 graphRevision="
              + draft.graphRevision
              + " 的图示未成功刷新；缺失的前置条件：graphRefreshedRevision 等于当前 graphRevision；可执行的下一步：刷新预览图示并确认核查后再提交。");
    }
    if (draft.graphReviewedRevision == null
        || !draft.graphReviewedRevision.equals(draft.graphRevision)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "graphReviewedRevision",
                  draft.id,
                  "当前 graphRevision="
                      + draft.graphRevision
                      + " 的图示尚未人工核查，或关系修改后旧核查已失效",
                  String.valueOf(draft.graphRevision))),
          "当前状态：当前 graphRevision="
              + draft.graphRevision
              + " 的图示未完成人工核查；缺失的前置条件：graphReviewedRevision 等于当前 graphRevision；可执行的下一步：刷新预览图示并确认核查后再提交。");
    }
  }

  private record OperandSpec(String role, String kind, String id) {}

  private record RelationRequest(
      String pRev,
      String kind,
      String relationId,
      List<OperandSpec> operands,
      String exceptionReason,
      String confirmationReason) {}

  /** 新增关系请求体解析（v1.11）：字段/枚举/类型非法 → 422 INVALID_OPERAND；`pRev` 与活跃基准不符 → 409 BASE_CHANGED。 */
  private static RelationRequest parseRelationRequest(JsonNode payload, WorkItem work, Draft draft) {
    if (payload == null || !payload.isObject()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  null, null, "新增关系请求体应为 JSON 对象", "pRev/kind/operands")));
    }
    Set<String> known =
        Set.of(
            "pRev",
            "basePRev",
            "kind",
            "operands",
            "members",
            "relationId",
            "exceptionReason",
            "confirmationReason");
    Iterator<String> names = payload.fieldNames();
    while (names.hasNext()) {
      String field = names.next();
      if (!known.contains(field)) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(new ErrorResponse.Detail(field, null, "未知的新增关系字段：" + field, "contract")));
      }
    }
    JsonNode pRevNode = payload.get("pRev");
    if (pRevNode == null || !pRevNode.isTextual() || pRevNode.asText().isBlank()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "pRev", null, "新增关系须携带基准 pRev（当前活跃冻结版本）", "pRev")));
    }
    String pRev = pRevNode.asText().trim();
    if (!Objects.equals(work.activePRev, pRev)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "pRev",
                  draft.id,
                  "请求 pRev 与当前活跃 pRev 不一致，须在当前冻结基准上新增关系",
                  work.activePRev)));
    }
    JsonNode kindNode = payload.get("kind");
    if (kindNode == null
        || !kindNode.isTextual()
        || !Set.of("S", "A", "J", "M", "I").contains(kindNode.asText())) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail("kind", null, "关系类型只允许 S/A/J/M/I", "S|A|J|M|I")));
    }
    String kind = kindNode.asText();

    boolean hasOperands = payload.has("operands");
    boolean hasMembers = payload.has("members");
    if (hasOperands && hasMembers) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "operands", null, "operands 与 members 只能二选一", "operands 或 members")));
    }
    List<OperandSpec> operands = new ArrayList<>();
    if (hasOperands) {
      JsonNode arr = payload.get("operands");
      if (!arr.isArray() || arr.isEmpty()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "operands", null, "操作数列表应为非空数组", "operands[]")));
      }
      int index = 0;
      for (JsonNode n : arr) {
        index++;
        if (!n.isObject()) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "operands[" + index + "]", null, "操作数应为对象", "role/kind/id")));
        }
        Set<String> allowed = Set.of("role", "kind", "id");
        Iterator<String> fn = n.fieldNames();
        while (fn.hasNext()) {
          String f = fn.next();
          if (!allowed.contains(f)) {
            throw new ApiException(
                "INVALID_OPERAND",
                List.of(
                    new ErrorResponse.Detail(
                        "operands[" + index + "]." + f,
                        null,
                        "未知的操作数字段：" + f,
                        "role/kind/id")));
          }
        }
        String role =
            n.hasNonNull("role") && n.get("role").isTextual() ? n.get("role").asText() : null;
        if (role == null || !Set.of("SOURCE", "TARGET", "MEMBER").contains(role)) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "operands[" + index + "].role",
                      null,
                      "操作数角色只允许 SOURCE/TARGET/MEMBER",
                      "SOURCE|TARGET|MEMBER")));
        }
        String opKind =
            n.hasNonNull("kind") && n.get("kind").isTextual() ? n.get("kind").asText() : null;
        if (opKind == null || !Set.of("PROPOSITION", "RELATION").contains(opKind)) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "operands[" + index + "].kind",
                      null,
                      "操作数类型只允许 PROPOSITION/RELATION",
                      "PROPOSITION|RELATION")));
        }
        String id =
            n.hasNonNull("id") && n.get("id").isTextual() ? n.get("id").asText().trim() : "";
        if (id.isBlank() || id.length() > 64) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "operands[" + index + "].id",
                      null,
                      "操作数应为非空稳定标识（≤64 字符）",
                      "elementId/relationId")));
        }
        operands.add(new OperandSpec(role, opKind, id));
      }
    } else if (hasMembers) {
      if (!"J".equals(kind) && !"I".equals(kind)) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "members", null, "members 简写仅适用于 J/I（其余关系请用 operands）", "operands")));
      }
      JsonNode arr = payload.get("members");
      if (!arr.isArray() || arr.isEmpty()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail("members", null, "成员列表应为非空数组", "members[]")));
      }
      int index = 0;
      for (JsonNode n : arr) {
        index++;
        String opKind = "PROPOSITION";
        String id = null;
        if (n.isTextual()) {
          id = n.asText().trim();
        } else if (n.isObject()) {
          if (n.hasNonNull("kind")) {
            if (!n.get("kind").isTextual()
                || !Set.of("PROPOSITION", "RELATION").contains(n.get("kind").asText())) {
              throw new ApiException(
                  "INVALID_OPERAND",
                  List.of(
                      new ErrorResponse.Detail(
                          "members[" + index + "].kind",
                          null,
                          "成员类型只允许 PROPOSITION/RELATION",
                          "PROPOSITION|RELATION")));
            }
            opKind = n.get("kind").asText();
          }
          id = n.hasNonNull("id") && n.get("id").isTextual() ? n.get("id").asText().trim() : null;
        }
        if (id == null || id.isBlank() || id.length() > 64) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "members[" + index + "]",
                      null,
                      "成员应为非空稳定标识（字符串或 {kind,id}）",
                      "elementId/relationId")));
        }
        operands.add(new OperandSpec("MEMBER", opKind, id));
      }
    } else {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "operands", null, "缺少操作数 operands（J/I 可用 members 简写）", "operands[]")));
    }

    String relationId = optionalText(payload, "relationId", 64);
    if (relationId != null) {
      relationId = relationId.trim();
      if (relationId.isBlank()) {
        relationId = null;
      }
    }
    String exceptionReason = optionalText(payload, "exceptionReason", 500);
    String confirmationReason = optionalText(payload, "confirmationReason", 500);
    return new RelationRequest(pRev, kind, relationId, operands, exceptionReason, confirmationReason);
  }

  private static String optionalText(JsonNode payload, String field, int maxLength) {
    if (!payload.has(field) || payload.get(field).isNull()) {
      return null;
    }
    JsonNode n = payload.get(field);
    if (!n.isTextual() || n.asText().length() > maxLength) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  field,
                  null,
                  field + " 应为不超过 " + maxLength + " 字符的字符串",
                  "≤" + maxLength)));
    }
    return n.asText();
  }

  /** 领域拒绝 → 平台错误码（INVALID_OPERAND / VALIDATION_FAILED）与操作数定位 details。 */
  private static ApiException relationRejected(RelationValidator.Rejected rejected) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    if (rejected.operand() != null) {
      details.add(
          new ErrorResponse.Detail(
              "operands[" + rejected.operand().ordinal() + "]",
              rejected.operand().id(),
              rejected.message(),
              rejected.relationId()));
    } else {
      details.add(
          new ErrorResponse.Detail("relation", rejected.relationId(), rejected.message(), null));
    }
    if (!rejected.path().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "path",
              rejected.relationId(),
              "引用路径：" + String.join(" → ", rejected.path()),
              null));
    }
    if (!rejected.direct().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "directDependents",
              rejected.relationId(),
              "直接引用者：" + rejected.direct(),
              null));
    }
    if (!rejected.transitive().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "transitiveDependents",
              rejected.relationId(),
              "传递引用者：" + rejected.transitive(),
              null));
    }
    String code =
        rejected.errorCode() == RelationValidator.ErrorCode.INVALID_OPERAND
            ? "INVALID_OPERAND"
            : "VALIDATION_FAILED";
    return new ApiException(code, details, rejected.message());
  }

  private static String nextRelationId(Draft draft) {
    int max = 0;
    for (StoredRelation relation : draft.relations) {
      String id = relation.relationId;
      if (id != null && id.startsWith("R-") && id.length() > 2) {
        try {
          max = Math.max(max, Integer.parseInt(id.substring(2)));
        } catch (NumberFormatException ignored) {
          // 非数字序号不参与自增
        }
      }
    }
    return String.format("R-%02d", max + 1);
  }

  /**
   * J/I 操作数规范化（v1.12，与 relation-render 规范化口径对齐）：命题成员按显示序号升序排在前面，
   * 关系引用排在其后（按 id 升序）；S/A/M 保持 SOURCE/TARGET 角色与请求位次。成功后按规范顺序
   * 自 1 连续重编号保存与回显；校验失败不调用本方法（保留请求原位置供定位）。
   */
  private static List<StoredRelation.Operand> canonicalizeOperands(
      String kind, List<StoredRelation.Operand> operands, Map<String, Integer> displayNos) {
    if (!"J".equals(kind) && !"I".equals(kind)) {
      return operands;
    }
    List<StoredRelation.Operand> ordered = new ArrayList<>(operands);
    ordered.sort(
        (a, b) -> {
          boolean aProp = "PROPOSITION".equals(a.kind());
          boolean bProp = "PROPOSITION".equals(b.kind());
          if (aProp && bProp) {
            return Integer.compare(
                displayNos.getOrDefault(a.id(), Integer.MAX_VALUE),
                displayNos.getOrDefault(b.id(), Integer.MAX_VALUE));
          }
          if (aProp != bProp) {
            return aProp ? -1 : 1;
          }
          return a.id().compareTo(b.id());
        });
    List<StoredRelation.Operand> renumbered = new ArrayList<>();
    for (int i = 0; i < ordered.size(); i++) {
      StoredRelation.Operand o = ordered.get(i);
      renumbered.add(new StoredRelation.Operand(o.role(), o.kind(), o.id(), i + 1));
    }
    return renumbered;
  }

  /**
   * 按稳定结构生成表达式（P-03；v1.11/v1.12）：操作数按已规范化的存储顺序；命题用显示序号 pN、
   * 内层关系展开为其已存表达式（如 S(p1, p2)、J(p1, p2)、J(p2, M(p1, p3)) 中命题在前）。
   */
  private static String buildExpression(
      String kind,
      List<StoredRelation.Operand> operands,
      Map<String, Integer> displayNos,
      Map<String, String> expressions) {
    List<String> parts = new ArrayList<>();
    for (StoredRelation.Operand op : operands) {
      if ("PROPOSITION".equals(op.kind())) {
        Integer no = displayNos.get(op.id());
        parts.add(no == null ? op.id() : "p" + no);
      } else {
        parts.add(expressions.getOrDefault(op.id(), op.id()));
      }
    }
    return kind + "(" + String.join(", ", parts) + ")";
  }

  /**
   * 确认命题裁定（T06 冻结，v1.11 / issue #12）：全部提交 + 人工确认后，同一事务内以命题域
   * {@code freezeForPlatform} 生成 pRev 与冻结快照（平台不再自行生成 pRev），原命题集只读（L1）。
   */
  @PostMapping("/works/{workId}/freeze")
  public ResponseEntity<?> freeze(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "FREEZE_PROPOSITION";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    kernel.requireNotArchived(work);

    if (!"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(work, freezeMissing(work), freezeNext(work));
    }
    // v1.9：应提交人数与已提交人数按事务中当前有效分配计算（不写回，被拒请求零副作用）
    int propRequired = kernel.effectiveRequired(work, true);
    int propSubmitted = kernel.effectiveSubmitted(work, true);
    if (propSubmitted < propRequired) {
      throw kernel.rejectStage(
          work,
          "命题轮全部有效标注员提交（当前 " + propSubmitted + "/" + propRequired + "）并完成人工确认",
          "等待其余命题标注员提交后确认推进");
    }
    // T06 守卫（v1.8/v1.9 / FR-F2-07、R-TASK-08）：关系轮人员在命题冻结前须补齐
    // （有效标注员 ≥2 且有效裁定者恰 1；每轮单裁定者）
    List<String> relProblems = kernel.roundStaffProblems(work, false);
    if (!relProblems.isEmpty()) {
      throw kernel.rejectStage(
          work,
          "关系轮人员已补齐（" + String.join("；", relProblems) + "）",
          "补齐关系轮人员（至少 2 名有效关系标注员与 1 名有效关系裁定者）后再冻结");
    }
    List<String> propProblems = kernel.roundStaffProblems(work, true);
    if (!propProblems.isEmpty()) {
      throw kernel.rejectStage(
          work,
          "命题轮人员已补齐（" + String.join("；", propProblems) + "）",
          "补齐命题轮人员（至少 2 名有效命题标注员与 1 名有效命题裁定者）后再冻结");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    // ---- v1.11/v1.12（issue #12）：命题域真实冻结，pRev 只取 FreezeOutcome.result().pRev() ----
    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "命题冻结", "待统一切割版与命题草稿接入后再执行");
    // FZ-12：全文无 IS 须显式确认——只认真实请求中显式提交的 true，缺失/null/false 均传 false
    boolean noIssueAcknowledged = false;
    if (payload != null && payload.isObject()) {
      JsonNode ack = payload.get("noIssueAcknowledged");
      noIssueAcknowledged = ack != null && ack.isBoolean() && ack.asBoolean();
    }
    PropositionWorkspace.Prerequisites prerequisites =
        kernel.propositionPrerequisites(work, noIssueAcknowledged);
    PropositionWorkspace.FreezePayload freezePayload = freezePayload(payload, binding);
    PropositionWorkspace.FreezeCommand freezeCommand =
        new PropositionWorkspace.FreezeCommand(idemKey, binding.revision, freezePayload);
    PropositionWorkspace workspace =
        PropositionBridge.workspace(
            binding, work.state, work.activePRev, prerequisites, Clock.systemUTC());
    PropositionWorkspace.FreezeOutcome outcome;
    try {
      outcome =
          workspace.freezeForPlatform(
              new PropositionWorkspace.Actor(actor.id(), actor.roles()),
              freezeCommand,
              prerequisites);
    } catch (PropositionViolation ex) {
      // 领域拒绝原码映射；此时工作项、绑定、回执、迁移与审计均未写入
      throw PropositionBridge.toApiException(ex);
    }

    // 命题域全部校验通过：同一事务提交领域状态、活跃 pRev 指针、迁移与审计
    PropositionBridge.applySnapshot(binding, workspace.snapshot());
    String newPRev = outcome.result().pRev();
    String from = work.state;
    work.activePRev = newPRev;
    work.state = outcome.result().state();
    // v1.13（issue #15 意见 4）：冻结成功进入关系轮，命题轮已结束的子标记清除
    // （ADJUDICATION_DRAFT / PENDING_RECHECK / PROPOSITION_REVISION_FLAG 仅属已结束的命题轮）
    work.subFlags.clear();
    work.pRevSequence = outcome.version().sequence();
    if (!work.pRevHistory.contains(newPRev)) {
      work.pRevHistory.add(newPRev);
    }
    // 关系轮在新 pRev 上重新归集有效关系提交（旧 pRev 的提交保留为历史）
    work.relationSubmitters.clear();
    work.relationSubmissionDrafts.clear();
    // 按当前有效分配重算各轮应提交人数并清零关系轮已提交计数（v1.9）
    kernel.recalcStaffCounts(work);
    work.revision++;
    kernel.recordTransition("T06", action, from, work.state, actor, "命题裁定确认冻结，生成 pRev");
    kernel.recordAudit(
        actor, action, workId, "冻结命题集并生成 pRev " + newPRev, "FREEZE", null, null);
    // v1.15（FR-F16-05 / FR-F15-11）：T06 冻结成功通知当前有效关系标注员
    kernel.notifyStageAdvanced(work, actor, "T06", from, work.state);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", action);
    resp.put("state", work.state);
    resp.put("pRev", newPRev);
    resp.put("pRevSequence", outcome.version().sequence());
    resp.put("subFlags", new ArrayList<>(work.subFlags));
    resp.put("frozenAt", outcome.version().frozenAt());
    resp.put("decisionId", outcome.version().decisionId());
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 冻结确认请求 → 命题域 FreezePayload（v1.11/v1.12）：confirm/confirmed 二次确认（FZ-11）；
   * submissionDigest 为必填的提交集合摘要（FZ-10）——省略、null、非字符串或空串/空白均交给命题域按
   * INVALID_OPERAND 拒绝，平台不得以服务端当前摘要补默认值；省略 reason/guideClauses 时以已保存的
   * 裁定依据（decisionDraft）为准（FZ-09）；noIssueAcknowledged 由 Prerequisites 显式传入（FZ-12）。
   */
  private static PropositionWorkspace.FreezePayload freezePayload(
      JsonNode payload, PropositionBinding binding) {
    boolean confirmed = false;
    String digest = null;
    boolean carriesBasis = false;
    String reason = null;
    List<String> clauses = List.of();
    if (payload != null && payload.isObject()) {
      JsonNode confirmNode = payload.has("confirm") ? payload.get("confirm") : payload.get("confirmed");
      confirmed = confirmNode != null && confirmNode.isBoolean() && confirmNode.asBoolean();
      if (payload.has("submissionDigest")) {
        JsonNode digestNode = payload.get("submissionDigest");
        digest = digestNode != null && digestNode.isTextual() ? digestNode.asText() : null;
      }
      if (payload.has("reason") || payload.has("guideClauses")) {
        carriesBasis = true;
        reason = payload.hasNonNull("reason") ? payload.get("reason").asText() : null;
        List<String> parsed = new ArrayList<>();
        JsonNode gc = payload.get("guideClauses");
        if (gc != null && gc.isArray()) {
          for (JsonNode n : gc) {
            parsed.add(n.asText());
          }
        }
        clauses = parsed;
      }
    }
    if (!carriesBasis && binding.decisionDraft != null) {
      reason = binding.decisionDraft.reason();
      clauses = binding.decisionDraft.guideClauses();
    }
    return new PropositionWorkspace.FreezePayload(confirmed, digest, reason, clauses);
  }

  /**
   * 确认关系定稿（T08，v1.17 接入 FR-F7-08 / 设计 §3.5.2）：全部关系提交 + 人工确认与复核后写 rRev 与
   * FinalSnapshot，关系集只读（L2）。
   *
   * <p>请求体 {@code {confirm: true, submissionDigest}}：confirm/confirmed 须为显式布尔 true（零关系同样需要
   * 人工确认）；submissionDigest 为 GET /works/{w} 的 relationSubmissionDigest（缺失/非字符串/空白 → 422
   * INVALID_OPERAND；非空但不一致 → 409 BASE_CHANGED）。校验通过后以当前 ACTIVE 冻结命题快照与权威关系集
   * （当前唯一有效关系裁定者在活跃 pRev 上的关系定稿草稿，kind=RELATION、operation=ADJUDICATE_RELATION、
   * boundPRev=activePRev）调用 {@link RelationFinalizeCheck#check}；多于一份定稿草稿 → 409 STAGE_CLOSED；
   * 缺失或为空视为零关系。阻断问题 → 422 VALIDATION_FAILED（details 逐项定位，FN-03~08 不新增错误码）；
   * 通过后写 T08、rRev、强制审计（FINALIZE，含零关系人工确认口径）与站内通知，响应附 relationCount /
   * manualConfirmationRequired / warnings（非阻断告警回显）。
   */
  @PostMapping("/works/{workId}/finalize")
  public ResponseEntity<?> finalizeRelation(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "FINALIZE_RELATION";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_RELATION");
    kernel.requireNotArchived(work);

    if (!"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work,
          "关系轮全部有效关系标注员提交（当前 "
              + kernel.effectiveSubmitted(work, false)
              + "/"
              + kernel.effectiveRequired(work, false)
              + "）并完成人工确认与图示复核",
          "等待其余关系标注员提交后确认推进");
    }
    List<String> relStaffProblems = kernel.roundStaffProblems(work, false);
    if (!relStaffProblems.isEmpty()) {
      throw kernel.rejectStage(
          work,
          "关系轮人员已补齐（" + String.join("；", relStaffProblems) + "）",
          "补齐关系轮人员（至少 2 名有效关系标注员与 1 名有效关系裁定者）后再确认定稿");
    }
    int relRequired = kernel.effectiveRequired(work, false);
    int relSubmitted = kernel.effectiveSubmitted(work, false);
    if (relSubmitted < relRequired) {
      throw kernel.rejectStage(
          work,
          "关系轮全部有效关系标注员提交（当前 " + relSubmitted + "/" + relRequired + "）",
          "等待其余关系标注员提交后确认推进");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    // v1.17（FR-F7-08 / 设计 §3.5.2）：定稿须显式二次确认；零关系同样须确认后定稿
    boolean confirmed = false;
    if (payload != null && payload.isObject()) {
      JsonNode confirmNode = payload.has("confirm") ? payload.get("confirm") : payload.get("confirmed");
      confirmed = confirmNode != null && confirmNode.isBoolean() && confirmNode.asBoolean();
    }
    if (!confirmed) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "confirm", workId, "定稿须显式二次确认（confirm: true）", "true")),
          "定稿须显式二次确认（confirm: true）");
    }

    // v1.17：提交集合摘要必填非空；缺失/null/非字符串/空串空白 → 422 INVALID_OPERAND（不补默认值），
    // 非空但不一致 → 409 BASE_CHANGED（提交或人员变化后须重新核对）
    String digest = null;
    if (payload != null && payload.isObject() && payload.has("submissionDigest")) {
      JsonNode digestNode = payload.get("submissionDigest");
      if (digestNode != null && digestNode.isTextual()) {
        digest = digestNode.asText();
      }
    }
    if (digest == null || digest.isBlank()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "submissionDigest",
                  workId,
                  "定稿须携带非空的提交集合摘要（取自 GET /works/{w} 的 relationSubmissionDigest）",
                  "非空字符串")),
          "定稿须携带非空的提交集合摘要（submissionDigest）");
    }
    String currentDigest = kernel.relationSubmissionDigest(work);
    if (!currentDigest.equals(digest)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "submissionDigest",
                  workId,
                  "提交集合摘要已变化（提交或人员变更），须重新核对提交集合后再定稿",
                  "当前 relationSubmissionDigest")),
          "提交集合摘要与当前集合不一致，须重新核对后定稿");
    }

    // v1.17（FR-F7-08）：以当前 ACTIVE 冻结命题快照为权威命题集，对权威关系集调用 RelationFinalizeCheck；
    // 权威关系集 = 当前唯一有效关系裁定者在活跃 pRev 上的关系定稿草稿（缺失或为空 → 零关系）。
    PropositionBinding binding =
        PropositionSnapshotGuard.requireBinding(
            kernel, work, "关系定稿", "待统一切割版与命题草稿接入后再执行");
    PropositionWorkspace.FrozenVersion frozen =
        PropositionSnapshotGuard.requireActiveFrozen(work, binding);
    List<Draft> authoritativeDrafts = kernel.authoritativeRelationDrafts(work);
    if (authoritativeDrafts.size() > 1) {
      throw kernel.rejectStage(
          work,
          "唯一一份当前有效关系裁定者在活跃 pRev 上的关系定稿草稿（当前发现 "
              + authoritativeDrafts.size()
              + " 份，无法确定权威关系集）",
          "保留唯一一份关系定稿草稿（移除或归档其余草稿）后再确认定稿");
    }
    List<StoredRelation> authoritativeRelations =
        authoritativeDrafts.isEmpty()
            ? List.of()
            : List.copyOf(authoritativeDrafts.get(0).relations);
    RelationValidator.Scope relationScope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<RelationValidator.Proposition> frozenPropositions = new ArrayList<>();
    for (PropositionElement e : frozen.elements()) {
      frozenPropositions.add(
          new RelationValidator.Proposition(e.elementId(), relationScope, e.typeCode(), e.displayNo()));
    }
    List<RelationFinalizeCheck.Entry> entries =
        RelationBridge.entries(authoritativeRelations, work.docId, work.activePRev);
    RelationFinalizeCheck.Result structureCheck =
        RelationFinalizeCheck.check(
            relationScope,
            frozenPropositions,
            entries,
            RelationBridge.numbering(authoritativeRelations));
    if (!structureCheck.passed()) {
      throw RelationBridge.structureRejected(structureCheck);
    }
    // v1.26（issue #102）：逐条认定记录与权威关系集定稿前对照，防止认定与最终快照脱节；
    // 先核验认定记录关联报告的轮次与活跃 pRev：历史 pRev 记录保留但不参与本轮对照，同 pRev 过期报告要求复核。
    boolean noRelationConfirmed =
        payload != null
            && payload.isObject()
            && payload.path("noRelationConfirmed").isBoolean()
            && payload.get("noRelationConfirmed").asBoolean();
    AdjudicationRecord relationRecord = currentRelationAdjudicationRecord(work);
    List<ErrorResponse.Detail> adjudicationMismatches = List.of();
    if (relationRecord != null && !relationRecord.items.isEmpty()) {
      CompareReport recordReport = store.compareReport(relationRecord.reportId);
      boolean historical =
          recordReport == null
              || !Objects.equals(recordReport.workId, work.id)
              || !"RELATION".equals(recordReport.round)
              || !Objects.equals(recordReport.pRev, work.activePRev);
      if (!historical) {
        if (!CompareBridge.reportCurrent(kernel, store, work, recordReport)) {
          throw new ApiException(
              "VALIDATION_FAILED",
              List.of(
                  new ErrorResponse.Detail(
                      "adjudicationRecord.reportId",
                      recordReport.reportId,
                      "关系认定记录关联的正式比对报告已过期（活跃 pRev 未变，但提交集合、版本或冻结状态已更新），须重新生成当前轮正式关系比对报告并复核认定记录后再定稿",
                      "当前有效正式关系比对报告")),
              "定稿前关系认定记录关联的报告已过期，须重新比对并复核关系认定记录");
        }
        adjudicationMismatches =
            relationAdjudicationMismatches(
                relationRecord,
                entries,
                relationScope,
                frozenPropositions,
                noRelationConfirmed);
      }
    }
    if (!adjudicationMismatches.isEmpty()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          adjudicationMismatches,
          "定稿前关系认定记录与权威关系集对照未通过（"
              + adjudicationMismatches.size()
              + " 项）："
              + adjudicationMismatches.getFirst().reason());
    }
    int relationCount = entries.size();
    boolean manualConfirmationRequired = structureCheck.manualConfirmationRequired();
    List<Map<String, Object>> warningsView = RelationBridge.warningsView(structureCheck);

    String from = work.state;
    work.state = "FINALIZED";
    work.rRev = "R-01";
    work.finalId = kernel.nextId("final");
    // v1.13（issue #15 意见 4）：定稿后关系轮结束，已结束子标记（ADJUDICATION_DRAFT / PENDING_RECHECK 等）清除
    work.subFlags.clear();
    kernel.recalcStaffCounts(work);
    work.revision++;
    String finalizedAt =
        java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS).toString();
    String relationDraftId =
        authoritativeDrafts.isEmpty() ? null : authoritativeDrafts.get(0).id;
    store.putFinalSnapshot(
        new FinalSnapshot(
            work.finalId,
            work.id,
            work.taskId,
            work.docId,
            work.activePRev,
            work.rRev,
            work.gRev,
            work.dRev,
            binding.cRev,
            finalizedAt,
            actor.id(),
            digest,
            relationCount,
            manualConfirmationRequired,
            warningsView,
            new ArrayList<>(
                kernel.effectiveAssigned(work, PlatformKernel.RELATION_ANNOTATOR_ROLE)),
            new ArrayList<>(work.relationSubmitters),
            relationDraftId,
            authoritativeRelations));
    kernel.recordTransition("T08", action, from, work.state, actor, "关系裁定确认定稿，写入 rRev 与 FinalSnapshot");
    StringBuilder auditDetail = new StringBuilder("定稿关系并写入 rRev / FinalSnapshot（权威关系 ")
        .append(relationCount)
        .append(" 条");
    if (manualConfirmationRequired) {
      auditDetail.append("，零关系人工确认");
    }
    if (!warningsView.isEmpty()) {
      auditDetail.append("，告警 ").append(warningsView);
    }
    auditDetail.append("）");
    kernel.recordAudit(actor, action, workId, auditDetail.toString(), "FINALIZE", null, null);
    // v1.15（FR-F16-05 / FR-F15-11）：T08 定稿成功通知任务创建者与两轮有效裁定者
    kernel.notifyStageAdvanced(work, actor, "T08", from, work.state);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", action);
    resp.put("state", work.state);
    resp.put("subFlags", new ArrayList<>(work.subFlags));
    resp.put("rRev", work.rRev);
    resp.put("finalId", work.finalId);
    resp.put("relationCount", relationCount);
    resp.put("manualConfirmationRequired", manualConfirmationRequired);
    resp.put("warnings", warningsView);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * v1.26（issue #102）：当前唯一有效关系裁定者本人的关系轮认定记录；无唯一有效裁定者时返回 null。
   */
  private AdjudicationRecord currentRelationAdjudicationRecord(WorkItem work) {
    Set<String> adjudicators =
        kernel.effectiveAssigned(work, PlatformKernel.RELATION_ADJUDICATOR_ROLE);
    if (adjudicators.size() != 1) {
      return null;
    }
    return store.adjudicationRecord(work.id, "RELATION", adjudicators.iterator().next());
  }

  /**
   * v1.26（issue #102）：关系轮认定记录与权威关系集定稿前对照。权威关系集非空时，每条 ADOPT_ANNOTATOR
   * 认定的采纳关系规范签名须出现在权威关系集中；权威关系集为空时，存在采纳认定直接拒绝，仅存在重画等非采纳
   * 认定须显式 noRelationConfirmed=true；无记录或记录无认定项时维持原口径。
   */
  private List<ErrorResponse.Detail> relationAdjudicationMismatches(
      AdjudicationRecord record,
      List<RelationFinalizeCheck.Entry> entries,
      RelationValidator.Scope scope,
      List<RelationValidator.Proposition> propositions,
      boolean noRelationConfirmed) {
    if (record == null || record.items.isEmpty()) {
      return List.of();
    }
    boolean zeroRelation = entries.isEmpty();
    Map<String, RelationSignatures.Signature> draftSignatures =
        zeroRelation ? Map.of() : RelationBridge.signatures(entries, scope, propositions);
    List<ErrorResponse.Detail> errors = new ArrayList<>();
    for (int i = 0; i < record.items.size(); i++) {
      AdjudicationRecord.Item item = record.items.get(i);
      if (!"RELATION".equals(item.target.kind) || !"ADOPT_ANNOTATOR".equals(item.method)) {
        continue;
      }
      String path = "adjudicationRecord.items[" + i + "]";
      String objectId = item.recordId != null ? item.recordId : item.target.relationId;
      String target = relationTargetText(item.target);
      if (zeroRelation) {
        errors.add(
            new ErrorResponse.Detail(
                path,
                objectId,
                "关系认定记录采纳了标注员关系 " + target
                    + "，但权威关系裁定草稿缺失或为空，不能按零关系定稿；须先保存权威关系裁定草稿或修正认定记录",
                "权威关系裁定草稿包含采纳关系 " + target));
        continue;
      }
      RelationSignatures.Signature adopted = adoptedRelationSignature(record, item);
      if (adopted == null) {
        errors.add(
            new ErrorResponse.Detail(
                path,
                objectId,
                "无法核验采纳关系 " + target + " 的规范签名（认定记录未提供 signature 且引用报告或来源版本缺失），请复核认定记录",
                "可核验的采纳关系规范签名"));
        continue;
      }
      if (!draftSignatures.containsValue(adopted)) {
        errors.add(
            new ErrorResponse.Detail(
                path,
                objectId,
                "采纳关系 " + signatureText(adopted) + " 未出现在权威关系裁定草稿中，须先写入权威裁定草稿或修正认定记录",
                "权威关系裁定草稿包含规范签名 " + signatureText(adopted)));
      }
    }
    if (zeroRelation && errors.isEmpty() && !noRelationConfirmed) {
      errors.add(
          new ErrorResponse.Detail(
              "noRelationConfirmed",
              record.workId,
              "存在 " + record.items.size()
                  + " 条关系认定记录但权威关系裁定草稿缺失或为空；如确认有意零关系请显式携带 noRelationConfirmed=true，否则先保存权威关系裁定草稿",
              "noRelationConfirmed=true"));
    }
    return errors;
  }

  private RelationSignatures.Signature adoptedRelationSignature(
      AdjudicationRecord record, AdjudicationRecord.Item item) {
    if (item.target.signatureType != null) {
      return new RelationSignatures.Signature(
          item.target.signatureType, item.target.signatureOperands);
    }
    CompareReport report = store.compareReport(record.reportId);
    if (report == null
        || !Objects.equals(report.workId, record.workId)
        || !"RELATION".equals(report.round)) {
      return null;
    }
    JsonNode body = mapper.valueToTree(report.body);
    for (JsonNode version : body.path("versions")) {
      if (!version.path("submissionId").asText("").equals(item.sourceSubmissionId)) {
        continue;
      }
      for (JsonNode relation : version.path("relations")) {
        if (item.target.relationId != null
            && !item.target.relationId.equals(relation.path("relationId").asText(""))) {
          continue;
        }
        JsonNode signature = relation.path("signature");
        String type = signature.path("type").asText("");
        List<String> operands = new ArrayList<>();
        for (JsonNode operand : signature.path("operands")) {
          operands.add(operand.asText(""));
        }
        if (!type.isBlank() && !operands.isEmpty()) {
          return new RelationSignatures.Signature(type, operands);
        }
      }
    }
    return null;
  }

  private static String relationTargetText(AdjudicationRecord.Target target) {
    String signature =
        target.signatureType == null
            ? ""
            : target.signatureType + "(" + String.join(",", target.signatureOperands) + ")";
    if (target.relationId == null) {
      return signature;
    }
    return signature.isBlank()
        ? target.relationId
        : target.relationId + " " + signature;
  }

  private static String signatureText(RelationSignatures.Signature signature) {
    return signature.type() + "(" + String.join(",", signature.operands()) + ")";
  }

  /**
   * 切割校验推进（T03 三条 routes / T04 失败出口，与 input/cut-consistency.json 同口径）：
   *
   * <ul>
   *   <li>待切割校验：单份合法切割 → PASS_SINGLE_RESULT；差异率 ≤ 阈值 → PASS_DIFF_RATE；
   *       多份且中位分母 m=0 → 不得放行（T04 自动校验不通过）；差异率 > 阈值 → T04 置待对齐。
   *   <li>切割待对齐：仅正式升级颗粒度争议且命题裁定者确认基准切割并留痕 → PASS_PROPORTION_DISPUTE；
   *       未升级争议时一般统一版不得放行（NC-17）。
   * </ul>
   */
  @PostMapping("/works/{workId}/cut-verify-pass")
  public ResponseEntity<?> cutVerifyPass(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_VERIFY_PASS";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    kernel.requireNotArchived(work);

    Optional<CutContext> inputCut = projectCutContext(workId);
    CutContext cut = inputCut.orElse(work.cut);
    String route;

    if ("CUT_VERIFYING".equals(work.state)) {
      boolean zeroDenominator = cut.medianDenominator != null && cut.medianDenominator == 0;
      if (zeroDenominator) {
        throw kernel.rejectStage(
            work,
            "切割基准边界数为 0（中位分母 m=0，d/m 不可定义），须先完成切割并补齐有效切割结果",
            "补齐或重切切割后经 T02 重新校验");
      }
      if (cut.cutCount <= 1) {
        route = "PASS_SINGLE_RESULT";
      } else if (cut.diffRate <= cut.threshold) {
        route = "PASS_DIFF_RATE";
      } else {
        return cutVerifyFailT04(work, actor, action, workId, idemKey, requestHash, ifMatch, rawBody);
      }
    } else if ("CUT_ALIGNING".equals(work.state)) {
      if (!proportionDisputeReady(cut)) {
        throw kernel.rejectStage(
            work,
            "差异率仍超阈值且未正式升级颗粒度争议（须校验轮次 ≥2 且为两次独立、有效的已完成校验报告、"
                + "各轮均超阈值、至少一次实际重切，并由命题裁定者确认基准切割并留痕）",
            "重切后经 T02 重新校验，或按 FR-F3-10 正式升级颗粒度争议");
      }
      route = "PASS_PROPORTION_DISPUTE";
    } else {
      throw kernel.rejectStage(
          work, "工作项处于待切割校验或切割待对齐", "先经 T02 发起切割校验并生成比对报告");
    }

    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    InputPlatformFacade.PropositionBindingCutPayload projection =
        resolveBindingProjection(workId);
    // 有实际切割校验记录时，必须先生成统一版。否则下一阶段无法读取分句。
    if (projection == null && inputCut.isPresent()) {
      throw kernel.rejectStage(work, "尚未生成统一切分版，不能进入命题标注", "先选择基准并生成统一切分版");
    }
    PropositionBinding preparedBinding =
        projection == null ? null : prepareBindingFromInput(work, projection);

    String from = work.state;
    work.state = "PENDING_ELEMENT_ANNOTATION";
    work.revision++;
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", route);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());

    if ("PASS_PROPORTION_DISPUTE".equals(route)) {
      // FR-F3-10 争议出口：基准切割即统一切割版，升级依据与裁定者留痕可追溯
      work.unifiedCutVersion =
          preparedBinding != null ? preparedBinding.cRev : cut.adjudicatorBenchmarkCut;
      work.unifiedCutBy = actor.id();
      work.disputeEscalationReason = "多轮重切仍未收敛，正式升级颗粒度争议（FR-F3-10）";
      work.disputeReports = new ArrayList<>(cut.independentReports);
      work.disputeBenchmarkCut = cut.adjudicatorBenchmarkCut;
      work.disputeDecidedBy = actor.id();
      work.verifyRounds = cut.verifyRounds;
      resp.put("unifiedCutVersion", work.unifiedCutVersion);
      resp.put("benchmarkCut", work.disputeBenchmarkCut);
      resp.put("verifyRounds", work.verifyRounds);
      resp.put("reports", work.disputeReports);
      resp.put("adjudicator", work.disputeDecidedBy);
      kernel.recordTransition(
          "T03", action, from, work.state, actor, "确认颗粒度争议基准切割并放行至要素标注");
      kernel.recordAudit(actor, action, workId, "切割校验通过（FR-F3-10 颗粒度争议出口）");
    } else {
      work.unifiedCutVersion =
          preparedBinding != null ? preparedBinding.cRev : "cRev_unified_auto";
      work.unifiedCutBy = actor.id();
      kernel.recordTransition("T03", action, from, work.state, actor, "切割校验通过（" + route + "）");
      kernel.recordAudit(actor, action, workId, "切割校验通过（" + route + "）");
    }
    if (preparedBinding != null) {
      store.putPropositionBinding(preparedBinding);
    }
    // v1.15（FR-F16-05 / FR-F15-11）：T03 放行成功通知当前有效命题标注员
    kernel.notifyStageAdvanced(work, actor, "T03", from, work.state);

    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /** T04：差异率超阈值 → 切割待对齐（不计算放行；记录迁移与审计）。 */
  private ResponseEntity<?> cutVerifyFailT04(
      WorkItem work,
      Actor actor,
      String action,
      String workId,
      String idemKey,
      String requestHash,
      String ifMatch,
      String rawBody) {
    kernel.requireIfMatch(ifMatch, work.etag());
    kernel.validatePayload(rawBody);
    String from = work.state;
    work.state = "CUT_ALIGNING";
    work.revision++;
    kernel.recordTransition("T04", "CUT_VERIFY_FAIL", from, work.state, actor, "差异率超阈值，置切割待对齐");
    kernel.recordAudit(actor, "CUT_VERIFY_FAIL", workId, "差异率超阈值，置切割待对齐");
    // v1.15（FR-F16-05 / FR-F15-11）：T04 置待对齐通知当前有效命题标注员与命题裁定者
    kernel.notifyStageAdvanced(work, actor, "T04", from, work.state);
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", "FAIL_ALIGNING");
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 输入域已产出切割校验快照时以其回填平台 CutContext（T02→T03/T04 门禁唯一口径，不在平台层重复计算
   * 差异率与争议轮次）；尚未接入输入状态时沿用工作项既有 cut 值，保持既有行为不变。
   */
  private Optional<CutContext> projectCutContext(String workId) {
    InputPlatformFacade input = inputFacadeProvider.getIfAvailable();
    if (input == null) {
      return Optional.empty();
    }
    Optional<InputPlatformFacade.CutVerificationSnapshot> found =
        input.getCutVerificationSnapshot(workId);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    InputPlatformFacade.CutVerificationSnapshot snapshot = found.get();
    CutContext projected = new CutContext();
    projected.cutCount = snapshot.cutCount();
    projected.medianDenominator = snapshot.medianDenominator();
    projected.diffRate = snapshot.diffRate() == null ? 0.0 : snapshot.diffRate();
    projected.threshold = snapshot.threshold();
    projected.verifyRounds = snapshot.verifyRounds();
    projected.recutPerformed = snapshot.recutPerformed();
    projected.proportionDisputeRaised = snapshot.proportionDisputeRaised();
    projected.independentReports = new ArrayList<>(snapshot.independentReportIds());
    projected.adjudicatorUnifiedCut = snapshot.adjudicatorUnifiedCut();
    projected.adjudicatorBenchmarkCut = snapshot.adjudicatorBenchmarkCut();
    return Optional.of(projected);
  }

  /**
   * 输入域已确认统一切割版时导出命题绑定投影；尚未接入输入状态（无统一切割版）时返回 null，
   * 保持既有切割放行行为不变。
   */
  private InputPlatformFacade.PropositionBindingCutPayload resolveBindingProjection(String workId) {
    InputPlatformFacade input = inputFacadeProvider.getIfAvailable();
    if (input == null || input.findUnifiedCut(workId).isEmpty()) {
      return null;
    }
    InputPlatformFacade.FacadeResult<InputPlatformFacade.PropositionBindingCutPayload> result =
        input.exportUnifiedCutForBinding(workId);
    if (!result.ok()) {
      List<ErrorResponse.Detail> details =
          result.details().stream()
              .map(d -> new ErrorResponse.Detail(d.field(), d.objectId(), d.reason(), d.expected()))
              .toList();
      throw new ApiException(result.errorCode(), details, result.message());
    }
    return result.data();
  }

  PropositionBinding prepareBindingFromInput(
      WorkItem work, InputPlatformFacade.PropositionBindingCutPayload payload) {
    if (!Objects.equals(work.id, payload.workId())) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "workId", work.id, "输入域统一切割版投影工作项与当前工作项不一致", "同版工作项")),
          "输入域统一切割版投影与工作项不一致");
    }
    if (!Objects.equals(work.docId, payload.docId())
        || !Objects.equals(work.dRev, payload.dRev())
        || !Objects.equals(work.gRev, payload.gRev())) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "docId", work.docId, "输入域统一切割版投影版次与工作项不一致", "同版 docId/dRev/gRev")),
          "输入域统一切割版投影与工作项版本不一致");
    }
    if (payload.cRev() == null || payload.cRev().isBlank()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "cRev", null, "输入域统一切割版版本不能为空", "非空字符串")),
          "命题绑定投影缺少统一切割版版本");
    }
    List<TextInterval> intervals = new ArrayList<>();
    if (payload.cutUnits() != null) {
      for (var unit : payload.cutUnits()) {
        intervals.add(unit == null ? null : unit.interval());
      }
    }
    Task task = work.taskId == null ? null : store.task(work.taskId);
    Set<String> enabled =
        task == null || task.enabledLabelCodes.isEmpty()
            ? Set.of()
            : Set.copyOf(task.enabledLabelCodes);
    return PropositionBindingAdapter.bind(
        work.id,
        work.taskId,
        work.docId,
        work.dRev,
        work.gRev,
        payload.cRev(),
        payload.reasoningText(),
        payload.reasoningRange(),
        intervals,
        payload.coordinateBasis() == null ? null : payload.coordinateBasis().name(),
        enabled);
  }

  /**
   * 颗粒度争议升级门槛（v1.3）：正式升级 + 校验轮次 ≥2 以两次独立、有效、已完成的校验报告为准
   * （至少一次实际重切，各轮均超阈值）；同一报告重复请求/幂等重放不累计；m=0 报告不计入；
   * 命题裁定者确认基准切割。
   */
  private boolean proportionDisputeReady(CutContext cut) {
    if (!cut.proportionDisputeRaised || cut.verifyRounds < 2 || !cut.recutPerformed) {
      return false;
    }
    if (cut.medianDenominator != null && cut.medianDenominator == 0) {
      return false;
    }
    if (cut.independentReports == null) {
      return false;
    }
    long distinctReports =
        cut.independentReports.stream()
            .filter(r -> r != null && !r.isBlank())
            .distinct()
            .count();
    if (distinctReports < 2) {
      return false;
    }
    return cut.adjudicatorBenchmarkCut != null && !cut.adjudicatorBenchmarkCut.isBlank();
  }

  private String freezeMissing(WorkItem work) {
    return switch (work.state) {
      case "PENDING_CUT" -> "完成切割校验并进入要素标注、命题轮全部标注员提交并完成命题裁定冻结";
      case "CUT_VERIFYING", "CUT_ALIGNING" -> "切割校验通过（统一切割版已确定）并进入要素标注";
      case "PENDING_ELEMENT_ANNOTATION" ->
          "命题轮全部有效标注员提交（当前 "
              + work.submittedProposition
              + "/"
              + work.requiredProposition
              + "）并满足推进条件（含人工确认）";
      default -> "工作项处于待命题裁定";
    };
  }

  private String freezeNext(WorkItem work) {
    return switch (work.state) {
      case "PENDING_CUT", "CUT_VERIFYING", "CUT_ALIGNING" -> "完成切割校验后进入要素标注";
      case "PENDING_ELEMENT_ANNOTATION" -> "等待其余命题标注员提交后确认推进";
      default -> "当前状态不可冻结；如需修改命题请按解冻流程建立新稿";
    };
  }

  /** 导出：步骤 4 仅三类角色（FR-F14-07），步骤 5 命中定稿门禁 G2（FR-F15-06），版本/完整性见 ExportBridge。 */
  @PostMapping("/exports")
  public ResponseEntity<?> export(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    JsonNode payload = kernel.validatePayload(rawBody);
    String workId =
        payload != null && payload.hasNonNull("workId")
            ? payload.get("workId").asText()
            : "w_2026_001";
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "EXPORT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return replayOrResumeExport(actor, action, work, workId, idemKey, requestHash, prior);
    }
    kernel.requireWriteScope(actor, work, "EXPORT");
    kernel.requireNotArchived(work);

    long volumeMaxBytes =
        environment.getProperty(
            "la.export.volume-max-bytes",
            Long.class,
            ExportBridge.DEFAULT_VOLUME_MAX_BYTES);
    ExportJob job =
        ExportBridge.create(kernel, store, actor, work, payload, volumeMaxBytes);
    store.putExportJob(job);

    Map<String, Object> resp = exportResponse(job);
    Map<String, Object> auditAfter = exportAuditAfter(job);
    kernel.recordAudit(
        actor,
        action,
        workId,
        "发起导出（三版本号齐全，范围=" + job.range + "，格式=" + job.format + "）",
        "EXPORT",
        null,
        auditAfter);
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 幂等回执命中：先按当前授权复验资格与归档门禁；既有产物全部通过哈希核验时原样重放（不重复写审计），
   * 仅当缺失/损坏分卷被定点重建时记录恢复审计并回写同一幂等键与新响应（EX-A4 / 设计 §8.5.2）。
   */
  private ResponseEntity<?> replayOrResumeExport(
      Actor actor,
      String action,
      WorkItem work,
      String workId,
      String idemKey,
      String requestHash,
      Receipt prior) {
    kernel.requireWriteScope(actor, work, "EXPORT");
    kernel.requireNotArchived(work);
    ExportJob job = null;
    try {
      JsonNode priorResp = mapper.readTree(prior.responseJson());
      String jobId = priorResp.path("jobId").asText(null);
      if (jobId != null && !jobId.isBlank()) {
        job = store.exportJob(jobId);
      }
    } catch (Exception ignored) {
      job = null;
    }
    if (job == null || !Objects.equals(job.workId, work.id)) {
      return kernel.replay(prior);
    }
    if (!"FINALIZED".equals(work.state)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail("state", work.id, "工作项尚未定稿，不能导出", "FINALIZED")),
          "关系轮尚未定稿，暂不可导出");
    }
    if (!Objects.equals(job.gRev, work.gRev)
        || !Objects.equals(job.pRev, work.activePRev)
        || !Objects.equals(job.rRev, work.rRev)
        || !Objects.equals(job.finalId, work.finalId)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "versions", work.id, "导出作业版本与当前定稿快照不一致", "重新导出")),
          "导出快照已过期，请重新发起导出");
    }
    ExportBridge.ResumeResult result = ExportBridge.resume(kernel, store, job);
    if (result.rebuiltParts().isEmpty()) {
      return kernel.replay(prior);
    }
    Map<String, Object> resp = exportResponse(job);
    resp.put("resumed", true);
    resp.put("reusedParts", result.reusedParts());
    resp.put("rebuiltParts", new ArrayList<>(result.rebuiltParts()));
    Map<String, Object> auditAfter = exportAuditAfter(job);
    auditAfter.put("reusedParts", result.reusedParts());
    auditAfter.put("rebuiltParts", new ArrayList<>(result.rebuiltParts()));
    kernel.recordAudit(
        actor,
        action,
        workId,
        "恢复导出分卷（复用 "
            + result.reusedParts()
            + " 卷，重建 "
            + result.rebuiltParts().size()
            + " 卷）",
        "EXPORT",
        null,
        auditAfter);
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @org.springframework.web.bind.annotation.GetMapping("/works/{workId}/exports")
  public ResponseEntity<?> personalExports(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    kernel.requireWriteScope(actor, work, "EXPORT");
    List<Map<String, Object>> jobs = store.personalExports(actor.id(), workId).stream()
        .map(this::exportResponse).toList();
    return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
        .body(Map.of("jobs", jobs));
  }

  private List<Map<String, Object>> exportFiles(ExportJob job) {
    List<Map<String, Object>> files = new ArrayList<>();
    for (ExportJob.FilePart part : job.files) {
      Map<String, Object> f = new LinkedHashMap<>();
      f.put("part", part.part());
      f.put("filename", part.filename());
      f.put("sizeBytes", part.content().length);
      f.put("sha256", part.sha256());
      for (ExportJob.VolumeSpec spec : job.volumeSpecs) {
        if (spec.part().equals(part.part())) {
          f.put("workIds", new ArrayList<>(spec.workIds()));
          break;
        }
      }
      files.add(f);
    }
    return files;
  }

  private Map<String, Object> exportResponse(ExportJob job) {
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("jobId", job.jobId);
    resp.put("guideIncluded", job.guideSnapshotJson != null);
    resp.put("status", "COMPLETED");
    resp.put("workId", job.workId);
    resp.put("taskId", job.taskId);
    resp.put("range", job.range);
    resp.put("format", job.format);
    resp.put("contentItem", job.contentItem);
    resp.put("gRev", job.gRev);
    resp.put("pRev", job.pRev);
    resp.put("rRev", job.rRev);
    resp.put("finalId", job.finalId);
    resp.put("exportedAt", job.exportedAt);
    resp.put("partial", job.partial);
    if (job.message != null) {
      resp.put("message", job.message);
    }
    resp.put("skippedCount", job.skipped.size());
    resp.put("skipped", new ArrayList<>(job.skipped));
    resp.put("volumeCount", job.files.size());
    resp.put("files", exportFiles(job));
    return resp;
  }

  private Map<String, Object> exportAuditAfter(ExportJob job) {
    Map<String, Object> auditAfter = new LinkedHashMap<>();
    auditAfter.put("jobId", job.jobId);
    auditAfter.put("range", job.range);
    auditAfter.put("format", job.format);
    auditAfter.put("contentItem", job.contentItem);
    auditAfter.put("files", exportFiles(job));
    auditAfter.put("skipped", new ArrayList<>(job.skipped));
    return auditAfter;
  }

  /**
   * 提交个人草稿修订（POST /works/{w}/submissions）：生成回执；首份可靠提交设置子标记 ADJUDICATION_DRAFT；
   * 全部有效标注员提交后，自动推进（AUTO）立即走 T05/T07，人工确认后推进（MANUAL，默认）等待
   * `advance-confirm`（FR-F15-03/07、BR04）。
   */
  @PostMapping("/works/{workId}/submissions")
  public ResponseEntity<?> submitDraft(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    JsonNode payload = kernel.validatePayload(rawBody);
    String draftId =
        payload != null && payload.hasNonNull("draftId") ? payload.get("draftId").asText() : null;
    if (draftId == null || draftId.isBlank()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail("draftId", workId, "缺少要提交的草稿 ID", "draftId")));
    }
    Draft draft = kernel.visibleDraft(actor, work, draftId);
    String action = "SUBMIT_DRAFT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireNotArchived(work);
    boolean propositionRound = "PROPOSITION".equals(draft.kind);
    if (propositionRound) {
      if (!"PENDING_ELEMENT_ANNOTATION".equals(work.state)
          && !"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
        throw kernel.rejectStage(
            work, "命题阶段开放（待要素标注 / 待命题裁定）且命题集未冻结", "命题集冻结后只读，如需修改须由裁定者解冻并生成新版本");
      }
    } else {
      kernel.requireRelationOpen(work);
      kernel.requireRelationEditable(work);
    }
    if (draft.submitted) {
      throw kernel.rejectStage(work, "草稿处于未提交状态", "已提交的草稿不可重复提交；如需修订请新建草稿或按流程处理");
    }
    kernel.requireIfMatch(ifMatch, draft.etag());
    kernel.requireBasePRev(payload, work);
    if (!propositionRound) {
      // 关系草稿以服务端绑定 pRev 校验当前活跃 pRev（请求 basePRev 不足以证明，v1.7 / NC-30/31）
      kernel.requireRelationDraftBound(work, draft);
      // v1.22（issue #66）：服务端复验冻结快照、结构完整性、无关系确认、图示刷新与人工核查，拒绝零写入
      requireRelationSubmissionReady(work, draft, payload);
    } else if (draft.formalContext && "ANNOTATE_PROPOSITION".equals(draft.operation)) {
      PropositionBinding binding =
          PropositionSnapshotGuard.requireBinding(
              kernel, work, "提交命题草稿", "待统一切割版与命题草稿接入后再提交");
      try {
        PropositionWriteBridge.submitDraft(
            binding,
            work,
            actor,
            draft,
            kernel.propositionPrerequisites(work, false),
            Clock.systemUTC());
      } catch (PropositionViolation ex) {
        throw PropositionBridge.toApiException(ex);
      }
    }

    draft.submitted = true;
    draft.submissionId = "sub_" + kernel.nextId("sub");
    draft.revision++;
    String from = work.state;
    String transitionId = null;
    String actionName = null;
    if (propositionRound) {
      // 按有效标注员去重归集：同一标注员多份草稿/不同幂等键只计 1 人，补交保留历史（v1.6 / NC-25）
      work.propositionSubmissionDrafts.add(draft.id);
      boolean newlyCounted = work.propositionSubmitters.add(actor.id());
      // v1.9：按事务中当前有效分配重算应提交/已提交人数
      kernel.recalcStaffCounts(work);
      boolean inAdjudication = "PENDING_PROPOSITION_ADJUDICATION".equals(from);
      if (newlyCounted && work.submittedProposition == 1) {
        work.subFlags.add("ADJUDICATION_DRAFT");
      }
      if (inAdjudication) {
        // v1.10：裁定阶段追加人员后补交，只更新集合/计数并置待重新审核（BR04），不得写 T05 自环迁移；
        // v1.13（issue #15 意见 3）：同一标注员补交（newlyCounted=false）同样使提交集合变化，也须置
        // PENDING_RECHECK（与是否新增有效人数解耦），不重复计数、不写自环
        work.subFlags.add("PENDING_RECHECK");
      } else if (newlyCounted) {
        boolean inAnnotating = "PENDING_ELEMENT_ANNOTATION".equals(from);
        boolean staffReady = kernel.roundStaffProblems(work, true).isEmpty();
        if (inAnnotating
            && staffReady
            && work.requiredProposition >= 2
            && work.submittedProposition >= work.requiredProposition
            && "AUTO".equals(work.advanceMode)) {
          work.state = "PENDING_PROPOSITION_ADJUDICATION";
          transitionId = "T05";
          actionName = "ALL_PROPOSITION_SUBMISSIONS_IN";
        }
      }
    } else {
      work.relationSubmissionDrafts.add(draft.id);
      work.relationSubmissionHistory.add(draft.id);
      boolean newlyCounted = work.relationSubmitters.add(actor.id());
      kernel.recalcStaffCounts(work);
      boolean inAdjudication = "PENDING_RELATION_ADJUDICATION".equals(from);
      if (newlyCounted && work.submittedRelation == 1) {
        work.subFlags.add("ADJUDICATION_DRAFT");
      }
      if (inAdjudication) {
        // v1.10：待关系裁定阶段追加人员后补交，只更新集合/计数并置待重新审核（BR04），不得写 T07 自环迁移；
        // v1.13（issue #15 意见 3）：同人补交同样置 PENDING_RECHECK
        work.subFlags.add("PENDING_RECHECK");
      } else if (newlyCounted) {
        boolean inAnnotating = "PENDING_RELATION_ANNOTATION".equals(from);
        boolean staffReady = kernel.roundStaffProblems(work, false).isEmpty();
        if (inAnnotating
            && staffReady
            && work.requiredRelation >= 2
            && work.submittedRelation >= work.requiredRelation
            && "AUTO".equals(work.advanceMode)) {
          work.state = "PENDING_RELATION_ADJUDICATION";
          transitionId = "T07";
          actionName = "ALL_RELATION_SUBMISSIONS_IN";
        }
      }
    }
    work.revision++;
    if (transitionId != null) {
      kernel.recordTransition(
          transitionId,
          actionName,
          from,
          work.state,
          actor,
          "全部有效标注员提交（自动推进 " + work.advanceMode + "）");
      kernel.recordAudit(actor, actionName, workId, "自动推进：" + from + " → " + work.state);
      // v1.15（FR-F16-05 / FR-F15-11）：AUTO 自动推进（T05/T07）通知目标状态受影响角色
      kernel.notifyStageAdvanced(work, actor, transitionId, from, work.state);
    }
    kernel.recordAudit(actor, action, workId, "提交个人草稿 " + draft.id);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("submissionId", draft.submissionId);
    resp.put("draftId", draft.id);
    resp.put("workId", workId);
    resp.put("state", work.state);
    resp.put("submitted", propositionRound ? work.submittedProposition : work.submittedRelation);
    resp.put("required", propositionRound ? work.requiredProposition : work.requiredRelation);
    resp.put("subFlags", new ArrayList<>(work.subFlags));
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 人工确认推进（FR-F15-07，默认 MANUAL）：命题轮裁定者确认 T05、关系轮裁定者确认 T07。
   * 全部有效标注员已提交前不得推进（NC-23）；非本裁定者 403（NC-24）。
   */
  @PostMapping("/works/{workId}/advance-confirm")
  public ResponseEntity<?> confirmAdvance(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "ADVANCE_CONFIRM";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    boolean propositionRound;
    String operation;
    if ("PENDING_ELEMENT_ANNOTATION".equals(work.state)) {
      propositionRound = true;
      operation = "ADJUDICATE_PROPOSITION";
    } else if ("PENDING_RELATION_ANNOTATION".equals(work.state)) {
      propositionRound = false;
      operation = "ADJUDICATE_RELATION";
    } else {
      throw kernel.rejectStage(
          work, "工作项处于待要素标注或待关系标注（等待全部有效标注员提交）", "当前阶段无需人工确认推进；冻结/定稿请使用对应命令");
    }
    kernel.requireWriteScope(actor, work, operation);
    kernel.requireNotArchived(work);
    if (propositionRound) {
      // v1.9：按事务中当前有效分配计算应提交/已提交人数；人员不齐备或零提交不得推进
      List<String> propProblems = kernel.roundStaffProblems(work, true);
      if (!propProblems.isEmpty()) {
        throw kernel.rejectStage(
            work,
            "命题轮人员已补齐（" + String.join("；", propProblems) + "）",
            "补齐命题轮人员（至少 2 名有效命题标注员与 1 名有效命题裁定者）后再确认推进");
      }
      int propRequired = kernel.effectiveRequired(work, true);
      int propSubmitted = kernel.effectiveSubmitted(work, true);
      if (propSubmitted < propRequired) {
        throw kernel.rejectStage(
            work,
            "命题轮全部有效标注员提交（当前 " + propSubmitted + "/" + propRequired + "）",
            "等待其余命题标注员提交后再确认推进");
      }
    } else {
      // v1.9：应提交人数与已提交人数按事务中当前有效分配计算（不写回）；零人/不齐备不得推进（0/0 不可放行）
      List<String> relProblems = kernel.roundStaffProblems(work, false);
      if (!relProblems.isEmpty()) {
        throw kernel.rejectStage(
            work,
            "关系轮人员已补齐（" + String.join("；", relProblems) + "）",
            "补齐关系轮人员（至少 2 名有效关系标注员与 1 名有效关系裁定者）后再确认推进");
      }
      int relRequired = kernel.effectiveRequired(work, false);
      int relSubmitted = kernel.effectiveSubmitted(work, false);
      if (relSubmitted < relRequired) {
        throw kernel.rejectStage(
            work,
            "关系轮全部有效关系标注员提交（当前 " + relSubmitted + "/" + relRequired + "）",
            "等待其余关系标注员提交后再确认推进");
      }
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    String from = work.state;
    String transitionId;
    String actionName;
    if (propositionRound) {
      work.state = "PENDING_PROPOSITION_ADJUDICATION";
      transitionId = "T05";
      actionName = "ALL_PROPOSITION_SUBMISSIONS_IN";
    } else {
      work.state = "PENDING_RELATION_ADJUDICATION";
      transitionId = "T07";
      actionName = "ALL_RELATION_SUBMISSIONS_IN";
    }
    kernel.recalcStaffCounts(work);
    work.revision++;
    kernel.recordTransition(
        transitionId, actionName, from, work.state, actor, "人工确认推进（" + work.advanceMode + "）");
    kernel.recordAudit(actor, actionName, workId, "人工确认推进：" + from + " → " + work.state);
    // v1.15（FR-F16-05 / FR-F15-11）：人工确认推进（T05/T07）通知目标状态受影响角色
    kernel.notifyStageAdvanced(work, actor, transitionId, from, work.state);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", workId);
    resp.put("route", actionName);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 定稿前回退申请（U1 第一步，P-04 三步链）：关系裁定者提交，记录原因、目标工作项、原 pRev 与影响预览；
   * 返回申请号，不改变主状态。已定稿不能走回退路径（FR-F7-11、设计 §3.7.3）。
   */
  @PostMapping("/works/{workId}/reopen-requests")
  public ResponseEntity<?> submitReopenRequest(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "REOPEN_REQUEST";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_RELATION");
    kernel.requireNotArchived(work);
    if ("FINALIZED".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于关系轮且未定稿（待关系标注 / 待关系裁定）", "已定稿版本请按新建任务或结果再导入路径修订");
    }
    if (!"PENDING_RELATION_ANNOTATION".equals(work.state)
        && !"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于关系轮且未定稿（待关系标注 / 待关系裁定）", "先完成命题冻结并进入关系轮");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    String reason =
        payload != null && payload.hasNonNull("reason") ? payload.get("reason").asText() : "";
    String impact =
        payload != null && payload.hasNonNull("impactPreview")
            ? payload.get("impactPreview").asText()
            : "";
    String reqId = "rr_" + kernel.nextId("req");
    ReopenRequest reopenRequest =
        new ReopenRequest(
            reqId, workId, actor.id(), reason, workId, work.activePRev, impact, work.revision);
    kernel.saveReopenRequest(reopenRequest);
    kernel.recordAudit(actor, action, workId, "提交定稿前回退申请 " + reqId);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("requestId", reqId);
    resp.put("workId", workId);
    resp.put("status", reopenRequest.status);
    resp.put("originalPRev", reopenRequest.originalPRev);
    resp.put("workItemRevision", reopenRequest.workItemRevisionAtRequest);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /** 定稿前回退审批（U1 第二步）：任务创建者审批；审批只对原 pRev 与该申请有效（设计 §3.7.3）。 */
  @PostMapping("/works/{workId}/reopen-requests/{reqId}/approve")
  public ResponseEntity<?> approveReopenRequest(
      @PathVariable String workId,
      @PathVariable String reqId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "APPROVE_ROLLBACK";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, reqId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CONFIGURE_ASSIGNMENT");
    kernel.requireNotArchived(work);
    ReopenRequest reopenRequest = kernel.reopenRequest(reqId);
    if (reopenRequest == null || !reopenRequest.workId.equals(workId)) {
      throw new ApiException("NOT_VISIBLE");
    }
    if ("FINALIZED".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于关系轮且未定稿（待关系标注 / 待关系裁定）", "已定稿版本请按新建任务或结果再导入路径修订");
    }
    if (!"SUBMITTED".equals(reopenRequest.status)) {
      throw kernel.rejectStage(
          work, "回退申请处于待审批状态（当前 " + reopenRequest.status + "）", "已审批或已执行的申请不能重复审批");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    if (!Objects.equals(reopenRequest.originalPRev, work.activePRev)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "basePRev",
                  workId,
                  "申请关联的原 pRev 已不是当前活跃 pRev，审批失效",
                  reopenRequest.originalPRev)));
    }

    reopenRequest.status = "APPROVED";
    reopenRequest.approvedBy = actor.id();
    kernel.recordAudit(actor, action, workId, "审批通过回退申请 " + reqId);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("requestId", reqId);
    resp.put("workId", workId);
    resp.put("status", reopenRequest.status);
    resp.put("originalPRev", reopenRequest.originalPRev);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, reqId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 执行定稿前回退（U1 第三步 / T09）：命题裁定者建立新稿——旧 pRev 保留历史并归档、清空活动关系基准指针、
   * 主状态回到待命题裁定并附 PROPOSITION_REVISION_FLAG、受影响关系置待复核；执行前复核审批、基准与权限。
   */
  @PostMapping("/works/{workId}/reopen-requests/{reqId}/execute")
  public ResponseEntity<?> executeReopenRequest(
      @PathVariable String workId,
      @PathVariable String reqId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "EXECUTE_ROLLBACK";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, reqId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    kernel.requireNotArchived(work);
    ReopenRequest reopenRequest = kernel.reopenRequest(reqId);
    if (reopenRequest == null || !reopenRequest.workId.equals(workId)) {
      throw new ApiException("NOT_VISIBLE");
    }
    if ("FINALIZED".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于关系轮且未定稿（待关系标注 / 待关系裁定）", "已定稿版本请按新建任务或结果再导入路径修订");
    }
    if (!"PENDING_RELATION_ANNOTATION".equals(work.state)
        && !"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于关系轮且未定稿（待关系标注 / 待关系裁定）", "先完成命题冻结并进入关系轮");
    }
    if (!"APPROVED".equals(reopenRequest.status)) {
      throw kernel.rejectStage(
          work,
          "回退申请已获任务创建者审批（当前 " + reopenRequest.status + "）",
          "先由关系裁定者提交申请并经任务创建者审批");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    if (!Objects.equals(reopenRequest.originalPRev, work.activePRev)) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "basePRev",
                  workId,
                  "审批关联的原 pRev 已不是当前活跃 pRev，审批失效",
                  reopenRequest.originalPRev)));
    }

    String from = work.state;
    work.archivedPRev = work.activePRev;
    if (work.archivedPRev != null && !work.pRevHistory.contains(work.archivedPRev)) {
      work.pRevHistory.add(work.archivedPRev);
    }
    work.activePRev = null;
    work.rRev = null;
    work.finalId = null;
    // 旧 pRev 上的关系提交保留为历史，不再计入新一轮关系轮（新 pRev 上须重新提交）
    work.relationSubmitters.clear();
    work.relationSubmissionDrafts.clear();
    work.submittedRelation = 0;
    work.state = "PENDING_PROPOSITION_ADJUDICATION";
    // v1.13（issue #15 意见 4）：回退后关系轮已结束，清除已结束轮次的子标记（ADJUDICATION_DRAFT / PENDING_RECHECK），
    // 仅保留新命题修订的 PROPOSITION_REVISION_FLAG
    work.subFlags.clear();
    work.subFlags.add("PROPOSITION_REVISION_FLAG");
    work.relationsPendingReview = true;
    work.revision++;
    reopenRequest.status = "EXECUTED";
    reopenRequest.executedBy = actor.id();
    kernel.recordTransition(
        "T09", "APPROVE_ROLLBACK_BEFORE_FINALIZE", from, work.state, actor, "批准并执行定稿前回退（命题解冻）");
    kernel.recordAudit(
        actor,
        "UNFREEZE",
        workId,
        "执行定稿前回退：旧 pRev " + work.archivedPRev + " 归档为历史，主状态回待命题裁定并附 PROPOSITION_REVISION_FLAG",
        "UNFREEZE",
        null,
        null);
    // v1.15（FR-F16-05 / FR-F15-11）：T09 回退执行通知目标状态当前有效命题裁定者
    kernel.notifyStageAdvanced(work, actor, "T09", from, work.state);
    kernel.recalcStaffCounts(work);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", workId);
    resp.put("requestId", reqId);
    resp.put("route", "APPROVE_ROLLBACK_BEFORE_FINALIZE");
    resp.put("state", work.state);
    resp.put("subFlags", new ArrayList<>(work.subFlags));
    resp.put("archivedPRev", work.archivedPRev);
    resp.put("activePRev", null);
    resp.put("relationsPendingReview", work.relationsPendingReview);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, reqId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  // ---------- 人员变更 / 补位（v1.9；FR-F2-09、R-TASK-11、FR-F14-08、FR-F16-02、设计 §3.1.1/§3.7.2） ----------

  /**
   * 人员变更 / 补齐（POST /works/{w}/assignments）：本任务配置者按轮次整份提交本轮人员
   * （annotatorIds + adjudicatorId + coAssignmentAcknowledged）。
   *
   * <ul>
   *   <li>轮次未开始前可增可减；已开始（命题轮进入待要素标注及之后；关系轮已冻结 activePRev
   *       非空或处于关系轮）只可增不可减（已分配标注员不得移除），裁定者按单裁定者语义可整份替换；
   *   <li>所有人员须为已注册主体且持有对应角色（否则 422 VALIDATION_FAILED，全部列出）；
   *       同轮兼任须 coAssignmentAcknowledged=true；每轮有效裁定者恰 1，命题轮始终 ≥2 有效标注员，
   *       关系轮开始后 ≥2；关系轮未开始允许暂缺；
   *   <li>成功更新当前有效分配、重算应提交人数、追加人员变更记录与 PERSONNEL_CHANGE 强制审计
   *       （含 before / after 与兼任标记）、写回执；同键同摘要重放原回执。
   * </ul>
   */
  @PostMapping("/works/{workId}/assignments")
  public ResponseEntity<?> changeAssignment(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CHANGE_ASSIGNMENT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CONFIGURE_ASSIGNMENT");
    kernel.requireNotArchived(work);
    if ("FINALIZED".equals(work.state)) {
      throw kernel.rejectStage(
          work, "工作项未定稿（已定稿只读，人员不可再变更）", "已定稿版本请按新建任务路径修订");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);
    AssignmentPayload ap = parseAssignmentPayload(payload);

    boolean propositionRound = "PROPOSITION".equals(ap.round());
    String annRole = PlatformKernel.annotatorRole(propositionRound);
    String adjRole = PlatformKernel.adjudicatorRole(propositionRound);
    String roundZh = propositionRound ? "命题轮" : "关系轮";
    boolean roundStarted =
        propositionRound ? kernel.propositionRoundStarted(work) : kernel.relationRoundStarted(work);

    // 已开始轮次只可增不可减（FR-F2-09：人员只可增不可减；不得移除已提交标注员）
    if (roundStarted) {
      List<String> currentAnn = new ArrayList<>(work.assignedIds(annRole));
      List<String> removed = new ArrayList<>();
      for (String id : currentAnn) {
        if (!ap.annotatorIds().contains(id)) {
          removed.add(id);
        }
      }
      if (!removed.isEmpty()) {
        java.util.Set<String> submitters =
            propositionRound ? work.propositionSubmitters : work.relationSubmitters;
        List<String> removedSubmitted = new ArrayList<>();
        for (String id : removed) {
          if (submitters.contains(id)) {
            removedSubmitted.add(id);
          }
        }
        String missing =
            removedSubmitted.isEmpty()
                ? "轮次已开始只可增不可减（不得移除已分配标注员：" + removed + "）"
                : "轮次已开始只可增不可减（不得移除已提交标注员：" + removedSubmitted + "）";
        throw kernel.rejectStage(
            work, missing, "保留现有标注员并以增加人员方式变更；轮次开始前调整人员请先完成调整再推进");
      }
    }

    // 有效人员校验：已注册主体且持有对应角色（全部列出，422 VALIDATION_FAILED）
    List<ErrorResponse.Detail> invalidDetails = new ArrayList<>();
    List<String> invalidMessages = new ArrayList<>();
    for (String id : ap.annotatorIds()) {
      invalidDetails.addAll(
          kernel.invalidStaffUser(id, annRole, "annotatorIds", invalidMessages));
    }
    if (ap.adjudicatorId() != null) {
      invalidDetails.addAll(
          kernel.invalidStaffUser(ap.adjudicatorId(), adjRole, "adjudicatorId", invalidMessages));
    }
    if (!invalidDetails.isEmpty()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          invalidDetails,
          roundZh + "人员含无效人员（须为已注册主体且持有对应角色）：" + String.join("；", invalidMessages));
    }

    // 同轮兼任须记录兼任标记（FR-F2-08、R-TASK-09）
    if (ap.adjudicatorId() != null
        && ap.annotatorIds().contains(ap.adjudicatorId())
        && !ap.coAssignmentAcknowledged()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "coAssignmentAcknowledged",
                  ap.adjudicatorId(),
                  roundZh
                      + "同一人兼任标注员与裁定者（职责冲突），须记录兼任标记 coAssignmentAcknowledged=true",
                  "true")),
          roundZh
              + "同一人兼任标注员与裁定者（职责冲突）：须记录兼任标记 coAssignmentAcknowledged=true");
    }

    boolean needFullStaff = propositionRound || roundStarted;
    if (needFullStaff && ap.annotatorIds().size() < 2) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "annotatorIds",
                  workId,
                  roundZh + "有效标注员少于 2 人（当前 " + ap.annotatorIds().size() + " 人）",
                  "≥2")),
          roundZh + "有效标注员少于 2 人（当前 " + ap.annotatorIds().size() + " 人）");
    }
    if (needFullStaff && ap.adjudicatorId() == null) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "adjudicatorId", workId, roundZh + "须指定 1 名有效裁定者", "1 人")),
          roundZh + "有效裁定者须恰为 1 人（当前 0 人）");
    }

    List<String> beforeAnn = new ArrayList<>(work.assignedIds(annRole));
    String beforeAdj =
        work.assignedIds(adjRole).isEmpty()
            ? null
            : work.assignedIds(adjRole).iterator().next();
    boolean beforeAck = work.roundCoAssignmentAck.getOrDefault(ap.round(), false);
    // v1.15（FR-F16-05）：变更前本轮有效被分配者集合（用于识别新增有效被分配者 → TASK_ASSIGNED 通知）
    java.util.Set<String> beforeEffective = new java.util.LinkedHashSet<>();
    beforeEffective.addAll(kernel.effectiveAssigned(work, annRole));
    beforeEffective.addAll(kernel.effectiveAssigned(work, adjRole));
    work.assigned(annRole).clear();
    work.assigned(annRole).addAll(ap.annotatorIds());
    work.assigned(adjRole).clear();
    if (ap.adjudicatorId() != null) {
      work.assigned(adjRole).add(ap.adjudicatorId());
    }
    // 记录该轮当前兼任确认标记（作为后续变更审计 before 值，v1.10）
    work.roundCoAssignmentAck.put(ap.round(), ap.coAssignmentAcknowledged());
    // 裁定阶段人员/兼任设置变化：原裁定草稿须按新集合复核（BR04），不改变主状态
    boolean inAdjudication =
        propositionRound
            ? "PENDING_PROPOSITION_ADJUDICATION".equals(work.state)
            : "PENDING_RELATION_ADJUDICATION".equals(work.state);
    if (inAdjudication) {
      work.subFlags.add("PENDING_RECHECK");
    }
    // 当前有效分配变化后重算应提交人数（已提交计数按当前有效标注员归集）
    kernel.recalcStaffCounts(work);

    String changeId = "pc_" + kernel.nextId("chg");
    PersonnelChange change =
        new PersonnelChange(
            changeId,
            work.taskId,
            work.id,
            ap.round(),
            beforeAnn,
            new ArrayList<>(ap.annotatorIds()),
            beforeAdj,
            ap.adjudicatorId(),
            beforeAck,
            ap.coAssignmentAcknowledged(),
            actor.id(),
            java.time.Instant.now().toString(),
            ap.reason());
    work.personnelChanges.add(change);
    work.revision++;

    Map<String, Object> before = new LinkedHashMap<>();
    before.put("taskId", work.taskId);
    before.put("workId", work.id);
    before.put("round", ap.round());
    before.put("annotatorIds", beforeAnn);
    before.put("adjudicatorId", beforeAdj);
    before.put("coAssignmentAcknowledged", beforeAck);
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("taskId", work.taskId);
    after.put("workId", work.id);
    after.put("round", ap.round());
    after.put("annotatorIds", new ArrayList<>(ap.annotatorIds()));
    after.put("adjudicatorId", ap.adjudicatorId());
    after.put("coAssignmentAcknowledged", ap.coAssignmentAcknowledged());
    kernel.recordAudit(
        actor,
        "PERSONNEL_CHANGE",
        workId,
        "人员变更（"
            + roundZh
            + "）：标注员 "
            + beforeAnn
            + " → "
            + ap.annotatorIds()
            + "，裁定者 "
            + beforeAdj
            + " → "
            + ap.adjudicatorId()
            + "，兼任标记="
            + beforeAck
            + " → "
            + ap.coAssignmentAcknowledged(),
        "PERSONNEL_CHANGE",
        before,
        after);
    // v1.15（FR-F16-05）：向本轮新增的有效被分配者各写 1 条 TASK_ASSIGNED（工作项级）；无新增不通知
    java.util.Set<String> afterEffective = new java.util.LinkedHashSet<>();
    afterEffective.addAll(kernel.effectiveAssigned(work, annRole));
    afterEffective.addAll(kernel.effectiveAssigned(work, adjRole));
    List<String> newlyAssigned = new ArrayList<>();
    for (String id : afterEffective) {
      if (!beforeEffective.contains(id)) {
        newlyAssigned.add(id);
      }
    }
    if (!newlyAssigned.isEmpty()) {
      kernel.notifyTaskAssigned(kernel.taskOf(work), work.id, newlyAssigned);
    }

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("taskId", work.taskId);
    resp.put("changeId", changeId);
    resp.put("round", ap.round());
    resp.put("annotatorIds", new ArrayList<>(ap.annotatorIds()));
    resp.put("adjudicatorId", ap.adjudicatorId());
    resp.put("coAssignmentAcknowledged", ap.coAssignmentAcknowledged());
    resp.put("requiredProposition", work.requiredProposition);
    resp.put("submittedProposition", work.submittedProposition);
    resp.put("requiredRelation", work.requiredRelation);
    resp.put("submittedRelation", work.submittedRelation);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  private record AssignmentPayload(
      String round,
      List<String> annotatorIds,
      String adjudicatorId,
      boolean coAssignmentAcknowledged,
      String reason) {}

  /** 人员变更请求体结构解析（字段/类型/枚举非法 → 422 INVALID_OPERAND；缺项由业务校验处理）。 */
  private static AssignmentPayload parseAssignmentPayload(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  null, null, "人员变更请求体应为 JSON 对象", "round/annotatorIds/adjudicatorId")));
    }
    java.util.Set<String> known =
        java.util.Set.of(
            "round", "annotatorIds", "adjudicatorId", "coAssignmentAcknowledged", "reason");
    java.util.Iterator<String> names = payload.fieldNames();
    while (names.hasNext()) {
      String f = names.next();
      if (!known.contains(f)) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(new ErrorResponse.Detail(f, null, "未知的人员变更字段：" + f, "contract")));
      }
    }
    JsonNode roundNode = payload.get("round");
    if (roundNode == null
        || !roundNode.isTextual()
        || (!"PROPOSITION".equals(roundNode.asText()) && !"RELATION".equals(roundNode.asText()))) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "round", null, "round 只允许 PROPOSITION 或 RELATION", "PROPOSITION|RELATION")));
    }
    String round = roundNode.asText();

    List<String> annotators = new ArrayList<>();
    if (payload.has("annotatorIds") && !payload.get("annotatorIds").isNull()) {
      JsonNode arr = payload.get("annotatorIds");
      if (!arr.isArray()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "annotatorIds", null, "标注员列表应为数组", "userId[]")));
      }
      java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
      for (JsonNode n : arr) {
        if (!n.isTextual() || n.asText().isBlank()) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "annotatorIds", null, "标注员应为非空 userId 字符串", "userId")));
        }
        String v = n.asText().trim();
        if (v.length() > 64) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "annotatorIds", v, "标注员 userId 过长", "≤64")));
        }
        set.add(v);
      }
      annotators = new ArrayList<>(set);
    }

    String adjudicatorId = null;
    if (payload.has("adjudicatorId") && !payload.get("adjudicatorId").isNull()) {
      JsonNode n = payload.get("adjudicatorId");
      if (!n.isTextual()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "adjudicatorId", null, "裁定者应为 userId 字符串或 null", "userId")));
      }
      String v = n.asText().trim();
      if (!v.isEmpty()) {
        if (v.length() > 64) {
          throw new ApiException(
              "INVALID_OPERAND",
              List.of(
                  new ErrorResponse.Detail(
                      "adjudicatorId", v, "裁定者 userId 过长", "≤64")));
        }
        adjudicatorId = v;
      }
    }

    boolean ack = false;
    if (payload.has("coAssignmentAcknowledged")
        && !payload.get("coAssignmentAcknowledged").isNull()) {
      JsonNode n = payload.get("coAssignmentAcknowledged");
      if (!n.isBoolean()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "coAssignmentAcknowledged", null, "兼任标记应为布尔值", "true|false")));
      }
      ack = n.asBoolean();
    }

    String reason = null;
    if (payload.has("reason") && !payload.get("reason").isNull()) {
      JsonNode n = payload.get("reason");
      if (!n.isTextual() || n.asText().length() > 500) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "reason", null, "变更原因应为不超过 500 字符的字符串", "≤500")));
      }
      reason = n.asText();
    }
    return new AssignmentPayload(round, annotators, adjudicatorId, ack, reason);
  }

  // ---------- 任务配置与发布（v1.8 / T01：FR-F2-01~10、R-TASK-13、UC03） ----------

  /**
   * 新建任务草稿（POST /tasks）：仅 TASK_CREATOR（CREATE_TASK，步骤 4）；草稿允许缺项，
   * 字段出现即校验（步骤 7）；不通知任何人（FR-F2-01）；同键同摘要重放返回同一任务。
   */
  @PostMapping("/tasks")
  public ResponseEntity<?> createTask(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "CREATE_TASK";
    String collection = "tasks";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, collection, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, action);

    JsonNode payload = kernel.validatePayload(rawBody);
    TaskConfigCodec.Config config = TaskConfigCodec.parse(payload);
    // v1.9：字段出现即校验有效人员（须为已注册主体且持有对应角色，否则 422 VALIDATION_FAILED，不建任务）
    kernel.requireValidTaskStaff(config);
    Task task = new Task(kernel.nextId("t"));
    TaskConfigCodec.apply(task, config);
    task.createdBy = actor.id();
    task.revision = 1;
    kernel.saveTask(task);
    kernel.recordAudit(actor, action, task.id, "新建任务草稿（未发布，不通知任何人）");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
    resp.put("deadlineAt", task.deadlineAt);
    resp.put("missingForPublish", TaskConfigCodec.missingForPublish(task));
    resp.put("revision", task.revision);
    resp.put("etag", task.etag());
    kernel.recordSuccess(actor, action, collection, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 保存任务草稿配置（PUT /tasks/{id}；UC03 步骤 2–4）：仅草稿且本任务配置者；整份替换；
   * 已发布任务阶段一配置锁定（409 STAGE_CLOSED，FR-F2-09）。
   */
  @PutMapping("/tasks/{taskId}")
  public ResponseEntity<?> updateTask(
      @PathVariable String taskId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    Task task = kernel.visibleTask(actor, taskId);
    String action = "UPDATE_TASK";
    String requestHash = RequestHasher.hash("PUT", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, taskId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTaskConfigureScope(actor, task, "CONFIGURE_ASSIGNMENT");
    if (!"DRAFT".equals(task.status)) {
      throw taskPublished(task);
    }
    kernel.requireIfMatch(ifMatch, task.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    TaskConfigCodec.Config config = TaskConfigCodec.parse(payload);
    kernel.requireValidTaskStaff(config);
    TaskConfigCodec.apply(task, config);
    task.revision++;
    kernel.recordAudit(actor, action, taskId, "保存任务草稿配置（整份替换）");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
    resp.put("deadlineAt", task.deadlineAt);
    resp.put("missingForPublish", TaskConfigCodec.missingForPublish(task));
    resp.put("revision", task.revision);
    resp.put("etag", task.etag());
    kernel.recordSuccess(actor, action, taskId, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 发布任务（POST /tasks/{id}/publish，T01）：仅任务配置者；任务须为 DRAFT；只校验公共配置与命题轮
   * （关系轮允许暂缺，冻结前补齐）；缺项 422 VALIDATION_FAILED 并列出全部缺失项；
   * 成功为每份选入文书生成 PENDING_CUT 工作项并置任务 PUBLISHED、阶段一配置锁定。
   */
  @PostMapping("/tasks/{taskId}/publish")
  public ResponseEntity<?> publishTask(
      @PathVariable String taskId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    Task task = kernel.visibleTask(actor, taskId);
    String action = "PUBLISH_TASK";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, taskId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTaskConfigureScope(actor, task, "CONFIGURE_ASSIGNMENT");
    if (!"DRAFT".equals(task.status)) {
      throw taskPublished(task);
    }
    kernel.requireIfMatch(ifMatch, task.etag());
    kernel.validatePayload(rawBody);

    List<String> missing = new ArrayList<>(TaskConfigCodec.missingForPublish(task));
    // v1.9：发布时再次校验有效人员（已注册主体 + 对应角色）并全部列出
    missing.addAll(kernel.taskStaffProblems(task));
    if (!missing.isEmpty()) {
      List<ErrorResponse.Detail> details = new ArrayList<>();
      for (String m : missing) {
        details.add(new ErrorResponse.Detail(null, task.id, m, "发布前补齐（R-TASK-13）"));
      }
      throw new ApiException("VALIDATION_FAILED", details, "发布条件未满足：" + String.join("；", missing));
    }

    List<String> propAnnotators = Task.distinct(task.proposition.annotatorIds());
    List<String> relAnnotators = Task.distinct(task.relation.annotatorIds());
    InputPlatformFacade input = inputFacadeProvider.getIfAvailable();
    if (input != null) {
      input.findGuide(task.guideRevisionId).ifPresent(guide -> {
        if (guide.status() != InputPlatformFacade.GuideStatus.BOUND) {
          throw new ApiException("VALIDATION_FAILED", List.of(), "指南尚未确认绑定");
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("gRev", guide.gRev());
        snapshot.put("title", guide.title());
        snapshot.put("versionNumber", guide.versionNumber());
        snapshot.put("fileFingerprint", guide.fileFingerprint());
        snapshot.put("fileFormat", guide.fileFormat());
        snapshot.put("extractionMode", guide.extractionMode());
        snapshot.put("sections", guide.sections());
        input.boundGuideText(guide.gRev()).ifPresent(text -> {
          snapshot.put("coverText", text.coverText());
          snapshot.put("headerText", text.headerText());
          snapshot.put("bodyText", text.bodyText());
        });
        task.publishedGuideJson = kernel.toJson(snapshot);
      });
    }
    task.status = "PUBLISHED";
    task.publishedAt = java.time.Instant.now().toString();
    task.configLocked = true;
    task.revision++;

    List<Map<String, Object>> works = new ArrayList<>();
    for (TaskConfigCodec.Doc doc : task.documents) {
      String workId = "w_" + task.id + "_" + doc.docId();
      WorkItem work = new WorkItem(workId, "PENDING_CUT");
      // v1.9 / 设计表 6-2：持久化 (taskId, docId) 外键，不靠解析 workId 猜
      work.taskId = task.id;
      work.docId = doc.docId();
      work.gRev = task.guideRevisionId;
      work.dRev = doc.dRev();
      work.advanceMode = task.advanceMode;
      for (String id : propAnnotators) {
        work.assigned("PROPOSITION_ANNOTATOR").add(id);
      }
      if (task.proposition.adjudicatorId() != null) {
        work.assigned("PROPOSITION_ADJUDICATOR").add(task.proposition.adjudicatorId());
      }
      for (String id : relAnnotators) {
        work.assigned("RELATION_ANNOTATOR").add(id);
      }
      if (task.relation.adjudicatorId() != null) {
        work.assigned("RELATION_ADJUDICATOR").add(task.relation.adjudicatorId());
      }
      work.assigned("TASK_CREATOR").add(task.createdBy);
      work.relationStaffRequired = true;
      // v1.10：每轮兼任确认标记初值继承发布配置，作为首次人员变更审计的 before 值
      work.roundCoAssignmentAck.put(
          "PROPOSITION", task.proposition.coAssignmentAcknowledged());
      work.roundCoAssignmentAck.put("RELATION", task.relation.coAssignmentAcknowledged());
      // v1.9：应提交人数按当前有效分配（已注册且持对应角色）计算；关系轮暂缺时为 0，补齐人员后重算
      kernel.recalcStaffCounts(work);
      kernel.saveWork(work);
      task.workIds.add(workId);
      kernel.recordTransition("T01", action, null, "PENDING_CUT", actor, "发布任务生成工作项 " + workId);

      Map<String, Object> w = new LinkedHashMap<>();
      w.put("workId", workId);
      w.put("docId", doc.docId());
      w.put("dRev", doc.dRev());
      w.put("state", work.state);
      works.add(w);
    }
    kernel.recordAudit(
        actor, action, task.id, "发布任务（T01）：生成 " + works.size() + " 个待切割工作项，阶段一配置锁定");
    // v1.15（FR-F16-05）：发布成功向全部有效被分配者各写 1 条任务级 TASK_ASSIGNED 通知
    kernel.notifyTaskAssigned(task, null, kernel.effectiveTaskAssignees(task));

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
    resp.put("publishedAt", task.publishedAt);
    resp.put("configLocked", task.configLocked);
    resp.put("deadlineAt", task.deadlineAt);
    resp.put("works", works);
    resp.put("transition", "T01");
    resp.put("revision", task.revision);
    resp.put("etag", task.etag());
    kernel.recordSuccess(actor, action, taskId, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
  }

  // ---------- 任务归档与恢复（v1.14 / FR-F16-09、设计 §8.2） ----------

  /**
   * 按任务归档（POST /tasks/{id}/archive，v1.14）：仅本任务创建者（TASK_CREATOR + ARCHIVE_TASK）；
   * 任务须已发布且未归档，否则 409 STAGE_CLOSED（草稿不可归档、重复归档 409）；须 If-Match + Idempotency-Key。
   * 只读封存：不改工作项主状态、子标记、修订号、pRev/rRev 与版本记录，不删除数据；归档期间该任务下
   * 全部写命令统一 409 STAGE_CLOSED，只读访问与历史版本清单不受影响。
   */
  @PostMapping("/tasks/{taskId}/archive")
  public ResponseEntity<?> archiveTask(
      @PathVariable String taskId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    Task task = kernel.visibleTask(actor, taskId);
    String action = "ARCHIVE_TASK";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, taskId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTaskConfigureScope(actor, task, action);
    if (!"PUBLISHED".equals(task.status)) {
      throw archiveGate(
          task, "任务处于已发布（PUBLISHED）", "草稿任务不可归档；请先完成发布（POST /tasks/" + task.id + "/publish）");
    }
    if (task.archived) {
      throw archiveGate(
          task,
          "任务未归档",
          "任务已归档（只读封存）；如需变更请由本任务创建者恢复归档（POST /tasks/" + task.id + "/unarchive）");
    }
    kernel.requireIfMatch(ifMatch, task.etag());
    kernel.validatePayload(rawBody);

    task.archived = true;
    task.archivedAt = java.time.Instant.now().toString();
    task.archivedBy = actor.id();
    task.revision++;
    // v1.15（issue #24）：before/after 完整可直接复算——两侧均含 archived/archivedAt/archivedBy，
    // 未归档一侧显式 null（允许 null 的 LinkedHashMap；顶层审计 schema 不变）
    Map<String, Object> archiveBefore = new LinkedHashMap<>();
    archiveBefore.put("archived", false);
    archiveBefore.put("archivedAt", null);
    archiveBefore.put("archivedBy", null);
    Map<String, Object> archiveAfter = new LinkedHashMap<>();
    archiveAfter.put("archived", true);
    archiveAfter.put("archivedAt", task.archivedAt);
    archiveAfter.put("archivedBy", task.archivedBy);
    kernel.recordAudit(
        actor,
        action,
        taskId,
        "按任务归档（只读封存）：不影响已定稿数据只读访问",
        "OTHER",
        archiveBefore,
        archiveAfter);

    Map<String, Object> resp = archiveResponse(task);
    kernel.recordSuccess(actor, action, taskId, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 恢复归档任务（POST /tasks/{id}/unarchive，v1.14）：仅本任务创建者（TASK_CREATOR + ARCHIVE_TASK）；
   * 任务须已归档，否则 409 STAGE_CLOSED；须 If-Match + Idempotency-Key。清除归档标记并写 UNARCHIVE_TASK
   * 审计；归档从未改动工作项状态与版本指针，恢复后按原状态继续适用 T01–T09 门禁。
   */
  @PostMapping("/tasks/{taskId}/unarchive")
  public ResponseEntity<?> unarchiveTask(
      @PathVariable String taskId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    Task task = kernel.visibleTask(actor, taskId);
    String action = "UNARCHIVE_TASK";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, taskId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTaskConfigureScope(actor, task, "ARCHIVE_TASK");
    if (!task.archived) {
      throw archiveGate(task, "任务已归档", "当前任务未归档，无需恢复");
    }
    kernel.requireIfMatch(ifMatch, task.etag());
    kernel.validatePayload(rawBody);

    String beforeArchivedAt = task.archivedAt;
    String beforeArchivedBy = task.archivedBy;
    task.archived = false;
    task.archivedAt = null;
    task.archivedBy = null;
    task.revision++;
    // v1.15（issue #24）：UNARCHIVE_TASK 审计 before/after 两侧完整（after 显式 null）
    Map<String, Object> unarchiveBefore = new LinkedHashMap<>();
    unarchiveBefore.put("archived", true);
    unarchiveBefore.put("archivedAt", beforeArchivedAt);
    unarchiveBefore.put("archivedBy", beforeArchivedBy);
    Map<String, Object> unarchiveAfter = new LinkedHashMap<>();
    unarchiveAfter.put("archived", false);
    unarchiveAfter.put("archivedAt", null);
    unarchiveAfter.put("archivedBy", null);
    kernel.recordAudit(
        actor,
        action,
        taskId,
        "恢复归档任务：按原工作项状态恢复可写",
        "OTHER",
        unarchiveBefore,
        unarchiveAfter);

    Map<String, Object> resp = archiveResponse(task);
    kernel.recordSuccess(actor, action, taskId, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
  }

  private static Map<String, Object> archiveResponse(Task task) {
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
    resp.put("archived", task.archived);
    resp.put("archivedAt", task.archivedAt);
    resp.put("archivedBy", task.archivedBy);
    resp.put("revision", task.revision);
    resp.put("etag", task.etag());
    return resp;
  }

  /** 归档/恢复状态门禁拒绝：报告当前状态、缺失前置条件与可执行下一步（FR-F15-09）。 */
  private static ApiException archiveGate(Task task, String missing, String next) {
    String stateZh = task.archived ? "已归档" : ("DRAFT".equals(task.status) ? "草稿" : "已发布");
    String message =
        "当前状态：" + stateZh + "；缺失的前置条件：" + missing + "；可执行的下一步：" + next + "。";
    return new ApiException(
        "STAGE_CLOSED",
        List.of(
            new ErrorResponse.Detail("taskStatus", task.id, "当前状态：" + stateZh, null),
            new ErrorResponse.Detail(null, task.id, "缺失的前置条件：" + missing, null),
            new ErrorResponse.Detail(null, task.id, "可执行的下一步：" + next, null)),
        message);
  }

  /** 已发布任务阶段一配置锁定：再配置或再次发布一律 409 STAGE_CLOSED（FR-F2-09、NC-37）。 */
  private ApiException taskPublished(Task task) {
    String stateZh = "PUBLISHED".equals(task.status) ? "已发布" : task.status;
    String message =
        "当前状态："
            + stateZh
            + "；缺失的前置条件：任务处于草稿（待发布）；可执行的下一步：阶段一配置已锁定，"
            + "如需调整请新建任务或沿用原任务继续标注。";
    return new ApiException(
        "STAGE_CLOSED",
        List.of(
            new ErrorResponse.Detail("taskStatus", task.id, "当前状态：" + stateZh, null),
            new ErrorResponse.Detail(null, task.id, "缺失的前置条件：任务处于草稿（DRAFT）", null),
            new ErrorResponse.Detail(null, task.id, "可执行的下一步：阶段一配置已锁定，新建任务或继续标注", null)),
        message);
  }
}
