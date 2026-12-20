package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * First in-memory proposition application boundary. All mutations are synchronized per work item;
 * callers supply the authorized work/actor context and platform integrates persistence and gates.
 */
public final class PropositionWorkspace {

  public record Actor(String id, Set<String> roles) {
    public Actor {
      roles = Set.copyOf(roles);
    }

    void require(String role) {
      if (!roles.contains(role)) {
        throw PropositionViolation.scopeDenied("当前用户不具备 " + role + " 权限");
      }
    }
  }

  public record Document(String workId, String taskId, String dRev, String gRev, String cRev,
      String text, List<TextInterval> cutUnits, Set<String> enabledLabelCodes) {
    public Document {
      Objects.requireNonNull(text, "text");
      cutUnits = List.copyOf(cutUnits);
      enabledLabelCodes = Set.copyOf(enabledLabelCodes);
    }
  }

  /** Fresh upstream facts supplied by the platform and input domain. */
  public record Prerequisites(int submitted, int required, int relationAnnotators,
      String relationAdjudicatorId, String submissionDigest, List<String> participantIds,
      List<String> sourceSubmissionIds, Set<String> unresolvedSelfDisputes,
      boolean unresolvedDifferences, boolean unmatchedReviewed, double unmatchedRate,
      Set<String> contractElementIds, boolean noIssueAcknowledged) {
    public Prerequisites {
      participantIds = List.copyOf(participantIds);
      sourceSubmissionIds = List.copyOf(sourceSubmissionIds);
      unresolvedSelfDisputes = Set.copyOf(unresolvedSelfDisputes);
      contractElementIds = Set.copyOf(contractElementIds);
    }
  }

  public record FreezePayload(boolean confirmed, String submissionDigest, String reason,
      List<String> guideClauses) {
    public FreezePayload {
      guideClauses = List.copyOf(guideClauses);
    }
  }

  public record PersonalDraft(String draftId, String ownerId, long rowVersion,
      List<PropositionElement> elements, boolean submitted) {
    public PersonalDraft {
      elements = List.copyOf(elements);
    }
  }

  public record Submission(String submissionId, String workId, String round, String ownerId,
      String submittedAt, String dRev, String gRev, String basedOnDraftRev,
      List<PropositionElement> elements) {
    public Submission {
      elements = List.copyOf(elements);
    }
  }

  public record DecisionDraft(String decisionId, String reason, List<String> guideClauses) {
    public DecisionDraft {
      guideClauses = List.copyOf(guideClauses);
    }
  }

  public record FreezeCommand(String idempotencyKey, long expectedRevision, FreezePayload payload) {}

  public record FreezeResult(String workId, String pRev, String state, long revision) {}

  /** Single domain outcome for the platform transaction; a replay must not be persisted again. */
  public record FreezeOutcome(FreezeResult result, FrozenVersion version, boolean replayed) {}

  public record FreezeReceipt(String actorId, String idempotencyKey, FreezePayload payload,
      FreezeResult result) {}

  /** Immutable frozen record. Its active status is the separate work-item pointer. */
  public record FrozenVersion(String pRev, String workId, String taskId, String dRev, String gRev,
      String cRev, int sequence, String status, String frozenAt, String adjudicatorId,
      List<String> participantIds, List<String> sourceSubmissionIds, String decisionId,
      String reason, List<String> guideClauses, List<PropositionElement> elements,
      Map<String, Integer> labelCounts, double unmatchedRate, String schemaVersion) {
    public FrozenVersion {
      participantIds = List.copyOf(participantIds);
      sourceSubmissionIds = List.copyOf(sourceSubmissionIds);
      guideClauses = List.copyOf(guideClauses);
      elements = List.copyOf(elements);
      labelCounts = Map.copyOf(labelCounts);
    }

    /** Lifecycle status is derived from the current pointer; frozen payload is never rewritten. */
    FrozenVersion withStatus(String lifecycleStatus) {
      return status.equals(lifecycleStatus) ? this : new FrozenVersion(pRev, workId, taskId, dRev,
          gRev, cRev, sequence, lifecycleStatus, frozenAt, adjudicatorId, participantIds,
          sourceSubmissionIds, decisionId, reason, guideClauses, elements, labelCounts,
          unmatchedRate, schemaVersion);
    }
  }

  public record AuditEvent(String actor, String occurredAt, String action, String objectId,
      String beforeValue, String afterValue) {}

  public record Transition(String fromState, String toState, String actor, String occurredAt,
      String action, long revision) {}

