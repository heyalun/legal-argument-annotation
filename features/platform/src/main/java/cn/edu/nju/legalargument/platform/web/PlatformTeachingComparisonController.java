package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AnswerRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AssignmentRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeQuestion;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.ReportHistory;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.VersionedReport;
import cn.edu.nju.legalargument.proposition.ConsistencyCalculator;
import cn.edu.nju.legalargument.proposition.ConsistencyReportAssembler;
import cn.edu.nju.legalargument.proposition.RelationComparison;
import cn.edu.nju.legalargument.proposition.TeachingComparison;
import cn.edu.nju.legalargument.proposition.TeachingFeedback;
import cn.edu.nju.legalargument.proposition.TeachingLearningSummary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 教学侧 F12/F13 只读路由（issue #124）：比对报告历史、已发布差异讲解、班级学情。
 *
 * <p>全部 GET 只读零副作用：不生成报告、不写审计/回执/持久化，不泄露标准要素数、差异或报告 ID。
 * 门禁顺序：认证 401 → 对象链与归属可见性 404 → 提交锁定/标准公开/反馈已发布/教师身份 403。
 */
@RestController
@RequestMapping("/api/v1/teaching")
public class PlatformTeachingComparisonController {

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final TeachingPracticeFacade practice;
  private final PlatformTeachingComparisonService comparisons;

  public PlatformTeachingComparisonController(PlatformKernel kernel, PlatformStore store,
      TeachingPracticeFacade practice, PlatformTeachingComparisonService comparisons) {
    this.kernel = kernel;
    this.store = store;
    this.practice = practice;
    this.comparisons = comparisons;
  }

  @GetMapping("/attempts/{attemptId}/answers/{questionId}/comparison-reports")
  public ResponseEntity<?> comparisonReports(@PathVariable String attemptId,
      @PathVariable String questionId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Resolved resolved = resolve(actor, attemptId, questionId);
    ReportHistory history = comparisons.history(resolved.attempt(), resolved.release(),
        resolved.set(), resolved.entry());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("attemptId", resolved.attempt().attemptId());
    body.put("questionId", questionId);
    body.put("standardSetId", resolved.set().standardSetId());
    body.put("sRev", resolved.entry().sRev());
    body.put("currentParamsDigest", history.currentParamsDigest());
    body.put("status", history.currentStatus().name());
    List<Map<String, Object>> reports = new ArrayList<>();
    for (VersionedReport report : history.reports()) {
      reports.add(reportView(report));
    }
    body.put("reports", reports);
    body.put("total", reports.size());
    return kernel.jsonOk(body);
  }

  @GetMapping("/attempts/{attemptId}/answers/{questionId}/feedback")
  public ResponseEntity<?> feedback(@PathVariable String attemptId, @PathVariable String questionId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Resolved resolved = resolve(actor, attemptId, questionId);
    List<TeachingFeedback.Explanation> explanations = comparisons
        .publishedFeedback(resolved.attempt(), resolved.release(), resolved.set(), resolved.entry())
        .orElseThrow(() -> new ApiException(
            "SCOPE_DENIED",
            List.of(new ErrorResponse.Detail("feedback", questionId, "尚未发布差异讲解",
                "feedbackPublished=true")),
            "尚未发布差异讲解"));
    List<Map<String, Object>> rows = explanations.stream().map(this::explanationView).toList();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("explanations", rows);
    body.put("total", rows.size());
    return kernel.jsonOk(body);
  }

