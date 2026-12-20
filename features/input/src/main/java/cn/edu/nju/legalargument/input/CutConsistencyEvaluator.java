package cn.edu.nju.legalargument.input;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 切割一致性计算与门禁判定器（来源：{@code contracts/input/cut-consistency.json} v1.2）。
 *
 * <p>对齐设计 V5.0 §7.1 / §7.2.2 / §10.4.2 与平台 v1.2 P-06：
 * <ul>
 *   <li>在 ±tolerance 代码单元内做有序一对一匹配（DP O(a×b)：最大匹配数 → 最小总偏移 → 按位置）；
 *   <li>放行依据以 SRS 差异率 {@code d / m <= threshold} 为准；指南双人一致率 {@code 2×匹配/(a+b) > 0.80} 仅作人工核对证据；
 *   <li>多份且中位分母 {@code m == 0} 直接判定 {@code FAIL_ALIGNING}，且不计入 P-06 争议升级有效轮次；
 *   <li>正式升级「颗粒度争议」（FR-F3-10）须满足：至少 2 轮独立有效且 {@code m > 0} 的超阈值报告 + 已尝试重切。
 * </ul>
 */
public final class CutConsistencyEvaluator {

  public static final int DEFAULT_TOLERANCE_CHARS = 2;
  public static final double DEFAULT_DIFF_THRESHOLD = 0.10;
  public static final double GUIDE_CONSISTENCY_THRESHOLD = 0.80;
  /** 对齐 {@code contracts/input/cut-consistency.json} 与 {@code contracts/platform/states.json} T04 的统一 m=0 文案。 */
  public static final String ZERO_DENOMINATOR_NOTE = "中位分母为 0，自动校验不通过，须先完成切割";

  private CutConsistencyEvaluator() {}

  public enum Outcome {
    PASS,
    FAIL_ALIGNING
  }

  public record MatchedPair(int cutA, int cutB) {
    public int offset() {
      return Math.abs(cutA - cutB);
    }
  }

  public record CutReport(
      String reportId,
      boolean singleResult,
      int toleranceChars,
      double threshold,
      List<MatchedPair> matches,
      List<Integer> unmatchedA,
      List<Integer> unmatchedB,
      double diffBoundaryCount,
      double medianBoundaryCount,
      Double diffRate,
      Double guideConsistency,
      boolean guideConsistencyGate,
      Outcome outcome,
      String note) {

    /** 是否为可计入 P-06 颗粒度争议升级门槛的有效数值超阈值报告（排除 m=0 无效分母）。 */
    public boolean isValidOverThresholdRound() {
      return !singleResult
          && medianBoundaryCount > 0.0
          && diffRate != null
          && diffRate > threshold
          && outcome == Outcome.FAIL_ALIGNING;
    }
  }

  /** 单份合法切割结果（FR-F3-11）：直接通过并标注「单份，无一致性数据」。 */
  public static CutReport evaluateSingle(String reportId, List<Integer> cuts, double threshold) {
    int count = cuts == null ? 0 : cuts.size();
    if (count == 0) {
      return new CutReport(
          reportId,
          true,
          DEFAULT_TOLERANCE_CHARS,
          threshold,
          List.of(),
          List.of(),
          List.of(),
          0.0,
          0.0,
          null,
          null,
          false,
          Outcome.FAIL_ALIGNING,
          ZERO_DENOMINATOR_NOTE);
    }
    return new CutReport(
        reportId,
        true,
        DEFAULT_TOLERANCE_CHARS,
        threshold,
        List.of(),
        List.of(),
        List.of(),
        0.0,
        count,
        0.0,
        null,
        false,
        Outcome.PASS,
        "单份，无一致性数据");
  }