  public record Snapshot(String state, String activePRev, long revision,
      List<PropositionElement> draft, Map<String, PersonalDraft> personalDrafts,
      List<Submission> submissions, DecisionDraft decisionDraft, Prerequisites prerequisites,
      List<FrozenVersion> versions, List<FreezeReceipt> receipts,
      List<AuditEvent> audits, List<Transition> transitions) {
    public Snapshot {
      draft = List.copyOf(draft);
      personalDrafts = Map.copyOf(personalDrafts);
      submissions = List.copyOf(submissions);
      versions = List.copyOf(versions);
      receipts = List.copyOf(receipts);
      audits = List.copyOf(audits);
      transitions = List.copyOf(transitions);
    }
  }

  private record ReceiptKey(String actorId, String key) {}

  private static final String EDITABLE = "PENDING_ELEMENT_ANNOTATION";
  private static final String ADJUDICATION = "PENDING_PROPOSITION_ADJUDICATION";
  private static final String RELATION_ANNOTATION = "PENDING_RELATION_ANNOTATION";
  private static final String RELATION_ADJUDICATION = "PENDING_RELATION_ADJUDICATION";
  private static final String ADJUDICATOR = "PROPOSITION_ADJUDICATOR";
  private static final String FROZEN_MESSAGE =
      "命题集已冻结，如需修改须由裁定者解冻并生成新版本";

  private static final Comparator<PropositionElement> ORIGINAL_ORDER =
      Comparator.comparingInt(PropositionElement::start16)
          .thenComparingInt(PropositionElement::end16).thenComparing(PropositionElement::elementId);

  private final Document document;
  private final Clock clock;
  private final List<FrozenVersion> versions = new ArrayList<>();
  private final Map<ReceiptKey, FreezeReceipt> receipts = new LinkedHashMap<>();
  private final List<AuditEvent> audits = new ArrayList<>();
  private final List<Transition> transitions = new ArrayList<>();
  private final Map<String, PersonalDraft> personalDrafts = new LinkedHashMap<>();
  private final List<Submission> submissions = new ArrayList<>();
  private List<PropositionElement> draft;
  private Prerequisites prerequisites;
  private DecisionDraft decisionDraft;
  private String state;
  private String activePRev;
  private long revision;

  public PropositionWorkspace(Document document, String state, String activePRev, long revision,
      List<PropositionElement> draft, Prerequisites prerequisites, DecisionDraft decisionDraft,
      List<FrozenVersion> history, List<FreezeReceipt> priorReceipts, Clock clock) {
    this(document, state, activePRev, revision, draft, prerequisites, decisionDraft, history,
        priorReceipts, Map.of(), List.of(), clock);
  }

  /**
   * Rebuild a workspace from persisted domain facts and the platform's current state and gates.
   * Personal drafts and immutable submissions must survive request boundaries independently of the
   * unified adjudication draft. Audit and transition persistence remains with the platform.
   */
  public PropositionWorkspace(Document document, String state, String activePRev, long revision,
      List<PropositionElement> draft, Prerequisites prerequisites, DecisionDraft decisionDraft,
      List<FrozenVersion> history, List<FreezeReceipt> priorReceipts,
      Map<String, PersonalDraft> priorPersonalDrafts, List<Submission> priorSubmissions, Clock clock) {
    this.document = Objects.requireNonNull(document);
    this.state = Objects.requireNonNull(state);
    this.activePRev = activePRev;
    this.revision = revision;
    this.draft = List.copyOf(draft);
    this.prerequisites = Objects.requireNonNull(prerequisites);
    this.decisionDraft = decisionDraft;
    this.clock = Objects.requireNonNull(clock);
    personalDrafts.putAll(priorPersonalDrafts);
    submissions.addAll(priorSubmissions);
    versions.addAll(history);
    for (FreezeReceipt receipt : priorReceipts) {
      receipts.put(new ReceiptKey(receipt.actorId(), receipt.idempotencyKey()), receipt);
    }
  }

  public synchronized Snapshot snapshot() {
    List<FrozenVersion> lifecycle = versions.stream().map(v -> v.withStatus(
        Objects.equals(v.pRev(), activePRev) ? "ACTIVE" : "SUPERSEDED")).toList();
    return new Snapshot(state, activePRev, revision, draft, personalDrafts, submissions,
        decisionDraft, prerequisites, lifecycle, new ArrayList<>(receipts.values()), audits, transitions);
  }

