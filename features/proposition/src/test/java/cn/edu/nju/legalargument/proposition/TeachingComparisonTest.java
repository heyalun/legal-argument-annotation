package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

import static cn.edu.nju.legalargument.proposition.TeachingComparison.ElementDifference.*;
import static cn.edu.nju.legalargument.proposition.TeachingComparison.RelationDifference.*;
import static org.junit.jupiter.api.Assertions.*;

class TeachingComparisonTest {
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC);
  private static final String REASONING = "𠮷" + "事实成立。依据如下。".repeat(6);
  private static final TeachingComparison.ReasoningBasis BASIS = new TeachingComparison.ReasoningBasis(
      "q1", "doc", "d1", "g1", new TextInterval(100, 100 + REASONING.length()), REASONING);
  private static final ConsistencyReportAssembler.Identity IDENTITY =
      new ConsistencyReportAssembler.Identity("report", "set", "s1", "answer", "attempt");
  private final TeachingComparison comparison = new TeachingComparison(CLOCK);

  @Test
  void keepsComparisonUnitsAndTeachingDifferencesConsistentWithSharedRules() {
    var standard = new TeachingComparison.Snapshot(BASIS, List.of(
        element("s1", 1, 0, 10, "SF"), element("s2", 2, 20, 31, "SF"),
        element("s3", 3, 40, 45, "SF")));
    var answer = new TeachingComparison.Snapshot(BASIS, List.of(
        element("a3", 3, 52, 58, "SF"), element("a1", 7, 0, 10, "SF"),
        element("a2", 2, 23, 32, "SM")));
    var excluded = new TeachingComparison.ExcludedRelation(TeachingComparison.Side.STANDARD,
        "unmatched", "S(J, p3)", "上游未对齐", List.of("s3"), List.of("J"));
    var aligned = new TeachingComparison.AlignedRelations(
        List.of(relation("exact", "S", "1", "2"), relation("type", "S", "3", "4"),
            relation("direction", "S", "5", "6"), relation("missing", "S", "7", "8")),
        List.of(relation("matching", "S", "1", "2"), relation("wrongType", "A", "3", "4"),
            relation("reversed", "S", "6", "5"), relation("extra", "S", "9", "10")),
        List.of(excluded));
    var weights = new ConsistencyCalculator.Weights(new BigDecimal("0.70"), new BigDecimal("0.30"));
    var parameters = PropositionComparison.Parameters.defaults();

    var report = comparison.compare(IDENTITY, standard, answer, parameters, weights, alignment -> {
      assertEquals(Map.of("s1", "s1", "s2", "s2"), alignment.leftKeys());
      assertEquals(Map.of("a1", "s1", "a2", "s2"), alignment.rightKeys());
      return aligned;
    });
    assertEquals(report, comparison.compare(IDENTITY, standard, answer, parameters, weights,
        ignored -> aligned));
    assertEquals(List.of(List.of(), List.of(TYPE_DIFF, BOUNDARY_DIFF),
        List.of(MISSING_ELEMENT), List.of(EXTRA_ELEMENT)),
        report.elements().stream().map(TeachingComparison.ElementRow::differences).toList());
    assertEquals(REASONING.substring(20, 31), report.elements().get(1).standard().text());
    assertEquals(new TextInterval(23, 32), report.elements().get(1).answer().range());
    assertEquals(Set.of(RELATION_TYPE_WRONG, DIRECTION_REVERSED, RELATION_MISSING, RELATION_EXTRA),
        Set.copyOf(report.relationDifferences().stream().map(TeachingComparison.RelationRow::difference).toList()));
    assertEquals(List.of(excluded), report.excludedRelations());
    assertEquals(new ConsistencyReportAssembler.ReportDimension(
        "element", 4, 1, new BigDecimal("0.2500"), 0), report.overview().dimensions().get(0));
    assertEquals(new ConsistencyReportAssembler.ReportDimension(
        "relation", 5, 1, new BigDecimal("0.2000"), 1), report.overview().dimensions().get(1));
    assertEquals(new BigDecimal("0.2350"), report.overview().overallRate());
    assertEquals(weights, report.overview().weights());
    assertEquals("g1", report.gRev());
    assertEquals("q1", report.questionId());
    assertEquals(BASIS.reasoningRange(), report.reasoningRange());
  }

  @Test
  void preservesDefaultWeightsAndAnEmptyRelationDimension() {
    var snapshot = new TeachingComparison.Snapshot(BASIS, List.of(element("s", 1, 0, 10, "SF")));
    var report = comparison.compare(IDENTITY, snapshot, snapshot,
        PropositionComparison.Parameters.defaults(), ConsistencyCalculator.Weights.defaults(),
        ignored -> new TeachingComparison.AlignedRelations(List.of(), List.of(), List.of()));

    assertEquals(new BigDecimal("1.0000"), report.overview().overallRate());
    assertNull(report.overview().dimensions().get(1).score());
    assertEquals(ConsistencyCalculator.Weights.defaults(), report.overview().weights());
  }

  @Test
  void rejectsDifferentVersionOrReasoningCoordinatesBeforeProjection() {
    var old = new TeachingComparison.Snapshot(BASIS, List.of());
    var shifted = new TeachingComparison.Snapshot(new TeachingComparison.ReasoningBasis(
        "q1", "doc", "d1", "g1", new TextInterval(101, 101 + REASONING.length()), REASONING), List.of());
    AtomicBoolean attempted = new AtomicBoolean();
    var error = assertThrows(PropositionViolation.class, () -> comparison.compare(
        IDENTITY, old, shifted, PropositionComparison.Parameters.defaults(),
        ConsistencyCalculator.Weights.defaults(), ignored -> {
          attempted.set(true);
          return new TeachingComparison.AlignedRelations(List.of(), List.of(), List.of());
        }));
    assertEquals("BASE_CHANGED", error.code());
    assertFalse(attempted.get());

    var otherQuestion = new TeachingComparison.Snapshot(new TeachingComparison.ReasoningBasis(
        "q2", "doc", "d1", "g1", BASIS.reasoningRange(), REASONING), List.of());
    assertEquals("BASE_CHANGED", assertThrows(PropositionViolation.class, () -> comparison.compare(
        IDENTITY, old, otherQuestion, PropositionComparison.Parameters.defaults(),
        ConsistencyCalculator.Weights.defaults(), ignored -> { throw new AssertionError("unexpected projection"); }))
        .code());
  }

  @Test
  void rejectsInvalidCoordinatesAndDuplicateOrDoubleCountedIdentities() {
    assertThrows(PropositionViolation.class, () -> new TeachingComparison.Snapshot(BASIS,
        List.of(element("split", 1, 1, 10, "SF"))));
    assertThrows(PropositionViolation.class, () -> new TeachingComparison.Snapshot(BASIS,
        List.of(element("same", 1, 0, 10, "SF"), element("same", 2, 12, 15, "SF"))));
    var duplicate = new TeachingComparison.ExcludedRelation(TeachingComparison.Side.STANDARD,
        "id", "S(p1,p2)", "上游未对齐", List.of("p1"), List.of());
    assertThrows(PropositionViolation.class, () -> new TeachingComparison.AlignedRelations(
        List.of(relation("id", "S", "a", "b")), List.of(), List.of(duplicate)));
  }

  private static PropositionElement element(String id, int no, int start, int end, String type) {
    return new PropositionElement(id, no, start, end, type, null, Set.of(), List.of());
  }

  private static RelationComparison.ParsedRelation relation(String id, String type, String from, String to) {
    return new RelationComparison.ParsedRelation(id, type + "(" + from + "," + to + ")",
        new RelationComparison.Signature(type, List.of(from, to)), null);
  }
}
