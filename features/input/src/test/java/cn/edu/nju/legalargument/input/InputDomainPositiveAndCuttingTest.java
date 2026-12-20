package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 输入域正向路径、标签字典、初切规则（R-CUT-01~03）与切割一致性（v1.2 / P-06 / m=0）单元测试。
 */
class InputDomainPositiveAndCuttingTest {

  private final InputDomainService service = new DefaultInputDomainService();

  @Test
  @DisplayName("唯一标签字典：15 个封闭编码（6 非命题 + 9 命题），禁用 GM-C、废弃 Non")
  void labelDictionaryIsClosed15Codes() {
    assertEquals(6, LabelDictionary.NON_PROPOSITION_CODES.size());
    assertEquals(9, LabelDictionary.PROPOSITION_CODES.size());
    assertEquals(15, LabelDictionary.ALL_VALID_CODES.size());
    assertFalse(LabelDictionary.isValidCode("GM-C"));
    assertFalse(LabelDictionary.isValidCode("Non"));
    assertTrue(LabelDictionary.isInvalidOrDeprecated("GM-C"));
    assertTrue(LabelDictionary.isInvalidOrDeprecated("Non"));
    assertTrue(LabelDictionary.isProposition("SM-C"));
    assertTrue(LabelDictionary.isNonProposition("Non-O"));
  }