  /**
   * Read an immutable frozen version by its exact work and version keys.
   * Platform is responsible for authentication and visibility before calling this method.
   * Historical versions remain readable, with status derived from the current active pointer.
   */
  public synchronized Optional<FrozenVersion> findFrozenVersion(String workId, String pRev) {
    if (!Objects.equals(document.workId(), workId) || blank(workId) || blank(pRev)) {
      return Optional.empty();
    }
    return versions.stream()
        .filter(v -> workId.equals(v.workId()) && pRev.equals(v.pRev()))
        .findFirst()
        .map(v -> v.withStatus(pRev.equals(activePRev) ? "ACTIVE" : "SUPERSEDED"));
  }

  /** Replace an editable draft, always deriving display order from the original text. */
  public synchronized List<PropositionElement> saveDraft(Actor actor, long expectedRevision,
      List<PropositionElement> elements) {
    if (!actor.roles().contains(ADJUDICATOR) && !actor.roles().contains("PROPOSITION_ANNOTATOR")) {
      throw PropositionViolation.scopeDenied("当前用户无权编辑命题");
    }
    requireEditable();
    PersonalDraft personal = null;
    if (ADJUDICATION.equals(state)) {
      actor.require(ADJUDICATOR);
      requireRevision(expectedRevision);
    } else if (EDITABLE.equals(state)) {
      requireParticipant(actor);
      personal = personalDrafts.get(actor.id());
      long current = personal == null ? 1L : personal.rowVersion();
      if (personal != null && personal.submitted()) {
        throw PropositionViolation.stageClosed(state, "个人草稿尚未提交", "已提交版本只读，修订须走授权流程");
      }
      requireDraftRevision(current, expectedRevision);
    }
    if (!EDITABLE.equals(state) && !ADJUDICATION.equals(state)) {
      throw PropositionViolation.stageClosed(state, "命题标注或裁定阶段", "完成当前阶段");
    }
    List<PropositionElement> sorted = orderedElements(elements);
    List<PropositionElement> renumbered = new ArrayList<>();
    for (int i = 0; i < sorted.size(); i++) {
      renumbered.add(sorted.get(i).withDisplayNo(i + 1));
    }
    validateElements(renumbered, false);
    List<PropositionElement> saved = List.copyOf(renumbered);
    if (EDITABLE.equals(state)) {
      String draftId = personal == null ? "draft-" + UUID.randomUUID() : personal.draftId();
      long previous = personal == null ? 1L : personal.rowVersion();
      PersonalDraft updated = new PersonalDraft(draftId, actor.id(), previous + 1, saved, false);
      personalDrafts.put(actor.id(), updated);
      audits.add(new AuditEvent(actor.id(), now(), "SAVE_DRAFT", draftId, Long.toString(previous),
          Long.toString(updated.rowVersion())));
    } else {
      String before = Long.toString(revision);
      draft = saved;
      revision++;
      audits.add(new AuditEvent(actor.id(), now(), "SAVE_DRAFT", document.workId(), before,
          Long.toString(revision)));
    }
    return saved;
  }

  /** The actor can read only their own personal draft. */
  public synchronized PersonalDraft personalDraft(Actor actor) {
    requireParticipant(actor);
    return personalDrafts.get(actor.id());
  }

  /** Publish one immutable personal submission. The platform owns submission counting and T05. */
  public synchronized Submission submitPersonalDraft(Actor actor, long expectedDraftRevision) {
    requireParticipant(actor);
    requireEditable();
    if (!EDITABLE.equals(state)) {
      throw PropositionViolation.stageClosed(state, "命题轮个人提交阶段", "按平台流程重新开放个人提交");
    }
    PersonalDraft personal = personalDrafts.get(actor.id());
    if (personal == null || personal.submitted()) {
      throw PropositionViolation.stageClosed(state, "存在本人未提交的草稿", "先保存本人草稿，已提交版本只读");
    }
    requireDraftRevision(personal.rowVersion(), expectedDraftRevision);
    validateElements(personal.elements(), true);
    String time = now();
    Submission submission = new Submission("sub-" + UUID.randomUUID(), document.workId(),
        "PROPOSITION", actor.id(), time, document.dRev(), document.gRev(),
        personal.draftId() + "@" + personal.rowVersion(), personal.elements());
    submissions.add(submission);
    personalDrafts.put(actor.id(), new PersonalDraft(personal.draftId(), actor.id(),
        personal.rowVersion() + 1, personal.elements(), true));
    audits.add(new AuditEvent(actor.id(), time, "SUBMIT_DRAFT", personal.draftId(), null,
        submission.submissionId()));
    return submission;
  }

