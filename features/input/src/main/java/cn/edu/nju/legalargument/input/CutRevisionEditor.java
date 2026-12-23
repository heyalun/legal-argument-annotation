package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 切割版本（CutRevision / cRev）编辑器（来源：{@code contracts/input/cut-structure.json} v1.3）。
 *
 * <p>对齐 FR-F3-02~06、FR-F4-08、R-CUT-06~11：
 * <ul>
 *   <li>支持拆分（split）、合并（merge，合并后只占一个序号）、调整边界（adjustBoundary）；
 *   <li>所有操作在原文 UTF-16 坐标系上执行，不改写原文、不截断代理对、相邻单元首尾相接无空洞无重叠；
 *   <li>序号按原文顺序从 1 连续自动重排，实时计算 {@code unitCount} 与 {@code avgLength}；
 *   <li>长度异常（>200 字 {@code TOO_LONG} 或 <8 字 {@code TOO_SHORT}）提示并要求填写 {@code reason}，不阻断；
 *   <li>跨段要素自动标 {@code crossParagraph=true}（{@code CROSS_PARAGRAPH}）；
 *   <li>个人版提交后只读；支持提取内部切点（去除首尾固定边界）直接对接 {@link CutConsistencyEvaluator}；
 *   <li>支持生成 {@code UNIFIED} 统一切割版并记录来源个人版与四项原则应用依据（R-CUT-11）。
 * </ul>
 */
public final class CutRevisionEditor {

  public static final int TOO_LONG_THRESHOLD = 200;
  public static final int TOO_SHORT_THRESHOLD = 8;

  private CutRevisionEditor() {}

  public enum Purpose {
    PERSONAL,
    UNIFIED
  }

  /** 切割单元坐标基准（对齐 issue #62：文档全文绝对坐标 vs 裁判理由局部坐标）。 */
  public enum CoordinateBasis {
    DOCUMENT_ABSOLUTE,
    REASONING_LOCAL
  }

  public enum ReasonCode {
    TOO_LONG,
    TOO_SHORT,
    CROSS_PARAGRAPH,
    BOUNDARY_ADJUSTED,
    ADJUDICATOR_CHOICE
  }

  public record CutUnit(
      int ordinal,
      TextInterval interval,
      String text,
      boolean crossParagraph,
      ReasonCode reasonCode,
      String reason) {}

  public record CutWarning(
      int ordinal, ReasonCode code, int length16, String message, boolean requiresReason) {}

  public record CutRevision(
      String cRev,
      String workId,
      String dRev,
      String gRev,
      String ownerId,
      Purpose purpose,
      TextInterval reasoningBounds,
      List<CutUnit> units,
      int unitCount,
      double avgLength,
      int rowVersion,
      boolean submitted,
      String submittedAtUtc,
      List<String> sourceCRevs,
      List<String> principlesApplied) {

    /**
     * 提取内部切点（去除首尾固定边界），可直接传入 {@link CutConsistencyEvaluator#evaluatePair}。
     */
    public List<Integer> internalCutOffsets() {
      if (units.size() <= 1) {
        return List.of();
      }
      List<Integer> cuts = new ArrayList<>(units.size() - 1);
      for (int i = 0; i < units.size() - 1; i++) {
        cuts.add(units.get(i).interval().end16());
      }
      return List.copyOf(cuts);
    }
  }

  /** 由固定文书的初始 U 单元初始化个人切割草稿。 */
  public static CutRevision createPersonalDraft(
      String cRev,
      String workId,
      String dRev,
      String gRev,
      String ownerId,
      TextInterval reasoningBounds,
      List<InitialCutter.InitialUnit> initialUnits) {
    if (initialUnits == null || initialUnits.isEmpty()) {
      throw new IllegalArgumentException("初始单元列表不能为空");
    }
    List<CutUnit> units = new ArrayList<>(initialUnits.size());
    for (int i = 0; i < initialUnits.size(); i++) {
      InitialCutter.InitialUnit u = initialUnits.get(i);
      ReasonCode rc = u.crossParagraph() ? ReasonCode.CROSS_PARAGRAPH : null;
      units.add(new CutUnit(i + 1, u.interval(), u.text(), u.crossParagraph(), rc, null));
    }
    return rebuild(
        cRev,
        workId,
        dRev,
        gRev,
        ownerId,
        Purpose.PERSONAL,
        reasoningBounds,
        units,
        1,
        false,
        null,
        List.of(),
        List.of());
  }

