package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static cn.edu.nju.legalargument.proposition.TeachingLearningSummary.AttemptPolicy.*;
import static org.junit.jupiter.api.Assertions.*;

class TeachingLearningSummaryTest {
  private static final ConsistencyCalculator.Weights WEIGHTS = ConsistencyCalculator.Weights.defaults();
  private static final PropositionComparison.Parameters PARAMETERS = PropositionComparison.Parameters.defaults();
  private static final TeachingComparison.ReasoningBasis BASIS = new TeachingComparison.ReasoningBasis(
      "q1", "doc", "d1", "g1", new TextInterval(20, 40), "甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸");
  private final TeachingComparison comparison =
      new TeachingComparison(Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC));
  private final TeachingLearningSummary summary = new TeachingLearningSummary();

  @Test
  void selectsOneComparableReportPerLearnerAndKeepsAssignmentDenominators() {
    var cohort = cohort(Set.of("element"));
    var low = report("low", "s1", WEIGHTS, List.of("SM", "SM"), false);
    var high = report("high", "s1", WEIGHTS, List.of("SF", "SM"), false);
    var differentVersion = report("other-standard", "s2", WEIGHTS, List.of("SF", "SF"), false);
    var differentWeights = report("other-weights", "s1",
        new ConsistencyCalculator.Weights(BigDecimal.ONE, BigDecimal.ZERO), List.of("SF", "SF"), false);
    var otherDimensions = report("with-relation", "s1", WEIGHTS, List.of("SF", "SF"), true);
    var best = report("best", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var empty = report("empty", "s1", WEIGHTS, List.of(), false);

    var otherQuestion = reportForQuestion("other-question", "s1", WEIGHTS, List.of("SF", "SF"), false, "q2");

    var result = summary.summarize(cohort, MULTI_BEST, List.of(
        assignment("alice", low, high, differentVersion, differentWeights, otherDimensions, otherQuestion),
        assignment("bob", best), new TeachingLearningSummary.Assignment("carol", List.of(attempt("pending", 1))),
        assignment("dan", empty), new TeachingLearningSummary.Assignment("eva", List.of())));

    assertEquals(5, result.assigned());
    assertEquals(4, result.submitted());
    assertEquals(3, result.reported());
    assertEquals(2, result.comparable());
    assertEquals(1, result.submittedWithoutReport());
    assertEquals(1, result.reportedWithoutComparableResult());
    assertEquals(new BigDecimal("0.8000"), result.submissionRate());
    assertEquals(new BigDecimal("0.7500"), result.averageConsistency());
    assertFalse(result.smallSample());
    assertEquals(List.of(new TeachingLearningSummary.ElementDistribution(
        TeachingComparison.ElementDifference.TYPE_DIFF, "SF", "SM", 1)), result.elementDifferences());
    assertTrue(result.relationDifferences().isEmpty());
  }

  @Test
  void preservesRelationDifferenceDistributionAndZeroConsistency() {
    var report = report("relation", "s1", WEIGHTS, List.of("SM", "SM"), true);
    var result = summary.summarize(cohort(Set.of("element", "relation")), SINGLE,
        List.of(assignment("alice", report)));
    assertTrue(result.smallSample());
    assertEquals(new BigDecimal("0.0000"), result.averageConsistency());
    assertEquals(List.of(new TeachingLearningSummary.RelationDistribution(
        TeachingComparison.RelationDifference.RELATION_TYPE_WRONG, 1)), result.relationDifferences());
  }

  @Test
  void reportsUnavailableRatesAndRefusesDuplicateOrUnsubmittedEvidence() {
    var cohort = cohort(Set.of("element"));
    var result = summary.summarize(cohort, SINGLE, List.of());
    assertNull(result.submissionRate());
    assertNull(result.averageConsistency());
    assertThrows(PropositionViolation.class, () ->
        summary.summarize(cohort, SINGLE, List.of(assignment("alice"), assignment("alice"))));
    var report = report("r", "s1", WEIGHTS, List.of(), false);
    assertThrows(PropositionViolation.class, () ->
        new TeachingLearningSummary.Attempt("other-attempt", 1, List.of(report)));
    assertThrows(PropositionViolation.class, () -> new TeachingLearningSummary.Assignment(
        "alice", List.of(attempt("first", 1), attempt("second", 1))));
  }

  @Test
  void latestUsesTheLockedAttemptEvenWithLowerOrPendingScore() {
    var cohort = cohort(Set.of("element"));
    var high = report("previous", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var low = report("latest", "s1", WEIGHTS, List.of("SM", "SF"), false);
    var newer = new TeachingLearningSummary.Assignment("alice", List.of(
        attempt("latest", 2, low), attempt("previous", 1, high)));
    assertEquals(new BigDecimal("0.5000"), summary.summarize(cohort, MULTI_LATEST, List.of(newer)).averageConsistency());
    assertEquals(new BigDecimal("1.0000"), summary.summarize(cohort, MULTI_BEST, List.of(newer)).averageConsistency());
    assertThrows(PropositionViolation.class, () -> summary.summarize(cohort, SINGLE, List.of(newer)));

    var pending = new TeachingLearningSummary.Assignment("alice", List.of(
        attempt("previous", 1, high), new TeachingLearningSummary.Attempt("newest", 3, List.of(), true)));
    var result = summary.summarize(cohort, MULTI_LATEST, List.of(pending));
    assertEquals(1, result.submitted());
    assertEquals(0, result.reported());
    assertEquals(1, result.pendingComparison());
    assertEquals(1, result.submittedWithoutReport());
    assertNull(result.averageConsistency());
  }

  @Test
  void bestWaitsForPendingCandidatesWithoutChangingSubmissionCounts() {
    var cohort = cohort(Set.of("element"));
    var high = report("previous", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var low = report("other", "s1", WEIGHTS, List.of("SM", "SF"), false);
    var inProgress = new TeachingLearningSummary.Attempt("newest", 2, List.of(), true);
    var alice = new TeachingLearningSummary.Assignment("alice", List.of(inProgress, attempt("previous", 1, high)));
    var bob = assignment("bob", low);
    var result = summary.summarize(cohort, MULTI_BEST, List.of(alice, bob, assignment("not-claimed")));

    assertEquals(3, result.assigned());
    assertEquals(2, result.submitted());
    assertEquals(2, result.reported());
    assertEquals(1, result.comparable());
    assertEquals(1, result.pendingComparison());
    assertEquals(0, result.submittedWithoutReport());
    assertEquals(1, result.reportedWithoutComparableResult());
    assertEquals(new BigDecimal("0.6667"), result.submissionRate());
    assertEquals(new BigDecimal("0.5000"), result.averageConsistency());
    assertEquals(List.of(new TeachingLearningSummary.ElementDistribution(
        TeachingComparison.ElementDifference.TYPE_DIFF, "SF", "SM", 1)), result.elementDifferences());
  }

  @Test
  void failedReportsDoNotBlockBestAndRemainMissingWhenThereIsNoOtherReport() {
    var cohort = cohort(Set.of("element"));
    var high = report("previous", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var failed = new TeachingLearningSummary.Attempt("failed", 2, List.of(), false);
    var alice = new TeachingLearningSummary.Assignment("alice", List.of(attempt("previous", 1, high), failed));
    var bob = new TeachingLearningSummary.Assignment("bob", List.of(attempt("bob-failed", 1)));
    var best = summary.summarize(cohort, MULTI_BEST, List.of(alice, bob));
    assertEquals(2, best.submitted());
    assertEquals(1, best.submittedWithoutReport());
    assertEquals(0, best.pendingComparison());
    assertEquals(1, best.comparable());
    assertEquals(new BigDecimal("1.0000"), best.averageConsistency());

    var latest = summary.summarize(cohort, MULTI_LATEST, List.of(alice));
    assertEquals(1, latest.submittedWithoutReport());
    assertEquals(0, latest.pendingComparison());
    assertNull(latest.averageConsistency());
  }

  @Test
  void bestBreaksScoreTiesBySubmissionOrdinalEvenWhenReportsFinishOutOfOrder() {
    var cohort = cohort(Set.of("element"));
    var late = report("a-late", "s1", WEIGHTS, List.of("GM-L", "SF"), false);
    var early = report("z-early", "s1", WEIGHTS, List.of("SM", "SF"), false);
    early = withGeneratedAt(early, "2026-12-25T00:00:01Z");
    var alice = new TeachingLearningSummary.Assignment("alice", List.of(
        attempt("a-late", 2, late), attempt("z-early", 1, early)));
    var result = summary.summarize(cohort, MULTI_BEST, List.of(alice));
    assertEquals(new BigDecimal("0.5000"), result.averageConsistency());
    assertEquals(List.of(new TeachingLearningSummary.ElementDistribution(
        TeachingComparison.ElementDifference.TYPE_DIFF, "SF", "GM-L", 1)), result.elementDifferences());
  }

  @Test
  void keepsEffectiveElementScoreWhenRelationDimensionIsNotApplicable() {
    var cohort = cohort(Set.of("element", "relation"));
    var elementOnly = report("no-relations", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var result = summary.summarize(cohort, SINGLE, List.of(assignment("alice", elementOnly)));
    assertEquals(1, result.reported());
    assertEquals(1, result.comparable());
    assertEquals(0, result.reportedWithoutComparableResult());
    assertEquals(new BigDecimal("1.0000"), result.averageConsistency());
    assertTrue(result.relationDifferences().isEmpty());
  }

  @Test
  void bestComparesOnlyWithinTheSameApplicableDimensionGroup() {
    var cohort = cohort(Set.of("element", "relation"));
    var elementOnlyHigh = report("element-only", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var fullDimensionsLow = report("full-dims", "s1", WEIGHTS, List.of("SM", "SF"), true);
    var alice = assignment("alice", elementOnlyHigh, fullDimensionsLow);
    var result = summary.summarize(cohort, MULTI_BEST, List.of(alice));
    assertEquals(1, result.reported());
    assertEquals(1, result.comparable());
    assertEquals(0, result.averageConsistency().compareTo(fullDimensionsLow.overview().overallRate()));
    assertEquals(List.of(new TeachingLearningSummary.ElementDistribution(
        TeachingComparison.ElementDifference.TYPE_DIFF, "SF", "SM", 1)), result.elementDifferences());
  }

  @Test
  void latestKeepsLatestEffectiveReportAcrossApplicableDimensionGroups() {
    var cohort = cohort(Set.of("element", "relation"));
    var earlierFull = report("earlier-full", "s1", WEIGHTS, List.of("SM", "SF"), true);
    var laterElementOnly = report("later-element", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var alice = new TeachingLearningSummary.Assignment("alice", List.of(
        attempt("later-element", 2, laterElementOnly),
        attempt("earlier-full", 1, earlierFull)));
    var result = summary.summarize(cohort, MULTI_LATEST, List.of(alice));
    assertEquals(1, result.reported());
    assertEquals(1, result.comparable());
    assertEquals(0, result.averageConsistency().compareTo(BigDecimal.ONE));
    assertTrue(result.elementDifferences().isEmpty());
  }

  @Test
  void mixedApplicableDimensionsAverageEachEffectiveReportOverComparableDenominator() {
    var cohort = cohort(Set.of("element", "relation"));
    var fullLow = report("full", "s1", WEIGHTS, List.of("SM", "SF"), true);
    var elementOnly = report("element-only", "s1", WEIGHTS, List.of("SF", "SF"), false);
    var result = summary.summarize(cohort, SINGLE, List.of(
        assignment("alice", fullLow), assignment("bob", elementOnly)));
    assertEquals(2, result.reported());
    assertEquals(2, result.comparable());
    var expected = fullLow.overview().overallRate().add(elementOnly.overview().overallRate())
        .divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP);
    assertEquals(0, result.averageConsistency().compareTo(expected));
    assertEquals(List.of(new TeachingLearningSummary.ElementDistribution(
        TeachingComparison.ElementDifference.TYPE_DIFF, "SF", "SM", 1)), result.elementDifferences());
  }

  private static TeachingComparison.Report withGeneratedAt(TeachingComparison.Report report, String generatedAt) {
    var overview = report.overview();
    var regenerated = new ConsistencyReportAssembler.Report(overview.reportId(), overview.standardSetId(),
        overview.sRev(), overview.answerId(), overview.attemptId(), overview.algorithmVersion(), overview.weights(),
        overview.dimensions(), overview.overallRate(), overview.notComparable(), generatedAt,
        overview.alignmentScoreThreshold(), overview.boundaryToleranceChars(), overview.countingGranularity());
    return new TeachingComparison.Report(regenerated, report.questionId(), report.docId(), report.dRev(),
        report.gRev(), report.reasoningRange(), report.elements(), report.relationDifferences(), report.excludedRelations());
  }

  private static TeachingLearningSummary.Cohort cohort(Set<String> dimensions) {
    return new TeachingLearningSummary.Cohort("q1", "set", "s1", ConsistencyCalculator.ALGORITHM_VERSION,
        WEIGHTS, PARAMETERS.alignmentScoreThreshold(), PARAMETERS.boundaryToleranceChars(), dimensions);
  }

  private TeachingComparison.Report report(String id, String sRev, ConsistencyCalculator.Weights weights,
      List<String> types, boolean relations) {
    return reportForQuestion(id, sRev, weights, types, relations, "q1");
  }

  private TeachingComparison.Report reportForQuestion(String id, String sRev, ConsistencyCalculator.Weights weights,
      List<String> types, boolean relations, String questionId) {
    var basis = new TeachingComparison.ReasoningBasis(questionId, BASIS.docId(), BASIS.dRev(),
        BASIS.gRev(), BASIS.reasoningRange(), BASIS.reasoningText());
    var standard = new TeachingComparison.Snapshot(basis, types.isEmpty() ? List.of()
        : List.of(element("s1", 1, "SF"), element("s2", 2, "SF")));
    var answer = new TeachingComparison.Snapshot(basis, types.isEmpty() ? List.of()
        : List.of(element("a1", 1, types.get(0)), element("a2", 2, types.get(1))));
    return comparison.compare(new ConsistencyReportAssembler.Identity(id, "set", sRev, id, id),
        standard, answer, PARAMETERS, weights, ignored ->
            new TeachingComparison.AlignedRelations(
                relations ? List.of(relation("s", "S")) : List.of(),
                relations ? List.of(relation("a", "A")) : List.of(), List.of()));
  }

  private static PropositionElement element(String id, int no, String type) {
    int start = (no - 1) * 10;
    return new PropositionElement(id, no, start, start + 8, type, null, Set.of(), List.of());
  }

  private static RelationComparison.ParsedRelation relation(String id, String type) {
    return new RelationComparison.ParsedRelation(id, type + "(p1,p2)",
        new RelationComparison.Signature(type, List.of("Ps1", "Ps2")), null);
  }

  private static TeachingLearningSummary.Assignment assignment(String learner,
      TeachingComparison.Report... reports) {
    var attempts = java.util.stream.IntStream.range(0, reports.length)
        .mapToObj(i -> attempt(reports[i].overview().attemptId(), i + 1, reports[i])).toList();
    return new TeachingLearningSummary.Assignment(learner, attempts);
  }

  private static TeachingLearningSummary.Attempt attempt(String attemptId, int ordinal,
      TeachingComparison.Report... reports) {
    return new TeachingLearningSummary.Attempt(attemptId, ordinal, List.of(reports));
  }
}
