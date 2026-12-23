package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 输入域切割版 → 平台 {@link PropositionBinding} 的唯一坐标适配边界（issue #62 甲乙丙确认口径）。
 *
 * <p>规定：
 * <ul>
 *   <li>全文绝对坐标（未带 {@code coordinateBasis} 或为空白）：按同版 {@code reasoningRange} 切出裁判理由原文，
 *       并将全部 {@code cutUnits} 统一减去 {@code reasoningRange.start16()}，恰好转换一次；
 *   <li>理由局部坐标（{@code coordinateBasis = REASONING_LOCAL}）：{@code sourceText} 即裁判理由原文，
 *       {@code cutUnits} 已局部化，原样透传，禁止再次减偏移；
 *   <li>区间保持 UTF-16 代码单元、0 起始、半开 {@code [start16, end16)}，拒绝越界、空区间、截断代理对与未知基准。
 * </ul>
 */
public final class PropositionBindingAdapter {

  public static final String REASONING_LOCAL = "REASONING_LOCAL";

  private PropositionBindingAdapter() {}

  /** 已归一到命题域理由局部坐标的绑定内容。 */
  public record LocalizedProposition(String reasoningText, List<TextInterval> cutUnits) {}

  /**
   * 按同版文书原文与裁判理由范围构造命题绑定。
   *
   * @param sourceText 全文绝对坐标时为固定文书全文；{@code REASONING_LOCAL} 时为裁判理由原文
   * @param reasoningRange 同版 dRev 的裁判理由区间；{@code REASONING_LOCAL} 时可为 null 且不参与换算
   * @param cutUnits 与 {@code coordinateBasis} 同基准的切割单元区间
   * @param coordinateBasis 可选的坐标基准，仅接受 {@code REASONING_LOCAL}
   */
  public static PropositionBinding bind(
      String workId,
      String taskId,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      String sourceText,
      TextInterval reasoningRange,
      List<TextInterval> cutUnits,
      String coordinateBasis,
      Set<String> enabledLabelCodes) {
    LocalizedProposition localized =
        localize(sourceText, reasoningRange, cutUnits, coordinateBasis);
    return new PropositionBinding(
        workId,
        taskId,
        docId,
        dRev,
        gRev,
        cRev,
        localized.reasoningText(),
        localized.cutUnits(),
        enabledLabelCodes);
  }

  /** 仅执行坐标归一并返回局部化的裁判理由原文与切割单元。 */
  public static LocalizedProposition localize(
      String sourceText,
      TextInterval reasoningRange,
      List<TextInterval> cutUnits,
      String coordinateBasis) {
    if (sourceText == null) {
      throw invalid("sourceText", "原文不能为空", "非空字符串");
    }
    List<TextInterval> units = cutUnits == null ? List.of() : cutUnits;
    if (REASONING_LOCAL.equals(coordinateBasis)) {
      validateUnits(sourceText, units, 0, sourceText.length());
      return new LocalizedProposition(sourceText, List.copyOf(units));
    }
    if (coordinateBasis != null && !coordinateBasis.isBlank()) {
      throw invalid(
          "coordinateBasis", "不支持的坐标基准：" + coordinateBasis, REASONING_LOCAL);
    }
    if (reasoningRange == null) {
      throw invalid("reasoningRange", "缺少裁判理由范围", "start16/end16");
    }
    int start = reasoningRange.start16();
    int end = reasoningRange.end16();
    if (end > sourceText.length()) {
      throw invalid("reasoningRange", "裁判理由范围超出原文 UTF-16 长度", "end16<=fullText.length");
    }
    if (start >= end) {
      throw invalid("reasoningRange", "裁判理由范围必须为非空半开区间", "start16<end16");
    }
    if (isSurrogateSplit(sourceText, start) || isSurrogateSplit(sourceText, end)) {
      throw invalid("reasoningRange", "裁判理由范围不得截断 UTF-16 代理对", "UTF-16 边界");
    }
    validateUnits(sourceText, units, start, end);
    List<TextInterval> local = new ArrayList<>(units.size());
    for (TextInterval unit : units) {
      local.add(new TextInterval(unit.start16() - start, unit.end16() - start));
    }
    return new LocalizedProposition(sourceText.substring(start, end), List.copyOf(local));
  }

  private static void validateUnits(
      String text, List<TextInterval> units, int lowerBound, int upperBound) {
    for (TextInterval unit : units) {
      if (unit == null) {
        throw invalid("cutUnits", "切割单元区间不能为空", "start16/end16");
      }
      int start = unit.start16();
      int end = unit.end16();
      if (start < lowerBound || end > upperBound) {
        throw invalid(
            "cutUnits",
            "切割单元[" + start + ", " + end + ")超出允许范围[" + lowerBound + ", " + upperBound + ")",
            "单元位于裁判理由范围内");
      }
      if (start >= end) {
        throw invalid("cutUnits", "切割单元必须为非空半开区间：[" + start + ", " + end + ")", "start16<end16");
      }
      if (isSurrogateSplit(text, start) || isSurrogateSplit(text, end)) {
        throw invalid("cutUnits", "切割单元不得截断 UTF-16 代理对：[" + start + ", " + end + ")", "UTF-16 边界");
      }
    }
  }

  private static boolean isSurrogateSplit(String text, int index) {
    return index > 0
        && index < text.length()
        && Character.isHighSurrogate(text.charAt(index - 1))
        && Character.isLowSurrogate(text.charAt(index));
  }

  private static ApiException invalid(String field, String reason, String expected) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)),
        "命题绑定坐标校验未通过");
  }
}