  /** 拆分指定序号的单元（FR-F3-02 / R-CUT-06），后续序号自动重排。 */
  public static CutRevision split(
      CutRevision revision, String fullText, int ordinal, int splitOffset16) {
    ensureEditable(revision);
    int idx = findUnitIndex(revision, ordinal);
    CutUnit target = revision.units().get(idx);
    TextInterval iv = target.interval();
    if (splitOffset16 <= iv.start16() || splitOffset16 >= iv.end16()) {
      throw new IllegalArgumentException(
          "拆分偏移必须严格位于单元内部：(" + iv.start16() + ", " + iv.end16() + ")，实际：" + splitOffset16);
    }
    ensureNoSurrogateSplit(fullText, splitOffset16);

    TextInterval leftIv = new TextInterval(iv.start16(), splitOffset16);
    TextInterval rightIv = new TextInterval(splitOffset16, iv.end16());
    String leftText = fullText.substring(leftIv.start16(), leftIv.end16());
    String rightText = fullText.substring(rightIv.start16(), rightIv.end16());

    List<CutUnit> next = new ArrayList<>(revision.units().size() + 1);
    for (int i = 0; i < revision.units().size(); i++) {
      if (i == idx) {
        next.add(makeEditedUnit(leftIv, leftText, ReasonCode.BOUNDARY_ADJUSTED, null));
        next.add(makeEditedUnit(rightIv, rightText, ReasonCode.BOUNDARY_ADJUSTED, null));
      } else {
        next.add(revision.units().get(i));
      }
    }
    return nextVersion(revision, next);
  }

  /** 合并连续区间 [fromOrdinal, toOrdinal] 为单个要素（只占一个序号，FR-F3-02 / R-CUT-06）。 */
  public static CutRevision merge(
      CutRevision revision, String fullText, int fromOrdinal, int toOrdinal, String reason) {
    ensureEditable(revision);
    if (fromOrdinal < 1 || toOrdinal > revision.units().size() || fromOrdinal >= toOrdinal) {
      throw new IllegalArgumentException(
          "合并范围无效：[" + fromOrdinal + ", " + toOrdinal + "]，当前单元数：" + revision.units().size());
    }
    int fromIdx = fromOrdinal - 1;
    int toIdx = toOrdinal - 1;
    int start = revision.units().get(fromIdx).interval().start16();
    int end = revision.units().get(toIdx).interval().end16();
    TextInterval mergedIv = new TextInterval(start, end);
    String mergedText = fullText.substring(start, end);

    List<CutUnit> next = new ArrayList<>(revision.units().size() - (toIdx - fromIdx));
    for (int i = 0; i < revision.units().size(); i++) {
      if (i == fromIdx) {
        next.add(makeEditedUnit(mergedIv, mergedText, ReasonCode.BOUNDARY_ADJUSTED, reason));
      } else if (i < fromIdx || i > toIdx) {
        next.add(revision.units().get(i));
      }
    }
    return nextVersion(revision, next);
  }

  /** 调整相邻两个单元（leftOrdinal 与 leftOrdinal + 1）之间的分界点（R-CUT-06）。 */
  public static CutRevision adjustBoundary(
      CutRevision revision, String fullText, int leftOrdinal, int newBoundary16, String reason) {
    ensureEditable(revision);
    if (leftOrdinal < 1 || leftOrdinal >= revision.units().size()) {
      throw new IllegalArgumentException("调整边界的左侧单元序号无效：" + leftOrdinal);
    }
    int leftIdx = leftOrdinal - 1;
    CutUnit left = revision.units().get(leftIdx);
    CutUnit right = revision.units().get(leftIdx + 1);
    if (newBoundary16 <= left.interval().start16() || newBoundary16 >= right.interval().end16()) {
      throw new IllegalArgumentException(
          "新边界必须严格位于相邻两单元起止之内：("
              + left.interval().start16()
              + ", "
              + right.interval().end16()
              + ")");
    }
    ensureNoSurrogateSplit(fullText, newBoundary16);

    TextInterval newLeftIv = new TextInterval(left.interval().start16(), newBoundary16);
    TextInterval newRightIv = new TextInterval(newBoundary16, right.interval().end16());

    List<CutUnit> next = new ArrayList<>(revision.units());
    next.set(
        leftIdx,
        makeEditedUnit(
            newLeftIv,
            fullText.substring(newLeftIv.start16(), newLeftIv.end16()),
            ReasonCode.BOUNDARY_ADJUSTED,
            reason));
    next.set(
        leftIdx + 1,
        makeEditedUnit(
            newRightIv,
            fullText.substring(newRightIv.start16(), newRightIv.end16()),
            ReasonCode.BOUNDARY_ADJUSTED,
            reason));
    return nextVersion(revision, next);
  }