  /** Personal results are isolated; only the assigned adjudicator can read reliable submissions. */
  public synchronized List<Submission> visibleSubmissions(Actor actor) {
    if (actor.roles().contains(ADJUDICATOR)) {
      return List.copyOf(submissions);
    }
    requireParticipant(actor);
    return submissions.stream().filter(s -> s.ownerId().equals(actor.id())).toList();
  }

  private void requireParticipant(Actor actor) {
    actor.require("PROPOSITION_ANNOTATOR");
    if (!prerequisites.participantIds().contains(actor.id())) {
      throw PropositionViolation.scopeDenied("当前标注员未分配至本工作项");
    }
  }

  private static void requireDraftRevision(long current, long expected) {
    if (current != expected) {
      throw new PropositionViolation("REV_CONFLICT", "个人草稿修订号已变化，请重新读取", List.of());
    }
  }

  /** First reliable submission permits saving a decision draft without advancing the state. */
  public synchronized DecisionDraft saveDecision(Actor actor, long expectedRevision, String reason,
      List<String> guideClauses) {
    actor.require(ADJUDICATOR);
    requireEditable();
    requireRevision(expectedRevision);
    if (!ADJUDICATION.equals(state) && !(EDITABLE.equals(state) && prerequisites.submitted() > 0)) {
      throw PropositionViolation.stageClosed(state, "至少一份可靠命题提交", "等待命题轮提交");
    }
    String before = decisionDraft == null ? null : decisionDraft.reason();
    String decisionId = decisionDraft == null ? "dec-" + UUID.randomUUID() : decisionDraft.decisionId();
    decisionDraft = new DecisionDraft(decisionId, reason, guideClauses);
    revision++;
    audits.add(new AuditEvent(actor.id(), now(), "SAVE_DRAFT", document.workId(), before, reason));
    return decisionDraft;
  }

  /** The old pRev is immutable; only a new draft can be edited following authorized rollback. */
  public synchronized void requireEditable() {
    if (activePRev != null || RELATION_ANNOTATION.equals(state)
        || RELATION_ADJUDICATION.equals(state) || "FINALIZED".equals(state)) {
      throw new PropositionViolation("STAGE_CLOSED", FROZEN_MESSAGE, List.of());
    }
  }

  public synchronized FreezeResult freeze(Actor actor, FreezeCommand command) {
    return freezeUsing(actor, command, prerequisites);
  }

  /**
   * Platform prepares an authorized, current context under the work-item transaction.
   * Rejected commands and successful replays leave the workspace unchanged.
   */
  public synchronized FreezeOutcome freezeForPlatform(Actor actor, FreezeCommand command,
      Prerequisites current) {
    boolean replayed = receipts.containsKey(new ReceiptKey(actor.id(), command.idempotencyKey()));
    FreezeResult result = freezeUsing(actor, command, Objects.requireNonNull(current));
    FrozenVersion version = versions.stream()
        .filter(v -> v.pRev().equals(result.pRev())).findFirst().orElseThrow();
    return new FreezeOutcome(result, version, replayed);
  }

