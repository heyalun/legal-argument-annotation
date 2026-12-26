package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionComparison;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import cn.edu.nju.legalargument.proposition.RelationComparison;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck;
import cn.edu.nju.legalargument.relationrender.RelationSignatures;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 正式多方比对平台接线（v1.18；FR-F5-01/02/03/14、FR-F7-01/02/04、设计 §7.2.1）：
 * 只读派生命题轮与关系轮 2~5 份已提交快照的差异与一致性，不写工作项、草稿、审计、回执或版本记录。
 */
public final class CompareBridge {

  public static final String RELATION_PARSE_FAILED =
      "解析失败项定位，要求标注员修正后重新提交";
  public static final String PROPOSITION_SNAPSHOT_FAILED =
      "命题提交快照解析失败，要求标注员修正后重新提交";
  public static final String PROPOSITION_REPORT_ALGORITHM = "proposition-compare-v1";
  public static final String RELATION_REPORT_ALGORITHM = "relation-compare-v1";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Set<String> PROPOSITION_CODES =
      Set.of("SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U", "GM-M", "GM-O");
  private static final Set<String> ALL_LABEL_CODES =
      Set.of(
          "IS", "AS", "SS", "JG", "JD", "Non-O",
          "SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U", "GM-M", "GM-O");
  private static final Set<String> ALLOWED_FLAGS =
      Set.of(
          "OUT_OF_BOUNDARY_LABEL",
          "UNLABELED_PENDING",
          "BOUNDARY_TOO_LONG",
          "BOUNDARY_TOO_SHORT",
          "CROSS_PARAGRAPH");

  private CompareBridge() {}

  public static Map<String, Object> comparePropositions(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work) {
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    return buildPropositionResult(kernel, store, work);
  }

  private static Map<String, Object> buildPropositionResult(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    if (!"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work,
          "工作项处于待命题裁定状态（全部有效命题标注员已提交）",
          "等待全部有效命题标注员提交并进入待命题裁定后再发起正式比对");
    }
    PropositionBinding binding = requireBinding(kernel, work);
    List<String> users = sorted(effectiveAnnotators(kernel, work, PlatformKernel.PROPOSITION_ANNOTATOR_ROLE));
    Map<String, Draft> latest =
        latestPropDrafts(store, work, new LinkedHashSet<>(users));
    requireVersions(kernel, work, users, latest);

    Task task = work.taskId == null ? null : store.task(work.taskId);
    int tolerance = task == null ? 2 : task.cutToleranceChars;
    PropositionComparison.Parameters defaults = PropositionComparison.Parameters.defaults();
    PropositionComparison.Parameters parameters =
        new PropositionComparison.Parameters(
            defaults.alignmentScoreThreshold(),
            tolerance,
            defaults.unmatchedAlertRate());

    List<PropVersion> versions = new ArrayList<>();
    for (String userId : users) {
      Draft draft = latest.get(userId);
      ParsedPropElements parsed = parsePropositionElements(draft, userId, binding);
      versions.add(
          new PropVersion(
              userId, draft.id, draft.revision, draft.submissionId, parsed.elements(), parsed.views()));
    }

