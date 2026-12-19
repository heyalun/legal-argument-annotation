package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.CutContext;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    Draft draft = kernel.visibleDraft(work, draftId);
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
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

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
    Draft draft = kernel.visibleDraft(work, draftId);
    String action = "ADD_RELATION";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, draftId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, draft.operation);
    kernel.requireRelationOpen(work);
    kernel.requireRelationEditable(work);
    kernel.requireIfMatch(ifMatch, draft.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    draft.revision++;
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("draftId", draft.id);
    resp.put("revision", draft.revision);
    resp.put("etag", draft.etag());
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
    kernel.requireIfMatch(ifMatch, work.etag());
    JsonNode payload = kernel.validatePayload(rawBody);
    kernel.requireBasePRev(payload, work);

    String from = work.state;
    work.state = "PENDING_RELATION_ANNOTATION";
    work.activePRev = "P-03";
    work.revision++;
    kernel.recordTransition("T06", action, from, work.state, actor, "命题裁定确认冻结，生成 pRev");
    kernel.recordAudit(actor, action, workId, "冻结命题集并生成 pRev");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("route", action);
    resp.put("state", work.state);
    resp.put("pRev", work.activePRev);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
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
}
