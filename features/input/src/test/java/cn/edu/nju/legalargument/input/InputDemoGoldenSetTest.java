package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 输入域金标准演示数据包自动化校验（2 份脱敏演示文书 + 金标准切分 + 1 份已冻结命题集样例 JSON）。
 *
 * <p>对齐分工方案 V2.0 与 {@code README.md} 乙（输入域）金标准交付物清单：逐项校验原文 UTF-16 坐标、
 * {@code DocumentExtractor}、{@code InitialCutter}、{@code CutRevisionEditor}、{@code CutConsistencyEvaluator}、
 * {@code LabelDictionary} 15 码闭集以及与平台 EX-A5 / 命题域同源的 SHA-256 {@code quoteHash}。
 */
class InputDemoGoldenSetTest {

  private static final Instant FIXED_TIME = Instant.parse("2026-12-22T03:00:00Z");

  private static final Set<String> REQUIRED_PREV_FIELDS =
      Set.of(
          "pRev",
          "workId",
          "taskId",
          "dRev",
          "gRev",
          "cRev",
          "sequence",
          "status",
          "frozenAt",
          "adjudicatorId",
          "participantIds",
          "sourceSubmissionIds",
          "decisionId",
          "reason",
          "guideClauses",
          "elements",
          "labelCounts",
          "unmatchedRate",
          "schemaVersion");

  @Test
  @DisplayName("演示文书一（普通民事判决书）：自动定位裁判理由、caseNo/元数据校验、初切与双引号保护")
  void demo01OrdinaryJudgmentExtractionAndInitialCut() throws Exception {
    String fullText = readResource("demo/demo-01-ordinary-judgment.txt");
    JSONObject gold = new JSONObject(readResource("demo/demo-01-gold-cut.json"));

    assertEquals(gold.getString("documentContentHash"), GuideParser.sha256Hex(fullText));
    assertEquals(
        gold.getString("caseNo"),
        DocumentExtractor.extractCaseNo(DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, fullText));

    DocumentExtractor.LocateResult located =
        DocumentExtractor.locateReasoningRange(DocumentExtractor.DocumentType.ORDINARY_JUDGMENT, fullText);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, located.status());
    assertEquals(1, located.candidates().size());

    JSONObject expectedRange = gold.getJSONObject("documentReasoningRange");
    TextInterval actualInterval = located.candidates().get(0).interval();
    assertEquals(expectedRange.getInt("start16"), actualInterval.start16());
    assertEquals(expectedRange.getInt("end16"), actualInterval.end16());

