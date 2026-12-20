package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.CutContext;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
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

  public PlatformCommandController(PlatformKernel kernel) {
    this.kernel = kernel;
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

  /** 新增关系（关系草稿写接口）：未冻结时命中 G1。 */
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

    if (bindRelationDraft) {
      draft.boundPRev = work.activePRev;
    }
    draft.revision++;
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("draftId", draft.id);
    resp.put("revision", draft.revision);
    resp.put("etag", draft.etag());
    resp.put("boundPRev", draft.boundPRev);
    kernel.recordAudit(actor, action, draft.id, "新增关系");
    kernel.recordSuccess(actor, action, draftId, idemKey, requestHash, 200, resp, draft.revision);
    return kernel.jsonOk(resp);
  }

  /** 确认命题裁定（T06 冻结）：全部提交 + 人工确认后生成 pRev，原命题集只读（L1）。 */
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

    if (!"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(work, freezeMissing(work), freezeNext(work));
    }
    if (work.submittedProposition < work.requiredProposition) {
      throw kernel.rejectStage(
          work,
          "命题轮全部有效标注员提交（当前 "
              + work.submittedProposition
              + "/"
              + work.requiredProposition
              + "）并完成人工确认",
          "等待其余命题标注员提交后确认推进");
    }
    // T06 守卫（v1.8 / FR-F2-07、R-TASK-08）：发布时关系轮允许暂缺，命题冻结前必须补齐
    if (work.relationStaffRequired) {
      int relAnnotators = work.assigned("RELATION_ANNOTATOR").size();
      boolean hasAdjudicator = !work.assigned("RELATION_ADJUDICATOR").isEmpty();
      if (relAnnotators < 2 || !hasAdjudicator) {
        throw kernel.rejectStage(
            work,
            "关系轮人员已补齐（有效标注员不少于 2 人且裁定者 1 人；当前标注员 "
                + relAnnotators
                + " 人、裁定者 "
                + (hasAdjudicator ? 1 : 0)
                + " 人）",
            "补齐关系轮人员（至少 2 名关系标注员与 1 名关系裁定者）后再冻结");
      }
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    String from = work.state;
    // 每次成功冻结生成新的稳定 pRev（sequence 单调递增），不得复用 T09 归档的旧 pRev（FR-F5-11、设计 §3.7.3）
    String newPRev = nextFreezePRev(work);
    work.activePRev = newPRev;
    work.state = "PENDING_RELATION_ANNOTATION";
    // 关系轮在新 pRev 上重新归集有效关系提交（旧 pRev 的提交保留为历史）
    work.relationSubmitters.clear();
    work.relationSubmissionDrafts.clear();
    work.submittedRelation = 0;
    work.revision++;
    kernel.recordTransition("T06", action, from, work.state, actor, "命题裁定确认冻结，生成 pRev");
    kernel.recordAudit(actor, action, workId, "冻结命题集并生成 pRev " + newPRev);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", action);
    resp.put("state", work.state);
    resp.put("pRev", work.activePRev);
    resp.put("pRevSequence", work.pRevSequence);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 生成新的冻结版本标识（v1.6 / NC-29）：每次冻结 sequence 递增；跳过已归档或历史出现过的 pRev，
   * 保证 T09 解冻后重新冻结不复用旧基准。
   */
  private static String nextFreezePRev(WorkItem work) {
    String candidate;
    do {
      work.pRevSequence++;
      candidate = String.format("P-%02d", work.pRevSequence + 2);
    } while (candidate.equals(work.archivedPRev) || work.pRevHistory.contains(candidate));
    work.pRevHistory.add(candidate);
    return candidate;
  }

  /** 确认关系定稿（T08）：全部关系提交 + 人工确认与复核后写 rRev 与 FinalSnapshot，关系集只读（L2）。 */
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

    if (!"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work,
          "关系轮全部有效关系标注员提交（当前 "
              + work.submittedRelation
              + "/"
              + work.requiredRelation
              + "）并完成人工确认与图示复核",
          "等待其余关系标注员提交后确认推进");
    }
    if (work.submittedRelation < work.requiredRelation) {
      throw kernel.rejectStage(
          work,
          "关系轮全部有效关系标注员提交（当前 "
              + work.submittedRelation
              + "/"
              + work.requiredRelation
              + "）",
          "等待其余关系标注员提交后确认推进");
    }
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    String from = work.state;
    work.state = "FINALIZED";
    work.rRev = "R-01";
    work.revision++;
    kernel.recordTransition("T08", action, from, work.state, actor, "关系裁定确认定稿，写入 rRev 与 FinalSnapshot");
    kernel.recordAudit(actor, action, workId, "定稿关系并写入 rRev / FinalSnapshot");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", action);
    resp.put("state", work.state);
    resp.put("rRev", work.rRev);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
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

    CutContext cut = work.cut;
    String route;

    if ("CUT_VERIFYING".equals(work.state)) {
      boolean zeroDenominator =
          cut.cutCount >= 2 && cut.medianDenominator != null && cut.medianDenominator == 0;
      if (zeroDenominator) {
        throw kernel.rejectStage(
            work,
            "存在多份切割且中位分母 m=0（d/m 不可定义），须先完成切割并补齐有效切割结果",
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
      work.unifiedCutVersion = cut.adjudicatorBenchmarkCut;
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
      work.unifiedCutVersion = "cRev_unified_auto";
      work.unifiedCutBy = actor.id();
      kernel.recordTransition("T03", action, from, work.state, actor, "切割校验通过（" + route + "）");
      kernel.recordAudit(actor, action, workId, "切割校验通过（" + route + "）");
    }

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

  /** 导出：步骤 4 仅三类角色（FR-F14-07），步骤 5 命中定稿门禁 G2（FR-F15-06）。 */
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
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "EXPORT");
    kernel.requireFinalized(work);
    kernel.requireBasePRev(payload, work);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("jobId", "exp_" + work.id);
    resp.put("workId", work.id);
    resp.put("gRev", work.gRev);
    resp.put("pRev", work.activePRev);
    resp.put("rRev", work.rRev);
    kernel.recordAudit(actor, action, workId, "发起导出（携带三版本号，留痕不改状态）");
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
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
    }

    draft.submitted = true;
    draft.revision++;
    String from = work.state;
    String transitionId = null;
    String actionName = null;
    if (propositionRound) {
      // 按有效标注员去重归集：同一标注员多份草稿/不同幂等键只计 1 人，补交保留历史（v1.6 / NC-25）
      work.propositionSubmissionDrafts.add(draft.id);
      boolean newlyCounted = work.propositionSubmitters.add(actor.id());
      if (newlyCounted) {
        work.submittedProposition++;
        if (work.submittedProposition == 1) {
          work.subFlags.add("ADJUDICATION_DRAFT");
        }
        if (work.submittedProposition >= work.requiredProposition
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
      if (newlyCounted) {
        work.submittedRelation++;
        if (work.submittedRelation == 1) {
          work.subFlags.add("ADJUDICATION_DRAFT");
        }
        if (work.submittedRelation >= work.requiredRelation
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
    }
    kernel.recordAudit(actor, action, workId, "提交个人草稿 " + draft.id);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("submissionId", "sub_" + kernel.nextId("sub"));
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
    if (propositionRound) {
      if (work.submittedProposition < work.requiredProposition) {
        throw kernel.rejectStage(
            work,
            "命题轮全部有效标注员提交（当前 "
                + work.submittedProposition
                + "/"
                + work.requiredProposition
                + "）",
            "等待其余命题标注员提交后再确认推进");
      }
    } else {
      if (work.submittedRelation < work.requiredRelation) {
        throw kernel.rejectStage(
            work,
            "关系轮全部有效关系标注员提交（当前 "
                + work.submittedRelation
                + "/"
                + work.requiredRelation
                + "）",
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
    work.revision++;
    kernel.recordTransition(
        transitionId, actionName, from, work.state, actor, "人工确认推进（" + work.advanceMode + "）");
    kernel.recordAudit(actor, actionName, workId, "人工确认推进：" + from + " → " + work.state);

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
    // 旧 pRev 上的关系提交保留为历史，不再计入新一轮关系轮（新 pRev 上须重新提交）
    work.relationSubmitters.clear();
    work.relationSubmissionDrafts.clear();
    work.submittedRelation = 0;
    work.state = "PENDING_PROPOSITION_ADJUDICATION";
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
        "执行定稿前回退：旧 pRev " + work.archivedPRev + " 归档为历史，主状态回待命题裁定并附 PROPOSITION_REVISION_FLAG");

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
    Task task = new Task(kernel.nextId("t"));
    TaskConfigCodec.apply(task, config);
    task.createdBy = actor.id();
    task.revision = 1;
    kernel.saveTask(task);
    kernel.recordAudit(actor, action, task.id, "新建任务草稿（未发布，不通知任何人）");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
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
    TaskConfigCodec.apply(task, config);
    task.revision++;
    kernel.recordAudit(actor, action, taskId, "保存任务草稿配置（整份替换）");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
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

    List<String> missing = TaskConfigCodec.missingForPublish(task);
    if (!missing.isEmpty()) {
      List<ErrorResponse.Detail> details = new ArrayList<>();
      for (String m : missing) {
        details.add(new ErrorResponse.Detail(null, task.id, m, "发布前补齐（R-TASK-13）"));
      }
      throw new ApiException("VALIDATION_FAILED", details, "发布条件未满足：" + String.join("；", missing));
    }

    List<String> propAnnotators = Task.distinct(task.proposition.annotatorIds());
    List<String> relAnnotators = Task.distinct(task.relation.annotatorIds());
    task.status = "PUBLISHED";
    task.publishedAt = java.time.Instant.now().toString();
    task.configLocked = true;
    task.revision++;

    List<Map<String, Object>> works = new ArrayList<>();
    for (TaskConfigCodec.Doc doc : task.documents) {
      String workId = "w_" + task.id + "_" + doc.docId();
      WorkItem work = new WorkItem(workId, "PENDING_CUT");
      work.gRev = task.guideRevisionId;
      work.dRev = doc.dRev();
      work.advanceMode = task.advanceMode;
      work.requiredProposition = propAnnotators.size();
      work.requiredRelation = relAnnotators.size();
      work.relationStaffRequired = true;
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

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("taskId", task.id);
    resp.put("taskStatus", task.status);
    resp.put("publishedAt", task.publishedAt);
    resp.put("configLocked", task.configLocked);
    resp.put("works", works);
    resp.put("transition", "T01");
    resp.put("revision", task.revision);
    resp.put("etag", task.etag());
    kernel.recordSuccess(actor, action, taskId, idemKey, requestHash, 200, resp, task.revision);
    return kernel.jsonOk(resp);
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