  private FreezeResult freezeUsing(Actor actor, FreezeCommand command, Prerequisites current) {
    if (command.idempotencyKey() == null || command.idempotencyKey().isBlank()) {
      throw new PropositionViolation("IDEMPOTENCY_KEY_REQUIRED", "变更请求缺少幂等键", List.of());
    }
    ReceiptKey key = new ReceiptKey(actor.id(), command.idempotencyKey());
    FreezeReceipt prior = receipts.get(key);
    if (prior != null) {
      if (!Objects.equals(prior.payload(), command.payload())) {
        throw new PropositionViolation("KEY_REUSED", "同一幂等键已被不同请求使用", List.of());
      }
      return prior.result();
    }

    actor.require(ADJUDICATOR);
    if (current.unresolvedSelfDisputes().contains(actor.id())) {
      throw PropositionViolation.scopeDenied("裁定者不得最终审定本人提交的争议项，须安排替代裁定者");
    }
    if (!ADJUDICATION.equals(state) || activePRev != null
        || current.required() <= 0 || current.submitted() != current.required()) {
      throw PropositionViolation.stageClosed(state, "命题轮全员提交并进入待命题裁定",
          "等待全部有效标注员提交并确认推进");
    }
    if (current.relationAnnotators() < 2
        || blank(current.relationAdjudicatorId())) {
      throw PropositionViolation.stageClosed(state, "关系轮人员须补齐", "先完成关系轮人员分配");
    }
    requireRevision(command.expectedRevision());
    FreezePayload payload = command.payload();
    if (payload == null || blank(payload.submissionDigest())) {
      throw PropositionViolation.invalidOperand("submissionDigest", "冻结请求须携带非空提交集合摘要");
    }
    if (!Objects.equals(current.submissionDigest(), payload.submissionDigest())) {
      throw PropositionViolation.baseChanged("提交集合摘要已变化，请重新核对裁定依据");
    }

    validateElements(draft, true, current);
    if (current.unresolvedDifferences()
        || (current.unmatchedRate() > 0.30 && !current.unmatchedReviewed())) {
      throw PropositionViolation.validation("FZ-08", "differences", document.workId(),
          "仍有未处理差异、疑难或待核对未匹配要素");
    }
    if (decisionDraft == null || blank(decisionDraft.reason()) || blank(decisionDraft.decisionId())
        || decisionDraft.guideClauses().isEmpty()
        || decisionDraft.guideClauses().stream().anyMatch(PropositionWorkspace::blank)
        || !Objects.equals(decisionDraft.reason(), payload.reason())
        || !decisionDraft.guideClauses().equals(payload.guideClauses())) {
      throw PropositionViolation.validation("FZ-09", "reason", document.workId(),
          "裁定理由或指南依据未保存、为空或与确认请求不一致");
    }
    if (!payload.confirmed()) {
      throw PropositionViolation.validation("FZ-11", "confirmed", document.workId(), "尚未完成冻结二次确认");
    }
    if (draft.stream().noneMatch(e -> "IS".equals(e.typeCode()))
        && !current.noIssueAcknowledged()) {
      throw PropositionViolation.validation("FZ-12", "elements", document.workId(),
          "全文无 IS 须显式确认");
    }

    int sequence = versions.stream().mapToInt(FrozenVersion::sequence).max().orElse(0) + 1;
    String versionId = "pRev-" + UUID.randomUUID();
    String time = now();
    Map<String, Integer> counts = new LinkedHashMap<>();
    draft.forEach(e -> counts.merge(e.typeCode(), 1, Integer::sum));
    FrozenVersion frozen = new FrozenVersion(versionId, document.workId(), document.taskId(),
        document.dRev(), document.gRev(), document.cRev(), sequence, "ACTIVE", time, actor.id(),
        current.participantIds(), current.sourceSubmissionIds(),
        decisionDraft.decisionId(), decisionDraft.reason(), decisionDraft.guideClauses(), draft, counts,
        current.unmatchedRate(), "1.0");

    // Publish the snapshot, receipt, state and audit only after all validations have succeeded.
    String before = state;
    prerequisites = current;
    versions.add(frozen);
    activePRev = frozen.pRev();
    state = RELATION_ANNOTATION;
    revision++;
    FreezeResult result = new FreezeResult(document.workId(), activePRev, state, revision);
    receipts.put(key, new FreezeReceipt(actor.id(), command.idempotencyKey(), payload, result));
    transitions.add(new Transition(before, state, actor.id(), time, "FREEZE", revision));
    audits.add(new AuditEvent(actor.id(), time, "FREEZE", document.workId(), before, activePRev));
    return result;
  }

  /** The relation owner retains relationship storage and grammar checks; this checks the base. */
  public synchronized void requireRelationBase(Actor actor, String requestedPRev) {
    actor.require("RELATION_ANNOTATOR");
    if (!RELATION_ANNOTATION.equals(state) || activePRev == null) {
      throw PropositionViolation.stageClosed(state, "当前命题集已冻结且关系轮开放", "完成命题冻结");
    }
    if (!Objects.equals(activePRev, requestedPRev)) {
      throw PropositionViolation.baseChanged("当前活跃 pRev 与请求基准不一致");
    }
  }

  public synchronized PropositionComparison.Result comparePropositions(Actor actor,
      List<PropositionElement> left, List<PropositionElement> right,
      PropositionComparison.Parameters parameters) {
    actor.require(ADJUDICATOR);
    if (!ADJUDICATION.equals(state)
        && !(EDITABLE.equals(state) && prerequisites.submitted() > 0)) {
      throw PropositionViolation.stageClosed(state, "至少一份可靠命题提交", "等待命题标注员提交");
    }
    return new PropositionComparison().compare(left, right, document.cutUnits(), parameters);
  }