  /** 为长度异常或跨段要素补充保留理由（R-CUT-08）。 */
  public static CutRevision attachReason(
      CutRevision revision, int ordinal, ReasonCode reasonCode, String reason) {
    ensureEditable(revision);
    int idx = findUnitIndex(revision, ordinal);
    CutUnit u = revision.units().get(idx);
    List<CutUnit> next = new ArrayList<>(revision.units());
    next.set(idx, new CutUnit(u.ordinal(), u.interval(), u.text(), u.crossParagraph(), reasonCode, reason));
    return nextVersion(revision, next);
  }

  /**
   * 实时扫描长度异常（>200 字 TOO_LONG / <8 字 TOO_SHORT）与跨段要素（CROSS_PARAGRAPH）。
   *
   * <p>长度异常只提示并要求填写 {@code reason}，不阻断提交（FR-F3-04 / R-CUT-08）。
   */
  public static List<CutWarning> inspectWarnings(CutRevision revision) {
    List<CutWarning> warnings = new ArrayList<>();
    for (CutUnit u : revision.units()) {
      int len = u.interval().length16();
      if (len > TOO_LONG_THRESHOLD) {
        boolean missingReason = u.reason() == null || u.reason().isBlank();
        warnings.add(
            new CutWarning(
                u.ordinal(),
                ReasonCode.TOO_LONG,
                len,
                "要素 #" + u.ordinal() + " 超过 200 字（当前 " + len + "），请确认并填写保留理由（FR-F3-04）",
                missingReason));
      } else if (len < TOO_SHORT_THRESHOLD) {
        boolean missingReason = u.reason() == null || u.reason().isBlank();
        warnings.add(
            new CutWarning(
                u.ordinal(),
                ReasonCode.TOO_SHORT,
                len,
                "要素 #" + u.ordinal() + " 少于 8 字（当前 " + len + "），请确认并填写保留理由（FR-F3-04）",
                missingReason));
      }
      if (u.crossParagraph()) {
        warnings.add(
            new CutWarning(
                u.ordinal(),
                ReasonCode.CROSS_PARAGRAPH,
                len,
                "要素 #" + u.ordinal() + " 为跨段要素，将计入差异关注项供裁定者核对（FR-F3-05）",
                false));
      }
    }
    return List.copyOf(warnings);
  }

  /** 提交个人切割版（提交后只读，不可再改；补交/重切须生成新 cRev）。 */
  public static CutRevision submitPersonal(CutRevision draft, Instant submittedAt) {
    ensureEditable(draft);
    validateContinuousCoverage(draft.reasoningBounds(), draft.units());
    return new CutRevision(
        draft.cRev(),
        draft.workId(),
        draft.dRev(),
        draft.gRev(),
        draft.ownerId(),
        draft.purpose(),
        draft.reasoningBounds(),
        draft.units(),
        draft.unitCount(),
        draft.avgLength(),
        draft.rowVersion() + 1,
        true,
        (submittedAt == null ? Instant.now() : submittedAt).toString(),
        draft.sourceCRevs(),
        draft.principlesApplied());
  }