    JSONObject metaJson = gold.getJSONObject("metadata");
    DocumentExtractor.DocumentMetadata metadata =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
            gold.getString("caseNo"),
            metaJson.getString("court"),
            metaJson.getString("trialLevel"),
            metaJson.getString("judgmentDate"),
            metaJson.getString("causeOfAction"),
            null,
            null,
            Map.of());

    DocumentExtractor.DocumentRevision revision =
        DocumentExtractor.confirmAndFix(
            gold.getString("docId"),
            gold.getString("dRev"),
            fullText,
            actualInterval,
            metadata,
            FIXED_TIME,
            null);

    assertEquals(2, revision.readOnlyIntervals().size());
    assertEquals(1, revision.paragraphs().size());

    String reasoningText = fullText.substring(actualInterval.start16(), actualInterval.end16());
    assertEquals(gold.getInt("reasoningLength16"), reasoningText.length());

    List<InitialCutter.InitialUnit> initialUnits = InitialCutter.cut(reasoningText);
    assertEquals(8, initialUnits.size(), "文书一裁判理由按句号初切应生成 8 个初始 U 单元");
    assertTrue(
        initialUnits.get(4).text().contains("“工程完工后三十日内结清全部劳务费，逾期按日万分之三计息”"),
        "中文双引号内的合同约定在初切时应保持完整不被拆断（R-CUT-02）");
  }

  @Test
  @DisplayName("演示文书一：双人个人切割版一致性 PASS、CutRevisionEditor 实操还原与 UNIFIED 金标准留痕")
  void demo01GoldPersonalCutsConsistencyAndUnifiedCut() throws Exception {
    String fullText = readResource("demo/demo-01-ordinary-judgment.txt");
    JSONObject gold = new JSONObject(readResource("demo/demo-01-gold-cut.json"));
    JSONObject range = gold.getJSONObject("documentReasoningRange");
    String reasoningText = fullText.substring(range.getInt("start16"), range.getInt("end16"));

    JSONArray personalCuts = gold.getJSONArray("personalCuts");
    assertEquals(2, personalCuts.length());

    JSONObject ann1 = personalCuts.getJSONObject(0);
    JSONObject ann2 = personalCuts.getJSONObject(1);
    List<Integer> cuts1 = extractAndVerifyInternalCuts(ann1, reasoningText);
    List<Integer> cuts2 = extractAndVerifyInternalCuts(ann2, reasoningText);

    JSONObject expectedCons = gold.getJSONObject("expectedConsistency");
    CutConsistencyEvaluator.CutReport report =
        CutConsistencyEvaluator.evaluatePair(
            "rep-demo01-01",
            cuts1,
            cuts2,
            expectedCons.getInt("toleranceChars"),
            expectedCons.getDouble("diffThreshold"));

    assertEquals(expectedCons.getInt("matchedCuts"), report.matches().size());
    assertEquals(
        expectedCons.getInt("unmatchedCuts"),
        report.unmatchedA().size() + report.unmatchedB().size());
    assertEquals(expectedCons.getDouble("medianDenominator"), report.medianBoundaryCount(), 1e-6);
    assertEquals(expectedCons.getDouble("srsDiffRate"), report.diffRate(), 1e-5);
    assertEquals(expectedCons.getDouble("guideConsistencyRate"), report.guideConsistency(), 1e-5);
    assertTrue(report.guideConsistencyGate());
    assertEquals(CutConsistencyEvaluator.Outcome.PASS, report.outcome());

    // 用真实 CutRevisionEditor 从初切逐步拆分还原至金标准 UNIFIED 切割版
    JSONObject unifiedJson = gold.getJSONObject("unifiedCut");
    List<Integer> unifiedInternalCuts = extractAndVerifyInternalCuts(unifiedJson, reasoningText);
    TextInterval localBounds = new TextInterval(0, reasoningText.length());
    CutRevisionEditor.CutRevision draft =
        CutRevisionEditor.createPersonalDraft(
            "cRev-demo01-ann1",
            gold.getString("workId"),
            gold.getString("dRev"),
            gold.getString("gRev"),
            "u_prop_ann_01",
            localBounds,
            InitialCutter.cut(reasoningText));

    for (int cutPos : unifiedInternalCuts) {
      int targetOrdinal = findContainingUnitOrdinal(draft, cutPos);
      if (targetOrdinal > 0) {
        draft = CutRevisionEditor.split(draft, reasoningText, targetOrdinal, cutPos);
      }
    }

    assertEquals(unifiedJson.getInt("unitCount"), draft.unitCount());
    assertEquals(unifiedInternalCuts, draft.internalCutOffsets());

    // 末单元「本院不予支持。」为 7 字（< 8），应触发 TOO_SHORT 预警并要求填写保留理由；补充理由后不再缺失
    List<CutRevisionEditor.CutWarning> warningsBefore = CutRevisionEditor.inspectWarnings(draft);
    assertTrue(
        warningsBefore.stream()
            .anyMatch(
                w ->
                    w.ordinal() == 16
                        && w.code() == CutRevisionEditor.ReasonCode.TOO_SHORT
                        && w.requiresReason()),
        "末单元 7 字应触发 TOO_SHORT 预警并要求填写保留理由");

    draft =
        CutRevisionEditor.attachReason(
            draft, 16, CutRevisionEditor.ReasonCode.TOO_SHORT, "裁判结论句短于8字但表达独立规范判断（指南 §7.2 表9 P13）");
    List<CutRevisionEditor.CutWarning> warningsAfter = CutRevisionEditor.inspectWarnings(draft);
    assertTrue(
        warningsAfter.stream()
            .anyMatch(
                w ->
                    w.ordinal() == 16
                        && w.code() == CutRevisionEditor.ReasonCode.TOO_SHORT
                        && !w.requiresReason()),
        "补充保留理由后 TOO_SHORT 预警不再缺失理由");

    CutRevisionEditor.CutRevision submitted1 =
        CutRevisionEditor.submitPersonal(draft, FIXED_TIME.minusSeconds(300));
    assertTrue(submitted1.submitted());

    CutRevisionEditor.CutRevision unified =
        CutRevisionEditor.buildUnified(
            unifiedJson.getString("cRev"),
            gold.getString("workId"),
            gold.getString("dRev"),
            gold.getString("gRev"),
            "u_prop_adj_01",
            localBounds,
            submitted1.units(),
            List.of("cRev-demo01-ann1", "cRev-demo01-ann2"),
            List.of("一致遵循", "不一致择一"),
            FIXED_TIME);

    assertEquals(CutRevisionEditor.Purpose.UNIFIED, unified.purpose());
    assertEquals(16, unified.unitCount());
    assertEquals(2, unified.sourceCRevs().size());
    assertEquals(2, unified.principlesApplied().size());
  }

  @Test
  @DisplayName("演示文书二（参考案例）：章节定位、分号与双引号内法条不切、PASS 与 FAIL_ALIGNING 双场景")
  void demo02ReferenceCaseExtractionDualConsistencyAndUnifiedCut() throws Exception {
    String fullText = readResource("demo/demo-02-reference-case.txt");
    JSONObject gold = new JSONObject(readResource("demo/demo-02-gold-cut.json"));

    assertEquals(gold.getString("documentContentHash"), GuideParser.sha256Hex(fullText));
    assertEquals(
        gold.getString("caseNo"),
        DocumentExtractor.extractCaseNo(DocumentExtractor.DocumentType.REFERENCE_CASE, fullText));

    DocumentExtractor.LocateResult located =
        DocumentExtractor.locateReasoningRange(DocumentExtractor.DocumentType.REFERENCE_CASE, fullText);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, located.status());
    assertEquals(1, located.candidates().size());

    JSONObject expectedRange = gold.getJSONObject("documentReasoningRange");
    TextInterval actualInterval = located.candidates().get(0).interval();
    assertEquals(expectedRange.getInt("start16"), actualInterval.start16());
    assertEquals(expectedRange.getInt("end16"), actualInterval.end16());

    JSONObject metaJson = gold.getJSONObject("metadata");
    DocumentExtractor.DocumentMetadata metadata =
        new DocumentExtractor.DocumentMetadata(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            gold.getString("caseNo"),
            null,
            null,
            null,
            null,
            metaJson.getString("caseType"),
            metaJson.getString("caseName"),
            Map.of());

    DocumentExtractor.DocumentRevision revision =
        DocumentExtractor.confirmAndFix(
            gold.getString("docId"),
            gold.getString("dRev"),
            fullText,
            actualInterval,
            metadata,
            FIXED_TIME,
            null);
    assertEquals(2, revision.paragraphs().size(), "文书二裁判理由应包含 2 个自然段");

    String reasoningText = fullText.substring(actualInterval.start16(), actualInterval.end16());
    assertEquals(gold.getInt("reasoningLength16"), reasoningText.length());

    List<InitialCutter.InitialUnit> initialUnits = InitialCutter.cut(reasoningText);
    assertEquals(6, initialUnits.size(), "文书二初切：双引号内含句号法条不切、分号处切开，共 6 单元");
    assertTrue(
        initialUnits.get(1).text().contains("“租赁期限不得超过二十年。超过二十年的，超过部分无效。”"),
        "中文双引号内的句号不得切分（R-CUT-02）");
    assertTrue(initialUnits.get(2).text().endsWith("；"), "分号处应初切（R-CUT-01）");

    JSONArray personalCuts = gold.getJSONArray("personalCuts");
    List<Integer> cuts1 = extractAndVerifyInternalCuts(personalCuts.getJSONObject(0), reasoningText);
    List<Integer> cuts2 = extractAndVerifyInternalCuts(personalCuts.getJSONObject(1), reasoningText);
    List<Integer> cuts3 = extractAndVerifyInternalCuts(personalCuts.getJSONObject(2), reasoningText);

    // 正向：ann1 vs ann2 → PASS
    JSONObject expectedPass = gold.getJSONObject("expectedConsistencyPass");
    CutConsistencyEvaluator.CutReport passReport =
        CutConsistencyEvaluator.evaluatePair(
            "rep-demo02-pass",
            cuts1,
            cuts2,
            expectedPass.getInt("toleranceChars"),
            expectedPass.getDouble("diffThreshold"));
    assertEquals(CutConsistencyEvaluator.Outcome.PASS, passReport.outcome());
    assertEquals(0.0, passReport.diffRate(), 1e-6);
    assertEquals(1.0, passReport.guideConsistency(), 1e-6);

    // 负向：ann1 vs ann3 → FAIL_ALIGNING（超阈值，计入有效超阈值轮次）
    JSONObject expectedFail = gold.getJSONObject("expectedConsistencyFailAligning");
    CutConsistencyEvaluator.CutReport failReport =
        CutConsistencyEvaluator.evaluatePair(
            "rep-demo02-fail",
            cuts1,
            cuts3,
            expectedFail.getInt("toleranceChars"),
            expectedFail.getDouble("diffThreshold"));
    assertEquals(CutConsistencyEvaluator.Outcome.FAIL_ALIGNING, failReport.outcome());
    assertTrue(failReport.isValidOverThresholdRound());
    assertEquals(expectedFail.getDouble("srsDiffRate"), failReport.diffRate(), 1e-5);
    assertEquals(expectedFail.getDouble("guideConsistencyRate"), failReport.guideConsistency(), 1e-5);

    extractAndVerifyInternalCuts(gold.getJSONObject("unifiedCut"), reasoningText);
  }

  @Test
  @DisplayName("已冻结命题集样例 JSON：19 字段完整、15 码闭集、含 IS/SM-C、全真实 UTF-16 与 SHA-256 quoteHash")
  void demo01FrozenPropositionSetMatchesContractAndExA5Hash() throws Exception {
    String fullText = readResource("demo/demo-01-ordinary-judgment.txt");
    JSONObject goldCut = new JSONObject(readResource("demo/demo-01-gold-cut.json"));
    JSONObject range = goldCut.getJSONObject("documentReasoningRange");
    String reasoningText = fullText.substring(range.getInt("start16"), range.getInt("end16"));

    JSONObject pRev = new JSONObject(readResource("demo/demo-01-frozen-pRev.json"));

    // 1. 校验 contracts/proposition/versioning.json 规定的全部 19 个 pRevRecord 字段
    for (String requiredField : REQUIRED_PREV_FIELDS) {
      assertTrue(pRev.has(requiredField), "已冻结命题集样例缺少必填字段：" + requiredField);
    }
    assertEquals("ACTIVE", pRev.getString("status"));
    assertEquals(1, pRev.getInt("sequence"));
    assertEquals(goldCut.getString("workId"), pRev.getString("workId"));
    assertEquals(goldCut.getString("dRev"), pRev.getString("dRev"));
    assertEquals(goldCut.getString("gRev"), pRev.getString("gRev"));
    assertEquals(goldCut.getJSONObject("unifiedCut").getString("cRev"), pRev.getString("cRev"));
    assertTrue(pRev.getJSONArray("participantIds").length() >= 2);
    assertFalse(pRev.getString("reason").isBlank());

    // 2. 逐条校验 elements：顺序、边界、15 码字典、真实 SHA-256 quoteHash、来源与统计
    JSONArray unifiedUnits = goldCut.getJSONObject("unifiedCut").getJSONArray("units");
    JSONArray elements = pRev.getJSONArray("elements");
    assertEquals(unifiedUnits.length(), elements.length());

    Set<String> seenIds = new HashSet<>();
    Map<String, Integer> countedLabels = new HashMap<>();
    boolean hasIssueFocus = false;
    boolean hasContractSubclass = false;

    for (int i = 0; i < elements.length(); i++) {
      JSONObject el = elements.getJSONObject(i);
      JSONObject cutUnit = unifiedUnits.getJSONObject(i);

      String elementId = el.getString("elementId");
      assertTrue(seenIds.add(elementId), "elementId 必须唯一：" + elementId);
      assertEquals(i + 1, el.getInt("displayNo"), "displayNo 必须从 1 连续递增");

      int start16 = el.getInt("start16");
      int end16 = el.getInt("end16");
      assertEquals(cutUnit.getInt("start16"), start16);
      assertEquals(cutUnit.getInt("end16"), end16);
      assertTrue(start16 >= 0 && start16 < end16 && end16 <= reasoningText.length());

      // 不得截断 UTF-16 代理对
      assertFalse(isSurrogateSplit(reasoningText, start16));
      assertFalse(isSurrogateSplit(reasoningText, end16));

      String typeCode = el.getString("typeCode");
      assertTrue(
          LabelDictionary.isValidCode(typeCode),
          "typeCode 必须属于唯一标签字典 15 码闭集，实际=" + typeCode);
      assertFalse("GM-C".equals(typeCode) || "Non".equals(typeCode));
      countedLabels.merge(typeCode, 1, Integer::sum);
      if ("IS".equals(typeCode)) {
        hasIssueFocus = true;
      }
      if ("SM-C".equals(typeCode)) {
        hasContractSubclass = true;
      }

      // 真实 SHA-256 十六进制哈希校验（与 PropositionWorkspace.hash / ExportBridge EX-A5 同源）
      String quote = reasoningText.substring(start16, end16);
      String expectedSha256 = GuideParser.sha256Hex(quote);
      assertEquals(64, el.getString("quoteHash").length(), "quoteHash 应为 64 位小写 SHA-256 十六进制");
      assertEquals(
          expectedSha256,
          el.getString("quoteHash"),
          "要素 " + elementId + " 的 quoteHash 必须与原文片段真实 SHA-256 一致");

      assertNotNull(el.getJSONObject("sourceRefs").getJSONArray("fromSubmissionIds"));
      assertTrue(el.getJSONObject("sourceRefs").getJSONArray("fromSubmissionIds").length() >= 1);
    }

    assertTrue(hasIssueFocus, "已冻结命题集样例应包含争议焦点 IS（满足 FZ-12）");
    assertTrue(hasContractSubclass, "已冻结命题集样例应包含合同子类 SM-C（FR-F4-04）");

    JSONObject labelCounts = pRev.getJSONObject("labelCounts");
    assertEquals(countedLabels.size(), labelCounts.length());
    for (Map.Entry<String, Integer> entry : countedLabels.entrySet()) {
      assertEquals(entry.getValue().intValue(), labelCounts.getInt(entry.getKey()));
    }
  }

  @Test
  @DisplayName("脱敏与去重守卫：两份演示文书已脱敏、跨类型不去重、同文书重导识别为同内容重复")
  void demoPackageIsAnonymizedAndCrossDocDedupSafe() throws Exception {
    String text1 = readResource("demo/demo-01-ordinary-judgment.txt");
    String text2 = readResource("demo/demo-02-reference-case.txt");
    JSONObject gold1 = new JSONObject(readResource("demo/demo-01-gold-cut.json"));
    JSONObject gold2 = new JSONObject(readResource("demo/demo-02-gold-cut.json"));

    assertTrue(text1.contains("已脱敏"), "文书一应明确标注已脱敏");
    assertTrue(text2.contains("已脱敏"), "文书二应明确标注已脱敏");

    JSONObject r1 = gold1.getJSONObject("documentReasoningRange");
    JSONObject m1 = gold1.getJSONObject("metadata");
    DocumentExtractor.DocumentRevision rev1 =
        DocumentExtractor.confirmAndFix(
            gold1.getString("docId"),
            gold1.getString("dRev"),
            text1,
            new TextInterval(r1.getInt("start16"), r1.getInt("end16")),
            new DocumentExtractor.DocumentMetadata(
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                gold1.getString("caseNo"),
                m1.getString("court"),
                m1.getString("trialLevel"),
                m1.getString("judgmentDate"),
                m1.getString("causeOfAction"),
                null,
                null,
                Map.of()),
            FIXED_TIME,
            null);

    DocumentExtractor.DedupDecision sameDoc =
        DocumentExtractor.checkDuplicate(
            DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
            gold1.getString("caseNo"),
            GuideParser.sha256Hex(text1),
            List.of(rev1));
    assertEquals(DocumentExtractor.DedupOutcome.SAME_CONTENT_DUPLICATE, sameDoc.outcome());

    DocumentExtractor.DedupDecision secondDoc =
        DocumentExtractor.checkDuplicate(
            DocumentExtractor.DocumentType.REFERENCE_CASE,
            gold2.getString("caseNo"),
            GuideParser.sha256Hex(text2),
            List.of(rev1));
    assertEquals(DocumentExtractor.DedupOutcome.NEW_DOCUMENT, secondDoc.outcome());
  }

  @Test
  @DisplayName("issue #62 跨域坐标回归：demo-01 全文绝对 cRev → 单次局部化 [0,34) 与 16/16 quoteHash 一致，且已局部输入不二次减")
  void demo01AbsoluteCutToPropositionBindingLocalizesOnceAndMatches16QuoteHashes() throws Exception {
    String fullText = readResource("demo/demo-01-ordinary-judgment.txt");
    JSONObject gold = new JSONObject(readResource("demo/demo-01-gold-cut.json"));
    JSONObject pRev = new JSONObject(readResource("demo/demo-01-frozen-pRev.json"));
    JSONObject range = gold.getJSONObject("documentReasoningRange");
    int rStart = range.getInt("start16");
    int rEnd = range.getInt("end16");
    assertEquals(310, rStart);
    assertEquals(641, rEnd);

    InMemoryInputPlatformFacade facade = new InMemoryInputPlatformFacade();
    JSONObject m1 = gold.getJSONObject("metadata");
    var imported =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                "doc_demo_01",
                "dRev-demo-01",
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                2,
                fullText,
                null,
                new DocumentExtractor.DocumentMetadata(
                    DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                    gold.getString("caseNo"),
                    m1.getString("court"),
                    m1.getString("trialLevel"),
                    m1.getString("judgmentDate"),
                    m1.getString("causeOfAction"),
                    null,
                    null,
                    Map.of()),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                FIXED_TIME));
    assertTrue(imported.ok());

    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-abs-a1", "w_demo_01_abs", "doc_demo_01", "dRev-demo-01", "gRev-v1.2", "u_ann_1"))
            .ok());
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    "cRev-abs-a2", "w_demo_01_abs", "doc_demo_01", "dRev-demo-01", "gRev-v1.2", "u_ann_2"))
            .ok());

    // 在全文绝对坐标系（rStart + localOffset）上将两份草稿拆分至与 demo-01 金标准一致
    String reasoningText = fullText.substring(rStart, rEnd);
    List<Integer> localCuts =
        extractAndVerifyInternalCuts(gold.getJSONObject("unifiedCut"), reasoningText);
    for (int localCut : localCuts) {
      int absCut = rStart + localCut;
      for (String cRev : List.of("cRev-abs-a1", "cRev-abs-a2")) {
        CutRevisionEditor.CutRevision cur = facade.findCutRevision(cRev).orElseThrow();
        int ord = findContainingUnitOrdinal(cur, absCut);
        if (ord > 0) {
          assertTrue(facade.splitCut(cRev, ord, absCut).ok());
        }
      }
    }

    assertTrue(facade.submitPersonalCut("cRev-abs-a1", FIXED_TIME).ok());
    assertTrue(facade.submitPersonalCut("cRev-abs-a2", FIXED_TIME).ok());
    assertTrue(
        facade
            .verifyCutConsistency(
                new InputPlatformFacade.VerifyCutRequest("w_demo_01_abs", "rep-abs-1", 2, 0.10))
            .ok());
    assertTrue(
        facade
            .buildUnifiedCut(
                new InputPlatformFacade.BuildUnifiedCutRequest(
                    "cRev-abs-unified",
                    "w_demo_01_abs",
                    "u_adj_1",
                    "cRev-abs-a1",
                    List.of("cRev-abs-a1", "cRev-abs-a2"),
                    List.of("一致遵循：双人切点一致"),
                    InputPlatformFacade.UnifiedCutMode.NORMAL_PASS,
                    null,
                    FIXED_TIME))
            .ok());

    // 1. 全文绝对 cRev 经唯一局部化入口投影为 REASONING_LOCAL
    var exported = facade.exportUnifiedCutForBinding("w_demo_01_abs");
    assertTrue(exported.ok());
    InputPlatformFacade.PropositionBindingCutPayload payload = exported.data();
    assertEquals(CutRevisionEditor.CoordinateBasis.REASONING_LOCAL, payload.coordinateBasis());
    assertEquals(new TextInterval(310, 641), payload.reasoningRange());
    assertEquals(reasoningText, payload.reasoningText());
    assertEquals(16, payload.cutUnits().size());

    // 首条 IS 局部 [0, 34) 对应全文 [310, 344)
    CutRevisionEditor.CutUnit first = payload.cutUnits().get(0);
    assertEquals(0, first.interval().start16());
    assertEquals(34, first.interval().end16());
    assertEquals(fullText.substring(310, 344), first.text());

    // 16/16 真实 SHA-256 quoteHash 逐条匹配 demo-01-frozen-pRev.json
    JSONArray pRevElements = pRev.getJSONArray("elements");
    assertEquals(16, pRevElements.length());
    for (int i = 0; i < 16; i++) {
      CutRevisionEditor.CutUnit u = payload.cutUnits().get(i);
      JSONObject el = pRevElements.getJSONObject(i);
      assertEquals(el.getInt("start16"), u.interval().start16());
      assertEquals(el.getInt("end16"), u.interval().end16());
      assertEquals(el.getString("quoteHash"), GuideParser.sha256Hex(u.text()));
      assertEquals(
          fullText.substring(rStart + u.interval().start16(), rStart + u.interval().end16()),
          u.text());
    }

    // 2. 幂等守卫：已局部化的 CutRevision 传入 REASONING_LOCAL 时绝不被二次减去 rStart
    CutRevisionEditor.CutRevision alreadyLocal =
        CutRevisionEditor.buildUnified(
            "cRev-local-demo01",
            "w_demo_01_abs",
            "dRev-demo-01",
            "gRev-v1.2",
            "u_adj_1",
            new TextInterval(0, reasoningText.length()),
            payload.cutUnits(),
            List.of("cRev-abs-a1"),
            List.of("已局部化样本"),
            FIXED_TIME);
    List<CutRevisionEditor.CutUnit> reLocalized =
        CutRevisionEditor.localizeToReasoning(
            alreadyLocal,
            payload.reasoningRange(),
            payload.reasoningText(),
            CutRevisionEditor.CoordinateBasis.REASONING_LOCAL);
    assertEquals(16, reLocalized.size());
    assertEquals(0, reLocalized.get(0).interval().start16());
    assertEquals(34, reLocalized.get(0).interval().end16());
    assertEquals(payload.cutUnits(), reLocalized);
  }

  @Test
  @DisplayName("教学候选冻结样本：demo-02 与 demo-03（指导性案例）19 字段、GF/GM-I 覆盖及全真实 SHA-256 核验")
  void demo02AndDemo03FrozenPropositionSetsCoverAllTypesIncludingGfAndGmI() throws Exception {
    // 1. 核验 demo-02-frozen-pRev.json
    verifyFrozenSample(
        "demo/demo-02-reference-case.txt",
        "demo/demo-02-gold-cut.json",
        "demo/demo-02-frozen-pRev.json",
        DocumentExtractor.DocumentType.REFERENCE_CASE,
        Set.of("IS", "GM-L", "SF", "SM"));

    // 2. 核验 demo-03（GUIDANCE_CASE，补齐 FR-F9-05 要求的 GF 与 GM-I）
    verifyFrozenSample(
        "demo/demo-03-guidance-case.txt",
        "demo/demo-03-gold-cut.json",
        "demo/demo-03-frozen-pRev.json",
        DocumentExtractor.DocumentType.GUIDANCE_CASE,
        Set.of("IS", "SM-C", "GM-I", "GF", "GM-L", "SF", "SM"));
  }

  private static void verifyFrozenSample(
      String textPath,
      String goldCutPath,
      String frozenPath,
      DocumentExtractor.DocumentType expectedType,
      Set<String> expectedTypesCovered)
      throws Exception {
    String fullText = readResource(textPath);
    JSONObject gold = new JSONObject(readResource(goldCutPath));
    JSONObject pRev = new JSONObject(readResource(frozenPath));

    assertEquals(gold.getString("documentContentHash"), GuideParser.sha256Hex(fullText));
    assertEquals(gold.getString("caseNo"), DocumentExtractor.extractCaseNo(expectedType, fullText));

    DocumentExtractor.LocateResult located =
        DocumentExtractor.locateReasoningRange(expectedType, fullText);
    assertEquals(DocumentExtractor.LocateStatus.LOCATED, located.status());
    JSONObject range = gold.getJSONObject("documentReasoningRange");
    int rStart = range.getInt("start16");
    int rEnd = range.getInt("end16");
    assertEquals(rStart, located.candidates().get(0).interval().start16());
    assertEquals(rEnd, located.candidates().get(0).interval().end16());

    String reasoningText = fullText.substring(rStart, rEnd);
    assertEquals(gold.getInt("reasoningLength16"), reasoningText.length());
    extractAndVerifyInternalCuts(gold.getJSONObject("unifiedCut"), reasoningText);

    for (String requiredField : REQUIRED_PREV_FIELDS) {
      assertTrue(pRev.has(requiredField), frozenPath + " 缺少必填字段：" + requiredField);
    }
    assertEquals("ACTIVE", pRev.getString("status"));
    assertEquals(gold.getString("dRev"), pRev.getString("dRev"));
    assertEquals(gold.getJSONObject("unifiedCut").getString("cRev"), pRev.getString("cRev"));

    JSONArray units = gold.getJSONObject("unifiedCut").getJSONArray("units");
    JSONArray elements = pRev.getJSONArray("elements");
    assertEquals(units.length(), elements.length());

    Map<String, Integer> counted = new HashMap<>();
    Set<String> seenIds = new HashSet<>();
    for (int i = 0; i < elements.length(); i++) {
      JSONObject el = elements.getJSONObject(i);
      JSONObject u = units.getJSONObject(i);
      assertTrue(seenIds.add(el.getString("elementId")));
      assertEquals(i + 1, el.getInt("displayNo"));
      int s = el.getInt("start16");
      int e = el.getInt("end16");
      assertEquals(u.getInt("start16"), s);
      assertEquals(u.getInt("end16"), e);

      String code = el.getString("typeCode");
      assertTrue(LabelDictionary.isValidCode(code), "非法标签编码：" + code);
      counted.merge(code, 1, Integer::sum);

      String localSlice = reasoningText.substring(s, e);
      String fullSlice = fullText.substring(rStart + s, rStart + e);
      assertEquals(localSlice, fullSlice);
      assertEquals(GuideParser.sha256Hex(localSlice), el.getString("quoteHash"));
    }

    for (String reqCode : expectedTypesCovered) {
      assertTrue(counted.containsKey(reqCode), frozenPath + " 应覆盖标签类型：" + reqCode);
    }
    JSONObject labelCounts = pRev.getJSONObject("labelCounts");
    assertEquals(counted.size(), labelCounts.length());
    for (Map.Entry<String, Integer> entry : counted.entrySet()) {
      assertEquals(entry.getValue().intValue(), labelCounts.getInt(entry.getKey()));
    }
  }

  private static List<Integer> extractAndVerifyInternalCuts(JSONObject cutObj, String reasoningText)
      throws Exception {
    JSONArray units = cutObj.getJSONArray("units");
    assertEquals(cutObj.getInt("unitCount"), units.length());

    int expectedStart = 0;
    int totalLen = 0;
    List<Integer> internalCuts = new ArrayList<>();
    for (int i = 0; i < units.length(); i++) {
      JSONObject u = units.getJSONObject(i);
      assertEquals(i + 1, u.getInt("ordinal"));
      int start = u.getInt("start16");
      int end = u.getInt("end16");
      assertEquals(expectedStart, start, "切割单元必须首尾相接无空洞无重叠");
      assertTrue(end > start && end <= reasoningText.length());
      assertFalse(isSurrogateSplit(reasoningText, start));
      assertFalse(isSurrogateSplit(reasoningText, end));
      totalLen += (end - start);
      expectedStart = end;
      if (i < units.length() - 1) {
        internalCuts.add(end);
      }
    }
    assertEquals(reasoningText.length(), expectedStart, "末单元终点必须覆盖至裁判理由末尾");
    double actualAvg = Math.round(((double) totalLen / units.length()) * 100.0) / 100.0;
    assertEquals(cutObj.getDouble("avgLength"), actualAvg, 0.01);
    return internalCuts;
  }

  private static int findContainingUnitOrdinal(CutRevisionEditor.CutRevision rev, int cutPos) {
    for (CutRevisionEditor.CutUnit u : rev.units()) {
      if (cutPos > u.interval().start16() && cutPos < u.interval().end16()) {
        return u.ordinal();
      }
    }
    return -1;
  }

  private static boolean isSurrogateSplit(String text, int offset16) {
    return offset16 > 0
        && offset16 < text.length()
        && Character.isHighSurrogate(text.charAt(offset16 - 1))
        && Character.isLowSurrogate(text.charAt(offset16));
  }

  private static String readResource(String path) throws IOException {
    try (InputStream in = InputDemoGoldenSetTest.class.getClassLoader().getResourceAsStream(path)) {
      assertNotNull(in, "缺少测试资源：" + path);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
  }
}
