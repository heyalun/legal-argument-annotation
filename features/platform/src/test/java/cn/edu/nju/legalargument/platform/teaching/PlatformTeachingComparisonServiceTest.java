package cn.edu.nju.legalargument.platform.teaching;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InMemoryTeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ComparisonParameters;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateReleaseRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateStandardSetRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ElementInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.QuestionInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.RelationInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SaveAnswerRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntryInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SubmitAttemptRequest;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.TeachingComparison;
import cn.edu.nju.legalargument.proposition.TeachingLearningSummary;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PlatformTeachingComparisonServiceTest {
  private static final String REASONING =
      "本案争议焦点为被告是否应支付报酬。原告提交欠条，被告尚欠劳务报酬一万元。";
  private static final Instant NOW = Instant.parse("2026-12-25T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

  private InMemoryTeachingPracticeFacade practice;
  private PlatformTeachingComparisonService service;

  @BeforeEach
  void setUp() {
    practice = new InMemoryTeachingPracticeFacade();
    service = new PlatformTeachingComparisonService(practice, CLOCK);
  }

  @Test
  void paramsDigestCoversAllMeteringParametersAndIgnoresDecimalScale() {
    ComparisonParameters defaults = ComparisonParameters.defaults();
    ComparisonParameters equivalent = new ComparisonParameters(
        new BigDecimal("0.6"), new BigDecimal("0.4"), 0.5, 2, List.of("element", "relation"));
    assertEquals(PlatformTeachingComparisonService.paramsDigest(defaults),
        PlatformTeachingComparisonService.paramsDigest(equivalent));
    String base = PlatformTeachingComparisonService.paramsDigest(defaults);
    assertTrue(base.matches("[0-9a-f]{64}"));

    assertNotEquals(base, PlatformTeachingComparisonService.paramsDigest(
        new ComparisonParameters(new BigDecimal("0.70"), new BigDecimal("0.30"), 0.5, 2,
            List.of("element", "relation"))));
    assertNotEquals(base, PlatformTeachingComparisonService.paramsDigest(
        new ComparisonParameters(new BigDecimal("0.60"), new BigDecimal("0.40"), 0.6, 2,
            List.of("element", "relation"))));
    assertNotEquals(base, PlatformTeachingComparisonService.paramsDigest(
        new ComparisonParameters(new BigDecimal("0.60"), new BigDecimal("0.40"), 0.5, 3,
            List.of("element", "relation"))));
    assertNotEquals(base, PlatformTeachingComparisonService.paramsDigest(
        new ComparisonParameters(new BigDecimal("0.60"), new BigDecimal("0.40"), 0.5, 2,
            List.of("element"))));
  }

  @Test
  void reusesImmutableReportForSameInputsAndCreatesNewVersionWhenParametersChange() {
    StandardSetRecord set = createStandard("set_v", true);
    PracticeReleaseRecord release = createRelease("rel_v", "set_v", "SINGLE", 1, null,
        List.of("s1"), ComparisonParameters.defaults());
    AttemptRecord attempt = submit("rel_v", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));

    TeachingComparison.Report first = service.generateReport(attempt, release, set,
        set.standards().getFirst(), release.comparisonParameters());
    TeachingComparison.Report same = service.generateReport(attempt, release, set,
        set.standards().getFirst(), release.comparisonParameters());
    assertEquals(first.overview().reportId(), same.overview().reportId());
    assertEquals(1, service.history(attempt, release, set, set.standards().getFirst())
        .reports().size());

    ComparisonParameters changed = new ComparisonParameters(
        new BigDecimal("0.70"), new BigDecimal("0.30"), 0.50, 2, List.of("element", "relation"));
    TeachingComparison.Report other = service.generateReport(attempt, release, set,
        set.standards().getFirst(), changed);
    assertNotEquals(first.overview().reportId(), other.overview().reportId());

    PlatformTeachingComparisonService.ReportHistory history =
        service.history(attempt, release, set, set.standards().getFirst());
    assertEquals(2, history.reports().size());
    assertEquals(PlatformTeachingComparisonService.paramsDigest(ComparisonParameters.defaults()),
        history.currentParamsDigest());
    assertTrue(history.reports().stream().anyMatch(r ->
        r.current() && r.report().overview().reportId().equals(first.overview().reportId())));
    assertTrue(history.reports().stream().anyMatch(r ->
        !r.current() && r.report().overview().reportId().equals(other.overview().reportId())));
    // 旧版本（非现行参数）仍可回读，且生成时间不进入 paramsDigest
    assertNotNullReportId(other.overview().reportId());
  }

  @Test
  void normalizesRelationsAndRecordsUnmatchedRelationAsExcluded() {
    StandardSetRecord set = createStandard("set_r", true);
    PracticeReleaseRecord release = createRelease("rel_r", "set_r", "SINGLE", 1, null,
        List.of("s1", "s2"), ComparisonParameters.defaults());

    // 作答缺 p_3，导致标准 S(p_2,p_3) 关系无法对齐 → 收入 excludedRelations
    AttemptRecord missing = submit("rel_r", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF"), List.of());
    TeachingComparison.Report excludedReport = service.generateReport(missing, release, set,
        set.standards().getFirst(), release.comparisonParameters());
    assertTrue(excludedReport.relationDifferences().isEmpty());
    assertEquals(1, excludedReport.excludedRelations().size());
    assertEquals(TeachingComparison.Side.STANDARD, excludedReport.excludedRelations().getFirst().side());
    assertTrue(excludedReport.excludedRelations().getFirst().unmatchedElementIds().contains("p_3"));

    // 作答方向相反的 S 关系参与比对并报告关系差异
    AttemptRecord reversed = submit("rel_r", "s2", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), List.of(
            new RelationInput("r_1", "S", 1, null, List.of(
                new PracticeOperand("SOURCE", "PROPOSITION", "p_3", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_2", 2)))));
    TeachingComparison.Report reversedReport = service.generateReport(reversed, release, set,
        set.standards().getFirst(), release.comparisonParameters());
    assertTrue(reversedReport.excludedRelations().isEmpty());
    assertFalse(reversedReport.relationDifferences().isEmpty());
    assertTrue(reversedReport.relationDifferences().stream().anyMatch(row ->
        row.difference() == TeachingComparison.RelationDifference.DIRECTION_REVERSED
            || row.difference() == TeachingComparison.RelationDifference.RELATION_TYPE_WRONG));

    // ELEMENTS_ONLY 只比较要素，不参与关系归一化
    PracticeReleaseRecord elementsOnly = createRelease("rel_eo", "set_r", "SINGLE", 1,
        "ELEMENTS_ONLY", List.of("s1"), ComparisonParameters.defaults());
    AttemptRecord elementsAttempt = submit("rel_eo", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), List.of());
    TeachingComparison.Report elementsReport = service.generateReport(elementsAttempt,
        elementsOnly, set, set.standards().getFirst(), elementsOnly.comparisonParameters());
    assertTrue(elementsReport.excludedRelations().isEmpty());
    assertTrue(elementsReport.relationDifferences().isEmpty());
    var relationDimension = elementsReport.overview().dimensions().stream()
        .filter(d -> d.dimension().equals("relation")).findFirst().orElseThrow();
    assertEquals(0, relationDimension.comparable());
  }

  @Test
  void recordsFailedReportWhenRelationStructureViolatesF6WithoutBlockingWrites() {
    StandardSetRecord set = createStandard("set_f", true);
    PracticeReleaseRecord release = createRelease("rel_f", "set_f", "SINGLE", 1, null,
        List.of("s1"), ComparisonParameters.defaults());
    List<RelationInput> invalid = List.of(
        new RelationInput("r_1", "S", 1, null, List.of(
            new PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
            new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))),
        new RelationInput("r_2", "S", 2, null, List.of(
            new PracticeOperand("SOURCE", "PROPOSITION", "p_1", 1),
            new PracticeOperand("TARGET", "PROPOSITION", "p_2", 2))),
        new RelationInput("r_3", "J", 3, null, List.of(
            new PracticeOperand("MEMBER", "RELATION", "r_1", 1),
            new PracticeOperand("MEMBER", "RELATION", "r_2", 2))));
    AttemptRecord attempt = submit("rel_f", "s1", List.of("IS", "SF", "SM"),
        List.of("SF", "SF", "SM"), invalid);

    assertThrows(PropositionViolation.class, () -> service.generateReport(attempt, release, set,
        set.standards().getFirst(), release.comparisonParameters()));
    PlatformTeachingComparisonService.ReportHistory history =
        service.history(attempt, release, set, set.standards().getFirst());
    assertEquals(PlatformTeachingComparisonService.ReportStatus.FAILED, history.currentStatus());
    assertTrue(history.reports().isEmpty());
  }

  @Test
  void summaryHonorsPendingAndFailedAttemptsUnderBestAndLatestPolicies() {
    StandardSetRecord set = createStandard("set_s", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();

    PracticeReleaseRecord bestRelease = createRelease("rel_best", "set_s", "MULTI_BEST", 2,
        null, List.of("s1", "s2"), defaults);
    AttemptRecord bestFirst = submit("rel_best", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    service.generateReport(bestFirst, bestRelease, set, set.standards().getFirst(), defaults);
    AttemptRecord bestSecond = openAndSubmitSecond("rel_best", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SF"), standardRelation("S"));
    service.markPending(bestSecond, bestRelease, set, set.standards().getFirst());

    TeachingLearningSummary.Summary pendingBest = service.learningSummary(bestRelease,
        set.standards().getFirst());
    assertEquals(2, pendingBest.assigned());
    assertEquals(1, pendingBest.submitted());
    assertEquals(1, pendingBest.reported());
    assertEquals(0, pendingBest.comparable());
    assertEquals(1, pendingBest.pendingComparison());
    assertEquals(0, pendingBest.submittedWithoutReport());
    assertEquals(1, pendingBest.reportedWithoutComparableResult());
    assertNull(pendingBest.averageConsistency());

    // 失败的第二遍不阻塞 MULTI_BEST，且不计为 pending
    service.generateReport(bestSecond, bestRelease, set, set.standards().getFirst(), defaults);
    PracticeReleaseRecord failedRelease = createRelease("rel_best_fail", "set_s", "MULTI_BEST", 2,
        null, List.of("s1", "s2"), defaults);
    AttemptRecord first = submit("rel_best_fail", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    service.generateReport(first, failedRelease, set, set.standards().getFirst(), defaults);
    AttemptRecord second = openAndSubmitSecond("rel_best_fail", "s1", List.of("IS", "SF", "SM"),
        List.of("SF", "SF", "SM"), List.of(
            new RelationInput("r_1", "S", 1, null, List.of(
                new PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))),
            new RelationInput("r_2", "S", 2, null, List.of(
                new PracticeOperand("SOURCE", "PROPOSITION", "p_1", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_2", 2))),
            new RelationInput("r_3", "J", 3, null, List.of(
                new PracticeOperand("MEMBER", "RELATION", "r_1", 1),
                new PracticeOperand("MEMBER", "RELATION", "r_2", 2)))));
    assertThrows(PropositionViolation.class, () -> service.generateReport(second, failedRelease,
        set, set.standards().getFirst(), defaults));
    TeachingLearningSummary.Summary afterFailure = service.learningSummary(failedRelease,
        set.standards().getFirst());
    assertEquals(1, afterFailure.submitted());
    assertEquals(1, afterFailure.reported());
    assertEquals(1, afterFailure.comparable());
    assertEquals(0, afterFailure.pendingComparison());
    assertEquals(0, afterFailure.submittedWithoutReport());
    assertEquals(0, afterFailure.reportedWithoutComparableResult());
    assertEquals(new BigDecimal("1.0000"), afterFailure.averageConsistency());

    // MULTI_LATEST 不回退到早先报告：最新一遍无成功报告/待比对 → 无可比一致率
    PracticeReleaseRecord latestRelease = createRelease("rel_latest", "set_s", "MULTI_LATEST", 2,
        null, List.of("s1"), defaults);
    AttemptRecord latestFirst = submit("rel_latest", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    service.generateReport(latestFirst, latestRelease, set, set.standards().getFirst(), defaults);
    AttemptRecord latestSecond = openAndSubmitSecond("rel_latest", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    service.markPending(latestSecond, latestRelease, set, set.standards().getFirst());
    TeachingLearningSummary.Summary latestPending = service.learningSummary(latestRelease,
        set.standards().getFirst());
    assertEquals(1, latestPending.submitted());
    assertEquals(0, latestPending.reported());
    assertEquals(0, latestPending.comparable());
    assertEquals(1, latestPending.pendingComparison());
    assertEquals(1, latestPending.submittedWithoutReport());
    assertNull(latestPending.averageConsistency());
    assertEquals(new BigDecimal("1.0000"), latestPending.submissionRate());
  }

  @Test
  void treatsMissingCurrentReportAsPendingInBothHistoryAndSummary() {
    StandardSetRecord set = createStandard("set_q", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease("rel_q", "set_q", "MULTI_BEST", 2, null,
        List.of("s1"), defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord first = submit("rel_q", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    service.generateReport(first, release, set, entry, defaults);
    AttemptRecord second = openAndSubmitSecond("rel_q", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));

    assertEquals(PlatformTeachingComparisonService.ReportStatus.PENDING,
        service.history(second, release, set, entry).currentStatus());
    TeachingLearningSummary.Summary summary = service.learningSummary(release, entry);
    assertEquals(1, summary.reported());
    assertEquals(0, summary.comparable());
    assertEquals(1, summary.pendingComparison());
    assertEquals(1, summary.reportedWithoutComparableResult());
    assertEquals(0, summary.submittedWithoutReport());
    assertNull(summary.averageConsistency());
  }

  @Test
  void ignoresHistoricalVersionWithDifferentParamsDigestInSummary() {
    StandardSetRecord set = createStandard("set_hist", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease("rel_hist", "set_hist", "SINGLE", 1, null,
        List.of("s1"), defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = submit("rel_hist", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    ComparisonParameters differentGranularity = new ComparisonParameters(
        defaults.elementWeight(), defaults.relationWeight(), defaults.alignmentScoreThreshold(),
        defaults.boundaryToleranceChars(), List.of("element"));
    TeachingComparison.Report historical = service.generateReport(attempt, release, set, entry,
        differentGranularity);

    PlatformTeachingComparisonService.ReportHistory history =
        service.history(attempt, release, set, entry);
    assertEquals(PlatformTeachingComparisonService.ReportStatus.PENDING, history.currentStatus());
    assertEquals(1, history.reports().size());
    assertFalse(history.reports().getFirst().current());
    assertEquals(historical.overview().reportId(),
        history.reports().getFirst().report().overview().reportId());

    TeachingLearningSummary.Summary summary = service.learningSummary(release, entry);
    assertEquals(0, summary.reported());
    assertEquals(0, summary.comparable());
    assertEquals(1, summary.pendingComparison());
    assertEquals(1, summary.submittedWithoutReport());
    assertNull(summary.averageConsistency());
    assertTrue(summary.relationDifferences().isEmpty());
  }

  @Test
  void preservesSingleSidedExtraRelationScoreAndDifferencesInSummary() {
    StandardSetRecord set = createStandard("set_norel", true, List.of());
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease("rel_norel", "set_norel", "SINGLE", 1, null,
        List.of("s1"), defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = submit("rel_norel", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), standardRelation("S"));
    TeachingComparison.Report report = service.generateReport(attempt, release, set, entry, defaults);
    assertEquals(0, report.overview().overallRate().compareTo(new BigDecimal("0.6000")));
    assertTrue(report.relationDifferences().stream().anyMatch(row ->
        row.difference() == TeachingComparison.RelationDifference.RELATION_EXTRA));

    TeachingLearningSummary.Summary summary = service.learningSummary(release, entry);
    assertEquals(1, summary.reported());
    assertEquals(1, summary.comparable());
    assertEquals(0, summary.pendingComparison());
    assertEquals(0, summary.averageConsistency().compareTo(new BigDecimal("0.6000")));
    assertTrue(summary.cohort().comparableDimensions().contains("relation"));
    assertEquals(1, summary.relationDifferences().size());
    assertEquals(TeachingComparison.RelationDifference.RELATION_EXTRA,
        summary.relationDifferences().getFirst().difference());
    assertEquals(1, summary.relationDifferences().getFirst().count());
    assertTrue(summary.elementDifferences().isEmpty());

    // 双方合法零关系：关系维度 N/A，但要素分数有效，按 FR-F13-15 保留 100.00%
    PracticeReleaseRecord emptyRelease = createRelease("rel_emptyrel", "set_norel", "SINGLE", 1,
        null, List.of("s1"), defaults);
    AttemptRecord emptyAttempt = submit("rel_emptyrel", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SM"), List.of());
    TeachingComparison.Report emptyReport =
        service.generateReport(emptyAttempt, emptyRelease, set, entry, defaults);
    assertEquals(0, emptyReport.overview().overallRate().compareTo(BigDecimal.ONE));
    TeachingLearningSummary.Summary emptySummary = service.learningSummary(emptyRelease, entry);
    assertEquals(1, emptySummary.reported());
    assertEquals(1, emptySummary.comparable());
    assertEquals(0, emptySummary.reportedWithoutComparableResult());
    assertEquals(0, emptySummary.averageConsistency().compareTo(BigDecimal.ONE));
    assertTrue(emptySummary.relationDifferences().isEmpty());
  }

  @Test
  void publishesFeedbackOnlyForCurrentReportAndRefusesUnpublishedOrInvalidNotes() {
    StandardSetRecord set = createStandard("set_fb", true);
    PracticeReleaseRecord release = createRelease("rel_fb", "set_fb", "SINGLE", 1, null,
        List.of("s1"), ComparisonParameters.defaults());
    AttemptRecord attempt = submit("rel_fb", "s1", List.of("IS", "SF", "SM"),
        List.of("IS", "SF", "SF"), standardRelation("S"));
    StandardEntry entry = set.standards().getFirst();
    assertTrue(service.publishedFeedback(attempt, release, set, entry).isEmpty());

    TeachingComparison.Report report = service.generateReport(attempt, release, set, entry,
        release.comparisonParameters());
    TeachingComparison.ElementRow diff = report.elements().stream()
        .filter(row -> !row.differences().isEmpty()).findFirst().orElseThrow();
    var annotation = new cn.edu.nju.legalargument.proposition.TeachingFeedback.Annotation(
        new TextInterval(0, 2),
        new cn.edu.nju.legalargument.proposition.TeachingFeedback.GuideCitation(
            "§1.1", new TextInterval(0, 2)),
        "kp_1", "复习要点", false);
    var explanations = service.publishFeedback(attempt, release, set, entry,
        new cn.edu.nju.legalargument.proposition.TeachingFeedback.GuideCopy("gRev-v1.2", REASONING),
        List.of(new cn.edu.nju.legalargument.proposition.TeachingFeedback.Note(diff, null, annotation)));
    assertEquals(1, explanations.size());
    assertEquals(1, service.publishedFeedback(attempt, release, set, entry).orElseThrow().size());
    assertEquals("本案", service.publishedFeedback(attempt, release, set, entry)
        .orElseThrow().getFirst().criterionText());

    // 无效目标不得发布，既有已发布反馈保持不变
    var bad = new cn.edu.nju.legalargument.proposition.TeachingFeedback.Annotation(
        new TextInterval(0, 2),
        new cn.edu.nju.legalargument.proposition.TeachingFeedback.GuideCitation(
            "§1.1", new TextInterval(0, 2)),
        "kp_1", "复习要点", false);
    var noDiffRow = report.elements().stream()
        .filter(row -> row.differences().isEmpty()).findFirst().orElseThrow();
    assertThrows(PropositionViolation.class, () -> service.publishFeedback(attempt, release, set,
        entry, new cn.edu.nju.legalargument.proposition.TeachingFeedback.GuideCopy(
            "gRev-v1.2", REASONING),
        List.of(new cn.edu.nju.legalargument.proposition.TeachingFeedback.Note(noDiffRow, null, bad))));
    assertEquals(1, service.publishedFeedback(attempt, release, set, entry).orElseThrow().size());
  }

  private static void assertNotNullReportId(String reportId) {
    assertTrue(reportId != null && reportId.startsWith("trpt_"));
  }

  private StandardSetRecord createStandard(String setId, boolean published) {
    return createStandard(setId, published, standardRelation("S"));
  }

  private StandardSetRecord createStandard(String setId, boolean published,
      List<RelationInput> relations) {
    var result = practice.createStandardSet(new CreateStandardSetRequest(
        setId, "CLASS_A", "标准集", "gRev-v1.2", published, "u_teacher", NOW,
        List.of(new StandardEntryInput("sRev_01", "q_1", REASONING,
            List.of(
                new ElementInput("p_1", 1, 0, 17, "IS", null, null),
                new ElementInput("p_2", 2, 17, 24, "SF", null, null),
                new ElementInput("p_3", 3, 24, 36, "SM", null, null)),
            relations))));
    assertTrue(result.ok(), result.message());
    return result.data();
  }

  private PracticeReleaseRecord createRelease(String releaseId, String setId, String policy,
      int maxAttempts, String scope, List<String> audience, ComparisonParameters parameters) {
    var result = practice.createRelease(new CreateReleaseRequest(
        releaseId, "CLASS_A", "练习", null, "gRev-v1.2", setId, "v1", policy, maxAttempts,
        scope == null ? "ELEMENTS_AND_RELATIONS" : scope, null, audience,
        List.of(new QuestionInput("q_1", "题目一", "doc_1", "dRev_1", "gRev-v1.2", "提示",
            new TextInterval(100, 100 + REASONING.length()), REASONING)),
        "u_teacher", NOW, parameters));
    assertTrue(result.ok(), result.message());
    return result.data();
  }

  private static List<RelationInput> standardRelation(String kind) {
    return List.of(new RelationInput("r_1", kind, 1, null, List.of(
        new PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
        new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))));
  }

  private static List<ElementInput> elements(List<String> types) {
    int[][] ranges = {{0, 17}, {17, 24}, {24, 36}};
    List<ElementInput> out = new java.util.ArrayList<>();
    for (int i = 0; i < types.size(); i++) {
      out.add(new ElementInput("p_" + (i + 1), i + 1, ranges[i][0], ranges[i][1],
          types.get(i), null, null));
    }
    return out;
  }

  private AttemptRecord submit(String releaseId, String studentId, List<String> standardTypes,
      List<String> answerTypes, List<RelationInput> relations) {
    var claim = practice.claimAssignment(releaseId, studentId, NOW);
    assertTrue(claim.ok(), claim.message());
    var open = practice.openOrGetDraftAttempt(claim.data().assignmentId(), studentId, NOW);
    assertTrue(open.ok(), open.message());
    return saveAndSubmit(open.data(), studentId, answerTypes, relations);
  }

  private AttemptRecord openAndSubmitSecond(String releaseId, String studentId,
      List<String> ignored, List<String> answerTypes, List<RelationInput> relations) {
    var assignment = practice.findAssignmentByReleaseAndStudent(releaseId, studentId).orElseThrow();
    var open = practice.openOrGetDraftAttempt(assignment.assignmentId(), studentId, NOW.plusSeconds(1));
    assertTrue(open.ok(), open.message());
    return saveAndSubmit(open.data(), studentId, answerTypes, relations);
  }

  private AttemptRecord saveAndSubmit(AttemptRecord draft, String studentId,
      List<String> answerTypes, List<RelationInput> relations) {
    var saved = practice.saveAnswer(new SaveAnswerRequest(draft.attemptId(), "q_1", studentId,
        draft.etag(), elements(answerTypes), relations, NOW.plusSeconds(1)));
    assertTrue(saved.ok(), saved.message());
    var submitted = practice.submitAttempt(new SubmitAttemptRequest(draft.attemptId(), studentId,
        saved.data().etag(), NOW.plusSeconds(2)));
    assertTrue(submitted.ok(), submitted.message());
    return submitted.data();
  }
}
