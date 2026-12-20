package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsistencyReportAssemblerTest {
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T00:00:00Z"),
      ZoneOffset.UTC);
  private final ConsistencyReportAssembler assembler = new ConsistencyReportAssembler(CLOCK);

  @Test
  void matchesContractSampleAndRecordsExcludedUnitsAndParameters() throws Exception {
    var sample = read("contracts/proposition/samples/consistency-report.sample.json");
    var identity = new ConsistencyReportAssembler.Identity(sample.path("reportId").asText(),
        sample.path("standardSetId").asText(), sample.path("sRev").asText(),
        sample.path("answerId").asText(), null);
    var diagnostics = new ArrayList<>(List.of(new ConsistencyReportAssembler.NotComparable(
        "relation", sample.path("notComparable").get(0).path("reason").asText(), 2)));
    var report = assembler.assemble(identity, counts(8, 6), counts(4, 2),
        ConsistencyCalculator.Weights.defaults(), new PropositionComparison.Parameters(0.65, 3, 0.30),
        diagnostics);
    diagnostics.clear();
    var json = new ObjectMapper().valueToTree(report);
    for (String field : List.of("reportId", "standardSetId", "sRev", "answerId",
        "algorithmVersion", "generatedAt", "notComparable")) {
      assertEquals(sample.path(field), json.path(field), field);
    }
    assertEquals(new BigDecimal("0.6500"), report.overallRate());
    assertEquals(0, report.dimensions().get(0).excluded());
    assertEquals(sample.path("dimensions").get(1).path("excluded").asInt(), report.dimensions().get(1).excluded());
    assertEquals(4, report.dimensions().get(1).comparable());
    assertEquals(0.65, report.alignmentScoreThreshold());
    assertEquals(3, report.boundaryToleranceChars());
    assertEquals(List.of("element", "relation"), report.countingGranularity());
    assertEquals(1, report.notComparable().size());
  }

  @Test
  void singleComparableDimensionRetainsZeroConfiguredWeightAndAllExcludedReasons() {
    var identity = new ConsistencyReportAssembler.Identity("r", "set", "s", null, "attempt");
    var weights = new ConsistencyCalculator.Weights(BigDecimal.ZERO, BigDecimal.ONE);
    var report = assembler.assemble(identity, counts(8, 6), counts(0, 0), weights,
        PropositionComparison.Parameters.defaults(), List.of(
            new ConsistencyReportAssembler.NotComparable("relation", "上游未对齐", 2),
            new ConsistencyReportAssembler.NotComparable("relation", "无法投影", 1)));
    assertEquals("attempt", report.attemptId());
    assertEquals(new BigDecimal("0.7500"), report.overallRate());
    assertEquals(weights, report.weights());
    assertNull(report.dimensions().get(1).score());
    assertEquals(3, report.dimensions().get(1).excluded());
    assertEquals(2, report.notComparable().size());
  }

  @Test
  void noComparableDataStaysNullAndInvalidDiagnosticsAreRejected() {
    var identity = new ConsistencyReportAssembler.Identity("r", "set", "s", "answer", null);
    var report = assembler.assemble(identity, counts(0, 0), counts(0, 0),
        ConsistencyCalculator.Weights.defaults(), PropositionComparison.Parameters.defaults(),
        List.of());
    var json = new ObjectMapper().valueToTree(report);
    assertTrue(json.has("overallRate") && json.path("overallRate").isNull());
    assertTrue(report.dimensions().stream().allMatch(d -> d.score() == null));
    assertEquals(List.of(), report.notComparable());
    assertEquals("INVALID_OPERAND", assertThrows(PropositionViolation.class,
        () -> new ConsistencyReportAssembler.NotComparable("relation", "无原因", 0)).code());
    assertEquals("INVALID_OPERAND", assertThrows(PropositionViolation.class,
        () -> new ConsistencyReportAssembler.Identity("r", "set", "s", null, null)).code());
  }

  @Test
  void countsRealComparisonUnitsOnceAndKeepsUnalignedRelationsOutsideDenominator() {
    var parameters = PropositionComparison.Parameters.defaults();
    var elementResult = new PropositionComparison().compare(
        List.of(element("s1", 1, 0, 10, "SF"), element("s2", 2, 20, 30, "SF"),
            element("s3", 3, 40, 45, "SF")),
        List.of(element("a1", 9, 0, 10, "SF"), element("a2", 2, 23, 31, "SM"),
            element("a3", 3, 50, 55, "SF")),
        List.of(), parameters);
    assertTrue(elementResult.matches().get(0).differences().contains("ORDER_OR_OWNERSHIP_MISMATCH"));
    assertTrue(elementResult.matches().get(1).differences().containsAll(
        List.of("LABEL_MISMATCH", "BOUNDARY_MISMATCH")));

    var standard = List.of(relation("sr1", "S", "x", "y"),
        relation("sr2", "S", "a", "b"), relation("sr3", "S", "c", "d"));
    var answer = List.of(relation("ar1", "S", "x", "y"),
        relation("ar2", "A", "a", "b"), relation("ar3", "S", "e", "f"));
    var identity = new ConsistencyReportAssembler.Identity("r", "set", "s", "answer", null);
    var report = assembler.assembleFromComparisons(identity, elementResult, standard, answer,
        ConsistencyCalculator.Weights.defaults(), parameters, List.of(
            new ConsistencyReportAssembler.NotComparable("relation", "依赖未对齐命题", 2)));

    assertEquals(new ConsistencyReportAssembler.ReportDimension(
        "element", 4, 1, new BigDecimal("0.2500"), 0), report.dimensions().get(0));
    assertEquals(new ConsistencyReportAssembler.ReportDimension(
        "relation", 4, 1, new BigDecimal("0.2500"), 2), report.dimensions().get(1));
    assertEquals(new BigDecimal("0.2500"), report.overallRate());
  }

  @Test
  void comparisonReportPreservesSingleDimensionAndRejectsUnparsedRelations() {
    var parameters = PropositionComparison.Parameters.defaults();
    var elements = List.of(element("p1", 1, 0, 10, "SF"));
    var elementResult = new PropositionComparison().compare(
        elements, elements, List.of(), parameters);
    var identity = new ConsistencyReportAssembler.Identity("r", "set", "s", "answer", null);
    var weights = new ConsistencyCalculator.Weights(BigDecimal.ZERO, BigDecimal.ONE);
    var report = assembler.assembleFromComparisons(identity, elementResult, List.of(), List.of(),
        weights, parameters, List.of(
            new ConsistencyReportAssembler.NotComparable("relation", "依赖未对齐命题", 2)));
    assertEquals(new BigDecimal("1.0000"), report.overallRate());
    assertEquals(weights, report.weights());
    assertNull(report.dimensions().get(1).score());
    assertEquals(2, report.dimensions().get(1).excluded());

    var invalid = new RelationComparison.ParsedRelation("bad", "S(", null, "表达式无法解析");
    assertThrows(PropositionViolation.class, () -> assembler.assembleFromComparisons(
        identity, elementResult, List.of(invalid), List.of(), weights, parameters, List.of()));
  }

  private static PropositionElement element(String id, int displayNo, int start, int end, String type) {
    return new PropositionElement(id, displayNo, start, end, type, "", Set.of(), List.of());
  }

  private static RelationComparison.ParsedRelation relation(String id, String type, String... operands) {
    return new RelationComparison.ParsedRelation(id, type + "(" + String.join(",", operands) + ")",
        new RelationComparison.Signature(type, List.of(operands)), null);
  }

  private static ConsistencyCalculator.Counts counts(int comparable, int consistent) {
    return new ConsistencyCalculator.Counts(comparable, consistent);
  }
}