  /** 双人内部切点一致性评估（切点均已去除首尾固定边界并按升序排列）。 */
  public static CutReport evaluatePair(
      String reportId,
      List<Integer> cutsA,
      List<Integer> cutsB,
      int toleranceChars,
      double threshold) {
    List<Integer> a = cutsA == null ? List.of() : cutsA.stream().sorted().toList();
    List<Integer> b = cutsB == null ? List.of() : cutsB.stream().sorted().toList();
    int n = a.size();
    int mSize = b.size();

    double median = (n + mSize) / 2.0;

    // 多份结果且中位分母 m = 0：自动校验不通过，diffRate 不可定义（null）
    if (median == 0.0) {
      return new CutReport(
          reportId,
          false,
          toleranceChars,
          threshold,
          List.of(),
          a,
          b,
          0.0,
          0.0,
          null,
          null,
          false,
          Outcome.FAIL_ALIGNING,
          ZERO_DENOMINATOR_NOTE);
    }

    // DP：优先最大匹配数，其次最小总偏移
    int[][] bestCount = new int[n + 1][mSize + 1];
    int[][] bestOffset = new int[n + 1][mSize + 1];
    int[][] choice = new int[n + 1][mSize + 1]; // 1 = skip A, 2 = skip B, 3 = match(i,j)

    for (int i = n - 1; i >= 0; i--) {
      for (int j = mSize - 1; j >= 0; j--) {
        // 选项 1：跳过 a[i]
        int cBest = bestCount[i + 1][j];
        int oBest = bestOffset[i + 1][j];
        int ch = 1;

        // 选项 2：跳过 b[j]
        if (isBetter(bestCount[i][j + 1], bestOffset[i][j + 1], cBest, oBest)) {
          cBest = bestCount[i][j + 1];
          oBest = bestOffset[i][j + 1];
          ch = 2;
        }

        // 选项 3：若在容差内则匹配 (a[i], b[j])
        int dist = Math.abs(a.get(i) - b.get(j));
        if (dist <= toleranceChars) {
          int cMatch = 1 + bestCount[i + 1][j + 1];
          int oMatch = dist + bestOffset[i + 1][j + 1];
          if (isBetter(cMatch, oMatch, cBest, oBest)) {
            cBest = cMatch;
            oBest = oMatch;
            ch = 3;
          }
        }

        bestCount[i][j] = cBest;
        bestOffset[i][j] = oBest;
        choice[i][j] = ch;
      }
    }

    List<MatchedPair> matches = new ArrayList<>();
    List<Integer> unmatchedA = new ArrayList<>();
    List<Integer> unmatchedB = new ArrayList<>();
    int i = 0;
    int j = 0;
    while (i < n && j < mSize) {
      int ch = choice[i][j];
      if (ch == 3) {
        matches.add(new MatchedPair(a.get(i), b.get(j)));
        i++;
        j++;
      } else if (ch == 1) {
        unmatchedA.add(a.get(i));
        i++;
      } else {
        unmatchedB.add(b.get(j));
        j++;
      }
    }
    while (i < n) {
      unmatchedA.add(a.get(i++));
    }
    while (j < mSize) {
      unmatchedB.add(b.get(j++));
    }

    double diffCount = unmatchedA.size() + unmatchedB.size();
    double diffRate = diffCount / median;
    double guideConsistency = (2.0 * matches.size()) / (n + mSize);
    boolean guideGate = guideConsistency > GUIDE_CONSISTENCY_THRESHOLD;

    // gateAuthority（设计 §10.4.2 / input v1.2）：放行只看 SRS 差异率 <= 阈值；指南 80% 不单独放行
    Outcome outcome = diffRate <= threshold ? Outcome.PASS : Outcome.FAIL_ALIGNING;

    return new CutReport(
        reportId,
        false,
        toleranceChars,
        threshold,
        Collections.unmodifiableList(matches),
        Collections.unmodifiableList(unmatchedA),
        Collections.unmodifiableList(unmatchedB),
        diffCount,
        median,
        diffRate,
        guideConsistency,
        guideGate,
        outcome,
        outcome == Outcome.PASS
            ? "SRS 差异率达标，可进入统一切割版确认"
            : "SRS 差异率超阈值，置切割待对齐（即使指南一致率 > 80% 亦不得直接放行）");
  }

  /**
   * 判定是否满足 P-06 / FR-F3-10 正式升级「颗粒度争议」门槛：
   * 至少 2 轮独立（reportId 去重）且分母有效（m > 0）的超阈值校验报告，且已尝试重切。
   */
  public static boolean canEscalateProportionDispute(
      List<CutReport> reports, boolean reCutAttempted) {
    if (!reCutAttempted || reports == null) {
      return false;
    }
    long distinctValidOverThreshold =
        reports.stream()
            .filter(CutReport::isValidOverThresholdRound)
            .map(CutReport::reportId)
            .distinct()
            .count();
    return distinctValidOverThreshold >= 2;
  }

  private static boolean isBetter(int c1, int o1, int c2, int o2) {
    if (c1 != c2) {
      return c1 > c2;
    }
    return o1 < o2;
  }
}