    PropositionComparison comparator = new PropositionComparison();
    List<Map<String, Object>> comparisons = new ArrayList<>();
    String warningCode = null;
    String warningMessage = null;
    try {
      for (int i = 0; i < versions.size(); i++) {
        for (int j = i + 1; j < versions.size(); j++) {
          PropVersion left = versions.get(i);
          PropVersion right = versions.get(j);
          PropositionComparison.Result result =
              comparator.compare(left.elements, right.elements, binding.cutUnits, parameters);
          Map<String, Object> view = new LinkedHashMap<>();
          view.put("leftUserId", left.userId);
          view.put("leftDraftId", left.draftId);
          view.put("rightUserId", right.userId);
          view.put("rightDraftId", right.draftId);
          view.put("matches", matchesView(result.matches(), left.views, right.views));
          view.put("unmatchedLeft", elementsView(result.unmatchedLeft(), left.views));
          view.put("unmatchedRight", elementsView(result.unmatchedRight(), right.views));
          view.put("unmatchedRate", result.unmatchedRate());
          view.put("warningCode", result.warningCode());
          view.put("message", result.message());
          view.put("blocked", result.blocked());
          comparisons.add(view);
          if (result.warningCode() != null) {
            warningCode = result.warningCode();
            warningMessage = result.message();
          }
        }
      }
    } catch (PropositionViolation ex) {
      throw PropositionBridge.toApiException(ex);
    }

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    Map<String, Object> paramsView = new LinkedHashMap<>();
    paramsView.put("alignmentScoreThreshold", parameters.alignmentScoreThreshold());
    paramsView.put("boundaryToleranceChars", parameters.boundaryToleranceChars());
    paramsView.put("unmatchedAlertRate", parameters.unmatchedAlertRate());
    body.put("parameters", paramsView);
    List<Map<String, Object>> versionsView = new ArrayList<>();
    for (PropVersion version : versions) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("userId", version.userId);
      view.put("draftId", version.draftId);
      view.put("revision", version.revision);
      if (version.submissionId != null) {
        view.put("submissionId", version.submissionId);
      }
      view.put("elements", elementsView(version.elements, version.views));
      versionsView.add(view);
    }
    body.put("versions", versionsView);
    body.put("comparisons", comparisons);
    body.put("warningCode", warningCode);
    body.put("message", warningMessage);
    body.put("blocked", false);
    return body;
  }

  public static Map<String, Object> compareRelations(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work) {
    kernel.requireWriteScope(actor, work, "ADJUDICATE_RELATION");
    return buildRelationResult(kernel, store, work);
  }

  private static Map<String, Object> buildRelationResult(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    if (!"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw kernel.rejectStage(
          work,
          "工作项处于待关系裁定状态（全部有效关系标注员已提交）",
          "等待全部有效关系标注员提交并进入待关系裁定后再发起正式比对");
    }
    PropositionBinding binding = requireBinding(kernel, work);
    PropositionWorkspace.FrozenVersion frozen = requireActiveFrozenVersion(work, binding);
    List<String> users = sorted(effectiveAnnotators(kernel, work, PlatformKernel.RELATION_ANNOTATOR_ROLE));
    Map<String, Draft> latest =
        latestRelationDrafts(store, work, new LinkedHashSet<>(users));
    requireVersions(kernel, work, users, latest);

    RelationValidator.Scope scope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    for (PropositionElement e : frozen.elements()) {
      propositions.add(
          new RelationValidator.Proposition(e.elementId(), scope, e.typeCode(), e.displayNo()));
    }

    List<RelVersion> versions = new ArrayList<>();
    for (String userId : users) {
      Draft draft = latest.get(userId);
      versions.add(buildRelVersion(draft, userId, scope, propositions));
    }

    List<PropositionViolation.Detail> parseDetails = new ArrayList<>();
    for (RelVersion version : versions) {
      for (RelRow row : version.rows) {
        if (row.parseError) {
          parseDetails.add(
              new PropositionViolation.Detail(
                  "submissions["
                      + version.userId
                      + "].relations["
                      + row.stored.relationId
                      + "].expression",
                  row.stored.relationId,
                  "草稿 "
                      + version.draftId
                      + "（用户 "
                      + version.userId
                      + "）已存表达式 "
                      + (row.stored.expression == null ? "" : row.stored.expression)
                      + "："
                      + row.parseErrorReason,
                  "修正后重新提交"));
        }
      }
    }
    if (!parseDetails.isEmpty()) {
      throw PropositionBridge.toApiException(
          new PropositionViolation("VALIDATION_FAILED", RELATION_PARSE_FAILED, parseDetails));
    }

    List<RelationComparison.VersionRelations> presenceInputs = new ArrayList<>();
    for (RelVersion version : versions) {
      List<RelationComparison.ParsedRelation> parsed = new ArrayList<>();
      for (RelRow row : version.rows) {
        RelationComparison.Signature signature =
            row.signature == null
                ? null
                : new RelationComparison.Signature(
                    row.signature.type(), row.signature.operands());
        parsed.add(
            new RelationComparison.ParsedRelation(
                row.stored.relationId, row.stored.expression, signature, null));
      }
      presenceInputs.add(new RelationComparison.VersionRelations(version.userId, parsed));
    }

    RelationComparison comparator = new RelationComparison();
    List<Map<String, Object>> comparisons = new ArrayList<>();
    for (int i = 0; i < versions.size(); i++) {
      for (int j = i + 1; j < versions.size(); j++) {
        RelVersion left = versions.get(i);
        RelVersion right = versions.get(j);
        List<RelationComparison.Difference> differences =
            comparator.compare(parsedOf(left), parsedOf(right));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("leftUserId", left.userId);
        view.put("leftDraftId", left.draftId);
        view.put("rightUserId", right.userId);
        view.put("rightDraftId", right.draftId);
        List<Map<String, Object>> diffViews = new ArrayList<>();
        for (RelationComparison.Difference difference : differences) {
          Map<String, Object> diff = new LinkedHashMap<>();
          diff.put("code", difference.code());
          diff.put("left", parsedView(difference.left()));
          diff.put("right", parsedView(difference.right()));
          diffViews.add(diff);
        }
        view.put("differences", diffViews);
        comparisons.add(view);
      }
    }

    List<Map<String, Object>> presenceView = new ArrayList<>();
    for (RelationComparison.Presence p : comparator.summarizePresence(presenceInputs)) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("signature", signatureView(p.signature()));
      view.put("presentVersionIds", p.presentVersionIds());
      view.put("absentVersionIds", p.absentVersionIds());
      view.put("majorityPresent", p.majorityPresent());
      presenceView.add(view);
    }

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("pRev", work.activePRev);
    List<Map<String, Object>> versionsView = new ArrayList<>();
    for (RelVersion version : versions) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("userId", version.userId);
      view.put("draftId", version.draftId);
      view.put("revision", version.revision);
      if (version.submissionId != null) {
        view.put("submissionId", version.submissionId);
      }
      List<Map<String, Object>> relations = new ArrayList<>();
      for (RelRow row : version.rows) {
        Map<String, Object> rel = new LinkedHashMap<>();
        rel.put("relationId", row.stored.relationId);
        rel.put("expression", row.stored.expression);
        rel.put("signature", signatureView(row.comparisonSignature()));
        relations.add(rel);
      }
      view.put("relations", relations);
      versionsView.add(view);
    }
    body.put("versions", versionsView);
    body.put("comparisons", comparisons);
    body.put("presence", presenceView);
    return body;
  }

  /**
   * 保存命题轮正式比对报告（v1.19；FR-F5-12、FR-F12-07/08、设计 §7.5.1/§7.5.3）：
   * 校验与派生同只读比对，成功后追加不可变报告并返回含 current=true 的完整快照。
   */
  public static Map<String, Object> savePropositionReport(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work, String rawBody) {
    Map<String, Object> result = buildPropositionResult(kernel, store, work);
    kernel.validatePayload(rawBody);
    PropositionBinding binding = kernel.propositionBinding(work.id);
    String digest = propositionSubmissionDigest(kernel, store, work, binding);
    String reportId = store.nextId("cr");
    String createdAt = Instant.now().toString();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("reportId", reportId);
    body.put("workId", work.id);
    body.put("taskId", work.taskId);
    body.put("docId", work.docId);
    body.put("dRev", work.dRev);
    body.put("gRev", work.gRev);
    body.put("cRev", binding.cRev);
    body.put("pRev", work.activePRev);
    body.put("round", "PROPOSITION");
    body.put("algorithmVersion", PROPOSITION_REPORT_ALGORITHM);
    copyResultFields(result, body);
    body.put("submissionSetDigest", digest);
    body.put("createdAt", createdAt);
    body.put("createdBy", actor.id());
    CompareReport report =
        new CompareReport(
            reportId,
            work.id,
            work.taskId,
            work.docId,
            "PROPOSITION",
            work.dRev,
            work.gRev,
            binding.cRev,
            work.activePRev,
            PROPOSITION_REPORT_ALGORITHM,
            digest,
            createdAt,
            actor.id(),
            body);
    store.putCompareReport(report);
    return reportView(report, true);
  }

  /**
   * 保存关系轮正式比对报告（v1.19；FR-F7-13、设计 §7.2.1/§7.5.1/§7.5.3）：
   * 记录算法标识、活跃 pRev 冻结快照的公共键对齐证据（SNAPSHOT_ELEMENT_ID）、各版关系与两两差异/presence。
   */
  public static Map<String, Object> saveRelationReport(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work, String rawBody) {
    Map<String, Object> result = buildRelationResult(kernel, store, work);
    kernel.validatePayload(rawBody);
    PropositionBinding binding = requireBinding(kernel, work);
    PropositionWorkspace.FrozenVersion frozen = requireActiveFrozenVersion(work, binding);
    List<Map<String, Object>> lanes = relationLanes(kernel, store, work, binding, frozen);
    String digest = relationSubmissionDigest(kernel, store, work);
    String reportId = store.nextId("cr");
    String createdAt = Instant.now().toString();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("reportId", reportId);
    body.put("workId", work.id);
    body.put("taskId", work.taskId);
    body.put("docId", work.docId);
    body.put("dRev", work.dRev);
    body.put("gRev", work.gRev);
    body.put("cRev", binding.cRev);
    body.put("pRev", work.activePRev);
    body.put("round", "RELATION");
    body.put("algorithmVersion", RELATION_REPORT_ALGORITHM);
    body.put("parameters", new LinkedHashMap<>());
    body.put("alignment", relationAlignmentView(frozen));
    copyResultFields(result, body);
    if (!lanes.isEmpty()) {
      body.put("lanes", lanes);
    }
    body.put("submissionSetDigest", digest);
    body.put("createdAt", createdAt);
    body.put("createdBy", actor.id());
    CompareReport report =
        new CompareReport(
            reportId,
            work.id,
            work.taskId,
            work.docId,
            "RELATION",
            work.dRev,
            work.gRev,
            binding.cRev,
            work.activePRev,
            RELATION_REPORT_ALGORITHM,
            digest,
            createdAt,
            actor.id(),
            body);
    store.putCompareReport(report);
    return reportView(report, true);
  }

  /** 命题轮报告回读（v1.19）：仅当前有效命题裁定者；按写入顺序返回，current 按当前提交集合计算。 */
  public static Map<String, Object> listPropositionReports(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work) {
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    List<Map<String, Object>> reports = new ArrayList<>();
    for (CompareReport report : store.compareReports(work.id, "PROPOSITION")) {
      reports.add(reportView(report, propositionReportCurrent(kernel, store, work, report)));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("round", "PROPOSITION");
    body.put("reports", reports);
    body.put("total", reports.size());
    return body;
  }

  /** 关系轮报告回读（v1.19）：仅当前有效关系裁定者；按写入顺序返回，current 按当前提交集合计算。 */
  public static Map<String, Object> listRelationReports(
      PlatformKernel kernel, PlatformStore store, Actor actor, WorkItem work) {
    kernel.requireWriteScope(actor, work, "ADJUDICATE_RELATION");
    List<Map<String, Object>> reports = new ArrayList<>();
    for (CompareReport report : store.compareReports(work.id, "RELATION")) {
      reports.add(reportView(report, relationReportCurrent(kernel, store, work, report)));
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("workId", work.id);
    body.put("round", "RELATION");
    body.put("reports", reports);
    body.put("total", reports.size());
    return body;
  }

  private static Map<String, Object> reportView(CompareReport report, boolean current) {
    Map<String, Object> view = new LinkedHashMap<>(report.body);
    view.put("current", current);
    return view;
  }

  private static void copyResultFields(Map<String, Object> result, Map<String, Object> target) {
    for (Map.Entry<String, Object> entry : result.entrySet()) {
      if (!"workId".equals(entry.getKey())) {
        target.put(entry.getKey(), entry.getValue());
      }
    }
  }

  /**
   * F8 授权对照通道（v1.30）：按当前有效关系标注员提交版本生成匿名稳定 versionId 与每版 COMPARISON
   * renderInput + 确定性布局，供平台前端在核验当前裁定者权限后注入 WorkGraphPage；无真实 submissionId
   * 的旧手工封存快照不生成 lanes，宿主将视为不可用而不绘图。
   */
  private static List<Map<String, Object>> relationLanes(
      PlatformKernel kernel,
      PlatformStore store,
      WorkItem work,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen) {
    List<String> users =
        sorted(effectiveAnnotators(kernel, work, PlatformKernel.RELATION_ANNOTATOR_ROLE));
    Map<String, Draft> latest = latestRelationDrafts(store, work, new LinkedHashSet<>(users));
    requireVersions(kernel, work, users, latest);
    RelationValidator.Scope scope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    for (PropositionElement e : frozen.elements()) {
      propositions.add(
          new RelationValidator.Proposition(e.elementId(), scope, e.typeCode(), e.displayNo()));
    }
    List<RelVersion> versions = new ArrayList<>();
    for (String userId : users) {
      Draft draft = latest.get(userId);
      RelVersion version = buildRelVersion(draft, userId, scope, propositions);
      if (version.rows.stream().anyMatch(row -> row.parseError)) {
        throw new ApiException("VALIDATION_FAILED", List.of(), RELATION_PARSE_FAILED);
      }
      versions.add(version);
    }
    if (versions.stream().anyMatch(v -> v.submissionId == null || v.submissionId.isBlank())) {
      return List.of();
    }
    List<RenderInputProjection.ComparisonVersion> comparisonVersions = new ArrayList<>();
    for (RelVersion version : versions) {
      Draft draft = latest.get(version.userId);
      RenderInputProjection.Snapshot snapshot =
          GraphBridge.snapshot(kernel, store, work, draft.relations, false);
      String versionId = relationVersionId(work.id, version);
      version.versionId = versionId;
      comparisonVersions.add(new RenderInputProjection.ComparisonVersion(versionId, snapshot));
    }
    RelationComparison comparator = new RelationComparison();
    List<RenderInputProjection.Difference> differences = new ArrayList<>();
    for (int i = 0; i < versions.size(); i++) {
      for (int j = i + 1; j < versions.size(); j++) {
        RelVersion left = versions.get(i);
        RelVersion right = versions.get(j);
        for (RelationComparison.Difference difference :
            comparator.compare(parsedOf(left), parsedOf(right))) {
          List<RenderInputProjection.DiffSide> sides = new ArrayList<>();
          if (difference.left() != null) {
            sides.add(
                new RenderInputProjection.DiffSide(
                    left.versionId, difference.left().relationId()));
          }
          if (difference.right() != null) {
            sides.add(
                new RenderInputProjection.DiffSide(
                    right.versionId, difference.right().relationId()));
          }
          differences.add(new RenderInputProjection.Difference(difference.code(), sides));
        }
      }
    }
    RenderInputProjection.ComparisonResult projected =
        RenderInputProjection.projectComparison(
            new RenderInputProjection.Comparison(comparisonVersions, differences));
    if (projected instanceof RenderInputProjection.Rejected rejected) {
      throw GraphBridge.rejected(rejected.issues());
    }
    RenderInputProjection.ComparisonProjected comparison =
        (RenderInputProjection.ComparisonProjected) projected;
    Map<String, RelVersion> byVersionId = new LinkedHashMap<>();
    for (RelVersion version : versions) {
      byVersionId.put(version.versionId, version);
    }
    List<Map<String, Object>> lanes = new ArrayList<>();
    for (RenderInputProjection.ComparisonLane lane : comparison.lanes()) {
      RelVersion version = byVersionId.get(lane.versionId());
      if (version == null) {
        continue;
      }
      ArgumentGraphLayout.LayoutResult layout =
          ArgumentGraphLayout.layout(
              lane.input(),
              new ArgumentGraphLayout.LayoutConfig(
                  GraphBridge.VIEWPORT_WIDTH, GraphBridge.VIEWPORT_HEIGHT));
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("versionId", lane.versionId());
      view.put("userId", version.userId);
      view.put("draftId", version.draftId);
      view.put("revision", version.revision);
      view.put("submissionId", version.submissionId);
      view.put("cRev", binding.cRev);
      view.put("docId", work.docId);
      view.put("renderInput", JSON.convertValue(lane.input(), Map.class));
      view.put("layout", JSON.convertValue(layout, Map.class));
      lanes.add(view);
    }
    return lanes;
  }

  private static String relationVersionId(String workId, RelVersion version) {
    String material =
        "RELATION|"
            + workId
            + "|"
            + version.userId
            + "|"
            + version.draftId
            + "|"
            + version.revision
            + "|"
            + version.submissionId;
    return "v_" + PropositionWorkspace.hash(material).substring(0, 24);
  }

  private static Map<String, Object> relationAlignmentView(
      PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> alignment = new LinkedHashMap<>();
    alignment.put("basis", "SNAPSHOT_ELEMENT_ID");
    alignment.put("pRev", frozen.pRev());
    List<PropositionElement> sortedElements = new ArrayList<>(frozen.elements());
    sortedElements.sort(
        Comparator.comparingInt(PropositionElement::displayNo)
            .thenComparing(PropositionElement::elementId));
    List<Map<String, Object>> mapping = new ArrayList<>();
    for (PropositionElement element : sortedElements) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("elementId", element.elementId());
      row.put("displayNo", element.displayNo());
      row.put("typeCode", element.typeCode());
      mapping.add(row);
    }
    alignment.put("mapping", mapping);
    return alignment;
  }

  public static boolean propositionReportCurrent(
      PlatformKernel kernel, PlatformStore store, WorkItem work, CompareReport report) {
    if (!"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
      return false;
    }
    try {
      PropositionBinding binding = requireBinding(kernel, work);
      if (!Objects.equals(binding.cRev, report.cRev)
          || !Objects.equals(work.taskId, report.taskId)
          || !Objects.equals(work.docId, report.docId)
          || !Objects.equals(work.dRev, report.dRev)
          || !Objects.equals(work.gRev, report.gRev)
          || !Objects.equals(work.activePRev, report.pRev)) {
        return false;
      }
      return Objects.equals(
          report.submissionSetDigest, propositionSubmissionDigest(kernel, store, work, binding));
    } catch (RuntimeException ex) {
      return false;
    }
  }

  public static boolean relationReportCurrent(
      PlatformKernel kernel, PlatformStore store, WorkItem work, CompareReport report) {
    if (!"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      return false;
    }
    try {
      PropositionBinding binding = requireBinding(kernel, work);
      requireActiveFrozenVersion(work, binding);
      if (!Objects.equals(work.taskId, report.taskId)
          || !Objects.equals(work.docId, report.docId)
          || !Objects.equals(work.activePRev, report.pRev)
          || !Objects.equals(work.dRev, report.dRev)
          || !Objects.equals(work.gRev, report.gRev)
          || !Objects.equals(binding.cRev, report.cRev)) {
        return false;
      }
      return Objects.equals(
          report.submissionSetDigest, relationSubmissionDigest(kernel, store, work));
    } catch (RuntimeException ex) {
      return false;
    }
  }

  /** 当前报告是否仍对应当前状态、版本与提交集合（v1.24 暴露给裁定认定记录校验）；未知轮次返回 false。 */
  public static boolean reportCurrent(
      PlatformKernel kernel, PlatformStore store, WorkItem work, CompareReport report) {
    if (report == null) {
      return false;
    }
    if ("PROPOSITION".equals(report.round)) {
      return propositionReportCurrent(kernel, store, work, report);
    }
    if ("RELATION".equals(report.round)) {
      return relationReportCurrent(kernel, store, work, report);
    }
    return false;
  }

  private static String propositionSubmissionDigest(
      PlatformKernel kernel, PlatformStore store, WorkItem work, PropositionBinding binding) {
    Set<String> users =
        effectiveAnnotators(kernel, work, PlatformKernel.PROPOSITION_ANNOTATOR_ROLE);
    Map<String, Draft> latest = latestPropDrafts(store, work, new LinkedHashSet<>(users));
    StringBuilder sb =
        new StringBuilder("PROPOSITION|")
            .append(work.id)
            .append('|')
            .append(work.dRev)
            .append('|')
            .append(work.gRev)
            .append('|')
            .append(binding.cRev)
            .append('|')
            .append(work.activePRev == null ? "" : work.activePRev)
            .append('|');
    for (String user : sorted(users)) {
      Draft draft = latest.get(user);
      sb.append(user)
          .append('=')
          .append(draft == null ? "-" : draft.id + "@" + draft.revision)
          .append(';');
    }
    return PropositionWorkspace.hash(sb.toString());
  }

  /** 关系正式比对报告口径的提交集合摘要（保存报告与 current 判定同口径）。 */
  public static String relationReportDigest(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    return relationSubmissionDigest(kernel, store, work);
  }

  private static String relationSubmissionDigest(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    Set<String> users = effectiveAnnotators(kernel, work, PlatformKernel.RELATION_ANNOTATOR_ROLE);
    Map<String, Draft> latest = latestRelationDrafts(store, work, new LinkedHashSet<>(users));
    StringBuilder sb =
        new StringBuilder("RELATION|")
            .append(work.id)
            .append('|')
            .append(work.dRev)
            .append('|')
            .append(work.gRev)
            .append('|')
            .append(work.activePRev == null ? "" : work.activePRev)
            .append('|');
    for (String user : sorted(users)) {
      Draft draft = latest.get(user);
      sb.append(user)
          .append('=')
          .append(draft == null ? "-" : draft.id + "@" + draft.revision)
          .append(';');
    }
    return PropositionWorkspace.hash(sb.toString());
  }

  // ---------- proposition helpers ----------

  private record ParsedPropElements(
      List<PropositionElement> elements, Map<String, Map<String, Object>> views) {}

  private record PropVersion(
      String userId,
      String draftId,
      long revision,
      String submissionId,
      List<PropositionElement> elements,
      Map<String, Map<String, Object>> views) {}

  private static Map<String, Draft> latestPropDrafts(
      PlatformStore store, WorkItem work, Set<String> users) {
    Map<String, Draft> out = new LinkedHashMap<>();
    for (String draftId : work.propositionSubmissionDrafts) {
      Draft d = store.draft(draftId);
      if (d == null
          || !d.submitted
          || !"PROPOSITION".equals(d.kind)
          || !work.id.equals(d.workId)
          || !users.contains(d.ownerId)) {
        continue;
      }
      out.put(d.ownerId, d);
    }
    return out;
  }

  private static ParsedPropElements parsePropositionElements(
      Draft draft, String userId, PropositionBinding binding) {
    String fieldPrefix = "submissions[" + userId + "]";
    String text = binding.text == null ? "" : binding.text;
    JsonNode root;
    try {
      root = JSON.readTree(draft.content == null ? "" : draft.content);
    } catch (Exception ex) {
      throw snapshotInvalid(
          fieldPrefix, draft.id, "提交内容不是合法 JSON", "JSON 对象含 elements[]");
    }
    if (root == null || !root.isObject()) {
      throw snapshotInvalid(fieldPrefix, draft.id, "提交内容须为 JSON 对象", "JSON 对象含 elements[]");
    }
    JsonNode elements = root.path("elements");
    if (!elements.isArray() || elements.isEmpty()) {
      throw snapshotInvalid(
          fieldPrefix + ".elements", draft.id, "elements 须为非空数组", "要素数组（至少 1 项）");
    }
    List<PropositionElement> out = new ArrayList<>();
    Map<String, Map<String, Object>> views = new LinkedHashMap<>();
    Set<String> ids = new HashSet<>();
    Set<Integer> displayNos = new HashSet<>();
    boolean hasProposition = false;
    for (int i = 0; i < elements.size(); i++) {
      JsonNode node = elements.get(i);
      String field = fieldPrefix + ".elements[" + i + "]";
      if (!node.isObject()) {
        throw snapshotInvalid(field, draft.id, "要素须为对象", "要素对象");
      }
      String elementId = textField(node, "elementId", field + ".elementId", draft.id);
      if (elementId.isBlank()) {
        throw snapshotInvalid(field + ".elementId", draft.id, "elementId 不能为空", "稳定要素 ID");
      }
      if (!ids.add(elementId)) {
        throw snapshotInvalid(field + ".elementId", draft.id, "同一版本内 elementId 不得重复", elementId);
      }
      int displayNo = intField(node, "displayNo", field + ".displayNo", draft.id);
      if (displayNo < 1) {
        throw snapshotInvalid(field + ".displayNo", draft.id, "displayNo 须 ≥ 1", "正整数");
      }
      if (!displayNos.add(displayNo)) {
        throw snapshotInvalid(
            field + ".displayNo",
            draft.id,
            "同一版本内 displayNo 不得重复：" + displayNo,
            "正整数且同版唯一");
      }
      int start16 = intField(node, "start16", field + ".start16", draft.id);
      int end16 = intField(node, "end16", field + ".end16", draft.id);
      if (start16 < 0 || end16 <= start16) {
        throw snapshotInvalid(
            field + ".start16",
            draft.id,
            "要素区间须满足 0 ≤ start16 < end16",
            "[start16, end16) UTF-16 半开区间");
      }
      if (end16 > text.length()) {
        throw snapshotInvalid(
            field + ".end16",
            draft.id,
            "end16 超出绑定原文长度 " + text.length(),
            "0 ≤ start16 < end16 ≤ " + text.length());
      }
      if (cutsSurrogate(text, start16)) {
        throw snapshotInvalid(
            field + ".start16", draft.id, "start16 不得截断 UTF-16 代理对", "合法 UTF-16 边界");
      }
      if (cutsSurrogate(text, end16)) {
        throw snapshotInvalid(
            field + ".end16", draft.id, "end16 不得截断 UTF-16 代理对", "合法 UTF-16 边界");
      }
      String typeCode = textField(node, "typeCode", field + ".typeCode", draft.id);
      if (!ALL_LABEL_CODES.contains(typeCode)) {
        throw snapshotInvalid(
            field + ".typeCode",
            draft.id,
            "未知的标签编码：" + typeCode,
            "15 个标签编码之一（非命题 6 类 / 命题 9 类）");
      }
      if (!binding.enabledLabelCodes.contains(typeCode)) {
        throw snapshotInvalid(
            field + ".typeCode",
            draft.id,
            "当前任务未启用的标签编码：" + typeCode,
            "当前任务启用的命题标签编码");
      }
      if (PROPOSITION_CODES.contains(typeCode)) {
        hasProposition = true;
      }
      String quoteHash = textField(node, "quoteHash", field + ".quoteHash", draft.id);
      if (quoteHash.isBlank()) {
        throw snapshotInvalid(
            field + ".quoteHash", draft.id, "quoteHash 不能为空", "原文区间的 SHA-256 十六进制哈希");
      }
      String expectedHash = PropositionWorkspace.hash(text.substring(start16, end16));
      if (!expectedHash.equals(quoteHash)) {
        throw snapshotInvalid(
            field + ".quoteHash",
            draft.id,
            "quoteHash 与原文区间 [start16, end16) 不匹配",
            "原文区间 SHA-256 十六进制哈希");
      }
      Set<String> flags = new LinkedHashSet<>();
      JsonNode flagsNode = node.get("flags");
      if (flagsNode != null && !flagsNode.isNull()) {
        if (!flagsNode.isArray()) {
          throw snapshotInvalid(field + ".flags", draft.id, "flags 须为字符串数组", "字符串数组");
        }
        for (JsonNode f : flagsNode) {
          if (!f.isTextual()) {
            throw snapshotInvalid(field + ".flags", draft.id, "flags 须为字符串数组", "字符串数组");
          }
          String flag = f.asText();
          if (!ALLOWED_FLAGS.contains(flag)) {
            throw snapshotInvalid(
                field + ".flags",
                draft.id,
                "未知 flags：" + flag,
                "OUT_OF_BOUNDARY_LABEL|UNLABELED_PENDING|BOUNDARY_TOO_LONG|BOUNDARY_TOO_SHORT|CROSS_PARAGRAPH");
          }
          if ("UNLABELED_PENDING".equals(flag)) {
            throw snapshotInvalid(
                field + ".flags",
                draft.id,
                "UNLABELED_PENDING（待补标签）草稿可存但不可提交",
                "补齐标签后再提交");
          }
          flags.add(flag);
        }
      }
      String reason = null;
      JsonNode reasonNode = node.get("reason");
      if (reasonNode != null && !reasonNode.isNull()) {
        if (!reasonNode.isTextual()) {
          throw snapshotInvalid(field + ".reason", draft.id, "reason 须为字符串", "字符串");
        }
        reason = reasonNode.asText();
      }
      List<String> sources = new ArrayList<>();
      Map<String, Object> sourceRefsView = null;
      JsonNode refs = node.get("sourceRefs");
      if (refs != null && !refs.isNull()) {
        if (!refs.isObject()) {
          throw snapshotInvalid(field + ".sourceRefs", draft.id, "sourceRefs 须为对象", "对象");
        }
        Map<String, Object> refsView = new LinkedHashMap<>();
        JsonNode fromElementIds = refs.get("fromElementIds");
        if (fromElementIds != null && !fromElementIds.isNull()) {
          if (!fromElementIds.isArray()) {
            throw snapshotInvalid(
                field + ".sourceRefs.fromElementIds",
                draft.id,
                "fromElementIds 须为字符串数组",
                "字符串数组");
          }
          List<String> idsView = new ArrayList<>();
          for (JsonNode idNode : fromElementIds) {
            if (!idNode.isTextual()) {
              throw snapshotInvalid(
                  field + ".sourceRefs.fromElementIds",
                  draft.id,
                  "fromElementIds 须为字符串数组",
                  "字符串数组");
            }
            idsView.add(idNode.asText());
          }
          refsView.put("fromElementIds", idsView);
        }
        JsonNode fromSubmissionIds = refs.get("fromSubmissionIds");
        if (fromSubmissionIds != null && !fromSubmissionIds.isNull()) {
          if (!fromSubmissionIds.isArray()) {
            throw snapshotInvalid(
                field + ".sourceRefs.fromSubmissionIds",
                draft.id,
                "fromSubmissionIds 须为字符串数组",
                "字符串数组");
          }
          List<String> submissionsView = new ArrayList<>();
          for (JsonNode sub : fromSubmissionIds) {
            if (!sub.isTextual()) {
              throw snapshotInvalid(
                  field + ".sourceRefs.fromSubmissionIds",
                  draft.id,
                  "fromSubmissionIds 须为字符串数组",
                  "字符串数组");
            }
            submissionsView.add(sub.asText());
            sources.add(sub.asText());
          }
          refsView.put("fromSubmissionIds", submissionsView);
        }
        sourceRefsView = refsView;
      }
      out.add(
          new PropositionElement(
              elementId, displayNo, start16, end16, typeCode, quoteHash, flags, sources));
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("elementId", elementId);
      view.put("displayNo", displayNo);
      view.put("start16", start16);
      view.put("end16", end16);
      view.put("typeCode", typeCode);
      view.put("quoteHash", quoteHash);
      view.put("flags", new ArrayList<>(flags));
      if (reason != null) {
        view.put("reason", reason);
      }
      if (sourceRefsView != null) {
        view.put("sourceRefs", sourceRefsView);
      }
      views.put(elementId, view);
    }
    if (!hasProposition) {
      throw snapshotInvalid(
          fieldPrefix + ".elements",
          draft.id,
          "提交快照至少须包含一个命题（P）要素",
          "至少一个命题要素（SF/GF/SM/SM-C/GM-L/GM-I/GM-U/GM-M/GM-O）");
    }
    return new ParsedPropElements(out, views);
  }

  private static boolean cutsSurrogate(String text, int offset) {
    return offset > 0
        && offset < text.length()
        && Character.isHighSurrogate(text.charAt(offset - 1))
        && Character.isLowSurrogate(text.charAt(offset));
  }

  private static String textField(JsonNode node, String name, String field, String draftId) {
    JsonNode value = node.get(name);
    if (value == null || !value.isTextual()) {
      throw snapshotInvalid(field, draftId, name + " 须为字符串", name);
    }
    return value.asText();
  }

  private static int intField(JsonNode node, String name, String field, String draftId) {
    JsonNode value = node.get(name);
    if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
      throw snapshotInvalid(field, draftId, name + " 须为 32 位整数", name);
    }
    return value.intValue();
  }

  private static ApiException snapshotInvalid(
      String field, String draftId, String reason, String expected) {
    return PropositionBridge.toApiException(
        new PropositionViolation(
            "VALIDATION_FAILED",
            PROPOSITION_SNAPSHOT_FAILED,
            List.of(new PropositionViolation.Detail(field, draftId, reason, expected))));
  }

  private static List<Map<String, Object>> matchesView(
      List<PropositionComparison.Match> matches,
      Map<String, Map<String, Object>> leftViews,
      Map<String, Map<String, Object>> rightViews) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (PropositionComparison.Match match : matches) {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("left", elementView(match.left(), leftViews));
      view.put("right", elementView(match.right(), rightViews));
      view.put("overlap", match.overlap());
      view.put("differences", match.differences());
      out.add(view);
    }
    return out;
  }

  private static List<Map<String, Object>> elementsView(
      List<PropositionElement> elements, Map<String, Map<String, Object>> views) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (PropositionElement element : elements) {
      out.add(elementView(element, views));
    }
    return out;
  }

  private static Map<String, Object> elementView(
      PropositionElement e, Map<String, Map<String, Object>> views) {
    Map<String, Object> view = views.get(e.elementId());
    if (view != null) {
      return new LinkedHashMap<>(view);
    }
    Map<String, Object> fallback = new LinkedHashMap<>();
    fallback.put("elementId", e.elementId());
    fallback.put("displayNo", e.displayNo());
    fallback.put("start16", e.start16());
    fallback.put("end16", e.end16());
    fallback.put("typeCode", e.typeCode());
    fallback.put("quoteHash", e.quoteHash());
    fallback.put("flags", new ArrayList<>(e.flags()));
    if (!e.sourceSubmissionIds().isEmpty()) {
      Map<String, Object> refs = new LinkedHashMap<>();
      refs.put("fromSubmissionIds", new ArrayList<>(e.sourceSubmissionIds()));
      fallback.put("sourceRefs", refs);
    }
    return fallback;
  }

  // ---------- relation helpers ----------

  private static final class RelRow {
    final StoredRelation stored;
    RelationValidator.Relation relation;
    String parseErrorReason;
    boolean parseError;
    RelationSignatures.Signature signature;

    RelRow(StoredRelation stored) {
      this.stored = stored;
    }

    RelationComparison.Signature comparisonSignature() {
      return signature == null
          ? null
          : new RelationComparison.Signature(signature.type(), signature.operands());
    }
  }

  private static final class RelVersion {
    final String userId;
    final String draftId;
    final long revision;
    final String submissionId;
    final List<RelRow> rows;
    String versionId;

    RelVersion(
        String userId, String draftId, long revision, String submissionId, List<RelRow> rows) {
      this.userId = userId;
      this.draftId = draftId;
      this.revision = revision;
      this.submissionId = submissionId;
      this.rows = rows;
    }
  }

  private static Map<String, Draft> latestRelationDrafts(
      PlatformStore store, WorkItem work, Set<String> users) {
    Map<String, Draft> out = new LinkedHashMap<>();
    for (String draftId : work.relationSubmissionDrafts) {
      Draft d = store.draft(draftId);
      if (d == null
          || !d.submitted
          || !"RELATION".equals(d.kind)
          || !work.id.equals(d.workId)
          || !users.contains(d.ownerId)
          || !Objects.equals(d.boundPRev, work.activePRev)) {
        continue;
      }
      out.put(d.ownerId, d);
    }
    return out;
  }

  private static RelVersion buildRelVersion(
      Draft draft,
      String userId,
      RelationValidator.Scope scope,
      List<RelationValidator.Proposition> propositions) {
    List<StoredRelation> ordered = new ArrayList<>(draft.relations);
    ordered.sort(
        Comparator.comparingInt((StoredRelation r) -> r.seq)
            .thenComparing(r -> r.relationId == null ? "" : r.relationId));
    List<RelRow> rows = new ArrayList<>();
    for (StoredRelation stored : ordered) {
      rows.add(new RelRow(stored));
    }

    // 逐个转换为校验关系；未知编码统一转为解析失败而不是未映射 500（issue #31 同口径）。
    boolean conversionFailed = false;
    for (RelRow row : rows) {
      try {
        row.relation = RelationBridge.toValidatorRelation(row.stored, scope);
      } catch (ApiException ex) {
        row.parseError = true;
        row.parseErrorReason =
            ex.details().isEmpty()
                ? ex.code() + " 关系结构无法解析"
                : ex.details().get(0).reason();
        conversionFailed = true;
      }
    }

    if (!conversionFailed) {
      List<RelationFinalizeCheck.Entry> entries = new ArrayList<>();
      for (RelRow row : rows) {
        entries.add(new RelationFinalizeCheck.Entry(row.relation, row.stored.expression));
      }
      RelationFinalizeCheck.Result check =
          RelationFinalizeCheck.check(
              scope, propositions, entries, RelationBridge.numbering(ordered));
      if (!check.passed()) {
        for (RelRow row : rows) {
          List<String> reasons = new ArrayList<>();
          for (RelationFinalizeCheck.Issue issue : check.issues()) {
            boolean idMatch =
                issue.relationId() != null
                    && Objects.equals(issue.relationId(), row.stored.relationId);
            boolean noMatch =
                issue.relationId() == null
                    && (issue.relationNo() == null || issue.relationNo() == row.stored.seq);
            if (idMatch || noMatch) {
              String reason =
                  issue.check().name().replace('_', '-')
                      + " "
                      + (issue.message() == null ? "关系结构校验失败" : issue.message());
              if (!reasons.contains(reason)) {
                reasons.add(reason);
              }
            }
          }
          if (!reasons.isEmpty()) {
            row.parseError = true;
            row.parseErrorReason = String.join("；", reasons);
          }
        }
        if (rows.stream().noneMatch(r -> r.parseError) && !check.issues().isEmpty()) {
          RelRow first = rows.isEmpty() ? null : rows.getFirst();
          if (first != null) {
            RelationFinalizeCheck.Issue issue = check.issues().getFirst();
            first.parseError = true;
            first.parseErrorReason =
                issue.check().name().replace('_', '-')
                    + " "
                    + (issue.message() == null ? "关系结构校验失败" : issue.message());
          } else {
            // 空关系集不会产生 issue；保守分支标记一个版本级失败。
            return new RelVersion(userId, draft.id, draft.revision, draft.submissionId, rows);
          }
        }
      } else {
        List<RelationValidator.Relation> relations = new ArrayList<>();
        for (RelRow row : rows) {
          relations.add(row.relation);
        }
        RelationValidator.Context context =
            new RelationValidator.Context(scope, propositions, relations);
        try {
          List<RelationSignatures.Signed> signed =
              RelationSignatures.sameVersion(List.of(context)).getFirst();
          Map<String, RelationSignatures.Signature> byId = new LinkedHashMap<>();
          for (RelationSignatures.Signed item : signed) {
            byId.put(item.original().id(), item.signature());
          }
          for (RelRow row : rows) {
            RelationSignatures.Signature signature = byId.get(row.stored.relationId);
            if (signature == null) {
              row.parseError = true;
              row.parseErrorReason = "关系结构未生成规范签名";
            } else {
              row.signature = signature;
            }
          }
        } catch (RelationSignatures.Incomparable ex) {
          RelRow target =
              ex.original() == null ? null : findRow(rows, ex.original().id());
          if (target != null) {
            target.parseError = true;
            target.parseErrorReason =
                ex.getMessage() == null ? "关系结构不可比较" : ex.getMessage();
          } else {
            for (RelRow row : rows) {
              if (!row.parseError) {
                row.parseError = true;
                row.parseErrorReason =
                    ex.getMessage() == null ? "关系结构不可比较" : ex.getMessage();
                break;
              }
            }
          }
        }
      }
    }
    return new RelVersion(userId, draft.id, draft.revision, draft.submissionId, rows);
  }

  private static RelRow findRow(List<RelRow> rows, String relationId) {
    for (RelRow row : rows) {
      if (Objects.equals(row.stored.relationId, relationId)) {
        return row;
      }
    }
    return null;
  }

  private static List<RelationComparison.ParsedRelation> parsedOf(RelVersion version) {
    List<RelationComparison.ParsedRelation> out = new ArrayList<>();
    for (RelRow row : version.rows) {
      out.add(
          new RelationComparison.ParsedRelation(
              row.stored.relationId,
              row.stored.expression,
              row.comparisonSignature(),
              null));
    }
    return out;
  }

  private static Map<String, Object> parsedView(RelationComparison.ParsedRelation relation) {
    if (relation == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("relationId", relation.relationId());
    view.put("expression", relation.expression());
    view.put("signature", signatureView(relation.signature()));
    return view;
  }

  private static Map<String, Object> signatureView(RelationComparison.Signature signature) {
    if (signature == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("type", signature.type());
    view.put("operands", signature.operands());
    return view;
  }

  // ---------- shared helpers ----------

  private static PropositionBinding requireBinding(PlatformKernel kernel, WorkItem work) {
    PropositionBinding binding = kernel.propositionBinding(work.id);
    if (binding == null) {
      throw kernel.rejectStage(
          work, "命题工作区已绑定（上游统一切割版与命题快照就绪）", "完成上游命题工作区初始化后再发起正式比对");
    }
    boolean consistent =
        Objects.equals(binding.workId, work.id)
            && Objects.equals(binding.taskId, work.taskId)
            && Objects.equals(binding.docId, work.docId)
            && Objects.equals(binding.dRev, work.dRev)
            && Objects.equals(binding.gRev, work.gRev);
    if (!consistent) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "docId",
                  work.id,
                  "命题绑定与工作项的 taskId/docId/dRev/gRev 不一致",
                  work.docId)));
    }
    return binding;
  }

  private static PropositionWorkspace.FrozenVersion requireActiveFrozenVersion(
      WorkItem work, PropositionBinding binding) {
    PropositionWorkspace.Prerequisites empty =
        new PropositionWorkspace.Prerequisites(
            0, 0, 0, null, "", List.of(), List.of(), Set.of(), false, true, 0.0, Set.of(), true);
    PropositionWorkspace workspace =
        PropositionBridge.workspace(binding, work.state, work.activePRev, empty, Clock.systemUTC());
    PropositionWorkspace.FrozenVersion frozen =
        workspace.findFrozenVersion(work.id, work.activePRev).orElse(null);
    boolean valid =
        frozen != null
            && "ACTIVE".equals(frozen.status())
            && Objects.equals(work.activePRev, frozen.pRev())
            && Objects.equals(work.dRev, frozen.dRev())
            && Objects.equals(work.gRev, frozen.gRev());
    if (!valid) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "pRev",
                  work.id,
                  "当前活跃 pRev 无对应 ACTIVE 冻结命题快照（或文书/指南版本不一致）",
                  work.activePRev)));
    }
    if (!Objects.equals(binding.cRev, frozen.cRev())) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "cRev",
                  work.id,
                  "命题绑定的统一切割版 cRev 与活跃冻结命题快照不一致",
                  frozen.cRev())));
    }
    return frozen;
  }

  private static Set<String> effectiveAnnotators(
      PlatformKernel kernel, WorkItem work, String role) {
    return kernel.effectiveAssigned(work, role);
  }

  private static List<String> sorted(Set<String> values) {
    TreeMap<String, String> sorted = new TreeMap<>();
    for (String value : values) {
      sorted.put(value, value);
    }
    return new ArrayList<>(sorted.values());
  }

  private static void requireVersions(
      PlatformKernel kernel, WorkItem work, List<String> users, Map<String, Draft> latest) {
    List<String> missing = new ArrayList<>();
    for (String user : users) {
      if (!latest.containsKey(user)) {
        missing.add(user);
      }
    }
    if (!missing.isEmpty()) {
      throw kernel.rejectStage(
          work,
          "全部有效标注员已提交（尚未提交：" + String.join("、", missing) + "）",
          "等待全部有效标注员提交后再发起正式比对");
    }
    if (users.size() < 2) {
      throw kernel.rejectStage(
          work,
          "至少 2 份有效提交快照（当前 " + users.size() + " 份）",
          "补齐本轮标注员并完成提交后再发起正式比对");
    }
    if (users.size() > 5) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "versions",
                  work.id,
                  "正式比对仅支持 2~5 份有效提交（当前 " + users.size() + " 份）",
                  "2~5")),
          "正式比对仅支持 2~5 份有效提交");
    }
  }
}
