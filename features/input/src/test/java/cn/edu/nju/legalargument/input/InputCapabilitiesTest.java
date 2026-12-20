package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 指南解析与降级、三类文书抽取与 caseNo 去重、切割版编辑（拆分/合并/调边界/重排/预警）综合测试。
 */
class InputCapabilitiesTest {

  private static final Instant FIXED_TIME = Instant.parse("2026-12-20T02:00:00Z");

  private static final String FULL_15_CODES_GUIDE =
      """
      # 4. 要素类型体系
      非命题：IS 争议焦点、AS 态度声明、SS 总结性陈述、JG 判决依据、JD 判决结果、Non-O 其它非论证成分。
      命题：SF 个别事实判断、GF 一般事实判断、SM 个别规范判断、SM-C 合同及合同解释、GM-L 法律条文、GM-I 法律解释、GM-U 习惯与行业惯例、GM-M 道德与价值观念、GM-O 其他规范判断。
      # 5. 命题间关系类型
      五类关系：S 支持、A 反对、J 组合、M 匹配、I 同一。
      # 6. 法律论证结构的图示规则
      命题矩形仅序号；关系圆形：S ●、A ○、J/M ⊕、I 框内 /。
      """;

  // ==================== GuideParser 测试 ====================

  @Test
  @DisplayName("指南自动解析：三章节抽取、15 码完全一致、版本号按 封面→页眉→文件名→补录 顺序识别")
  void guideParserExtractsThreeSectionsAndResolvesVersionPriority() {
    assertEquals(
        "v1.2", GuideParser.resolveVersionNumber("法律论证指南 v1.2", "页眉 v1.1", "file_v1.0.docx", "v0.9"));
    assertEquals(
        "v1.1", GuideParser.resolveVersionNumber("无版本封面", "页眉 v1.1", "file_v1.0.docx", "v0.9"));
    assertEquals(
        "v1.0", GuideParser.resolveVersionNumber("无版本封面", null, "guide_v1.0.md", "v0.9"));
    assertEquals("v1.2", GuideParser.resolveVersionNumber("无版本封面", null, "guide.md", "v1.2"));

    GuideParser.GuideRevisionDraft draft =
        GuideParser.parseText(
            "标注指南 v1.2", null, "guide.md", FULL_15_CODES_GUIDE, "MD", null, FIXED_TIME);

    assertEquals("gRev-v1.2", draft.gRev());
    assertEquals("v1.2", draft.versionNumber());
    assertEquals(GuideParser.ExtractionMode.PARSED, draft.extractionMode());
    assertEquals(3, draft.sections().size());
    assertEquals(15, draft.extractedCodes().size());
    assertFalse(draft.bindingBlocked());
    assertEquals("PENDING_CONFIRMATION", draft.bindingState());
    assertFalse(draft.autoRewriteGuide());
    assertEquals(64, draft.fileFingerprint().length());
    assertTrue(
        draft.reportItems().stream()
            .anyMatch(i -> i.category() == GuideParser.ReportCategory.CONSISTENT));
  }

  @Test
  @DisplayName("指南解析编码冲突：合同及合同解释归入 GM 记 CODE_CONFLICT、不阻断、不自动改写")
  void guideParserFlagsContractUnderGmAsNonBlockingCodeConflict() {
    String conflictGuide =
        """
        # 4. 要素类型体系
        IS AS SS JG JD Non-O SF GF SM SM-C GM-L GM-I GM-U GM-M GM-O
        合同及合同解释：暂归入一般规范判断 GM 类。
        # 5. 命题间关系类型
        S A J M I
        # 6. 法律论证结构的图示规则
        矩形与圆形符号
        """;

    GuideParser.GuideRevisionDraft draft =
        GuideParser.parseText("指南 v1.2", null, "g.md", conflictGuide, "MD", null, FIXED_TIME);

    assertFalse(draft.bindingBlocked());
    assertEquals("PENDING_CONFIRMATION", draft.bindingState());
    assertFalse(draft.autoRewriteGuide());
    assertTrue(
        draft.reportItems().stream()
            .anyMatch(
                i ->
                    i.category() == GuideParser.ReportCategory.CODE_CONFLICT
                        && !i.blocking()
                        && i.suggestedFix().contains("SM-C")));
  }