  /** 命题裁定者按四项原则生成 UNIFIED 统一切割版并记录来源与依据（R-CUT-11）。 */
  public static CutRevision buildUnified(
      String cRev,
      String workId,
      String dRev,
      String gRev,
      String adjudicatorId,
      TextInterval reasoningBounds,
      List<CutUnit> unifiedUnits,
      List<String> sourceCRevs,
      List<String> principlesApplied,
      Instant createdAt) {
    if (adjudicatorId == null || adjudicatorId.isBlank()) {
      throw new IllegalArgumentException("统一切割版必须记录命题裁定者 ID");
    }
    if (principlesApplied == null || principlesApplied.isEmpty()) {
      throw new IllegalArgumentException("统一切割版必须记录四项原则应用依据（R-CUT-11）");
    }
    validateContinuousCoverage(reasoningBounds, unifiedUnits);
    return rebuild(
        cRev,
        workId,
        dRev,
        gRev,
        adjudicatorId,
        Purpose.UNIFIED,
        reasoningBounds,
        unifiedUnits,
        1,
        true,
        (createdAt == null ? Instant.now() : createdAt).toString(),
        sourceCRevs == null ? List.of() : List.copyOf(sourceCRevs),
        List.copyOf(principlesApplied));
  }

  /**
   * 将切割版本投影为「裁判理由文本局部 UTF-16 半开区间 [0, reasoningText.length())」（issue #62 唯一局部化入口）。
   *
   * <ul>
   *   <li>当 {@code inputBasis == DOCUMENT_ABSOLUTE} 时，对每个单元区间恰好减去一次 {@code reasoningRange.start16()}；
   *   <li>当 {@code inputBasis == REASONING_LOCAL} 时，校验后原样返回，绝不二次相减；
   *   <li>严格校验连续覆盖全文、非空区间、不截断 UTF-16 代理对且切片文本与原单元逐字一致。
   * </ul>
   */
  public static List<CutUnit> localizeToReasoning(
      CutRevision revision,
      TextInterval reasoningRange,
      String reasoningText,
      CoordinateBasis inputBasis) {
    if (revision == null || reasoningRange == null || reasoningText == null || inputBasis == null) {
      throw new IllegalArgumentException("局部化参数不得为空（revision/reasoningRange/reasoningText/inputBasis）");
    }
    if (reasoningText.length() != reasoningRange.length16()) {
      throw new IllegalArgumentException(
          "裁判理由文本长度（" + reasoningText.length() + "）与 reasoningRange 长度（" + reasoningRange.length16() + "）不一致");
    }

    int offsetToSubtract;
    if (inputBasis == CoordinateBasis.DOCUMENT_ABSOLUTE) {
      if (!reasoningRange.equals(revision.reasoningBounds())) {
        throw new IllegalArgumentException(
            "全文绝对坐标切割边界 " + revision.reasoningBounds() + " 与文书 reasoningRange " + reasoningRange + " 不一致");
      }
      offsetToSubtract = reasoningRange.start16();
    } else {
      TextInterval expectedLocalBounds = new TextInterval(0, reasoningText.length());
      if (!expectedLocalBounds.equals(revision.reasoningBounds())) {
        throw new IllegalArgumentException(
            "已局部化切割边界应为 " + expectedLocalBounds + "，实际为 " + revision.reasoningBounds());
      }
      offsetToSubtract = 0;
    }

    List<CutUnit> localized = new ArrayList<>(revision.units().size());
    for (int i = 0; i < revision.units().size(); i++) {
      CutUnit u = revision.units().get(i);
      int localStart = u.interval().start16() - offsetToSubtract;
      int localEnd = u.interval().end16() - offsetToSubtract;
      if (localStart < 0 || localEnd > reasoningText.length() || localStart >= localEnd) {
        throw new IllegalArgumentException(
            "局部化后区间越界或为空：ordinal=" + u.ordinal() + " [" + localStart + ", " + localEnd + ")");
      }
      ensureNoSurrogateSplit(reasoningText, localStart);
      ensureNoSurrogateSplit(reasoningText, localEnd);
      String slice = reasoningText.substring(localStart, localEnd);
      if (!slice.equals(u.text())) {
        throw new IllegalArgumentException(
            "局部化后切片文本与原切割单元不一致：ordinal=" + u.ordinal());
      }
      localized.add(
          new CutUnit(
              i + 1,
              new TextInterval(localStart, localEnd),
              slice,
              u.crossParagraph(),
              u.reasonCode(),
              u.reason()));
    }
    validateContinuousCoverage(new TextInterval(0, reasoningText.length()), localized);
    return List.copyOf(localized);
  }

