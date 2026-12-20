package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pairwise comparison of independent submissions on one document axis (FR-F5-01/02).
 * Matching maximizes total overlap weight, rather than greedily picking local pairs.
 */
public final class PropositionComparison {
  public record Parameters(double alignmentScoreThreshold, int boundaryToleranceChars,
      double unmatchedAlertRate) {
    public Parameters {
      if (!Double.isFinite(alignmentScoreThreshold) || alignmentScoreThreshold <= 0
          || alignmentScoreThreshold > 1 || boundaryToleranceChars < 0
          || !Double.isFinite(unmatchedAlertRate) || unmatchedAlertRate < 0 || unmatchedAlertRate > 1) {
        throw PropositionViolation.invalidOperand("alignmentParameters", "比对参数无效");
      }
    }

    public static Parameters defaults() {
      return new Parameters(0.50, 2, 0.30);
    }
  }

  public record Match(PropositionElement left, PropositionElement right, double overlap,
      List<String> differences) {
    public Match {
      differences = List.copyOf(differences);
    }
  }

  /** Pair-local keys anchored to the left/reference elements, with their reference display order. */
  public record RelationAlignment(Map<String, String> leftKeys, Map<String, String> rightKeys,
      Map<String, Integer> commonDisplayNos) {
    public RelationAlignment {
      leftKeys = Map.copyOf(leftKeys);
      rightKeys = Map.copyOf(rightKeys);
      commonDisplayNos = Map.copyOf(commonDisplayNos);
    }
  }

  public record Result(List<Match> matches, List<PropositionElement> unmatchedLeft,
      List<PropositionElement> unmatchedRight, double unmatchedRate,
      String warningCode, String message, boolean blocked) {
    public Result {
      matches = List.copyOf(matches);
      unmatchedLeft = List.copyOf(unmatchedLeft);
      unmatchedRight = List.copyOf(unmatchedRight);
    }

    /**
     * Project matched propositions into a shared relation key space. The caller must first verify
     * compatible document/scope versions; these keys are only valid for this comparison.
     * Unmatched elements and pairs where either member is a non-proposition have no relation key.
     */
    public RelationAlignment relationAlignment() {
      Map<String, String> leftKeys = new HashMap<>();
      Map<String, String> rightKeys = new HashMap<>();
      Map<String, Integer> displayNos = new HashMap<>();
      Set<String> leftIds = new HashSet<>();
      Set<String> rightIds = new HashSet<>();
      for (PropositionElement element : unmatchedLeft) {
        registerElementId(leftIds, element);
      }
      for (PropositionElement element : unmatchedRight) {
        registerElementId(rightIds, element);
      }
      for (Match match : matches) {
        PropositionElement left = match.left();
        PropositionElement right = match.right();
        registerElementId(leftIds, left);
        registerElementId(rightIds, right);
        if (isRelationEndpoint(left) && isRelationEndpoint(right)) {
          String key = left.elementId();
          leftKeys.put(left.elementId(), key);
          rightKeys.put(right.elementId(), key);
          displayNos.put(key, left.displayNo());
        }
      }
      return new RelationAlignment(leftKeys, rightKeys, displayNos);
    }
  }

  private static final Set<String> RELATION_ENDPOINT_TYPES = Set.of(
      "SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U", "GM-M", "GM-O");

  private static boolean isRelationEndpoint(PropositionElement element) {
    return element.typeCode() != null && RELATION_ENDPOINT_TYPES.contains(element.typeCode());
  }

  private static void registerElementId(Set<String> ids, PropositionElement element) {
    String id = element.elementId();
    if (id == null || id.isBlank() || !ids.add(id)) {
      throw PropositionViolation.invalidOperand("elementId", "同一比对版本的要素标识须非空且唯一");
    }
  }

  private static final Comparator<PropositionElement> ORDER =
      Comparator.comparingInt(PropositionElement::start16)
          .thenComparingInt(PropositionElement::end16).thenComparing(PropositionElement::elementId);