  @Test
  @DisplayName("指南解析阻断：含 GM-C、缺图示章节或无版本号均阻断绑定")
  void guideParserBlocksOnGmCMissingSectionOrMissingVersion() {
    String withGmC =
        """
        # 4. 要素类型体系
        IS SF GM-C
        # 5. 命题间关系类型
        S A J M I
        """;

    GuideParser.GuideRevisionDraft draft =
        GuideParser.parseText("无版本号封面", null, "guide.docx", withGmC, "DOCX", null, FIXED_TIME);

    assertTrue(draft.bindingBlocked());
    assertEquals("BLOCKED", draft.bindingState());
    assertNull(draft.gRev());
    assertTrue(
        draft.reportItems().stream().anyMatch(i -> "GM-C".equals(i.code()) && i.blocking()));
    assertTrue(
        draft.reportItems().stream()
            .anyMatch(i -> "DIAGRAM_SYMBOLS".equals(i.code()) && i.blocking()));
    assertTrue(
        draft.reportItems().stream()
            .anyMatch(i -> "versionNumber".equals(i.code()) && i.blocking()));
  }

  @Test
  @DisplayName("指南降级入口：手工录入（MANUAL）与模板粘贴（TEMPLATE_PASTE）均保留指纹与修正清单")
  void guideParserSupportsManualAndTemplatePasteFallbacks() {
    GuideParser.CalibrationEntry cal =
        new GuideParser.CalibrationEntry(
            GuideParser.ReportCategory.CODE_CONFLICT,
            "GM 类",
            "SM-C",
            "u_creator",
            FIXED_TIME.toString());

    GuideParser.GuideRevisionDraft manual =
        GuideParser.fromManualEntry(
            "手工录入指南",
            "v1.2",
            "IS AS SS JG JD Non-O SF GF SM SM-C GM-L GM-I GM-U GM-M GM-O",
            "S A J M I",
            "● ○ ⊕ /",
            List.of(cal),
            FIXED_TIME);
    assertEquals(GuideParser.ExtractionMode.MANUAL, manual.extractionMode());
    assertFalse(manual.bindingBlocked());
    assertEquals(1, manual.calibrationList().size());
    assertEquals(64, manual.fileFingerprint().length());

    GuideParser.GuideRevisionDraft pasted =
        GuideParser.fromTemplatePaste(
            "模板粘贴指南", FULL_15_CODES_GUIDE, "v1.2", List.of(cal), FIXED_TIME);
    assertEquals(GuideParser.ExtractionMode.TEMPLATE_PASTE, pasted.extractionMode());
    assertFalse(pasted.bindingBlocked());
    assertEquals(1, pasted.calibrationList().size());
    assertEquals(3, pasted.sections().size());
  }

  // ==================== DocumentExtractor 测试 ====================

  @Test
  @DisplayName("普通判决书抽取：定位「本院认为」后至「判决如下」句前、保留首尾只读区间、生成段落与初始 U 单元")
  void documentExtractorLocatesAndFixesOrdinaryJudgment() {
    String fullText =
        "江苏省南京市鼓楼区人民法院\n"
            + "民事判决书\n"
            + "(2023)苏0106民初18909号\n"
            + "原告余某诉被告徐某劳务合同纠纷一案。\n"
            + "本院认为，依法成立的合同，对当事人具有法律约束力。原告已提供劳务；被告应支付报酬。\n"
            + "综上，原告请求有理，本院予以支持。\n"
            + "依照民法典相关规定，判决如下：被告于十日内支付原告劳务费。";

    assertEquals(
        "(2023)苏0106民初18909号",
        DocumentExtractor.extractCaseNo(DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, fullText));

    DocumentExtractor.LocateResult locate =
        DocumentExtractor.locateReasoningRange(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, fullText);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, locate.status());
    assertEquals(1, locate.candidates().size());

    TextInterval iv = locate.candidates().get(0).interval();
    String extracted = fullText.substring(iv.start16(), iv.end16());
    assertTrue(extracted.startsWith("依法成立的合同"));
    assertTrue(extracted.endsWith("本院予以支持。"));
    assertFalse(extracted.contains("本院认为"));
    assertFalse(extracted.contains("判决如下"));

