package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link InputPlatformFacade} / {@link InMemoryInputPlatformFacade} 面向平台联调的综合单元测试。
 *
 * <p>覆盖指南导入与确认绑定、三类文书导入与去重/边界调整、个人切割草稿与提交、切割一致性校验
 * （含单份例外 FR-F3-11、m=0 零分母 T04、幂等重放不累计）与 P-06 颗粒度争议正反闭环（NC-17/19）。
 */
class InputPlatformFacadeTest {

  private static final Instant T0 = Instant.parse("2026-12-22T04:00:00Z");

  private static final String FULL_GUIDE_BODY =
      """
      # 4. 要素类型体系
      非命题：IS 争议焦点、AS 态度声明、SS 总结性陈述、JG 判决依据、JD 判决结果、Non-O 其它非论证成分。
      命题：SF 个别事实判断、GF 一般事实判断、SM 个别规范判断、SM-C 合同及合同解释、GM-L 法律条文、GM-I 法律解释、GM-U 习惯与行业惯例、GM-M 道德与价值观念、GM-O 其他规范判断。
      # 5. 命题间关系类型
      五类关系：S 支持、A 反对、J 组合、M 匹配、I 同一。
      # 6. 法律论证结构的图示规则
      命题矩形仅序号；关系圆形：S ●、A ○、J/M ⊕、I 框内 /。
      """;

  private static final String SAMPLE_JUDGMENT =
      """
      某市某区人民法院
      民事判决书
      (2026)苏0106民初9100号
      原告：甲某。被告：乙某。
      本院认为，依法成立的合同，自成立时生效。当事人应当按照约定全面履行自己的义务。本案中，原、被告之间系劳务合同关系，原告已依约提供劳务，被告应按照约定支付报酬。根据欠条可以认定，被告尚欠11000元，被告应向原告支付该款项。
      综上所述，依照《中华人民共和国民法典》第五百零二条规定，判决如下：
      一、被告乙某支付原告甲某11000元。
      """;

  private static DocumentExtractor.DocumentMetadata ordinaryMeta(String caseNo) {
    return new DocumentExtractor.DocumentMetadata(
        DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
        caseNo,
        "某市某区人民法院",
        "一审",
        "2026-03-20",
        "劳务合同纠纷",
        null,
        null,
        Map.of());
  }

