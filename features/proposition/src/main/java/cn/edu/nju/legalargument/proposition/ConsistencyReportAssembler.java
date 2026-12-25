package cn.edu.nju.legalargument.proposition;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Assembles the persisted report envelope without changing the Q-05 calculation. */
public final class ConsistencyReportAssembler {
  public record Identity(String reportId, String standardSetId, String sRev,
      String answerId, String attemptId) {
    public Identity {
      requireId(reportId, "reportId");
      requireId(standardSetId, "standardSetId");
      requireId(sRev, "sRev");
      if (blank(answerId) && blank(attemptId)) {
        throw PropositionViolation.invalidOperand("answerId", "报告须绑定作答或尝试标识");
      }
    }
  }

  public record NotComparable(String dimension, String reason, int count) {
    public NotComparable {
      if (!"element".equals(dimension) && !"relation".equals(dimension)) {
        throw PropositionViolation.invalidOperand("dimension", "不可比项须属于要素或关系维度");
      }
      if (blank(reason) || count <= 0) {
        throw PropositionViolation.invalidOperand("notComparable", "不可比项须包含原因和正数计数");
      }
    }
  }

  public record ReportDimension(String dimension, int comparable, int consistent,
      BigDecimal score, int excluded) {}

  public record Report(String reportId, String standardSetId, String sRev, String answerId,
      String attemptId, String algorithmVersion, ConsistencyCalculator.Weights weights,
      List<ReportDimension> dimensions, BigDecimal overallRate, List<NotComparable> notComparable,
      String generatedAt, double alignmentScoreThreshold, int boundaryToleranceChars,
      List<String> countingGranularity) {
    public Report {
      dimensions = List.copyOf(dimensions);
      notComparable = List.copyOf(notComparable);
      countingGranularity = List.copyOf(countingGranularity);
    }
  }

  private final Clock clock;
  private final ConsistencyCalculator calculator = new ConsistencyCalculator();

  public ConsistencyReportAssembler(Clock clock) {
    this.clock = Objects.requireNonNull(clock);
  }

  /**
   * Inputs are the authoritative report identity, original counting units and upstream diagnostic
   * items already excluded from the denominators. Platform owns access and report persistence.
   */
  public Report assemble(Identity identity, ConsistencyCalculator.Counts element,
      ConsistencyCalculator.Counts relation, ConsistencyCalculator.Weights weights,
      PropositionComparison.Parameters parameters, List<NotComparable> notComparable) {
    Objects.requireNonNull(identity);
    Objects.requireNonNull(parameters);
    List<NotComparable> diagnostics = List.copyOf(notComparable);
    var calculation = calculator.calculate(element, relation, weights);
    List<ReportDimension> dimensions = calculation.dimensions().stream()
        .map(d -> new ReportDimension(d.dimension(), d.comparable(), d.consistent(), d.score(),
            excludedCount(d.dimension(), diagnostics)))
        .toList();
    return new Report(identity.reportId(), identity.standardSetId(), identity.sRev(),
        identity.answerId(), identity.attemptId(), calculation.algorithmVersion(),
        calculation.weights(), dimensions, calculation.overallRate(), diagnostics,
        Instant.now(clock).toString(), parameters.alignmentScoreThreshold(),
        parameters.boundaryToleranceChars(), List.of("element", "relation"));
  }

  /**
   * Count the mutually exclusive units from the existing comparison rules before assembling a
   * report. The caller supplies the element comparison made with the same parameters and only
   * comparable relation signatures normalized on the shared element alignment. Relations whose
   * dependencies cannot be aligned belong in notComparable, outside both relation lists.
   */
  public Report assembleFromComparisons(Identity identity, PropositionComparison.Result elements,
      List<RelationComparison.ParsedRelation> standardRelations,
      List<RelationComparison.ParsedRelation> answerRelations, ConsistencyCalculator.Weights weights,
      PropositionComparison.Parameters parameters, List<NotComparable> notComparable) {
    var relationDifferences = new RelationComparison().compare(standardRelations, answerRelations);
    return assembleFromDifferences(identity, elements, standardRelations.size(), relationDifferences,
        weights, parameters, notComparable);
  }

  Report assembleFromDifferences(Identity identity, PropositionComparison.Result elements,
      int standardRelationCount, List<RelationComparison.Difference> relationDifferences,
      ConsistencyCalculator.Weights weights, PropositionComparison.Parameters parameters,
      List<NotComparable> notComparable) {
    int comparableElements = elements.matches().size() + elements.unmatchedLeft().size()
        + elements.unmatchedRight().size();
    int consistentElements = (int) elements.matches().stream()
        .filter(match -> !match.differences().contains("LABEL_MISMATCH")
            && !match.differences().contains("BOUNDARY_MISMATCH"))
        .count();

    // Each non-exact pair or unmatched relation contributes one difference. Every remaining
    // standard relation was matched exactly once by the comparison.
    int differentStandardRelations = (int) relationDifferences.stream()
        .filter(difference -> difference.left() != null)
        .count();
    int consistentRelations = standardRelationCount - differentStandardRelations;
    int comparableRelations = consistentRelations + relationDifferences.size();

    return assemble(identity, new ConsistencyCalculator.Counts(comparableElements, consistentElements),
        new ConsistencyCalculator.Counts(comparableRelations, consistentRelations), weights,
        parameters, notComparable);
  }

  private static int excludedCount(String dimension, List<NotComparable> diagnostics) {
    int total = 0;
    for (NotComparable item : diagnostics) {
      if (dimension.equals(item.dimension())) {
        try {
          total = Math.addExact(total, item.count());
        } catch (ArithmeticException ex) {
          throw PropositionViolation.invalidOperand("notComparable", "不可比项总数超出计数范围");
        }
      }
    }
    return total;
  }

  private static void requireId(String value, String field) {
    if (blank(value)) {
      throw PropositionViolation.invalidOperand(field, "报告版本和对象标识不得为空");
    }
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