    DocumentExtractor.DocumentMetadata meta =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
            "(2023)苏0106民初18909号",
            "江苏省南京市鼓楼区人民法院",
            "一审",
            "2023年12月28日",
            "劳务合同纠纷",
            null,
            null,
            Map.of("courtLevel", "基层"));

    DocumentExtractor.DocumentRevision rev =
        DocumentExtractor.confirmAndFix("doc_01", "dRev-1", fullText, iv, meta, FIXED_TIME, null);

    assertEquals(2, rev.readOnlyIntervals().size());
    assertEquals(2, rev.paragraphs().size());
    assertEquals(4, rev.initialUnits().size());
    // 每个初始 U 单元坐标在原文上逐字精确对应
    for (InitialCutter.InitialUnit u : rev.initialUnits()) {
      assertEquals(u.text(), fullText.substring(u.interval().start16(), u.interval().end16()));
    }
  }

  @Test
  @DisplayName("指导性案例与参考案例：定位「裁判理由」章节、提取 caseNo 与校验缺失必填项（I-04）")
  void documentExtractorHandlesGuidanceAndReferenceCases() {
    String refCase =
        "入库编号：2025-07-2-111-002\n"
            + "华阴市某股份经济合作社诉某中心租赁合同纠纷案\n"
            + "基本案情\n双方签订租赁合同。\n"
            + "裁判理由\n本案的争议焦点是：合同是否有效。依法成立的合同受法律保护。\n"
            + "裁判要旨\n依法订立的租赁合同有效。";

    assertEquals(
        "2025-07-2-111-002",
        DocumentExtractor.extractCaseNo(DocumentExtractor.DocumentType.REFERENCE_CASE, refCase));

    DocumentExtractor.LocateResult locate =
        DocumentExtractor.locateReasoningRange(DocumentExtractor.DocumentType.REFERENCE_CASE, refCase);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, locate.status());
    TextInterval iv = locate.candidates().get(0).interval();
    assertEquals(
        "本案的争议焦点是：合同是否有效。依法成立的合同受法律保护。",
        refCase.substring(iv.start16(), iv.end16()));

    // 指导性案例缺失 caseNo（未载明且未补录）→ 422 VALIDATION_FAILED，保留候选
    DocumentExtractor.DocumentMetadata missingCaseNo =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.GUIDANCE_CASE,
            "",
            null,
            null,
            null,
            null,
            "指导性案例",
            "上海中原物业顾问有限公司诉陶德华居间合同纠纷案",
            Map.of());
    InputOutcome invalid = DocumentExtractor.validateMetadata(missingCaseNo);
    assertEquals(422, invalid.httpStatus());
    assertEquals("VALIDATION_FAILED", invalid.errorCode());
    assertEquals(Boolean.TRUE, invalid.attributes().get("candidateKept"));
    assertFalse(invalid.persisted());

    // 补录「指导案例1号」后通过
    DocumentExtractor.DocumentMetadata validGuidance =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.GUIDANCE_CASE,
            "指导案例1号",
            null,
            null,
            null,
            null,
            "指导性案例",
            "上海中原物业顾问有限公司诉陶德华居间合同纠纷案",
            Map.of());
    assertEquals(200, DocumentExtractor.validateMetadata(validGuidance).httpStatus());
  }

  @Test
  @DisplayName("定位失败、多候选区间与边界调整生成新 dRev 留痕（BR-EX-01 / BR-EX-04）")
  void documentExtractorHandlesLocateFailuresMultiCandidatesAndBoundaryAdjustment() {
    DocumentExtractor.LocateResult failed =
        DocumentExtractor.locateReasoningRange(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, "这是一份没有标准锚点的普通文本。");
    assertEquals(DocumentExtractor.LocateStatus.AUTO_LOCATE_FAILED, failed.status());

    String multi =
        "一审本院认为，第一段说理。判决如下：驳回。\n二审本院认为，第二段说理。判决如下：维持原判。";
    DocumentExtractor.LocateResult multiRes =
        DocumentExtractor.locateReasoningRange(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, multi);
    assertEquals(DocumentExtractor.LocateStatus.MULTIPLE_CANDIDATES, multiRes.status());
    assertEquals(2, multiRes.candidates().size());

    // 边界调整生成新 dRev 并留痕
    DocumentExtractor.DocumentMetadata meta =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            "2025-07-2-111-002",
            null,
            null,
            null,
            null,
            "参考案例",
            "某租赁合同纠纷案",
            Map.of());
    DocumentExtractor.DocumentRevision d1 =
        DocumentExtractor.confirmAndFix(
            "doc_02", "dRev-1", multi, multiRes.candidates().get(0).interval(), meta, FIXED_TIME, null);
    DocumentExtractor.DocumentRevision d2 =
        DocumentExtractor.adjustBoundary(
            d1, "dRev-2", multi, multiRes.candidates().get(1).interval(), "人工选择二审说理段", FIXED_TIME);

    assertEquals("dRev-2", d2.dRev());
    assertNotEquals(d1.reasoningInterval(), d2.reasoningInterval());
    assertTrue(d2.boundaryChangeNote().contains("dRev-1"));
    assertTrue(d2.boundaryChangeNote().contains("二审说理段"));
  }

  @Test
  @DisplayName("caseNoPolicy 去重：跨类型不合并；同内容选用/跳过；不同内容默认另存为新版本")
  void documentExtractorEnforcesCaseNoDedupPolicy() {
    String textV1 = "裁判理由\n第一版裁判理由正文。";
    String textV2 = "裁判理由\n第二版修订裁判理由正文。";
    DocumentExtractor.DocumentMetadata meta =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            "2025-07-2-111-002",
            null,
            null,
            null,
            null,
            "参考案例",
            "某案",
            Map.of());
    DocumentExtractor.DocumentRevision existing =
        DocumentExtractor.confirmAndFix(
            "doc_r1", "dRev-1", textV1, new TextInterval(5, textV1.length()), meta, FIXED_TIME, null);

    // 跨类型不做去重合并
    DocumentExtractor.DedupDecision crossType =
        DocumentExtractor.checkDuplicate(
            DocumentExtractor.DocumentType.GUIDANCE_CASE,
            "2025-07-2-111-002",
            existing.contentHash(),
            List.of(existing));
    assertEquals(DocumentExtractor.DedupOutcome.NEW_DOCUMENT, crossType.outcome());

    // 同类型同 caseNo 同内容
    DocumentExtractor.DedupDecision same =
        DocumentExtractor.checkDuplicate(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            "2025-07-2-111-002",
            existing.contentHash(),
            List.of(existing));
    assertEquals(DocumentExtractor.DedupOutcome.SAME_CONTENT_DUPLICATE, same.outcome());
    assertEquals("USE_EXISTING", same.defaultAction());

    // 同类型同 caseNo 不同内容 → 默认另存为新版本
    DocumentExtractor.DedupDecision diff =
        DocumentExtractor.checkDuplicate(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            "2025-07-2-111-002",
            GuideParser.sha256Hex(textV2),
            List.of(existing));
    assertEquals(DocumentExtractor.DedupOutcome.DIFFERENT_CONTENT_DUPLICATE, diff.outcome());
    assertEquals("SAVE_AS_NEW", diff.defaultAction());
    assertTrue(diff.mustOffer().stream().anyMatch(s -> s.contains("另存为新版本")));
  }

  // ==================== CutRevisionEditor 测试 ====================

  @Test
  @DisplayName("切割编辑器：拆分、合并、调边界全程保留原文坐标连续覆盖并自动重排序号")
  void cutRevisionEditorSupportsSplitMergeAdjustAndAutoRenumber() {
    String reasoning = "依法成立的合同，对当事人具有法律约束力。原告已提供劳务；被告应支付报酬。";
    TextInterval bounds = new TextInterval(0, reasoning.length());
    List<InitialCutter.InitialUnit> initialUnits = InitialCutter.cut(reasoning);
    assertEquals(3, initialUnits.size());

    CutRevisionEditor.CutRevision draft =
        CutRevisionEditor.createPersonalDraft(
            "cRev_a1", "w_1", "dRev-1", "gRev-v1.2", "u_a", bounds, initialUnits);
    assertEquals(3, draft.unitCount());

    // 1. 拆分第 1 句（在逗号后拆开）
    int commaEnd = reasoning.indexOf('，') + 1;
    CutRevisionEditor.CutRevision afterSplit =
        CutRevisionEditor.split(draft, reasoning, 1, commaEnd);
    assertEquals(4, afterSplit.unitCount());
    assertEquals("依法成立的合同，", afterSplit.units().get(0).text());
    assertEquals("对当事人具有法律约束力。", afterSplit.units().get(1).text());
    assertEquals(4, afterSplit.units().get(3).ordinal());

    // 2. 合并第 3、4 句（只占一个序号）
    CutRevisionEditor.CutRevision afterMerge =
        CutRevisionEditor.merge(afterSplit, reasoning, 3, 4, "共同构成同一事实与结论");
    assertEquals(3, afterMerge.unitCount());
    assertEquals("原告已提供劳务；被告应支付报酬。", afterMerge.units().get(2).text());
    assertEquals(3, afterMerge.units().get(2).ordinal());

    // 3. 调整第 1、2 单元分界点左移 1 字符
    CutRevisionEditor.CutRevision afterAdjust =
        CutRevisionEditor.adjustBoundary(afterMerge, reasoning, 1, commaEnd - 1, "微调逗号归属");
    assertEquals("依法成立的合同", afterAdjust.units().get(0).text());
    assertEquals("，对当事人具有法律约束力。", afterAdjust.units().get(1).text());
    assertEquals(2, afterAdjust.internalCutOffsets().size());
  }

  @Test
  @DisplayName("切割预警：超 200 字 TOO_LONG、少于 8 字 TOO_SHORT、跨段 CROSS_PARAGRAPH 不阻断且提示理由")
  void cutRevisionEditorInspectsLengthAndCrossParagraphWarnings() {
    String shortClause = "本院认可。"; // 5 字 < 8
    String longClause = "甲".repeat(205) + "。"; // 206 字 > 200
    String para2 = "第二段补充说明构成完整论证要素。";
    String full = shortClause + longClause + "\n" + para2;
    TextInterval bounds = new TextInterval(0, full.length());

    CutRevisionEditor.CutRevision draft =
        CutRevisionEditor.createPersonalDraft(
            "cRev_w", "w_1", "dRev-1", "gRev-v1.2", "u_a", bounds, InitialCutter.cut(full));
    // 将后两段合并制造跨段要素
    CutRevisionEditor.CutRevision merged =
        CutRevisionEditor.merge(draft, full, 2, 3, null);

    List<CutRevisionEditor.CutWarning> warnings = CutRevisionEditor.inspectWarnings(merged);
    assertTrue(
        warnings.stream()
            .anyMatch(w -> w.code() == CutRevisionEditor.ReasonCode.TOO_SHORT && w.requiresReason()));
    assertTrue(
        warnings.stream()
            .anyMatch(w -> w.code() == CutRevisionEditor.ReasonCode.TOO_LONG && w.requiresReason()));
    assertTrue(
        warnings.stream().anyMatch(w -> w.code() == CutRevisionEditor.ReasonCode.CROSS_PARAGRAPH));

    // 补填理由后 requiresReason 变为 false，且不阻断提交
    CutRevisionEditor.CutRevision reasoned =
        CutRevisionEditor.attachReason(merged, 1, CutRevisionEditor.ReasonCode.TOO_SHORT, "独立态度声明");
    reasoned =
        CutRevisionEditor.attachReason(
            reasoned, 2, CutRevisionEditor.ReasonCode.TOO_LONG, "完整复合长句不可拆");
    assertTrue(
        CutRevisionEditor.inspectWarnings(reasoned).stream().noneMatch(CutRevisionEditor.CutWarning::requiresReason));

    CutRevisionEditor.CutRevision submitted =
        CutRevisionEditor.submitPersonal(reasoned, FIXED_TIME);
    assertTrue(submitted.submitted());
    // 已提交后只读，再次修改拒绝
    assertThrows(
        IllegalStateException.class, () -> CutRevisionEditor.split(submitted, full, 1, 2));
  }

  @Test
  @DisplayName("切割版对接一致性评估器与生成 UNIFIED 统一切割版留痕（R-CUT-11）")
  void cutRevisionIntegratesWithConsistencyEvaluatorAndUnifiedBuild() {
    String reasoning = "第一句事实认定。第二句规范引用；第三句结论认定。";
    TextInterval bounds = new TextInterval(0, reasoning.length());
    List<InitialCutter.InitialUnit> init = InitialCutter.cut(reasoning);

    CutRevisionEditor.CutRevision revA =
        CutRevisionEditor.submitPersonal(
            CutRevisionEditor.createPersonalDraft(
                "cRev_a1", "w_1", "dRev-1", "gRev-v1.2", "u_a", bounds, init),
            FIXED_TIME);
    CutRevisionEditor.CutRevision revB =
        CutRevisionEditor.submitPersonal(
            CutRevisionEditor.createPersonalDraft(
                "cRev_b1", "w_1", "dRev-1", "gRev-v1.2", "u_b", bounds, init),
            FIXED_TIME);

    CutConsistencyEvaluator.CutReport report =
        CutConsistencyEvaluator.evaluatePair(
            "rep-pair", revA.internalCutOffsets(), revB.internalCutOffsets(), 2, 0.10);
    assertEquals(CutConsistencyEvaluator.Outcome.PASS, report.outcome());
    assertEquals(0.0, report.diffRate(), 1e-9);
    assertEquals(1.0, report.guideConsistency(), 1e-9);

    CutRevisionEditor.CutRevision unified =
        CutRevisionEditor.buildUnified(
            "cRev_u1",
            "w_1",
            "dRev-1",
            "gRev-v1.2",
            "u_adj",
            bounds,
            revA.units(),
            List.of("cRev_a1", "cRev_b1"),
            List.of("一致遵循"),
            FIXED_TIME);
    assertEquals(CutRevisionEditor.Purpose.UNIFIED, unified.purpose());
    assertEquals(List.of("cRev_a1", "cRev_b1"), unified.sourceCRevs());
    assertEquals(List.of("一致遵循"), unified.principlesApplied());
  }
}