  public synchronized List<RelationComparison.Difference> compareRelations(Actor actor,
      List<RelationComparison.ParsedRelation> left, List<RelationComparison.ParsedRelation> right) {
    actor.require("RELATION_ADJUDICATOR");
    if (!RELATION_ANNOTATION.equals(state) && !RELATION_ADJUDICATION.equals(state)) {
      throw PropositionViolation.stageClosed(state, "关系轮已经开放", "完成命题冻结");
    }
    if (activePRev == null) {
      throw PropositionViolation.stageClosed(state, "命题集已冻结", "完成命题冻结");
    }
    return new RelationComparison().compare(left, right);
  }

  /** A platform supplied fresh revision is used when entering the next freeze attempt. */
  public synchronized void refreshPrerequisites(Prerequisites current) {
    prerequisites = Objects.requireNonNull(current);
  }

  private void requireRevision(long expectedRevision) {
    if (revision != expectedRevision) {
      throw new PropositionViolation("REV_CONFLICT", "草稿修订号已变化，请重新读取", List.of());
    }
  }

  private void validateElements(List<PropositionElement> elements, boolean freeze) {
    validateElements(elements, freeze, prerequisites);
  }

  private void validateElements(List<PropositionElement> elements, boolean freeze,
      Prerequisites current) {
    List<PropositionElement> ordered = orderedElements(elements);
    if (freeze && (ordered.isEmpty() || document.cutUnits().isEmpty())) {
      throw PropositionViolation.validation("FZ-05", "elements", document.workId(),
          "未归属切割单元区间：命题集为空");
    }

    Set<String> ids = new HashSet<>();
    for (int i = 0; i < ordered.size(); i++) {
      PropositionElement e = ordered.get(i);
      if (blank(e.elementId()) || !ids.add(e.elementId()) || e.displayNo() != i + 1) {
        throw PropositionViolation.validation("FZ-03", "displayNo", e.elementId(),
            "序号缺口或重复：应按原文顺序从 1 连续编号");
      }
      if ((freeze || !blank(e.typeCode())) && !document.enabledLabelCodes().contains(e.typeCode())) {
        throw PropositionViolation.validation("FZ-04", "typeCode", e.elementId(), "未知类型要素");
      }
      if (e.start16() < 0 || e.start16() >= e.end16() || e.end16() > document.text().length()
          || cutsSurrogate(e.start16()) || cutsSurrogate(e.end16())) {
        throw PropositionViolation.validation("FZ-06", "start16/end16", e.elementId(),
            "区间越界、为空或截断 UTF-16 代理对");
      }
      if (freeze && !hash(document.text().substring(e.start16(), e.end16())).equals(e.quoteHash())) {
        throw PropositionViolation.validation("FZ-06", "quoteHash", e.elementId(), "引文哈希与原文区间不一致");
      }
      if (current.contractElementIds().contains(e.elementId()) && !"SM-C".equals(e.typeCode())) {
        throw PropositionViolation.validation("FZ-07", "typeCode", e.elementId(), "合同相关要素须标 SM-C");
      }
    }
    if (freeze) {
      for (TextInterval unit : document.cutUnits()) {
        int coveredThrough = unit.start16();
        for (PropositionElement e : ordered) {
          if (e.start16() > coveredThrough) {
            break;
          }
          coveredThrough = Math.max(coveredThrough, e.end16());
          if (coveredThrough >= unit.end16()) {
            break;
          }
        }
        if (coveredThrough < unit.end16()) {
          throw PropositionViolation.validation("FZ-05", "cutUnits", document.workId(),
              "未归属切割单元区间 [" + unit.start16() + "," + unit.end16() + ")");
        }
      }
    }
  }

  private static List<PropositionElement> orderedElements(List<PropositionElement> elements) {
    for (PropositionElement element : elements) {
      if (element == null || blank(element.elementId())) {
        throw PropositionViolation.validation("FZ-03", "elementId", null, "缺少稳定要素 ID");
      }
    }
    return elements.stream().sorted(ORIGINAL_ORDER).toList();
  }

  private boolean cutsSurrogate(int offset) {
    return offset > 0 && offset < document.text().length()
        && Character.isHighSurrogate(document.text().charAt(offset - 1))
        && Character.isLowSurrogate(document.text().charAt(offset));
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }

  private String now() {
    return Instant.now(clock).toString();
  }

  public static String hash(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
          .digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("JDK 缺少 SHA-256", ex);
    }
  }
}
