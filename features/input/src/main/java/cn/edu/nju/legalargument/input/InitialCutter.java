package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 初始切割（初切）引擎（来源：{@code contracts/input/cut-structure.json} v1.2）。
 *
 * <p>规则：
 * <ul>
 *   <li>R-CUT-01：以句号（{@code 。}）+ 分号（{@code ；}）为单位初切；
 *   <li>R-CUT-02：双引号（{@code “...”} / {@code "..."}）内部不按句号/分号切分；
 *   <li>R-CUT-03：常见过渡语词（如「理由如下：」「因此，」「综上来看，」）与其后第一个要素合并，不单独成要素；
 *   <li>R-CUT-09 / R-CUT-10：保留原文 UTF-16 半开区间 {@code [start16, end16)}，不改写原文，序号从 1 连续分配。
 * </ul>
 */
public final class InitialCutter {

  private static final Set<String> TRANSITION_PHRASES =
      Set.of("理由如下：", "理由如下:", "因此，", "综上，", "综上来看，", "综上所述，", "具体理由如下：", "本院认为：");

  private InitialCutter() {}

  public record InitialUnit(int uNo, TextInterval interval, String text, boolean crossParagraph) {}

  /** 对固定裁判理由原文执行初切，返回连续覆盖全文的初始 U 单元列表。 */
  public static List<InitialUnit> cut(String reasoningText) {
    if (reasoningText == null || reasoningText.isEmpty()) {
      return List.of();
    }

    List<TextInterval> rawIntervals = new ArrayList<>();
    int start = 0;
    boolean inChineseDoubleQuote = false;
    boolean inAsciiDoubleQuote = false;

    for (int i = 0; i < reasoningText.length(); i++) {
      char ch = reasoningText.charAt(i);
      boolean closedQuoteJustNow = false;
      if (ch == '“') {
        inChineseDoubleQuote = true;
      } else if (ch == '”') {
        inChineseDoubleQuote = false;
        closedQuoteJustNow = true;
      } else if (ch == '"') {
        boolean wasInAscii = inAsciiDoubleQuote;
        inAsciiDoubleQuote = !inAsciiDoubleQuote;
        closedQuoteJustNow = wasInAscii;
      }

      boolean inQuote = inChineseDoubleQuote || inAsciiDoubleQuote;
      if (!inQuote && (ch == '。' || ch == '；')) {
        int end = i + 1;
        // 若句末紧跟右引号，将右引号并入本句
        if (end < reasoningText.length()
            && (reasoningText.charAt(end) == '”' || reasoningText.charAt(end) == '"')) {
          end++;
          i++;
        }
        rawIntervals.add(new TextInterval(start, end));
        start = end;
      } else if (!inQuote && closedQuoteJustNow && i > start) {
        // 中文完整引文常以「。”」或「；”」收尾且引号外不再重复标点；若后面无外层标点则在此切开
        char prev = reasoningText.charAt(i - 1);
        boolean nextIsOuterPunct =
            (i + 1 < reasoningText.length())
                && "。；，、！？".indexOf(reasoningText.charAt(i + 1)) >= 0;
        if ((prev == '。' || prev == '；') && !nextIsOuterPunct) {
          int end = i + 1;
          rawIntervals.add(new TextInterval(start, end));
          start = end;
        }
      }
    }
    if (start < reasoningText.length()) {
      rawIntervals.add(new TextInterval(start, reasoningText.length()));
    }

    // 合并仅包含过渡语词的碎片至其后一单元（R-CUT-03）
    List<TextInterval> merged = new ArrayList<>();
    for (int idx = 0; idx < rawIntervals.size(); idx++) {
      TextInterval current = rawIntervals.get(idx);
      String slice = reasoningText.substring(current.start16(), current.end16()).trim();
      if (TRANSITION_PHRASES.contains(slice) && idx + 1 < rawIntervals.size()) {
        TextInterval next = rawIntervals.get(idx + 1);
        rawIntervals.set(idx + 1, new TextInterval(current.start16(), next.end16()));
      } else {
        merged.add(current);
      }
    }

    List<InitialUnit> result = new ArrayList<>(merged.size());
    for (int i = 0; i < merged.size(); i++) {
      TextInterval iv = merged.get(i);
      String text = reasoningText.substring(iv.start16(), iv.end16());
      boolean crossParagraph = text.indexOf('\n') >= 0 && text.trim().indexOf('\n') >= 0;
      result.add(new InitialUnit(i + 1, iv, text, crossParagraph));
    }
    return List.copyOf(result);
  }
}