  public Result compare(List<PropositionElement> left, List<PropositionElement> right,
      List<TextInterval> cutUnits, Parameters parameters) {
    List<PropositionElement> a = left.stream().sorted(ORDER).toList();
    List<PropositionElement> b = right.stream().sorted(ORDER).toList();
    int n = Math.max(a.size(), b.size());
    double[][] weights = new double[n][n];
    for (int i = 0; i < a.size(); i++) {
      for (int j = 0; j < b.size(); j++) {
        double score = overlap(a.get(i), b.get(j));
        if (score >= parameters.alignmentScoreThreshold()) {
          weights[i][j] = score;
        }
      }
    }
    int[] assignment = maximumAssignment(weights);
    List<Match> matches = new ArrayList<>();
    List<PropositionElement> unmatchedLeft = new ArrayList<>();
    Set<Integer> matchedRight = new HashSet<>();
    for (int i = 0; i < a.size(); i++) {
      int j = assignment[i];
      if (j >= b.size() || weights[i][j] == 0) {
        unmatchedLeft.add(a.get(i));
      } else {
        PropositionElement x = a.get(i);
        PropositionElement y = b.get(j);
        matchedRight.add(j);
        List<String> differences = new ArrayList<>();
        if (!Objects.equals(x.typeCode(), y.typeCode())) {
          differences.add("LABEL_MISMATCH");
        }
        if (Math.abs((long) x.start16() - y.start16()) > parameters.boundaryToleranceChars()
            || Math.abs((long) x.end16() - y.end16()) > parameters.boundaryToleranceChars()) {
          differences.add("BOUNDARY_MISMATCH");
        }
        if (x.displayNo() != y.displayNo()
            || !coverage(x, cutUnits).equals(coverage(y, cutUnits))
            || x.flags().contains("CROSS_PARAGRAPH") != y.flags().contains("CROSS_PARAGRAPH")) {
          differences.add("ORDER_OR_OWNERSHIP_MISMATCH");
        }
        matches.add(new Match(x, y, weights[i][j], differences));
      }
    }
    List<PropositionElement> unmatchedRight = new ArrayList<>();
    for (int j = 0; j < b.size(); j++) {
      if (!matchedRight.contains(j)) {
        unmatchedRight.add(b.get(j));
      }
    }
    int total = a.size() + b.size();
    double rate = total == 0 ? 0.0
        : (double) (unmatchedLeft.size() + unmatchedRight.size()) / total;
    boolean warning = rate > parameters.unmatchedAlertRate();
    return new Result(matches, unmatchedLeft, unmatchedRight, rate,
        warning ? "UPSTREAM_CUT_TOO_LARGE" : null,
        warning ? "上游切割差异过大，建议先退回 F3 重新对齐再回到裁定" : null, false);
  }

  private static Set<Integer> coverage(PropositionElement e, List<TextInterval> cutUnits) {
    Set<Integer> result = new HashSet<>();
    for (int i = 0; i < cutUnits.size(); i++) {
      TextInterval unit = cutUnits.get(i);
      if (e.start16() < unit.end16() && e.end16() > unit.start16()) {
        result.add(i);
      }
    }
    return result;
  }

  private static double overlap(PropositionElement a, PropositionElement b) {
    if (a.start16() < 0 || b.start16() < 0 || a.start16() >= a.end16()
        || b.start16() >= b.end16()) {
      throw PropositionViolation.invalidOperand("elements", "要素区间必须合法");
    }
    long intersection = Math.max(0L, (long) Math.min(a.end16(), b.end16())
        - Math.max(a.start16(), b.start16()));
    long union = (long) Math.max(a.end16(), b.end16()) - Math.min(a.start16(), b.start16());
    return (double) intersection / union;
  }

  // Hungarian algorithm on a padded square matrix. Zero-weight assignments represent unmatched
  // elements. The fixed iteration order and sorted inputs make ties deterministic.
  static int[] maximumAssignment(double[][] weights) {
    int n = weights.length;
    double[] u = new double[n + 1];
    double[] v = new double[n + 1];
    int[] p = new int[n + 1];
    int[] way = new int[n + 1];
    for (int i = 1; i <= n; i++) {
      p[0] = i;
      double[] minimum = new double[n + 1];
      Arrays.fill(minimum, Double.POSITIVE_INFINITY);
      boolean[] used = new boolean[n + 1];
      int j0 = 0;
      do {
        used[j0] = true;
        int i0 = p[j0];
        double delta = Double.POSITIVE_INFINITY;
        int j1 = 0;
        for (int j = 1; j <= n; j++) {
          if (used[j]) {
            continue;
          }
          double cost = -weights[i0 - 1][j - 1] - u[i0] - v[j];
          if (cost < minimum[j]) {
            minimum[j] = cost;
            way[j] = j0;
          }
          if (minimum[j] < delta) {
            delta = minimum[j];
            j1 = j;
          }
        }
        for (int j = 0; j <= n; j++) {
          if (used[j]) {
            u[p[j]] += delta;
            v[j] -= delta;
          } else {
            minimum[j] -= delta;
          }
        }
        j0 = j1;
      } while (p[j0] != 0);
      do {
        int j1 = way[j0];
        p[j0] = p[j1];
        j0 = j1;
      } while (j0 != 0);
    }
    int[] result = new int[n];
    for (int j = 1; j <= n; j++) {
      result[p[j] - 1] = j - 1;
    }
    return result;
  }
}
