package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TeachingLearningSummaryTest {
  private static final ConsistencyCalculator.Weights WEIGHTS = ConsistencyCalculator.Weights.defaults();
  private static final PropositionComparison.Parameters PARAMETERS = PropositionComparison.Parameters.defaults();
  private static final TeachingComparison.ReasoningBasis BASIS = new TeachingComparison.ReasoningBasis(
      "doc", "d1", "g1", new TextInterval(20, 40), "甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸");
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

    var result = summary.summarize(cohort, List.of(
        assignment("alice", low, high, differentVersion, differentWeights, otherDimensions),
        assignment("bob", best), assignment("carol"), assignment("dan", empty),
        new TeachingLearningSummary.Assignment("eva", false, List.of())));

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
    var result = summary.summarize(cohort(Set.of("element", "relation")), List.of(assignment("alice", report)));
    assertTrue(result.smallSample());
    assertEquals(new BigDecimal("0.0000"), result.averageConsistency());
    assertEquals(List.of(new TeachingLearningSummary.RelationDistribution(
        TeachingComparison.RelationDifference.RELATION_TYPE_WRONG, 1)), result.relationDifferences());
  }

  @Test
  void reportsUnavailableRatesAndRefusesDuplicateOrUnsubmittedEvidence() {
    var cohort = cohort(Set.of("element"));
    var result = summary.summarize(cohort, List.of());
    assertNull(result.submissionRate());
    assertNull(result.averageConsistency());
    assertThrows(PropositionViolation.class, () ->
        summary.summarize(cohort, List.of(assignment("alice"), assignment("alice"))));
    var report = report("r", "s1", WEIGHTS, List.of(), false);
    assertThrows(PropositionViolation.class, () ->
        new TeachingLearningSummary.Assignment("alice", false, List.of(report)));
  }

  private static TeachingLearningSummary.Cohort cohort(Set<String> dimensions) {
    return new TeachingLearningSummary.Cohort("set", "s1", ConsistencyCalculator.ALGORITHM_VERSION,
        WEIGHTS, PARAMETERS.alignmentScoreThreshold(), PARAMETERS.boundaryToleranceChars(), dimensions);
  }

  private TeachingComparison.Report report(String id, String sRev, ConsistencyCalculator.Weights weights,
      List<String> types, boolean relations) {
    var standard = new TeachingComparison.Snapshot(BASIS, types.isEmpty() ? List.of()
        : List.of(element("s1", 1, "SF"), element("s2", 2, "SF")));
    var answer = new TeachingComparison.Snapshot(BASIS, types.isEmpty() ? List.of()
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
    return new TeachingLearningSummary.Assignment(learner, true, List.of(reports));
  }
}
