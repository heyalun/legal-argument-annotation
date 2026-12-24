package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.CutRevisionEditor;
import cn.edu.nju.legalargument.input.DocumentExtractor;
import cn.edu.nju.legalargument.input.GuideParser;
import cn.edu.nju.legalargument.input.InMemoryInputPlatformFacade;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * issue #62 跨域回归：真实输入域 demo-01 全文绝对 cRev → {@code PlatformKernel.bindProposition}
 * 经 {@code PropositionBindingAdapter} 单次局部化为理由局部坐标（首条 [0,34)，全文 [310,344)），
 * 16/16 要素区间与 SHA-256 {@code quoteHash} 对齐 demo-01-frozen-pRev.json；已局部化投影原样透传
 * 不二次减偏移；绑定后经真实 T06 冻结、T07 提交、T08 零关系定稿与 JSON 导出仍保持 16/16 一致。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformDemo01BindingCrossDomainTest {

  private static final Instant FIXED_TIME = Instant.parse("2026-12-23T00:00:00Z");
  private static final Set<String> ENABLED = PropositionTestSupport.ENABLED;

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private PlatformKernel kernel;
  @Autowired private ObjectMapper mapper;
  @Autowired private InputPlatformFacade inputFacade;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("creator", "TASK_CREATOR");
    putActor("p1", "PROPOSITION_ANNOTATOR");
    putActor("p2", "PROPOSITION_ANNOTATOR");
    putActor("pa", "PROPOSITION_ADJUDICATOR");
    putActor("r1", "RELATION_ANNOTATOR");
    putActor("r2", "RELATION_ANNOTATOR");
    putActor("ra", "RELATION_ADJUDICATOR");
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  @Test
  void demo01AbsoluteAndLocalCutFreezeFinalizeExportKeep16QuoteHashes() throws Exception {
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    JsonNode frozen = mapper.readTree(readFixture("demo-01-frozen-pRev.json"));
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    int rEnd = gold.path("documentReasoningRange").path("end16").asInt();
    assertEquals(310, rStart);
    assertEquals(641, rEnd);
    String reasoningText = fullText.substring(rStart, rEnd);
    assertEquals(gold.path("reasoningLength16").asInt(), reasoningText.length());
    assertEquals(GuideParser.sha256Hex(fullText), gold.path("documentContentHash").asText());

    String workId = publishDemoTask("demo-abs");
    WorkItem work = store.work(workId);
    assertEquals("doc_demo_01", work.docId);
    assertEquals("dRev-demo-01", work.dRev);
    assertEquals("gRev-v1.2", work.gRev);

    InputCut input =
        buildInputCut(
            new InMemoryInputPlatformFacade(),
            "abs",
            workId,
            "doc_demo_01",
            "dRev-demo-01",
            fullText,
            gold,
            reasoningText);
    CutRevisionEditor.CutRevision absoluteUnified = input.absoluteUnified();
    assertEquals(new TextInterval(rStart, rStart + 34), absoluteUnified.units().get(0).interval());

    // 1. 输入门面局部投影（REASONING_LOCAL）经内核绑定：原样透传，不二次减偏移
    InputPlatformFacade.PropositionBindingCutPayload payload = input.payload();
    PropositionBinding localBinding = kernel.bindProposition(work.taskId, payload, ENABLED);
    assertEquals(workId, localBinding.workId);
    assertEquals("doc_demo_01", localBinding.docId);
    assertEquals("dRev-demo-01", localBinding.dRev);
    assertEquals("gRev-v1.2", localBinding.gRev);
    assertEquals(reasoningText, localBinding.text);
    assertDemoElementsLocalized(localBinding, frozen, reasoningText, fullText, rStart);

    // 2. 全文绝对 cRev 经内核绑定适配层恰好减一次：首条 [310,344) → 局部 [0,34)
    List<TextInterval> absoluteIntervals =
        absoluteUnified.units().stream().map(CutRevisionEditor.CutUnit::interval).toList();
    PropositionBinding binding =
        kernel.bindProposition(
            workId,
            work.taskId,
            work.docId,
            work.dRev,
            work.gRev,
            absoluteUnified.cRev(),
            fullText,
            new TextInterval(rStart, rEnd),
            absoluteIntervals,
            null,
            ENABLED);
    assertEquals(reasoningText, binding.text);
    assertEquals(absoluteUnified.cRev(), binding.cRev);
    assertDemoElementsLocalized(binding, frozen, reasoningText, fullText, rStart);
    assertEquals(
        payload.cutUnits().stream().map(CutRevisionEditor.CutUnit::interval).toList(),
        binding.cutUnits,
        "绝对与局部两路绑定应得到同一组理由局部切割单元");

    // 3. 绑定后经真实冻结、定稿与导出保持 16/16 一致
    binding.draft = new ArrayList<>(demoElements(frozen));
    binding.decisionDraft =
        new PropositionWorkspace.DecisionDraft(
            frozen.path("decisionId").asText(),
            frozen.path("reason").asText(),
            textList(frozen.path("guideClauses")));

    WorkItem current = store.work(workId);
    current.state = "CUT_VERIFYING";
    MvcResult cutPassed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "demo-cut",
            current.etag(),
            "{}");
    assertEquals(200, cutPassed.getResponse().getStatus(), raw(cutPassed));
    draft("d_prop_p1", workId, "p1", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    draft("d_prop_p2", workId, "p2", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    assertEquals(200, submit(workId, "p1", "demo-sp1", "d_prop_p1").getResponse().getStatus());
    assertEquals(200, submit(workId, "p2", "demo-sp2", "d_prop_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    String submissionDigest =
        getJson("/api/v1/annotation/works/" + workId, "pa").path("submissionDigest").asText();
    MvcResult frozenRes =
        postJson(
            "/api/v1/annotation/works/" + workId + "/freeze",
            "pa",
            "demo-freeze",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + submissionDigest + "\"}");
    assertEquals(200, frozenRes.getResponse().getStatus(), raw(frozenRes));
    String pRev = json(frozenRes).path("pRev").asText();
    assertTrue(pRev.startsWith("pRev-"), raw(frozenRes));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);

    MvcResult frozenRead =
        mvc.perform(
                get("/api/v1/annotation/works/" + workId + "/frozen-propositions?rev=" + pRev)
                    .header("X-Actor-Id", "r1"))
            .andReturn();
    assertEquals(200, frozenRead.getResponse().getStatus(), raw(frozenRead));
    JsonNode frozenView = json(frozenRead);
    assertEquals("REASONING_LOCAL", frozenView.path("coordinateBasis").asText());
    assertEquals(absoluteUnified.cRev(), frozenView.path("cRev").asText());
    assertEquals(16, frozenView.path("elements").size());
    for (int i = 0; i < 16; i++) {
      JsonNode expected = frozen.path("elements").get(i);
      JsonNode actual = frozenView.path("elements").get(i);
      assertEquals(expected.path("elementId").asText(), actual.path("elementId").asText());
      assertEquals(expected.path("start16").asInt(), actual.path("start16").asInt());
      assertEquals(expected.path("end16").asInt(), actual.path("end16").asInt());
      assertEquals(expected.path("typeCode").asText(), actual.path("typeCode").asText());
      assertEquals(expected.path("quoteHash").asText(), actual.path("quoteHash").asText());
    }

    draft("d_rel_r1", workId, "r1", "RELATION", "ANNOTATE_RELATION", pRev);
    draft("d_rel_r2", workId, "r2", "RELATION", "ANNOTATE_RELATION", pRev);
    assertEquals(200, submit(workId, "r1", "demo-sr1", "d_rel_r1").getResponse().getStatus());
    assertEquals(200, submit(workId, "r2", "demo-sr2", "d_rel_r2").getResponse().getStatus());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    String relationDigest =
        getJson("/api/v1/annotation/works/" + workId, "ra")
            .path("relationSubmissionDigest")
            .asText();
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "demo-finalize",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + relationDigest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);

    MvcResult exported =
        postJson(
            "/api/v1/annotation/exports",
            "creator",
            "demo-export",
            null,
            "{\"workId\":\""
                + workId
                + "\",\"format\":\"JSON\",\"contentItem\":\"MERGED_RESULT\",\"range\":\"SINGLE_DOCUMENT\"}");
    assertEquals(200, exported.getResponse().getStatus(), raw(exported));
    String jobId = json(exported).path("jobId").asText();
    MvcResult download =
        mvc.perform(
                get("/api/v1/annotation/exports/" + jobId + "/files/1")
                    .header("X-Actor-Id", "creator"))
            .andReturn();
    assertEquals(200, download.getResponse().getStatus(), raw(download));
    JsonNode exportedJson = mapper.readTree(download.getResponse().getContentAsByteArray());
    assertEquals(pRev, exportedJson.path("pRev").asText());
    assertEquals(reasoningText, exportedJson.path("document").path("text").asText());
    assertEquals(16, exportedJson.path("elements").size());
    for (int i = 0; i < 16; i++) {
      JsonNode expected = frozen.path("elements").get(i);
      JsonNode actual = exportedJson.path("elements").get(i);
      int s = expected.path("start16").asInt();
      int e = expected.path("end16").asInt();
      String localSlice = reasoningText.substring(s, e);
      assertEquals(expected.path("elementId").asText(), actual.path("elementId").asText());
      assertEquals(s, actual.path("start16").asInt());
      assertEquals(e, actual.path("end16").asInt());
      assertEquals(expected.path("typeCode").asText(), actual.path("typeCode").asText());
      assertEquals(expected.path("quoteHash").asText(), actual.path("quoteHash").asText());
      assertEquals(localSlice, actual.path("quote").asText());
      assertEquals(localSlice, fullText.substring(rStart + s, rStart + e));
      assertEquals(expected.path("quoteHash").asText(), GuideParser.sha256Hex(localSlice));
    }
  }

  @Test
  void cutVerifyPassCreatesBindingFromConfirmedInputUnifiedCut() throws Exception {
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    JsonNode frozen = mapper.readTree(readFixture("demo-01-frozen-pRev.json"));
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    int rEnd = gold.path("documentReasoningRange").path("end16").asInt();
    String reasoningText = fullText.substring(rStart, rEnd);
    String docId = "doc_formal_binding_auto";
    String dRev = "dRev-formal-binding-auto";

    String workId = publishTask("auto-bind", docId, dRev);
    WorkItem work = store.work(workId);
    InputCut input =
        buildInputCut(
            inputFacade, "auto", workId, docId, dRev, fullText, gold, reasoningText);
    assertEquals(input.payload().cRev(), input.absoluteUnified().cRev());

    work.state = "CUT_VERIFYING";
    MvcResult cutPassed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "auto-bind-cut",
            work.etag(),
            "{}");
    assertEquals(200, cutPassed.getResponse().getStatus(), raw(cutPassed));

    PropositionBinding binding = store.propositionBinding(workId);
    assertNotNull(binding, "输入域统一切割版存在时 cut-verify-pass 应自动创建命题绑定");
    assertEquals(input.payload().cRev(), binding.cRev);
    assertEquals(input.payload().cRev(), work.unifiedCutVersion);
    assertEquals(work.taskId, binding.taskId);
    assertEquals(docId, binding.docId);
    assertEquals(dRev, binding.dRev);
    assertEquals(work.gRev, binding.gRev);
    assertEquals(Set.copyOf(store.task(work.taskId).enabledLabelCodes), binding.enabledLabelCodes);
    assertDemoElementsLocalized(binding, frozen, reasoningText, fullText, rStart);
  }

  @Test
  void cutVerifyPassRejectsMismatchedUnifiedCutProjectionWithoutSideEffects() throws Exception {
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    int rEnd = gold.path("documentReasoningRange").path("end16").asInt();
    String reasoningText = fullText.substring(rStart, rEnd);
    String workId = publishTask("auto-mismatch", "doc_formal_binding_mismatch", "dRev-auto-mismatch");
    buildInputCut(
        inputFacade,
        "mismatch",
        workId,
        "doc_formal_binding_other",
        "dRev-auto-mismatch-other",
        fullText,
        gold,
        reasoningText);

    WorkItem work = store.work(workId);
    work.state = "CUT_VERIFYING";
    long revisionBefore = work.revision;
    MvcResult failed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "auto-mismatch-cut",
            work.etag(),
            "{}");
    assertEquals(409, failed.getResponse().getStatus(), raw(failed));
    assertEquals("BASE_CHANGED", json(failed).path("error").path("code").asText());
    assertEquals("CUT_VERIFYING", work.state);
    assertEquals(revisionBefore, work.revision);
    assertNull(work.unifiedCutVersion);
    assertNull(store.propositionBinding(workId));
  }

  private void assertDemoElementsLocalized(
      PropositionBinding binding,
      JsonNode frozen,
      String reasoningText,
      String fullText,
      int rStart) {
    JsonNode elements = frozen.path("elements");
    assertEquals(16, elements.size());
    assertEquals(16, binding.cutUnits.size());
    assertEquals(new TextInterval(0, 34), binding.cutUnits.get(0));
    for (int i = 0; i < 16; i++) {
      JsonNode el = elements.get(i);
      int s = el.path("start16").asInt();
      int e = el.path("end16").asInt();
      assertEquals(new TextInterval(s, e), binding.cutUnits.get(i));
      String localSlice = reasoningText.substring(s, e);
      assertEquals(localSlice, binding.text.substring(s, e));
      assertEquals(localSlice, fullText.substring(rStart + s, rStart + e));
      assertEquals(el.path("quoteHash").asText(), PropositionWorkspace.hash(localSlice));
      assertEquals(el.path("quoteHash").asText(), GuideParser.sha256Hex(localSlice));
    }
  }

  @Test
  void cutVerifyPassUsesInputSnapshotOverThresholdToEnterAligning() throws Exception {
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    String reasoningText = reasoningText(fullText, gold);
    String docId = "doc_cut_snapshot_fail";
    String dRev = "dRev-cut-snapshot-fail";
    String workId = publishTask("cut-snap-fail", docId, dRev);
    WorkItem work = store.work(workId);

    importDemoDocument(inputFacade, "snapfail", docId, dRev, fullText, gold);
    submitDemoCut(inputFacade, "cRev-snapfail-a1", workId, docId, dRev, "u_ann_1", gold, reasoningText, 0);
    submitDemoCut(inputFacade, "cRev-snapfail-b1", workId, docId, dRev, "u_ann_2", gold, reasoningText, 2);
    var verified =
        inputFacade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest(workId, "rep-snapfail-1", 2, 0.10));
    assertTrue(verified.ok(), verified.message());
    assertEquals(
        cn.edu.nju.legalargument.input.CutConsistencyEvaluator.Outcome.FAIL_ALIGNING,
        verified.data().outcome());

    work.state = "CUT_VERIFYING";
    MvcResult failed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "snapfail-cut",
            work.etag(),
            "{}");
    assertEquals(200, failed.getResponse().getStatus(), raw(failed));
    assertEquals("FAIL_ALIGNING", json(failed).path("route").asText());
    assertEquals("CUT_ALIGNING", work.state);
  }

  @Test
  void cutVerifyPassFollowsInputSnapshotDisputeBenchmarkToRelease() throws Exception {
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    String reasoningText = reasoningText(fullText, gold);
    String docId = "doc_cut_snapshot_dispute";
    String dRev = "dRev-cut-snapshot-dispute";
    String workId = publishTask("cut-snap-dispute", docId, dRev);
    WorkItem work = store.work(workId);

    importDemoDocument(inputFacade, "snapdispute", docId, dRev, fullText, gold);
    submitDemoCut(inputFacade, "cRev-snapdispute-a1", workId, docId, dRev, "u_ann_1", gold, reasoningText, 0);
    submitDemoCut(inputFacade, "cRev-snapdispute-b1", workId, docId, dRev, "u_ann_2", gold, reasoningText, 2);
    assertTrue(
        inputFacade
            .verifyCutConsistency(
                new InputPlatformFacade.VerifyCutRequest(workId, "rep-snapdispute-1", 2, 0.10))
            .ok());

    work.state = "CUT_VERIFYING";
    MvcResult firstPass =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "snapdispute-cut-1",
            work.etag(),
            "{}");
    assertEquals(200, firstPass.getResponse().getStatus(), raw(firstPass));
    assertEquals("FAIL_ALIGNING", json(firstPass).path("route").asText());
    assertEquals("CUT_ALIGNING", work.state);

    submitDemoCut(inputFacade, "cRev-snapdispute-a2", workId, docId, dRev, "u_ann_1", gold, reasoningText, 0);
    submitDemoCut(inputFacade, "cRev-snapdispute-b2", workId, docId, dRev, "u_ann_2", gold, reasoningText, 2);
    var secondVerified =
        inputFacade.verifyCutConsistency(
            new InputPlatformFacade.VerifyCutRequest(workId, "rep-snapdispute-2", 2, 0.10));
    assertTrue(secondVerified.ok(), secondVerified.message());
    assertEquals(2, secondVerified.data().verifyRounds());
    assertTrue(secondVerified.data().recutPerformed());

    String benchmarkCRev = "cRev-snapdispute-bench";
    var unified =
        inputFacade.buildUnifiedCut(
            new InputPlatformFacade.BuildUnifiedCutRequest(
                benchmarkCRev,
                workId,
                "pa",
                "cRev-snapdispute-a2",
                List.of("cRev-snapdispute-a2", "cRev-snapdispute-b2"),
                List.of("一致遵循：多轮重切未收敛，取基准切割"),
                InputPlatformFacade.UnifiedCutMode.DISPUTE_BENCHMARK,
                "多轮重切仍未收敛，正式升级颗粒度争议",
                FIXED_TIME));
    assertTrue(unified.ok(), unified.message());

    MvcResult disputePass =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "snapdispute-cut-2",
            work.etag(),
            "{}");
    assertEquals(200, disputePass.getResponse().getStatus(), raw(disputePass));
    JsonNode passed = json(disputePass);
    assertEquals("PASS_PROPORTION_DISPUTE", passed.path("route").asText());
    assertEquals("PENDING_ELEMENT_ANNOTATION", work.state);
    assertEquals(benchmarkCRev, work.unifiedCutVersion);
    assertEquals(benchmarkCRev, work.disputeBenchmarkCut);
    assertEquals(2, work.verifyRounds);
    assertEquals(List.of("rep-snapdispute-1", "rep-snapdispute-2"), work.disputeReports);
    assertEquals("pa", work.disputeDecidedBy);
    PropositionBinding binding = store.propositionBinding(workId);
    assertNotNull(binding, "争议基准切割存在时应自动创建命题绑定");
    assertEquals(benchmarkCRev, binding.cRev);
  }

  private static String reasoningText(String fullText, JsonNode gold) {
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    int rEnd = gold.path("documentReasoningRange").path("end16").asInt();
    return fullText.substring(rStart, rEnd);
  }

  private void importDemoDocument(
      InputPlatformFacade facade,
      String idPrefix,
      String docId,
      String dRev,
      String fullText,
      JsonNode gold) {
    JsonNode metadata = gold.path("metadata");
    var imported =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                docId,
                dRev,
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                2,
                fullText,
                null,
                new DocumentExtractor.DocumentMetadata(
                    DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                    gold.path("caseNo").asText() + "-" + idPrefix,
                    metadata.path("court").asText(),
                    metadata.path("trialLevel").asText(),
                    metadata.path("judgmentDate").asText(),
                    metadata.path("causeOfAction").asText(),
                    null,
                    null,
                    Map.of()),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                FIXED_TIME));
    assertTrue(imported.ok(), "导入 demo-01 文书失败：" + imported.message());
  }

  private void submitDemoCut(
      InputPlatformFacade facade,
      String cRev,
      String workId,
      String docId,
      String dRev,
      String ownerId,
      JsonNode gold,
      String reasoningText,
      int trailingCutsSkipped) {
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    cRev, workId, docId, dRev, "gRev-v1.2", ownerId))
            .ok());
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    List<Integer> cuts = new ArrayList<>(internalCuts(gold.path("unifiedCut"), reasoningText));
    if (trailingCutsSkipped > 0) {
      cuts = cuts.subList(0, cuts.size() - trailingCutsSkipped);
    }
    for (int localCut : cuts) {
      int absCut = rStart + localCut;
      CutRevisionEditor.CutRevision cur = facade.findCutRevision(cRev).orElseThrow();
      int ordinal = findContainingUnitOrdinal(cur, absCut);
      if (ordinal > 0) {
        assertTrue(facade.splitCut(cRev, ordinal, absCut).ok());
      }
    }
    assertTrue(facade.submitPersonalCut(cRev, FIXED_TIME).ok());
  }

  private record InputCut(
      CutRevisionEditor.CutRevision absoluteUnified,
      InputPlatformFacade.PropositionBindingCutPayload payload) {}

  private InputCut buildInputCut(
      InputPlatformFacade facade,
      String idPrefix,
      String workId,
      String docId,
      String dRev,
      String fullText,
      JsonNode gold,
      String reasoningText)
      throws Exception {
    JsonNode metadata = gold.path("metadata");
    String baseCRev = "cRev-" + idPrefix + "-a1";
    String otherCRev = "cRev-" + idPrefix + "-a2";
    String unifiedCRev = "cRev-" + idPrefix + "-unified";
    var imported =
        facade.importDocument(
            new InputPlatformFacade.DocumentImportRequest(
                docId,
                dRev,
                DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                "TXT",
                true,
                1,
                2,
                fullText,
                null,
                new DocumentExtractor.DocumentMetadata(
                    DocumentExtractor.DocumentType.ORDINARY_JUDGMENT,
                    gold.path("caseNo").asText() + "-" + idPrefix,
                    metadata.path("court").asText(),
                    metadata.path("trialLevel").asText(),
                    metadata.path("judgmentDate").asText(),
                    metadata.path("causeOfAction").asText(),
                    null,
                    null,
                    Map.of()),
                InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
                FIXED_TIME));
    assertTrue(imported.ok(), "导入 demo-01 文书失败：" + imported.message());

    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    baseCRev, workId, docId, dRev, "gRev-v1.2", "u_ann_1"))
            .ok());
    assertTrue(
        facade
            .initPersonalCut(
                new InputPlatformFacade.InitPersonalCutRequest(
                    otherCRev, workId, docId, dRev, "gRev-v1.2", "u_ann_2"))
            .ok());

    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    for (int localCut : internalCuts(gold.path("unifiedCut"), reasoningText)) {
      int absCut = rStart + localCut;
      for (String cRev : List.of(baseCRev, otherCRev)) {
        CutRevisionEditor.CutRevision cur = facade.findCutRevision(cRev).orElseThrow();
        int ordinal = findContainingUnitOrdinal(cur, absCut);
        if (ordinal > 0) {
          assertTrue(facade.splitCut(cRev, ordinal, absCut).ok());
        }
      }
    }

    assertTrue(facade.submitPersonalCut(baseCRev, FIXED_TIME).ok());
    assertTrue(facade.submitPersonalCut(otherCRev, FIXED_TIME).ok());
    assertTrue(
        facade
            .verifyCutConsistency(
                new InputPlatformFacade.VerifyCutRequest(
                    workId, "rep-" + idPrefix + "-1", 2, 0.10))
            .ok());
    assertTrue(
        facade
            .buildUnifiedCut(
                new InputPlatformFacade.BuildUnifiedCutRequest(
                    unifiedCRev,
                    workId,
                    "u_adj_1",
                    baseCRev,
                    List.of(baseCRev, otherCRev),
                    List.of("一致遵循：双人切点一致"),
                    InputPlatformFacade.UnifiedCutMode.NORMAL_PASS,
                    null,
                    FIXED_TIME))
            .ok());
    InputPlatformFacade.PropositionBindingCutPayload projection =
        facade.exportUnifiedCutForBinding(workId).data();
    assertEquals(CutRevisionEditor.CoordinateBasis.REASONING_LOCAL, projection.coordinateBasis());
    return new InputCut(facade.findUnifiedCut(workId).orElseThrow(), projection);
  }

  private List<PropositionElement> demoElements(JsonNode frozen) {
    List<PropositionElement> elements = new ArrayList<>();
    for (JsonNode el : frozen.path("elements")) {
      elements.add(
          new PropositionElement(
              el.path("elementId").asText(),
              el.path("displayNo").asInt(),
              el.path("start16").asInt(),
              el.path("end16").asInt(),
              el.path("typeCode").asText(),
              el.path("quoteHash").asText(),
              Set.of(),
              textList(el.path("sourceRefs").path("fromSubmissionIds"))));
    }
    return elements;
  }

  private static List<Integer> internalCuts(JsonNode cut, String reasoningText) {
    JsonNode units = cut.path("units");
    int expectedStart = 0;
    List<Integer> cuts = new ArrayList<>();
    for (int i = 0; i < units.size(); i++) {
      JsonNode unit = units.get(i);
      int start = unit.path("start16").asInt();
      int end = unit.path("end16").asInt();
      assertEquals(expectedStart, start, "切割单元必须首尾相接无空洞无重叠");
      assertTrue(end > start && end <= reasoningText.length());
      expectedStart = end;
      if (i < units.size() - 1) {
        cuts.add(end);
      }
    }
    assertEquals(reasoningText.length(), expectedStart);
    return cuts;
  }

  private static int findContainingUnitOrdinal(CutRevisionEditor.CutRevision rev, int cutPos) {
    for (CutRevisionEditor.CutUnit unit : rev.units()) {
      if (cutPos > unit.interval().start16() && cutPos < unit.interval().end16()) {
        return unit.ordinal();
      }
    }
    return -1;
  }

  private String publishDemoTask(String keyPrefix) throws Exception {
    return publishTask(keyPrefix, "doc_demo_01", "dRev-demo-01");
  }

  private String publishTask(String keyPrefix, String docId, String dRev) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"demo-01 跨域绑定回归\","
            + "\"guideRevisionId\":\"gRev-v1.2\","
            + "\"documents\":[{\"docId\":\""
            + docId
            + "\",\"dRev\":\""
            + dRev
            + "\",\"title\":\"demo-01\",\"caseNo\":\"(2026)苏0106民初9001号\"}],"
            + "\"diffThreshold\":0.10,"
            + "\"cutToleranceChars\":2,"
            + "\"advanceMode\":\"AUTO\","
            + "\"rounds\":{"
            + "\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},"
            + "\"relation\":{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}}}";
    MvcResult created =
        postJson("/api/v1/annotation/tasks", "creator", keyPrefix + "-create", null, taskBody);
    assertEquals(200, created.getResponse().getStatus(), raw(created));
    String taskId = json(created).path("taskId").asText();
    Task task = store.task(taskId);
    MvcResult published =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "creator",
            keyPrefix + "-publish",
            task.etag(),
            "{\"confirm\":true}");
    assertEquals(200, published.getResponse().getStatus(), raw(published));
    return store.task(taskId).workIds.get(0);
  }

  private void draft(
      String draftId, String workId, String owner, String kind, String operation, String pRev) {
    Draft d = new Draft(draftId, workId, owner, kind, operation);
    d.content = "seed";
    if (pRev != null) {
      d.boundPRev = pRev;
    }
    if ("RELATION".equals(kind)) {
      PropositionTestSupport.markGraphReviewed(d);
    }
    store.putDraft(d);
  }

  private MvcResult submit(String workId, String actor, String key, String draftId) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        store.draft(draftId).etag(),
        PropositionTestSupport.submissionBody(store.draft(draftId)));
  }

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    MockHttpServletRequestBuilder req = post(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return mvc.perform(req.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private static List<String> textList(JsonNode array) {
    List<String> out = new ArrayList<>();
    if (array != null && array.isArray()) {
      for (JsonNode n : array) {
        out.add(n.asText());
      }
    }
    return out;
  }

  private static String readFixture(String name) throws IOException {
    for (Path base :
        List.of(
            Path.of("../input/src/test/resources/demo"),
            Path.of("features/input/src/test/resources/demo"),
            Path.of("../../features/input/src/test/resources/demo"))) {
      Path file = base.resolve(name);
      if (Files.isRegularFile(file)) {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
      }
    }
    throw new IOException("缺少输入域 demo-01 测试夹具：" + name);
  }
}
