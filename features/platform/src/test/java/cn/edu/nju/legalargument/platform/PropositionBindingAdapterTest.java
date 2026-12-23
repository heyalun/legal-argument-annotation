package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.CutRevisionEditor;
import cn.edu.nju.legalargument.input.DocumentExtractor;
import cn.edu.nju.legalargument.input.InitialCutter;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.PropositionBindingAdapter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 平台命题绑定坐标适配（issue #62）：全文绝对坐标按同版 reasoningRange 仅减一次；
 * REASONING_LOCAL 已局部化结果原样透传，不得重复减偏移；非法坐标 422 VALIDATION_FAILED。
 */
class PropositionBindingAdapterTest {

  private static final Set<String> ENABLED = Set.of("SF", "SM", "SM-C", "GM-L");

  @Test
  void fullTextAbsoluteCutUnitsAreLocalizedOnceFromInputDomainCut() {
    String fullText =
        "江苏省南京市鼓楼区人民法院\n"
            + "民事判决书\n"
            + "（2026）苏0106民初9001号\n"
            + "原告请求被告支付劳务费。\n"
            + "本院认为，甲说明。乙说明。合同约定“不得转让”。丙说明。判决如下：\n"
            + "一、被告支付原告劳务费。";
    DocumentExtractor.LocateResult located =
        DocumentExtractor.locateReasoningRange(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, fullText);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, located.status());
    TextInterval range = located.candidates().get(0).interval();
    String reasoning = fullText.substring(range.start16(), range.end16());

    List<InitialCutter.InitialUnit> localUnits = InitialCutter.cut(reasoning);
    assertFalse(localUnits.isEmpty());
    List<CutRevisionEditor.CutUnit> absoluteUnits = new ArrayList<>();
    for (int i = 0; i < localUnits.size(); i++) {
      InitialCutter.InitialUnit u = localUnits.get(i);
      TextInterval abs =
          new TextInterval(
              range.start16() + u.interval().start16(), range.start16() + u.interval().end16());
      absoluteUnits.add(
          new CutRevisionEditor.CutUnit(
              i + 1,
              abs,
              fullText.substring(abs.start16(), abs.end16()),
              u.crossParagraph(),
              null,
              null));
    }
    CutRevisionEditor.CutRevision cRev =
        CutRevisionEditor.buildUnified(
            "cRev-abs",
            "w-1",
            "d-1",
            "g-1",
            "u_adj",
            range,
            absoluteUnits,
            List.of(),
            List.of("一致遵循"),
            Instant.parse("2026-12-23T00:00:00Z"));
    List<TextInterval> cutIntervals = cRev.units().stream().map(CutRevisionEditor.CutUnit::interval).toList();
    assertTrue(cutIntervals.get(0).start16() >= range.start16());

    PropositionBinding binding =
        PropositionBindingAdapter.bind(
            "w-1", "t-1", "d-1", "dRev-1", "g-1", "cRev-abs", fullText, range, cutIntervals, null, ENABLED);

    assertEquals(reasoning, binding.text);
    List<TextInterval> expectedLocal =
        localUnits.stream().map(InitialCutter.InitialUnit::interval).toList();
    assertEquals(expectedLocal, binding.cutUnits);
    assertEquals(0, binding.cutUnits.get(0).start16());
    assertEquals(reasoning.length(), binding.cutUnits.get(binding.cutUnits.size() - 1).end16());
  }

  @Test
  void reasoningLocalPassesThroughWithoutSecondShift() {
    String reasoning = "甲说明。乙说明。合同约定“不得转让”。丙说明。";
    List<TextInterval> localIntervals =
        InitialCutter.cut(reasoning).stream().map(InitialCutter.InitialUnit::interval).toList();
    TextInterval originalFullTextRange = new TextInterval(120, 120 + reasoning.length());

    PropositionBindingAdapter.LocalizedProposition localized =
        PropositionBindingAdapter.localize(
            reasoning, originalFullTextRange, localIntervals, PropositionBindingAdapter.REASONING_LOCAL);

    assertEquals(reasoning, localized.reasoningText());
    assertEquals(localIntervals, localized.cutUnits());
    assertEquals(0, localized.cutUnits().get(0).start16());

    PropositionBinding binding =
        PropositionBindingAdapter.bind(
            "w-1",
            "t-1",
            "d-1",
            "dRev-1",
            "g-1",
            "cRev-local",
            reasoning,
            originalFullTextRange,
            localIntervals,
            PropositionBindingAdapter.REASONING_LOCAL,
            ENABLED);
    assertEquals(reasoning, binding.text);
    assertEquals(localIntervals, binding.cutUnits);
  }

  @Test
  void invalidCoordinatesAndBasisAreRejectedWithValidationFailed() {
    String reasoning = "甲说明。乙说明。";
    List<TextInterval> local = List.of(new TextInterval(0, 4), new TextInterval(4, 8));

    ApiException unknownBasis =
        assertThrows(
            ApiException.class,
            () ->
                PropositionBindingAdapter.localize(
                    reasoning, new TextInterval(10, 18), local, "FULL_TEXT_RELATIVE"));
    assertEquals("VALIDATION_FAILED", unknownBasis.code());

    ApiException missingRange =
        assertThrows(
            ApiException.class, () -> PropositionBindingAdapter.localize(reasoning, null, local, null));
    assertEquals("VALIDATION_FAILED", missingRange.code());

    ApiException outOfRange =
        assertThrows(
            ApiException.class,
            () ->
                PropositionBindingAdapter.localize(
                    "前缀" + reasoning,
                    new TextInterval(2, 2 + reasoning.length()),
                    List.of(new TextInterval(0, 4)),
                    null));
    assertEquals("VALIDATION_FAILED", outOfRange.code());

    String withEmoji = "甲😀乙说明。";
    ApiException surrogateRange =
        assertThrows(
            ApiException.class,
            () ->
                PropositionBindingAdapter.localize(
                    withEmoji, new TextInterval(0, 2), List.of(new TextInterval(0, 2)), null));
    assertEquals("VALIDATION_FAILED", surrogateRange.code());
    assertTrue(surrogateRange.details().stream().anyMatch(d -> "reasoningRange".equals(d.field())));

    ApiException surrogateLocalUnit =
        assertThrows(
            ApiException.class,
            () ->
                PropositionBindingAdapter.localize(
                    withEmoji,
                    null,
                    List.of(new TextInterval(0, 2)),
                    PropositionBindingAdapter.REASONING_LOCAL));
    assertEquals("VALIDATION_FAILED", surrogateLocalUnit.code());
  }
}
