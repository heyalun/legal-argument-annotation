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
import java.util.TreeSet;

/** FR-F13-10/11/15 aggregates authorized F12 reports without producing teacher evaluations. */
public final class TeachingLearningSummary {
  public enum AttemptPolicy { SINGLE, MULTI_BEST, MULTI_LATEST }

  /** One calculation cohort for a question in a release. */
  public record Cohort(String questionId, String standardSetId, String sRev, String algorithmVersion,
      ConsistencyCalculator.Weights weights, double alignmentScoreThreshold, int boundaryToleranceChars,
      Set<String> comparableDimensions) {
    public Cohort {
      if (blank(questionId) || blank(standardSetId) || blank(sRev) || blank(algorithmVersion)) {
        throw PropositionViolation.invalidOperand("cohort", "须指定题目、标准集、标准版和算法版本");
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

  /** A locked submission and whether its report for the requested cohort is queued or running. */
  public record Attempt(String attemptId, int ordinal, List<TeachingComparison.Report> reports,
      boolean reportInProgress) {
    public Attempt(String attemptId, int ordinal, List<TeachingComparison.Report> reports) {
      this(attemptId, ordinal, reports, false);
    }

    public Attempt {
      if (blank(attemptId) || ordinal < 1) {
        throw PropositionViolation.invalidOperand("attempt", "已提交作答须有真实尝试标识和次序");
      }
      reports = List.copyOf(reports);
      if (reports.stream().anyMatch(report -> !attemptId.equals(report.overview().attemptId()))) {
        throw PropositionViolation.invalidOperand("attemptId", "报告须属于该次已提交作答");
      }
    }
  }

  /** One assignment per learner in the fixed release audience. Omit drafts from submissions. */
  public record Assignment(String learnerId, List<Attempt> submissions) {
    public Assignment {
      if (blank(learnerId)) {
        throw PropositionViolation.invalidOperand("assignments", "布置须标记学习者");
      }
      submissions = List.copyOf(submissions);
      Set<String> attempts = new HashSet<>();
      Set<Integer> ordinals = new HashSet<>();
      for (Attempt attempt : submissions) {
        if (!attempts.add(attempt.attemptId()) || !ordinals.add(attempt.ordinal())) {
          throw PropositionViolation.invalidOperand("attempts", "同一布置的作答标识和次序须唯一");
        }
      }
    }
  }

  public record ElementDistribution(TeachingComparison.ElementDifference difference,
      String standardType, String answerType, int count) {}

  public record RelationDistribution(TeachingComparison.RelationDifference difference, int count) {}

  /** The pending count can overlap the two counts for submissions without an effective report. */
  public record Summary(Cohort cohort, AttemptPolicy attemptPolicy, int assigned, int submitted, int reported, int comparable,
      int submittedWithoutReport, int reportedWithoutComparableResult, BigDecimal submissionRate,
      BigDecimal averageConsistency, boolean smallSample, List<ElementDistribution> elementDifferences,
      List<RelationDistribution> relationDifferences, int pendingComparison) {
    public Summary {
      elementDifferences = List.copyOf(elementDifferences);
      relationDifferences = List.copyOf(relationDifferences);
    }
  }

  private record ElementKey(TeachingComparison.ElementDifference code, String standard, String answer) {}

  private record AttemptReport(int ordinal, TeachingComparison.Report report) {}

  private static final Comparator<TeachingComparison.Report> LAST_REPORT = Comparator
      .comparing((TeachingComparison.Report report) -> Instant.parse(report.overview().generatedAt()))
      .thenComparing(report -> report.overview().reportId());
  private static final Comparator<AttemptReport> LATEST_SUBMISSION = Comparator
      .comparingInt(AttemptReport::ordinal)
      .thenComparing(AttemptReport::report, LAST_REPORT);
  private static final Comparator<AttemptReport> BEST_REPORT = Comparator
      .comparing((AttemptReport candidate) -> candidate.report().overview().overallRate())
      .thenComparing(LATEST_SUBMISSION);

  public Summary summarize(Cohort cohort, AttemptPolicy policy, List<Assignment> assignments) {
    Objects.requireNonNull(policy);
    Set<String> learners = new HashSet<>();
    List<TeachingComparison.Report> selected = new ArrayList<>();
    int submitted = 0;
    int reported = 0;
    int pendingComparison = 0;
    for (Assignment assignment : assignments) {
      if (!learners.add(assignment.learnerId())) {
        throw PropositionViolation.invalidOperand("assignments", "同一次布置中学习者不得重复");
      }
      if (assignment.submissions().isEmpty()) {
        continue;
      }
      submitted++;
      List<Attempt> attempts = eligibleAttempts(assignment.submissions(), policy);
      var candidates = attempts.stream().flatMap(attempt -> attempt.reports().stream()
          .filter(report -> sameConfiguration(cohort, report))
          .map(report -> new AttemptReport(attempt.ordinal(), report))).toList();
      if (!candidates.isEmpty()) {
        reported++;
      }
      if (attempts.stream().anyMatch(Attempt::reportInProgress)) {
        pendingComparison++;
        continue;
      }
      // Compare repeated attempts only within the same applicable dimensions and calculation cohort.
      // A dimension with zero comparable units is N/A (e.g. both sides have no relations); the
      // report is still effective via Q-05 weight renormalisation as long as some dimension is
      // comparable and none exceeds the cohort's enabled dimensions.
      var effective = candidates.stream()
          .filter(candidate -> isEffectiveReport(cohort, candidate.report()))
          .toList();
      if (!effective.isEmpty()) {
        if (policy == AttemptPolicy.MULTI_BEST) {
          Comparator<Set<String>> dimensionsOrder =
              Comparator.comparing((Set<String> dims) -> dims.equals(cohort.comparableDimensions()))
                  .thenComparingInt(Set::size)
                  .thenComparing(TeachingLearningSummary::dimensionKey);
          Set<String> selectedDimensions = effective.stream()
              .map(candidate -> comparableDimensions(candidate.report().overview()))
              .max(dimensionsOrder)
              .orElseThrow();
          effective.stream()
              .filter(candidate -> comparableDimensions(candidate.report().overview())
                  .equals(selectedDimensions))
              .max(BEST_REPORT)
              .map(AttemptReport::report)
              .ifPresent(selected::add);
        } else {
          effective.stream()
              .max(LATEST_SUBMISSION)
              .map(AttemptReport::report)
              .ifPresent(selected::add);
        }
      }
    }
    var rates = selected.stream().map(report -> report.overview().overallRate())
        .reduce(BigDecimal.ZERO, BigDecimal::add);
    return new Summary(cohort, policy, learners.size(), submitted, reported, selected.size(),
        submitted - reported, reported - selected.size(), divide(BigDecimal.valueOf(submitted), learners.size()),
        divide(rates, selected.size()), learners.size() < 5, elementDistribution(selected),
        relationDistribution(selected), pendingComparison);
  }

  private static List<Attempt> eligibleAttempts(List<Attempt> submissions, AttemptPolicy policy) {
    return switch (policy) {
      case SINGLE -> {
        if (submissions.size() != 1) {
          throw PropositionViolation.invalidOperand("attempts", "单次策略只能使用一份可靠提交");
        }
        yield submissions;
      }
      case MULTI_BEST -> submissions;
      // Select the submission before looking at its reports so a pending latest attempt
      // does not silently fall back to a report from a previous attempt.
      case MULTI_LATEST -> List.of(submissions.stream().max(Comparator.comparingInt(Attempt::ordinal)).orElseThrow());
    };
  }

  private static boolean sameConfiguration(Cohort cohort, TeachingComparison.Report comparison) {
    var report = comparison.overview();
    return cohort.questionId().equals(comparison.questionId())
        && cohort.standardSetId().equals(report.standardSetId()) && cohort.sRev().equals(report.sRev())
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

  private static boolean isEffectiveReport(Cohort cohort, TeachingComparison.Report report) {
    if (report.overview().overallRate() == null) {
      return false;
    }
    Set<String> actual = comparableDimensions(report.overview());
    return !actual.isEmpty() && cohort.comparableDimensions().containsAll(actual);
  }

  private static String dimensionKey(Set<String> dimensions) {
    return String.join(",", new TreeSet<>(dimensions));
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