  @Test
  @DisplayName("正向链路：指南导入、文书导入、建任务、发布（含兼任确认）、SM-C 与命题端点均放行")
  void positiveDomainOperationsSucceed() {
    InputOutcome guideOk =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                4096L,
                "v1.2",
                "sha256:ok",
                Set.of("ELEMENT_TYPES", "RELATION_TYPES", "DIAGRAM_SYMBOLS"),
                LabelDictionary.ALL_VALID_CODES,
                false,
                null,
                null,
                null,
                null,
                null));
    assertEquals(200, guideOk.httpStatus());
    assertTrue(guideOk.persisted());

    InputOutcome docOk =
        service.importDocuments(
            new InputDomainService.DocumentImportCommand(
                Set.of("TASK_CREATOR"), "DOCX", true, 2, new TextInterval(10, 260)));
    assertEquals(200, docOk.httpStatus());
    assertTrue(docOk.persisted());

    InputOutcome taskOk =
        service.createTask(
            new InputDomainService.TaskCreateCommand(
                Set.of("TASK_CREATOR"), "劳务合同纠纷任务", "gRev-v1.2", 0.10, 2));
    assertEquals(200, taskOk.httpStatus());
    assertEquals("DRAFT", taskOk.attributes().get("taskStatus"));

    InputOutcome rebindDraftOk =
        service.rebindTaskGuide(
            new InputDomainService.TaskGuideRebindCommand(
                Set.of("TASK_CREATOR"), "t_2026_001", "DRAFT", "gRev-v1.3"));
    assertEquals(200, rebindDraftOk.httpStatus());

    InputOutcome publishOk =
        service.publishTask(
            new InputDomainService.TaskPublishCommand(
                Set.of("TASK_CREATOR"), "t_2026_001", List.of("u_a", "u_b"), "u_a", true));
    assertEquals(200, publishOk.httpStatus());
    assertEquals("PUBLISHED", publishOk.attributes().get("taskStatus"));
    assertEquals(Boolean.TRUE, publishOk.attributes().get("coAssignmentRecorded"));

    InputOutcome smcOk =
        service.validateLabelUsage(
            new InputDomainService.LabelUsageCommand(
                Set.of("PROPOSITION_ANNOTATOR"), "w_1", "d_1", "双方在合同中约定违约金", true, "SM-C"));
    assertEquals(200, smcOk.httpStatus());

    InputOutcome endpointOk =
        service.validateRelationEndpoint(
            new InputDomainService.RelationEndpointCommand(
                Set.of("RELATION_ANNOTATOR"), "w_1", "d_1", "SM-C"));
    assertEquals(200, endpointOk.httpStatus());
  }

  @Test
  @DisplayName("初切引擎：句号+分号切分、双引号内不切、UTF-16 坐标连续覆盖原文不改写")
  void initialCutterFollowsGuideV12Rules() {
    String text = "原告主张：“被告应支付工资。被告未支付；应承担责任。”本院认为，原告请求有理；被告抗辩不成立。";
    List<InitialCutter.InitialUnit> units = InitialCutter.cut(text);

    assertEquals(3, units.size());
    assertEquals(1, units.get(0).uNo());
    assertEquals("原告主张：“被告应支付工资。被告未支付；应承担责任。”", units.get(0).text());
    assertEquals("本院认为，原告请求有理；", units.get(1).text());
    assertEquals("被告抗辩不成立。", units.get(2).text());

    // 坐标连续首尾相接且精确还原原文
    assertEquals(0, units.get(0).interval().start16());
    assertEquals(units.get(0).interval().end16(), units.get(1).interval().start16());
    assertEquals(units.get(1).interval().end16(), units.get(2).interval().start16());
    assertEquals(text.length(), units.get(2).interval().end16());
  }

  @Test
  @DisplayName("切割一致性：复现设计 §7.2.2 官方算例（d=2, m=3, diffRate=2/3, guideConsistency=2/3）")
  void cutConsistencyMatchesDesignWorkedExample() {
    CutConsistencyEvaluator.CutReport report =
        CutConsistencyEvaluator.evaluatePair(
            "rep-1", List.of(8, 20, 31), List.of(9, 20, 35), 2, 0.10);

    assertEquals(2, report.matches().size());
    assertEquals(new CutConsistencyEvaluator.MatchedPair(8, 9), report.matches().get(0));
    assertEquals(new CutConsistencyEvaluator.MatchedPair(20, 20), report.matches().get(1));
    assertEquals(List.of(31), report.unmatchedA());
    assertEquals(List.of(35), report.unmatchedB());
    assertEquals(2.0, report.diffBoundaryCount(), 1e-9);
    assertEquals(3.0, report.medianBoundaryCount(), 1e-9);
    assertEquals(2.0 / 3.0, report.diffRate(), 1e-9);
    assertEquals(2.0 / 3.0, report.guideConsistency(), 1e-9);
    assertFalse(report.guideConsistencyGate());
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, report.outcome());
  }

  @Test
  @DisplayName("切割一致性 gateAuthority：指南一致率 90% > 80% 但 SRS 差异率 20% > 10% 仍不得放行")
  void guideConsistencyAbove80CannotBypassSrsDiffRateGate() {
    // 各 10 个切点，9 个匹配、各 1 个未匹配 → 指南一致率 18/20 = 0.90 > 0.80；差异率 2/10 = 0.20 > 0.10
    List<Integer> a = List.of(10, 20, 30, 40, 50, 60, 70, 80, 90, 100);
    List<Integer> b = List.of(10, 20, 30, 40, 50, 60, 70, 80, 90, 130);

    CutConsistencyEvaluator.CutReport report =
        CutConsistencyEvaluator.evaluatePair("rep-high-guide", a, b, 2, 0.10);

    assertEquals(0.90, report.guideConsistency(), 1e-9);
    assertTrue(report.guideConsistencyGate());
    assertEquals(0.20, report.diffRate(), 1e-9);
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, report.outcome());
  }

  @Test
  @DisplayName("单份合法切割（FR-F3-11）直接通过并标注「单份，无一致性数据」")
  void singleValidCutPassesDirectly() {
    CutConsistencyEvaluator.CutReport report =
        CutConsistencyEvaluator.evaluateSingle("rep-single", List.of(12, 30), 0.10);

    assertEquals(CutConsistencyEvaluator.Outcome.PASS, report.outcome());
    assertTrue(report.singleResult());
    assertTrue(report.note().contains("单份，无一致性数据"));
  }

  @Test
  @DisplayName("多份零分母（m=0）与 P-06 颗粒度争议升级门槛：m=0 及重复 reportId 均不计入有效轮次")
  void zeroDenominatorAndProportionDisputeEscalationRules() {
    CutConsistencyEvaluator.CutReport zeroM =
        CutConsistencyEvaluator.evaluatePair("rep-zero", List.of(), List.of(), 2, 0.10);
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, zeroM.outcome());
    assertNull(zeroM.diffRate());
    assertEquals(CutConsistencyEvaluator.ZERO_DENOMINATOR_NOTE, zeroM.note());
    assertFalse(zeroM.isValidOverThresholdRound());

    CutConsistencyEvaluator.CutReport singleZeroM =
        CutConsistencyEvaluator.evaluateSingle("rep-single-zero", List.of(), 0.10);
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, singleZeroM.outcome());
    assertEquals(CutConsistencyEvaluator.ZERO_DENOMINATOR_NOTE, singleZeroM.note());

    CutConsistencyEvaluator.CutReport round1 =
        CutConsistencyEvaluator.evaluatePair(
            "rep-r1", List.of(8, 20, 31), List.of(9, 20, 35), 2, 0.10);
    CutConsistencyEvaluator.CutReport round2 =
        CutConsistencyEvaluator.evaluatePair(
            "rep-r2", List.of(8, 20, 31), List.of(9, 20, 40), 2, 0.10);

    // 1 轮有效 + 1 轮 m=0：不得升级
    assertFalse(CutConsistencyEvaluator.canEscalateProportionDispute(List.of(round1, zeroM), true));
    // 同一 reportId 重放两次：不得升级
    assertFalse(
        CutConsistencyEvaluator.canEscalateProportionDispute(List.of(round1, round1), true));
    // 未尝试重切：不得升级
    assertFalse(
        CutConsistencyEvaluator.canEscalateProportionDispute(List.of(round1, round2), false));
    // 2 轮独立有效超阈值报告 + 已尝试重切：允许正式升级颗粒度争议（P-06 / FR-F3-10）
    assertTrue(CutConsistencyEvaluator.canEscalateProportionDispute(List.of(round1, round2), true));
  }
}