  @Test
  @DisplayName("1. 指南导入、双降级入口、同号覆盖分层（NC-IN-07/18）与确认绑定")
  void guideImportDegradeDuplicateAndBindLifecycle() {
    InputPlatformFacade facade = new InMemoryInputPlatformFacade();

    // 超 20MB → 413 FILE_TOO_LARGE
    var tooLarge =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.PARSED,
                "PDF",
                InputPlatformFacade.MAX_GUIDE_SIZE_BYTES + 1,
                "指南 v1.2",
                null,
                "guide.pdf",
                FULL_GUIDE_BODY,
                null,
                null,
                null,
                null,
                List.of(),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                "u_creator",
                T0));
    assertFalse(tooLarge.ok());
    assertEquals(413, tooLarge.httpStatus());
    assertEquals("FILE_TOO_LARGE", tooLarge.errorCode());
    assertTrue(facade.listGuides().isEmpty());

    // 含非法 GM-C（位于 §4 要素类型体系）→ 422 INVALID_OPERAND 阻断零写入
    var withGmC =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.PARSED,
                "MD",
                1024,
                "指南 v1.2",
                null,
                "guide.md",
                FULL_GUIDE_BODY.replace("SM-C 合同及合同解释", "GM-C 合同及合同解释"),
                null,
                null,
                null,
                null,
                List.of(),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                "u_creator",
                T0));
    assertFalse(withGmC.ok());
    assertEquals(422, withGmC.httpStatus());
    assertEquals("INVALID_OPERAND", withGmC.errorCode());
    assertTrue(facade.listGuides().isEmpty());

    // 正常 PARSED 导入 → PENDING_CONFIRM
    var ok =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.PARSED,
                "MD",
                2048,
                "中文裁判文书指南 v1.2",
                null,
                "guide_v1.2.md",
                FULL_GUIDE_BODY,
                null,
                null,
                null,
                null,
                List.of(),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                "u_creator",
                T0));
    assertTrue(ok.ok());
    assertEquals("gRev-v1.2", ok.data().gRev());
    assertEquals(InputPlatformFacade.GuideStatus.PENDING_CONFIRM, ok.data().status());

    // 未绑定版本同号导入（未选策略）→ 422 VALIDATION_FAILED（NC-IN-07）
    var dupUnbound =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.TEMPLATE_PASTE,
                "MD",
                0,
                "模板粘贴指南",
                null,
                null,
                FULL_GUIDE_BODY,
                "v1.2",
                null,
                null,
                null,
                List.of(),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                "u_creator",
                T0.plusSeconds(10)));
    assertFalse(dupUnbound.ok());
    assertEquals(422, dupUnbound.httpStatus());
    assertEquals("VALIDATION_FAILED", dupUnbound.errorCode());
    assertEquals(Boolean.TRUE, dupUnbound.attributes().get("existingVersionKept"));

    // 确认绑定 → BOUND
    var bound = facade.confirmBindGuide("gRev-v1.2", "u_creator", T0.plusSeconds(20));
    assertTrue(bound.ok());
    assertEquals(InputPlatformFacade.GuideStatus.BOUND, bound.data().status());
    assertNotNull(bound.data().boundAtUtc());

    // 已绑定版本同号尝试 OVERWRITE → 409 STAGE_CLOSED（NC-IN-18）
    var overwriteBound =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.MANUAL,
                "MANUAL",
                0,
                "手工录入指南",
                null,
                null,
                null,
                "v1.2",
                "IS AS SS JG JD Non-O SF GF SM SM-C GM-L GM-I GM-U GM-M GM-O",
                "S A J M I",
                "矩形 圆形 ● ○ ⊕ /",
                List.of(),
                InputPlatformFacade.DuplicatePolicy.OVERWRITE,
                "u_creator",
                T0.plusSeconds(30)));
    assertFalse(overwriteBound.ok());
    assertEquals(409, overwriteBound.httpStatus());
    assertEquals("STAGE_CLOSED", overwriteBound.errorCode());

    // 已绑定版本选择 SAVE_AS_NEW → 成功生成新版本 gRev-v1.2-r2
    var saveAsNew =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.MANUAL,
                "MANUAL",
                0,
                "手工录入指南",
                null,
                null,
                null,
                "v1.2",
                "IS AS SS JG JD Non-O SF GF SM SM-C GM-L GM-I GM-U GM-M GM-O",
                "S A J M I",
                "矩形 圆形 ● ○ ⊕ /",
                List.of(),
                InputPlatformFacade.DuplicatePolicy.SAVE_AS_NEW,
                "u_creator",
                T0.plusSeconds(40)));
    assertTrue(saveAsNew.ok());
    assertEquals("gRev-v1.2-r2", saveAsNew.data().gRev());
    assertEquals(2, facade.listGuides().size());
  }

  @Test
  @DisplayName("2. 文书导入校验、扫描 PDF 拒绝、同内容/不同内容去重与边界调整新 dRev")
  void documentImportValidationDedupAndBoundaryAdjust() {
    InputPlatformFacade facade = new InMemoryInputPlatformFacade();

    // 扫描 PDF（无文本层）→ 422 FORMAT_UNSUPPORTED（NC-IN-09）
    var scannedPdf =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_1",
                "dRev-1",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "PDF",
                false,
                1,
                5,
                SAMPLE_JUDGMENT,
                null,
                ordinaryMeta("(2026)苏0106民初9100号"),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                T0));
    assertFalse(scannedPdf.ok());
    assertEquals(422, scannedPdf.httpStatus());
    assertEquals("FORMAT_UNSUPPORTED", scannedPdf.errorCode());

    // 正常导入 → 自动定位 + 固定 + 初始 U 单元
    var imported =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_1",
                "dRev-1",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                3,
                SAMPLE_JUDGMENT,
                null,
                ordinaryMeta("(2026)苏0106民初9100号"),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                T0));
    assertTrue(imported.ok());
    assertEquals(4, imported.data().revision().initialUnits().size());
    assertTrue(facade.findDocumentFullText("doc_1", "dRev-1").isPresent());

    // 同类型同案号同内容：USE_EXISTING 复用既有版本
    var sameReuse =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_dup",
                "dRev-dup",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                3,
                SAMPLE_JUDGMENT,
                null,
                ordinaryMeta("(2026)苏0106民初9100号"),
                InputPlatformFacade.DuplicatePolicy.USE_EXISTING,
                T0.plusSeconds(10)));
    assertTrue(sameReuse.ok());
    assertTrue(sameReuse.data().reusedExisting());
    assertEquals("doc_1", sameReuse.data().revision().docId());

    // 同类型同案号不同内容：默认 422 提示；选 SAVE_AS_NEW 另存新版本
    String modifiedJudgment = SAMPLE_JUDGMENT + "\n补充附注。";
    var diffPrompt =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_1",
                "dRev-1",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                3,
                modifiedJudgment,
                null,
                ordinaryMeta("(2026)苏0106民初9100号"),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                T0.plusSeconds(20)));
    assertFalse(diffPrompt.ok());
    assertEquals(422, diffPrompt.httpStatus());
    assertEquals("VALIDATION_FAILED", diffPrompt.errorCode());
    assertEquals("SAVE_AS_NEW", diffPrompt.attributes().get("defaultAction"));

    // 边界调整 → 必须有原因，生成新 dRev 并留痕
    var missingReason =
        facade.adjustDocumentBoundary(
            "doc_1",
            "dRev-1",
            "dRev-2",
            imported.data().revision().reasoningInterval(),
            "   ",
            T0.plusSeconds(30));
    assertFalse(missingReason.ok());
    assertEquals(422, missingReason.httpStatus());

    TextInterval orig = imported.data().revision().reasoningInterval();
    var adjusted =
        facade.adjustDocumentBoundary(
            "doc_1",
            "dRev-1",
            "dRev-2",
            new TextInterval(orig.start16(), orig.end16() - 1),
            "人工核对微调末句边界",
            T0.plusSeconds(35));
    assertTrue(adjusted.ok());
    assertEquals("dRev-2", adjusted.data().dRev());
    assertTrue(adjusted.data().boundaryChangeNote().contains("人工核对微调末句边界"));
  }

  @Test
  @DisplayName("3. 正向全链路：双人切割编辑提交 → 校验 PASS_DIFF_RATE → NORMAL_PASS 统一切割版")
  void fullHappyPathTwoAnnotatorsPassAndBuildUnifiedCut() {
    InputPlatformFacade facade = new InMemoryInputPlatformFacade();
    setupGuideAndDoc(facade);

    var d1 =
        facade.initPersonalCut(
            new InputPlatformFacade.InitPersonalCutRequest(
                "cRev-a1", "w_1", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_1"));
    var d2 =
        facade.initPersonalCut(
            new InputPlatformFacade.InitPersonalCutRequest(
                "cRev-a2", "w_1", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_2"));
    assertTrue(d1.ok() && d2.ok());

    // 两人对第 3 单元按同一逗号拆分
    CutRevisionEditor.CutUnit unit3 = d1.data().revision().units().get(2);
    int splitAt = unit3.interval().start16() + unit3.text().indexOf("原告已依约");
    assertTrue(facade.splitCut("cRev-a1", 3, splitAt).ok());
    assertTrue(facade.splitCut("cRev-a2", 3, splitAt).ok());

    // 提交个人切割版；提交后再写返回 409 STAGE_CLOSED
    assertTrue(facade.submitPersonalCut("cRev-a1", T0.plusSeconds(10)).ok());
    assertTrue(facade.submitPersonalCut("cRev-a2", T0.plusSeconds(15)).ok());
    var writeAfterSubmit = facade.mergeCut("cRev-a1", 1, 2, "尝试修改已提交切割版");
    assertFalse(writeAfterSubmit.ok());
    assertEquals(409, writeAfterSubmit.httpStatus());
    assertEquals("STAGE_CLOSED", writeAfterSubmit.errorCode());

    // 一致性校验：差异率 0.0 <= 0.10 → PASS_DIFF_RATE
    var verified =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_1", "rep-1", 2, 0.10));
    assertTrue(verified.ok());
    assertEquals(2, verified.data().cutCount());
    assertEquals(0.0, verified.data().diffRate(), 1e-6);
    assertEquals(1.0, verified.data().guideConsistency(), 1e-6);
    assertEquals(CutConsistencyEvaluator.Outcome.PASS, verified.data().outcome());
    assertEquals(
        InputPlatformFacade.RecommendedRoute.PASS_DIFF_RATE, verified.data().recommendedRoute());
    assertEquals(0, verified.data().verifyRounds());

    // 确认统一切割版（NORMAL_PASS）
    var unified =
        facade.buildUnifiedCut(
            new InputPlatformFacade.BuildUnifiedCutRequest(
                "cRev-unified-1",
                "w_1",
                "u_adj_1",
                "cRev-a1",
                List.of("cRev-a1", "cRev-a2"),
                List.of("一致遵循：双人切点完全一致"),
                InputPlatformFacade.UnifiedCutMode.NORMAL_PASS,
                null,
                T0.plusSeconds(30)));
    assertTrue(unified.ok());
    assertEquals(CutRevisionEditor.Purpose.UNIFIED, unified.data().unifiedCut().purpose());
    assertEquals("cRev-unified-1", facade.findUnifiedCut("w_1").orElseThrow().cRev());
  }

  @Test
  @DisplayName("4. 单份合法切割 PASS_SINGLE_RESULT 与多份零分母 m=0 独立失败出口（T04 / NC-18）")
  void singleCutPassAndZeroDenominatorFailExcludedFromRounds() {
    InputPlatformFacade facade = new InMemoryInputPlatformFacade();
    setupGuideAndDoc(facade);

    // 工作项 w_single：仅 1 人提交合法切割 → PASS_SINGLE_RESULT
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-s1", "w_single", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_1"))
            .ok());
    assertTrue(facade.submitPersonalCut("cRev-s1", T0).ok());

    var singleReport =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_single", "rep-single", 2, 0.10));
    assertTrue(singleReport.ok());
    assertEquals(1, singleReport.data().cutCount());
    assertEquals(
        InputPlatformFacade.RecommendedRoute.PASS_SINGLE_RESULT,
        singleReport.data().recommendedRoute());
    assertEquals("单份，无一致性数据", singleReport.data().latestReport().note());

    // 工作项 w_m0：两人均将全文合并为 1 个单元（内部切点=0，m=0）→ FAIL_T04，且不计入争议升级轮次
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-m0-1", "w_m0", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_1"))
            .ok());
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-m0-2", "w_m0", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_2"))
            .ok());
    assertTrue(facade.mergeCut("cRev-m0-1", 1, 4, "合并全部单元模拟零内部切点").ok());
    assertTrue(facade.mergeCut("cRev-m0-2", 1, 4, "合并全部单元模拟零内部切点").ok());
    assertTrue(facade.submitPersonalCut("cRev-m0-1", T0).ok());
    assertTrue(facade.submitPersonalCut("cRev-m0-2", T0).ok());

    var m0Report =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_m0", "rep-m0", 2, 0.10));
    assertTrue(m0Report.ok());
    assertEquals(0, m0Report.data().medianDenominator());
    assertNull(m0Report.data().diffRate());
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, m0Report.data().outcome());
    assertEquals(InputPlatformFacade.RecommendedRoute.FAIL_T04, m0Report.data().recommendedRoute());
    assertEquals(CutConsistencyEvaluator.ZERO_DENOMINATOR_NOTE, m0Report.data().latestReport().note());
    assertEquals(0, m0Report.data().verifyRounds(), "m=0 报告不得计入 P-06 争议升级轮次");
  }

  @Test
  @DisplayName("5. P-06 颗粒度争议正反闭环：一般统一版不可绕过门禁（NC-17）→ 两轮独立超阈值+重切后争议放行（NC-19）")
  void proportionDisputeEscalationGateMatchesNc17AndNc19() {
    InputPlatformFacade facade = new InMemoryInputPlatformFacade();
    setupGuideAndDoc(facade);

    // 第 1 轮：ann1 保留 4 单元（3 内部切点），ann2 合并 1..3 仅剩 2 单元（1 内部切点）→ diff=2, median=2, rate=1.0 > 0.10
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-r1-a1", "w_disp", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_1"))
            .ok());
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-r1-a2", "w_disp", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_2"))
            .ok());
    assertTrue(facade.mergeCut("cRev-r1-a2", 1, 3, "粗粒度切分").ok());
    assertTrue(facade.submitPersonalCut("cRev-r1-a1", T0).ok());
    assertTrue(facade.submitPersonalCut("cRev-r1-a2", T0).ok());

    var round1 =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_disp", "rep-round-1", 2, 0.10));
    assertTrue(round1.ok());
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, round1.data().outcome());
    assertEquals(1, round1.data().verifyRounds());
    assertFalse(round1.data().recutPerformed());

    // 同一 reportId 幂等重放不累计轮次
    var replayRound1 =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_disp", "rep-round-1", 2, 0.10));
    assertTrue(replayRound1.ok());
    assertEquals(Boolean.TRUE, replayRound1.attributes().get("idempotentReplay"));
    assertEquals(1, replayRound1.data().verifyRounds());

    // 未升级争议时：裁定者可出 ALIGNMENT_ONLY 统一版作对齐基准，但 recommendedRoute 仍 FAIL_T04（NC-17）
    var alignUnified =
        facade.buildUnifiedCut(
            new InputPlatformFacade.BuildUnifiedCutRequest(
                "cRev-align-01",
                "w_disp",
                "u_adj_1",
                "cRev-r1-a1",
                List.of("cRev-r1-a1", "cRev-r1-a2"),
                List.of("不一致择一：暂定细粒度对齐基准供重切"),
                InputPlatformFacade.UnifiedCutMode.ALIGNMENT_ONLY,
                null,
                T0.plusSeconds(10)));
    assertTrue(alignUnified.ok());
    assertEquals("cRev-align-01", alignUnified.data().verificationSnapshot().adjudicatorUnifiedCut());
    assertEquals(
        InputPlatformFacade.RecommendedRoute.FAIL_T04,
        alignUnified.data().verificationSnapshot().recommendedRoute());
    assertTrue(facade.findUnifiedCut("w_disp").isEmpty(), "ALIGNMENT_ONLY 不应作为放行用统一切割版");

    // 轮次不足 2 且未重切时尝试 DISPUTE_BENCHMARK → 409 STAGE_CLOSED（NC-17）
    var prematureDispute =
        facade.buildUnifiedCut(
            new InputPlatformFacade.BuildUnifiedCutRequest(
                "cRev-bench-premature",
                "w_disp",
                "u_adj_1",
                "cRev-r1-a1",
                List.of("cRev-r1-a1", "cRev-r1-a2"),
                List.of("尝试提前升级争议"),
                InputPlatformFacade.UnifiedCutMode.DISPUTE_BENCHMARK,
                "颗粒度分歧",
                T0.plusSeconds(15)));
    assertFalse(prematureDispute.ok());
    assertEquals(409, prematureDispute.httpStatus());
    assertEquals("STAGE_CLOSED", prematureDispute.errorCode());

    // 第 2 轮：ann2 实际重切补交（合并 2..3，仍与 ann1 差异超阈值）→ recutPerformed=true、verifyRounds=2
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-r2-a2", "w_disp", "doc_1", "dRev-1", "gRev-v1.2", "u_ann_2"))
            .ok());
    assertTrue(facade.mergeCut("cRev-r2-a2", 2, 3, "第二轮重切仍保留合并").ok());
    var recutSubmit = facade.submitPersonalCut("cRev-r2-a2", T0.plusSeconds(20));
    assertTrue(recutSubmit.ok());
    assertEquals(Boolean.TRUE, recutSubmit.attributes().get("recutPerformed"));

    var round2 =
        facade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest("w_disp", "rep-round-2", 2, 0.10));
    assertTrue(round2.ok());
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, round2.data().outcome());
    assertEquals(2, round2.data().verifyRounds());
    assertTrue(round2.data().recutPerformed());
    assertEquals(List.of("rep-round-1", "rep-round-2"), round2.data().independentReportIds());

    // 正式升级颗粒度争议并确认基准切割（NC-19）→ 200，PASS_PROPORTION_DISPUTE
    var disputeBenchmark =
        facade.buildUnifiedCut(
            new InputPlatformFacade.BuildUnifiedCutRequest(
                "cRev-bench-02",
                "w_disp",
                "u_adj_1",
                "cRev-r1-a1",
                List.of("cRev-r1-a1", "cRev-r2-a2"),
                List.of("明显违背纠正：两轮重切仍未收敛，确认细粒度基准切割"),
                InputPlatformFacade.UnifiedCutMode.DISPUTE_BENCHMARK,
                "两轮独立校验均超 10% 阈值且已重切仍未收敛，按 FR-F3-10 升级颗粒度争议",
                T0.plusSeconds(30)));
    assertTrue(disputeBenchmark.ok());
    assertTrue(disputeBenchmark.data().verificationSnapshot().proportionDisputeRaised());
    assertEquals("cRev-bench-02", disputeBenchmark.data().verificationSnapshot().adjudicatorBenchmarkCut());
    assertEquals(
        InputPlatformFacade.RecommendedRoute.PASS_PROPORTION_DISPUTE,
        disputeBenchmark.data().verificationSnapshot().recommendedRoute());
    assertEquals("cRev-bench-02", facade.findUnifiedCut("w_disp").orElseThrow().cRev());
  }

  private static void setupGuideAndDoc(InputPlatformFacade facade) {
    var g =
        facade.importGuide(
            new InputPlatformFacade.GuideImportRequest(
                GuideParser.ExtractionMode.PARSED,
                "MD",
                1024,
                "指南 v1.2",
                null,
                "guide_v1.2.md",
                FULL_GUIDE_BODY,
                null,
                null,
                null,
                null,
                List.of(),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                "u_creator",
                T0));
    assertTrue(g.ok());
    assertTrue(facade.confirmBindGuide(g.data().gRev(), "u_creator", T0).ok());

    var d =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_1",
                "dRev-1",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                2,
                SAMPLE_JUDGMENT,
                null,
                ordinaryMeta("(2026)苏0106民初9100号"),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                T0));
    assertTrue(d.ok());
  }
}
