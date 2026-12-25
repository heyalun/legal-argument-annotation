package cn.edu.nju.legalargument.proposition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** FR-F13-10/11/15 aggregates authorized F12 reports without producing teacher evaluations. */
public final class TeachingLearningSummary {
  /** One calculation cohort for a question in a release. */
  public record Cohort(String standardSetId, String sRev, String algorithmVersion,
      ConsistencyCalculator.Weights weights, double alignmentScoreThreshold, int boundaryToleranceChars,
      Set<String> comparableDimensions) {
    public Cohort {
      if (blank(standardSetId) || blank(sRev) || blank(algorithmVersion)) {
        throw PropositionViolation.invalidOperand("cohort", "须指定标准集、标准版和算法版本");
      }
      Objects.requireNonNull(weights);
      // Reuse comparison-parameter validation. The alert threshold does not enter the counts.
      new PropositionComparison.Parameters(alignmentScoreThreshold, boundaryToleranceChars, 0);
      comparableDimensions = Set.copyOf(comparableDimensions);
      if (!Set.of("element", "relation").containsAll(comparableDimensions)) {
        throw PropositionViolation.invalidOperand("comparableDimensions", "可比维度须属于要素或关系");
      }
    }
  }

  /** The authorized teaching store supplies one assignment per assigned learner in this release. */
  public record Assignment(String learnerId, boolean submitted, List<TeachingComparison.Report> reports) {
    public Assignment {
      reports = List.copyOf(reports);
      if (blank(learnerId) || (!submitted && !reports.isEmpty())) {
        throw PropositionViolation.invalidOperand("assignments", "布置须标记学习者，未提交不能有比对报告");
      }
    }
  }

  public record ElementDistribution(TeachingComparison.ElementDifference difference,
      String standardType, String answerType, int count) {}

  public record RelationDistribution(TeachingComparison.RelationDifference difference, int count) {}

  public record Summary(Cohort cohort, int assigned, int submitted, int reported, int comparable,
      int submittedWithoutReport, int reportedWithoutComparableResult, BigDecimal submissionRate,
      BigDecimal averageConsistency, boolean smallSample, List<ElementDistribution> elementDifferences,
      List<RelationDistribution> relationDifferences) {
    public Summary {
      elementDifferences = List.copyOf(elementDifferences);
      relationDifferences = List.copyOf(relationDifferences);
    }
  }

  private record ElementKey(TeachingComparison.ElementDifference code, String standard, String answer) {}

  private static final Comparator<TeachingComparison.Report> BEST_REPORT = Comparator
      .comparing((TeachingComparison.Report report) -> report.overview().overallRate())
      .thenComparing(report -> Instant.parse(report.overview().generatedAt()))
      .thenComparing(report -> report.overview().reportId());

  public Summary summarize(Cohort cohort, List<Assignment> assignments) {
    Set<String> learners = new HashSet<>();
    List<TeachingComparison.Report> selected = new ArrayList<>();
    int submitted = 0;
    int reported = 0;
    for (Assignment assignment : assignments) {
      if (!learners.add(assignment.learnerId())) {
        throw PropositionViolation.invalidOperand("assignments", "同一次布置中学习者不得重复");
      }
      if (!assignment.submitted()) {
        continue;
      }
      submitted++;
      var reports = assignment.reports().stream()
          .filter(report -> sameConfiguration(cohort, report.overview())).toList();
      if (!reports.isEmpty()) {
        reported++;
      }
      // Compare repeated attempts only within the same applicable dimensions and calculation cohort.
      reports.stream().filter(report -> report.overview().overallRate() != null
              && comparableDimensions(report.overview()).equals(cohort.comparableDimensions()))
          .max(BEST_REPORT)
          .ifPresent(selected::add);
    }
    var rates = selected.stream().map(report -> report.overview().overallRate())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Summary(cohort, learners.size(), submitted, reported, selected.size(),
        submitted - reported, reported - selected.size(), divide(BigDecimal.valueOf(submitted), learners.size()),
        divide(rates, selected.size()), learners.size() < 5, elementDistribution(selected),
        relationDistribution(selected));
  }

  private static boolean sameConfiguration(Cohort cohort, ConsistencyReportAssembler.Report report) {
    return cohort.standardSetId().equals(report.standardSetId()) && cohort.sRev().equals(report.sRev())
        && cohort.algorithmVersion().equals(report.algorithmVersion())
        && cohort.weights().element().compareTo(report.weights().element()) == 0
        && cohort.weights().relation().compareTo(report.weights().relation()) == 0
        && Double.compare(cohort.alignmentScoreThreshold(), report.alignmentScoreThreshold()) == 0
        && cohort.boundaryToleranceChars() == report.boundaryToleranceChars();
  }

  private static Set<String> comparableDimensions(ConsistencyReportAssembler.Report report) {
    Set<String> dimensions = new HashSet<>();
    for (var dimension : report.dimensions()) {
      if (dimension.comparable() > 0) {
        dimensions.add(dimension.dimension());
      }
    }
    return dimensions;
  }

  private static List<ElementDistribution> elementDistribution(List<TeachingComparison.Report> selected) {
    Map<ElementKey, Integer> counts = new LinkedHashMap<>();
    for (var report : selected) {
      for (var row : report.elements()) {
        String standard = row.standard() == null ? null : row.standard().typeCode();
        String answer = row.answer() == null ? null : row.answer().typeCode();
        for (var code : row.differences()) {
          counts.merge(new ElementKey(code, standard, answer), 1, Integer::sum);
        }
      }
    }
    Comparator<String> typeOrder = Comparator.nullsFirst(Comparator.naturalOrder());
    return counts.entrySet().stream().map(entry -> new ElementDistribution(entry.getKey().code(),
            entry.getKey().standard(), entry.getKey().answer(), entry.getValue()))
        .sorted(Comparator.comparingInt(ElementDistribution::count).reversed()
            .thenComparing(ElementDistribution::difference)
            .thenComparing(ElementDistribution::standardType, typeOrder)
            .thenComparing(ElementDistribution::answerType, typeOrder))
        .toList();
  }

  private static List<RelationDistribution> relationDistribution(List<TeachingComparison.Report> selected) {
    Map<TeachingComparison.RelationDifference, Integer> counts =
        new EnumMap<>(TeachingComparison.RelationDifference.class);
    for (var report : selected) {
      for (var row : report.relationDifferences()) {
        counts.merge(row.difference(), 1, Integer::sum);
      }
    }
    return counts.entrySet().stream().map(entry -> new RelationDistribution(entry.getKey(), entry.getValue()))
        .toList();
  }

  private static BigDecimal divide(BigDecimal value, int count) {
    return count == 0 ? null : value.divide(BigDecimal.valueOf(count), 4, RoundingMode.HALF_UP);
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