  private static CutRevision nextVersion(CutRevision previous, List<CutUnit> rawUnits) {
    return rebuild(
        previous.cRev(),
        previous.workId(),
        previous.dRev(),
        previous.gRev(),
        previous.ownerId(),
        previous.purpose(),
        previous.reasoningBounds(),
        rawUnits,
        previous.rowVersion() + 1,
        false,
        null,
        previous.sourceCRevs(),
        previous.principlesApplied());
  }

  private static CutRevision rebuild(
      String cRev,
      String workId,
      String dRev,
      String gRev,
      String ownerId,
      Purpose purpose,
      TextInterval reasoningBounds,
      List<CutUnit> rawUnits,
      int rowVersion,
      boolean submitted,
      String submittedAtUtc,
      List<String> sourceCRevs,
      List<String> principlesApplied) {
    List<CutUnit> renumbered = new ArrayList<>(rawUnits.size());
    int totalLen = 0;
    for (int i = 0; i < rawUnits.size(); i++) {
      CutUnit u = rawUnits.get(i);
      renumbered.add(
          new CutUnit(i + 1, u.interval(), u.text(), u.crossParagraph(), u.reasonCode(), u.reason()));
      totalLen += u.interval().length16();
    }
    validateContinuousCoverage(reasoningBounds, renumbered);
    double avg = renumbered.isEmpty() ? 0.0 : (double) totalLen / renumbered.size();
    return new CutRevision(
        cRev,
        workId,
        dRev,
        gRev,
        ownerId,
        purpose,
        reasoningBounds,
        List.copyOf(renumbered),
        renumbered.size(),
        avg,
        rowVersion,
        submitted,
        submittedAtUtc,
        sourceCRevs,
        principlesApplied);
  }

  private static void validateContinuousCoverage(TextInterval bounds, List<CutUnit> units) {
    if (units == null || units.isEmpty()) {
      throw new IllegalArgumentException("切割单元不得为空");
    }
    if (units.get(0).interval().start16() != bounds.start16()) {
      throw new IllegalArgumentException("首单元起点必须等于裁判理由起点：" + bounds.start16());
    }
    for (int i = 0; i < units.size(); i++) {
      TextInterval iv = units.get(i).interval();
      if (iv.length16() <= 0) {
        throw new IllegalArgumentException("切割单元长度必须 > 0，ordinal=" + (i + 1));
      }
      if (i > 0 && units.get(i - 1).interval().end16() != iv.start16()) {
        throw new IllegalArgumentException(
            "相邻切割单元必须首尾相接无空洞无重叠，ordinal=" + i + " 与 " + (i + 1));
      }
    }
    if (units.get(units.size() - 1).interval().end16() != bounds.end16()) {
      throw new IllegalArgumentException("末单元终点必须等于裁判理由终点：" + bounds.end16());
    }
  }

  private static CutUnit makeEditedUnit(
      TextInterval iv, String text, ReasonCode defaultReasonCode, String reason) {
    boolean crossPara = isCrossParagraph(text);
    ReasonCode rc = crossPara ? ReasonCode.CROSS_PARAGRAPH : defaultReasonCode;
    return new CutUnit(0, iv, text, crossPara, rc, reason);
  }

  private static boolean isCrossParagraph(String text) {
    if (text == null) {
      return false;
    }
    String trimmed = text.trim();
    return trimmed.indexOf('\n') >= 0;
  }

  private static void ensureEditable(CutRevision revision) {
    if (revision.submitted()) {
      throw new IllegalStateException("STAGE_CLOSED: 已提交切割版只读，不得再修改，请新建切割版本");
    }
  }

  private static int findUnitIndex(CutRevision revision, int ordinal) {
    if (ordinal < 1 || ordinal > revision.units().size()) {
      throw new IllegalArgumentException("切割单元序号越界：" + ordinal);
    }
    return ordinal - 1;
  }

  private static void ensureNoSurrogateSplit(String text, int offset16) {
    if (offset16 > 0
        && offset16 < text.length()
        && Character.isHighSurrogate(text.charAt(offset16 - 1))
        && Character.isLowSurrogate(text.charAt(offset16))) {
      throw new IllegalArgumentException("切分点不得截断 UTF-16 代理对：" + offset16);
    }
  }
}