  @GetMapping("/releases/{releaseId}/questions/{questionId}/learning-summary")
  public ResponseEntity<?> learningSummary(@PathVariable String releaseId,
      @PathVariable String questionId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release kernelRelease = kernel.visibleTeachingRelease(actor, releaseId);
    PracticeReleaseRecord release = practice.findRelease(releaseId)
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    if (!Objects.equals(kernelRelease.classId(), release.classId())
        || store.classGroup(release.classId()) == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!isClassTeacher(actor, release.classId())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("operation", releaseId,
              "仅本班任课教师可查看班级学情", "TEACHER")),
          "仅本班任课教师可查看班级学情");
    }
    PracticeQuestion question =
        PlatformTeachingComparisonService.question(release, questionId);
    if (question == null || release.standardSetId() == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    StandardSetRecord set = practice.findStandardSet(release.standardSetId())
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    StandardEntry entry = PlatformTeachingComparisonService.entry(set, questionId);
    if (entry == null || !Objects.equals(set.classId(), release.classId())
        || !Objects.equals(entry.contentHash(), question.contentHash())) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!set.published()) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("standardSetId", set.standardSetId(),
              "标准标注尚未公开，暂不可查看班级学情", "published=true")),
          "标准标注尚未公开，暂不可查看班级学情");
    }
    TeachingLearningSummary.Summary result = comparisons.learningSummary(release, entry);
    return kernel.jsonOk(summaryView(result));
  }

  // ==================== 对象链解析与门禁 ====================

  private record Resolved(AttemptRecord attempt, AssignmentRecord assignment,
      PracticeReleaseRecord release, StandardSetRecord set, StandardEntry entry,
      PracticeQuestion question, AnswerRecord answer) {}

  private Resolved resolve(Actor actor, String attemptId, String questionId) {
    AttemptRecord attempt = practice.findAttempt(attemptId)
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    AssignmentRecord assignment = practice.findAssignment(attempt.assignmentId())
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    PracticeReleaseRecord release = practice.findRelease(attempt.releaseId())
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    if (!Objects.equals(assignment.releaseId(), attempt.releaseId())
        || !Objects.equals(assignment.studentId(), attempt.studentId())
        || !Objects.equals(assignment.classId(), release.classId())
        || !Objects.equals(attempt.classId(), release.classId())) {
      throw new ApiException("NOT_VISIBLE");
    }
    Release kernelRelease = kernel.visibleTeachingRelease(actor, attempt.releaseId());
    if (!Objects.equals(kernelRelease.classId(), release.classId())) {
      throw new ApiException("NOT_VISIBLE");
    }
    boolean owner = Objects.equals(attempt.studentId(), actor.id())
        && isActiveClassStudent(actor, release.classId(), attempt.classId());
    boolean teacher = isClassTeacher(actor, release.classId());
    if (!owner && !teacher) {
      throw new ApiException("NOT_VISIBLE");
    }
    // 对象链按 releaseId → assignmentId → attemptId → questionId → standardSetId/sRev 全部一致
    PracticeQuestion question =
        PlatformTeachingComparisonService.question(release, questionId);
    if (question == null || release.standardSetId() == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    StandardSetRecord set = practice.findStandardSet(release.standardSetId())
        .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    StandardEntry entry = PlatformTeachingComparisonService.entry(set, questionId);
    if (entry == null || !Objects.equals(set.classId(), release.classId())
        || !Objects.equals(entry.contentHash(), question.contentHash())) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!PlatformTeachingComparisonService.isSubmitted(attempt)) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("attemptId", attemptId,
              "作答尚未提交锁定，暂不可查看比对结果", "lockedAttempt=true")),
          "作答尚未提交锁定，暂不可查看比对结果");
    }
    AnswerRecord answer = attempt.answers().get(questionId);
    if (answer == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!set.published()) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("standardSetId", set.standardSetId(),
              "标准标注尚未公开，暂不可查看", "published=true")),
          "标准标注尚未公开，暂不可查看");
    }
    return new Resolved(attempt, assignment, release, set, entry, question, answer);
  }

  private boolean isClassTeacher(Actor actor, String classId) {
    ClassGroup group = store.classGroup(classId);
    return group != null
        && actor.hasRole(PlatformKernel.TEACHER_ROLE)
        && Objects.equals(group.teacherId(), actor.id());
  }

  private boolean isActiveClassStudent(Actor actor, String classId, String attemptClassId) {
    return Objects.equals(classId, attemptClassId)
        && actor.hasRole(PlatformKernel.STUDENT_ROLE)
        && Objects.equals(actor.classId(), classId)
        && store.isActiveClassMember(classId, actor.id());
  }

  // ==================== 响应视图 ====================

  private Map<String, Object> reportView(VersionedReport versioned) {
    TeachingComparison.Report report = versioned.report();
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("overview", overviewView(report.overview(), versioned.paramsDigest()));
    view.put("questionId", report.questionId());
    view.put("docId", report.docId());
    view.put("dRev", report.dRev());
    view.put("gRev", report.gRev());
    view.put("reasoningRange", rangeView(report.reasoningRange()));
    view.put("elements", report.elements().stream().map(this::elementRowView).toList());
    view.put("relationDifferences",
        report.relationDifferences().stream().map(this::relationRowView).toList());
    view.put("excludedRelations",
        report.excludedRelations().stream().map(this::excludedView).toList());
    view.put("paramsDigest", versioned.paramsDigest());
    view.put("current", versioned.current());
    return view;
  }

  private Map<String, Object> overviewView(ConsistencyReportAssembler.Report overview,
      String paramsDigest) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("reportId", overview.reportId());
    view.put("standardSetId", overview.standardSetId());
    view.put("sRev", overview.sRev());
    view.put("answerId", overview.answerId());
    view.put("attemptId", overview.attemptId());
    view.put("algorithmVersion", overview.algorithmVersion());
    view.put("weights", weightsView(overview.weights()));
    List<Map<String, Object>> dimensions = new ArrayList<>();
    for (ConsistencyReportAssembler.ReportDimension d : overview.dimensions()) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("dimension", d.dimension());
      row.put("comparable", d.comparable());
      row.put("consistent", d.consistent());
      row.put("score", d.score());
      row.put("excluded", d.excluded());
      dimensions.add(row);
    }
    view.put("dimensions", dimensions);
    view.put("overallRate", overview.overallRate());
    List<Map<String, Object>> notComparable = new ArrayList<>();
    for (ConsistencyReportAssembler.NotComparable row : overview.notComparable()) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("dimension", row.dimension());
      item.put("reason", row.reason());
      item.put("count", row.count());
      notComparable.add(item);
    }
    view.put("notComparable", notComparable);
    view.put("generatedAt", overview.generatedAt());
    view.put("alignmentScoreThreshold", overview.alignmentScoreThreshold());
    view.put("boundaryToleranceChars", overview.boundaryToleranceChars());
    view.put("countingGranularity", overview.countingGranularity());
    view.put("paramsDigest", paramsDigest);
    return view;
  }

  private Map<String, Object> elementRowView(TeachingComparison.ElementRow row) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("standard", elementValueView(row.standard()));
    view.put("answer", elementValueView(row.answer()));
    view.put("differences",
        row.differences().stream().map(TeachingComparison.ElementDifference::name).toList());
    return view;
  }

  private Map<String, Object> elementValueView(TeachingComparison.ElementValue value) {
    if (value == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("elementId", value.elementId());
    view.put("displayNo", value.displayNo());
    view.put("range", rangeView(value.range()));
    view.put("typeCode", value.typeCode());
    view.put("text", value.text());
    return view;
  }

  private Map<String, Object> relationRowView(TeachingComparison.RelationRow row) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("difference", row.difference().name());
    view.put("standard", relationValueView(row.standard()));
    view.put("answer", relationValueView(row.answer()));
    return view;
  }

  private Map<String, Object> relationValueView(RelationComparison.ParsedRelation relation) {
    if (relation == null) {
      return null;
    }
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("relationId", relation.relationId());
    view.put("expression", relation.expression());
    if (relation.signature() != null) {
      view.put("type", relation.signature().type());
      view.put("operands", relation.signature().operands());
    }
    return view;
  }

  private Map<String, Object> excludedView(TeachingComparison.ExcludedRelation row) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("side", row.side().name());
    view.put("relationId", row.relationId());
    view.put("expression", row.expression());
    view.put("reason", row.reason());
    view.put("unmatchedElementIds", row.unmatchedElementIds());
    view.put("excludedChildIds", row.excludedChildIds());
    return view;
  }

  private Map<String, Object> explanationView(TeachingFeedback.Explanation row) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("element", row.element() == null ? null : elementRowView(row.element()));
    view.put("relation", row.relation() == null ? null : relationRowView(row.relation()));
    view.put("criterionRange", rangeView(row.criterionRange()));
    view.put("criterionText", row.criterionText());
    view.put("guideLocator", row.guideLocator());
    view.put("guideQuote", row.guideQuote());
    view.put("knowledgePointId", row.knowledgePointId());
    view.put("suggestion", row.suggestion());
    view.put("disputed", row.disputed());
    return view;
  }

  private Map<String, Object> summaryView(TeachingLearningSummary.Summary summary) {
    Map<String, Object> view = new LinkedHashMap<>();
    TeachingLearningSummary.Cohort cohort = summary.cohort();
    Map<String, Object> cohortView = new LinkedHashMap<>();
    cohortView.put("questionId", cohort.questionId());
    cohortView.put("standardSetId", cohort.standardSetId());
    cohortView.put("sRev", cohort.sRev());
    cohortView.put("algorithmVersion", cohort.algorithmVersion());
    cohortView.put("weights", weightsView(cohort.weights()));
    cohortView.put("alignmentScoreThreshold", cohort.alignmentScoreThreshold());
    cohortView.put("boundaryToleranceChars", cohort.boundaryToleranceChars());
    cohortView.put("countingGranularity", List.of("element", "relation"));
    view.put("cohort", cohortView);
    view.put("attemptPolicy", summary.attemptPolicy().name());
    view.put("assigned", summary.assigned());
    view.put("submitted", summary.submitted());
    view.put("reported", summary.reported());
    view.put("comparable", summary.comparable());
    view.put("submittedWithoutReport", summary.submittedWithoutReport());
    view.put("reportedWithoutComparableResult", summary.reportedWithoutComparableResult());
    view.put("pendingComparison", summary.pendingComparison());
    view.put("submissionRate", summary.submissionRate());
    view.put("averageConsistency", summary.averageConsistency());
    view.put("smallSample", summary.smallSample());
    List<Map<String, Object>> elementDiffs = new ArrayList<>();
    for (TeachingLearningSummary.ElementDistribution row : summary.elementDifferences()) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("difference", row.difference().name());
      item.put("standardType", row.standardType());
      item.put("answerType", row.answerType());
      item.put("count", row.count());
      elementDiffs.add(item);
    }
    view.put("elementDifferences", elementDiffs);
    List<Map<String, Object>> relationDiffs = new ArrayList<>();
    for (TeachingLearningSummary.RelationDistribution row : summary.relationDifferences()) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("difference", row.difference().name());
      item.put("count", row.count());
      relationDiffs.add(item);
    }
    view.put("relationDifferences", relationDiffs);
    return view;
  }

  private static Map<String, Object> weightsView(ConsistencyCalculator.Weights weights) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("element", weights.element());
    view.put("relation", weights.relation());
    return view;
  }

  private static Map<String, Object> rangeView(TextInterval range) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("start16", range.start16());
    view.put("end16", range.end16());
    return view;
  }
}
