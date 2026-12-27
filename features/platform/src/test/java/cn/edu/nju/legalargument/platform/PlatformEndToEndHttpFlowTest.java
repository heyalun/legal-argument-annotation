package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.input.GuideParser;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * 平台四域 HTTP 全链路回归：指南导入确认 → 文书导入 → 任务创建发布 → 双人切割、校验与统一切割版 →
 * cut-verify-pass 绑定 → 命题标注/裁定/冻结 → 关系草稿、刷新核查、提交 → 定稿 → 正式图示 → JSON 导出下载。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformEndToEndHttpFlowTest {

  private static final String GUIDE_BODY =
      """
      §4 要素类型体系
      非命题要素：IS 争议焦点、AS 态度声明、SS 总结性陈述、JG 判决依据、JD 判决结果、Non-O 其他非论证成分。
      命题要素：SF 事实命题、GF 一般事实命题、SM 价值命题、SM-C 合同及合同解释、GM-L 法律规则、GM-I 法律解释、GM-U 法律适用、GM-M 方法论、GM-O 其他一般规范判断。

      §5 命题间关系类型
      支持 S、反对 A、组合 J、匹配 M、同一 I。

      §6 图示规则
      命题用圆角矩形表示，S 实线箭头、A 虚线箭头、J 汇总节点、M 双线箭头、I 虚线无向连线。
      """;

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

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

  @Test
  void fullHttpFlowFromGuideImportThroughFinalizeAndExport() throws Exception {
    String suffix = String.valueOf(Math.abs(UUID.randomUUID().hashCode() % 100000));
    String fullText = readFixture("demo-01-ordinary-judgment.txt");
    JsonNode gold = mapper.readTree(readFixture("demo-01-gold-cut.json"));
    JsonNode frozen = mapper.readTree(readFixture("demo-01-frozen-pRev.json"));
    int rStart = gold.path("documentReasoningRange").path("start16").asInt();
    int rEnd = gold.path("documentReasoningRange").path("end16").asInt();
    String reasoningText = fullText.substring(rStart, rEnd);
    String caseNo = gold.path("caseNo").asText() + "-" + suffix;
    String docId = "doc_http_e2e_" + suffix;
    String dRev = "dRev_http_e2e_" + suffix;

    // 1. 指南导入并确认绑定
    MvcResult guideImport =
        postJson(
            "/api/v1/annotation/guides/import",
            "creator",
            "e2e-" + suffix + "-guide-import",
            null,
            mapper.writeValueAsString(
                Map.of(
                    "extractionMode", "PARSED",
                    "fileFormat", "MD",
                    "fileName", "guide_http_e2e_" + suffix + ".md",
                    "coverText", "中文裁判文书法律论证标注指南 v1.2-" + suffix,
                    "bodyText", GUIDE_BODY)));
    assertEquals(200, guideImport.getResponse().getStatus(), raw(guideImport));
    String gRev = json(guideImport).path("gRev").asText();
    assertFalse(gRev.isBlank());
    assertEquals("PENDING_CONFIRM", json(guideImport).path("status").asText());

    MvcResult guideConfirm =
        postJson(
            "/api/v1/annotation/guides/" + gRev + "/confirm",
            "creator",
            "e2e-" + suffix + "-guide-confirm",
            null,
            "{}");
    assertEquals(200, guideConfirm.getResponse().getStatus(), raw(guideConfirm));
    assertEquals("BOUND", json(guideConfirm).path("status").asText());

    // 2. 文书导入并回读理由部分
    Map<String, Object> metadata = new LinkedHashMap<>();
    metadata.put("court", gold.path("metadata").path("court").asText());
    metadata.put("trialLevel", gold.path("metadata").path("trialLevel").asText());
    metadata.put("judgmentDate", gold.path("metadata").path("judgmentDate").asText());
    metadata.put("causeOfAction", gold.path("metadata").path("causeOfAction").asText());
    Map<String, Object> docPayload = new LinkedHashMap<>();
    docPayload.put("docId", docId);
    docPayload.put("dRev", dRev);
    docPayload.put("documentType", "ORDINARY_JUDGMENT");
    docPayload.put("fileFormat", "TXT");
    docPayload.put("fullText", fullText);
    docPayload.put("caseNo", caseNo);
    docPayload.put("metadata", metadata);
    MvcResult docImport =
        postJson(
            "/api/v1/annotation/documents/import",
            "creator",
            "e2e-" + suffix + "-doc-import",
            null,
            mapper.writeValueAsString(docPayload));
    assertEquals(200, docImport.getResponse().getStatus(), raw(docImport));
    assertEquals(docId, json(docImport).path("docId").asText());

    JsonNode docView = getJson("/api/v1/annotation/documents/" + docId + "/" + dRev, "p1");
    assertEquals(reasoningText, docView.path("reasoningText").asText());
    assertEquals(reasoningText.length(), gold.path("reasoningLength16").asInt());

    // 3. 创建并发布任务，生成 PENDING_CUT 工作项
    String taskBody =
        "{"
            + "\"name\":\"demo-01 HTTP 全链路回归\","
            + "\"guideRevisionId\":\""
            + gRev
            + "\","
            + "\"documents\":[{\"docId\":\""
            + docId
            + "\",\"dRev\":\""
            + dRev
            + "\",\"title\":\"demo-01\",\"caseNo\":\""
            + caseNo
            + "\"}],"
            + "\"diffThreshold\":0.10,"
            + "\"cutToleranceChars\":2,"
            + "\"advanceMode\":\"AUTO\","
            + "\"rounds\":{"
            + "\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},"
            + "\"relation\":{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}}}";
    MvcResult taskCreated =
        postJson(
            "/api/v1/annotation/tasks",
            "creator",
            "e2e-" + suffix + "-task-create",
            null,
            taskBody);
    assertEquals(200, taskCreated.getResponse().getStatus(), raw(taskCreated));
    String taskId = json(taskCreated).path("taskId").asText();
    Task task = store.task(taskId);
    MvcResult taskPublished =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "creator",
            "e2e-" + suffix + "-task-publish",
            task.etag(),
            "{\"confirm\":true}");
    assertEquals(200, taskPublished.getResponse().getStatus(), raw(taskPublished));
    String workId = store.task(taskId).workIds.get(0);
    WorkItem work = store.work(workId);
    assertEquals("PENDING_CUT", work.state);
    assertEquals(gRev, work.gRev);
    assertEquals(docId, work.docId);
    assertEquals(dRev, work.dRev);

    // 4. 双人初始化个人切割草稿并按 demo-01 金标准切点拆分
    String workEtag = work.etag();
    MvcResult p1Init =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/init",
            "p1",
            "e2e-" + suffix + "-cut-init-p1",
            workEtag,
            "{}");
    assertEquals(200, p1Init.getResponse().getStatus(), raw(p1Init));
    String p1CRev = json(p1Init).path("cutRevision").path("cRev").asText();
    workEtag = json(p1Init).path("etag").asText();

    MvcResult p2Init =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/init",
            "p2",
            "e2e-" + suffix + "-cut-init-p2",
            workEtag,
            "{}");
    assertEquals(200, p2Init.getResponse().getStatus(), raw(p2Init));
    String p2CRev = json(p2Init).path("cutRevision").path("cRev").asText();
    workEtag = json(p2Init).path("etag").asText();

    workEtag =
        splitToGold(
            workId,
            "p1",
            p1CRev,
            workEtag,
            gold,
            reasoningText,
            rStart,
            suffix);
    workEtag =
        splitToGold(
            workId,
            "p2",
            p2CRev,
            workEtag,
            gold,
            reasoningText,
            rStart,
            suffix);

    MvcResult p1Submit =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/" + p1CRev + "/submit",
            "p1",
            "e2e-" + suffix + "-cut-submit-p1",
            workEtag,
            "{}");
    assertEquals(200, p1Submit.getResponse().getStatus(), raw(p1Submit));
    workEtag = json(p1Submit).path("etag").asText();

    MvcResult p2Submit =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/" + p2CRev + "/submit",
            "p2",
            "e2e-" + suffix + "-cut-submit-p2",
            workEtag,
            "{}");
    assertEquals(200, p2Submit.getResponse().getStatus(), raw(p2Submit));
    workEtag = json(p2Submit).path("etag").asText();

    // 5. T02 校验、生成统一切割版、cut-verify-pass 建 PropositionBinding
    MvcResult verify =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/verify",
            "pa",
            "e2e-" + suffix + "-cut-verify",
            workEtag,
            "{\"toleranceChars\":2,\"diffThreshold\":0.10}");
    assertEquals(200, verify.getResponse().getStatus(), raw(verify));
    assertEquals("CUT_VERIFYING", json(verify).path("state").asText());
    assertEquals(
        "PASS_DIFF_RATE", json(verify).path("snapshot").path("recommendedRoute").asText());
    workEtag = json(verify).path("etag").asText();

    Map<String, Object> unifiedPayload = new LinkedHashMap<>();
    unifiedPayload.put("baseCutCRev", p1CRev);
    unifiedPayload.put("sourceCRevs", List.of(p1CRev, p2CRev));
    unifiedPayload.put("principlesApplied", List.of("一致遵循：双人切点一致"));
    unifiedPayload.put("mode", "NORMAL_PASS");
    MvcResult unified =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cuts/unified",
            "pa",
            "e2e-" + suffix + "-cut-unified",
            workEtag,
            mapper.writeValueAsString(unifiedPayload));
    assertEquals(200, unified.getResponse().getStatus(), raw(unified));
    String unifiedCRev = json(unified).path("unifiedCut").path("cRev").asText();
    assertFalse(unifiedCRev.isBlank());
    workEtag = json(unified).path("etag").asText();

    MvcResult cutPass =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "e2e-" + suffix + "-cut-pass",
            workEtag,
            "{}");
    assertEquals(200, cutPass.getResponse().getStatus(), raw(cutPass));
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(cutPass).path("state").asText());
    assertNotNull(store.propositionBinding(workId));
    assertEquals(unifiedCRev, store.propositionBinding(workId).cRev);

    // 6. 命题标注（真实 HTTP 保存结构化要素）、提交、裁定、冻结
    String elementsBody = elementsBody(frozen);
    JsonNode p1Draft =
        openDraft(workId, "p1", "e2e-" + suffix + "-open-prop-p1", "PROPOSITION", null);
    assertEquals("ANNOTATE_PROPOSITION", p1Draft.path("operation").asText());
    String p1DraftId = p1Draft.path("draftId").asText();
    assertEquals(
        200,
        saveDraft(workId, "p1", p1DraftId, "e2e-" + suffix + "-save-prop-p1", elementsBody)
            .getResponse()
            .getStatus());

    JsonNode p2Draft =
        openDraft(workId, "p2", "e2e-" + suffix + "-open-prop-p2", "PROPOSITION", null);
    String p2DraftId = p2Draft.path("draftId").asText();
    assertEquals(
        200,
        saveDraft(workId, "p2", p2DraftId, "e2e-" + suffix + "-save-prop-p2", elementsBody)
            .getResponse()
            .getStatus());

    MvcResult p1Sub =
        submitDraft(workId, "p1", "e2e-" + suffix + "-submit-prop-p1", p1DraftId, null);
    assertEquals(200, p1Sub.getResponse().getStatus(), raw(p1Sub));
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work(workId).state);
    MvcResult p2Sub =
        submitDraft(workId, "p2", "e2e-" + suffix + "-submit-prop-p2", p2DraftId, null);
    assertEquals(200, p2Sub.getResponse().getStatus(), raw(p2Sub));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    JsonNode paDraft =
        openDraft(workId, "pa", "e2e-" + suffix + "-open-prop-pa", "PROPOSITION", null);
    assertEquals("ADJUDICATE_PROPOSITION", paDraft.path("operation").asText());
    String paDraftId = paDraft.path("draftId").asText();
    Map<String, Object> adjudication = new LinkedHashMap<>();
    adjudication.put("elements", elementMaps(frozen));
    adjudication.put("reason", frozen.path("reason").asText());
    List<String> clauses = new ArrayList<>();
    for (JsonNode clause : frozen.path("guideClauses")) {
      clauses.add(clause.asText());
    }
    adjudication.put("guideClauses", clauses);
    MvcResult paSaved =
        saveDraft(
            workId,
            "pa",
            paDraftId,
            "e2e-" + suffix + "-save-prop-pa",
            mapper.writeValueAsString(adjudication));
    assertEquals(200, paSaved.getResponse().getStatus(), raw(paSaved));

    String submissionDigest =
        getJson("/api/v1/annotation/works/" + workId, "pa").path("submissionDigest").asText();
    assertFalse(submissionDigest.isBlank());
    MvcResult freeze =
        postJson(
            "/api/v1/annotation/works/" + workId + "/freeze",
            "pa",
            "e2e-" + suffix + "-freeze",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\""
                + submissionDigest
                + "\",\"noIssueAcknowledged\":true}");
    assertEquals(200, freeze.getResponse().getStatus(), raw(freeze));
    String pRev = json(freeze).path("pRev").asText();
    assertTrue(pRev.startsWith("pRev-"), raw(freeze));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    assertEquals(pRev, store.work(workId).activePRev);

    JsonNode frozenView =
        getJson(
            "/api/v1/annotation/works/" + workId + "/frozen-propositions?rev=" + pRev, "r1");
    assertEquals("REASONING_LOCAL", frozenView.path("coordinateBasis").asText());
    assertEquals(16, frozenView.path("elements").size());
    for (int i = 0; i < 16; i++) {
      JsonNode expected = frozen.path("elements").get(i);
      JsonNode actual = frozenView.path("elements").get(i);
      assertEquals(expected.path("elementId").asText(), actual.path("elementId").asText());
      assertEquals(expected.path("typeCode").asText(), actual.path("typeCode").asText());
      assertEquals(expected.path("quoteHash").asText(), actual.path("quoteHash").asText());
      assertEquals(expected.path("start16").asInt(), actual.path("start16").asInt());
      assertEquals(expected.path("end16").asInt(), actual.path("end16").asInt());
    }

    // 7. 关系标注草稿：新增 S 关系、刷新图示、人工核查、提交
    JsonNode r1Draft =
        openDraft(workId, "r1", "e2e-" + suffix + "-open-rel-r1", "RELATION", "ANNOTATE_RELATION");
    String r1DraftId = r1Draft.path("draftId").asText();
    assertEquals(pRev, r1Draft.path("boundPRev").asText());
    addSupportAndReview(workId, "r1", r1DraftId, pRev, "e2e-" + suffix + "-r1");
    MvcResult r1Sub =
        submitDraft(workId, "r1", "e2e-" + suffix + "-submit-rel-r1", r1DraftId, 1);
    assertEquals(200, r1Sub.getResponse().getStatus(), raw(r1Sub));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);

    JsonNode r2Draft =
        openDraft(workId, "r2", "e2e-" + suffix + "-open-rel-r2", "RELATION", "ANNOTATE_RELATION");
    String r2DraftId = r2Draft.path("draftId").asText();
    addSupportAndReview(workId, "r2", r2DraftId, pRev, "e2e-" + suffix + "-r2");
    MvcResult r2Sub =
        submitDraft(workId, "r2", "e2e-" + suffix + "-submit-rel-r2", r2DraftId, 1);
    assertEquals(200, r2Sub.getResponse().getStatus(), raw(r2Sub));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    // 8. 关系裁定者权威关系定稿草稿（HTTP 新增同一 S 关系）并定稿
    JsonNode raDraft =
        openDraft(
            workId, "ra", "e2e-" + suffix + "-open-rel-ra", "RELATION", "ADJUDICATE_RELATION");
    assertEquals("ADJUDICATE_RELATION", raDraft.path("operation").asText());
    String raDraftId = raDraft.path("draftId").asText();
    assertEquals(pRev, raDraft.path("boundPRev").asText());
    MvcResult addAdj =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/" + raDraftId + "/relations",
            "ra",
            "e2e-" + suffix + "-ra-add-relation",
            store.draft(raDraftId).etag(),
            supportRelationBody(pRev));
    assertEquals(200, addAdj.getResponse().getStatus(), raw(addAdj));
    assertEquals("R-01", json(addAdj).path("relationId").asText());

    String relationDigest =
        getJson("/api/v1/annotation/works/" + workId, "ra")
            .path("relationSubmissionDigest")
            .asText();
    assertFalse(relationDigest.isBlank());
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "e2e-" + suffix + "-finalize",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + relationDigest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    JsonNode fin = json(finalized);
    assertEquals("FINALIZED", fin.path("state").asText());
    assertEquals("R-01", fin.path("rRev").asText());
    String finalId = fin.path("finalId").asText();
    assertFalse(finalId.isBlank(), raw(finalized));

    // 9. 正式图示与 JSON 全量导出下载
    JsonNode graph =
        getJson("/api/v1/annotation/works/" + workId + "/graph?rev=formal", "ra");
    JsonNode graphMeta = graph.path("renderInput").path("meta");
    assertEquals(workId, graphMeta.path("workId").asText());
    assertEquals(gRev, graphMeta.path("gRev").asText());
    assertEquals(pRev, graphMeta.path("pRev").asText());
    assertEquals("R-01", graphMeta.path("rRev").asText());
    assertEquals(finalId, graphMeta.path("finalId").asText());
    assertTrue(graphMeta.path("exportReady").asBoolean());
    assertEquals(17, graph.path("renderInput").path("nodes").size());
    assertEquals(2, graph.path("renderInput").path("edges").size());
    assertEquals("2.0", graph.path("layout").path("algorithmVersion").asText());

    Map<String, Object> exportPayload = new LinkedHashMap<>();
    exportPayload.put("workId", workId);
    exportPayload.put("format", "JSON");
    exportPayload.put("contentItem", "MERGED_RESULT");
    exportPayload.put("range", "SINGLE_DOCUMENT");
    MvcResult exported =
        postJson(
            "/api/v1/annotation/exports",
            "creator",
            "e2e-" + suffix + "-export",
            null,
            mapper.writeValueAsString(exportPayload));
    assertEquals(200, exported.getResponse().getStatus(), raw(exported));
    String jobId = json(exported).path("jobId").asText();
    MvcResult download =
        mvc.perform(
                get("/api/v1/annotation/exports/" + jobId + "/files/1")
                    .header("X-Actor-Id", "creator"))
            .andReturn();
    assertEquals(200, download.getResponse().getStatus(), raw(download));
    JsonNode exportedJson = mapper.readTree(download.getResponse().getContentAsByteArray());
    assertEquals(gRev, exportedJson.path("gRev").asText());
    assertEquals(dRev, exportedJson.path("dRev").asText());
    assertEquals(pRev, exportedJson.path("pRev").asText());
    assertEquals("R-01", exportedJson.path("rRev").asText());
    assertEquals(finalId, exportedJson.path("finalId").asText());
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
      assertEquals(expected.path("quoteHash").asText(), GuideParser.sha256Hex(localSlice));
    }
    assertEquals(1, exportedJson.path("relations").size());
    JsonNode relation = exportedJson.path("relations").get(0);
    assertEquals("S", relation.path("kind").asText());
    assertEquals("S(p6, p8)", relation.path("expression").asText());
    exportPayload.put("range", "WHOLE_TASK");
    MvcResult whole = postJson("/api/v1/annotation/exports", "creator",
        "e2e-" + suffix + "-zip", null, mapper.writeValueAsString(exportPayload));
    assertEquals(200, whole.getResponse().getStatus(), raw(whole));
    assertTrue(json(whole).path("guideIncluded").asBoolean());
    String zipId = json(whole).path("jobId").asText();
    String history = "/api/v1/annotation/works/" + workId + "/exports";
    MvcResult list = mvc.perform(get(history).header("X-Actor-Id", "creator")).andReturn();
    assertEquals(200, list.getResponse().getStatus(), raw(list));
    assertEquals(2, json(list).path("jobs").size());
    assertFalse(raw(list).contains("bodyText"));
    MvcResult denied = mvc.perform(get(history).header("X-Actor-Id", "p1")).andReturn();
    assertTrue(denied.getResponse().getStatus() == 403 || denied.getResponse().getStatus() == 404);
    MvcResult archive = mvc.perform(get("/api/v1/annotation/exports/" + zipId + "/files/1")
        .header("X-Actor-Id", "creator")).andReturn();
    Map<String, byte[]> entries = new java.util.HashMap<>();
    try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(
        archive.getResponse().getContentAsByteArray()))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        entries.put(entry.getName(), zip.readAllBytes());
      }
    }
    byte[] guideBytes = entries.get("guide.json");
    assertEquals(GUIDE_BODY, mapper.readTree(guideBytes).path("bodyText").asText());
    assertEquals(gRev, mapper.readTree(guideBytes).path("gRev").asText());
    assertEquals(cn.edu.nju.legalargument.platform.kernel.ExportBridge.sha256Hex(guideBytes),
        mapper.readTree(entries.get("manifest.json")).path("guide").path("sha256").asText());

  }

  private void addSupportAndReview(
      String workId, String actor, String draftId, String pRev, String keyPrefix) throws Exception {
    MvcResult added =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/" + draftId + "/relations",
            actor,
            keyPrefix + "-add-relation",
            store.draft(draftId).etag(),
            supportRelationBody(pRev));
    assertEquals(200, added.getResponse().getStatus(), raw(added));
    assertEquals(1, json(added).path("graphRevision").asInt());
    assertEquals(true, json(added).path("graphDirty").asBoolean());

    MvcResult refreshed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/" + draftId + "/graph-refresh",
            actor,
            keyPrefix + "-graph-refresh",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1}");
    assertEquals(200, refreshed.getResponse().getStatus(), raw(refreshed));
    assertEquals(true, json(refreshed).path("preview").asBoolean());
    assertEquals(false, json(refreshed).path("graphDirty").asBoolean());

    MvcResult reviewed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/" + draftId + "/graph-review",
            actor,
            keyPrefix + "-graph-review",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1,\"reviewed\":true}");
    assertEquals(200, reviewed.getResponse().getStatus(), raw(reviewed));
    assertEquals(1, json(reviewed).path("graphReviewedRevision").asInt());
  }

  private static String supportRelationBody(String pRev) {
    return "{"
        + "\"pRev\":\""
        + pRev
        + "\","
        + "\"kind\":\"S\","
        + "\"operands\":["
        + "{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p_demo01_0006\"},"
        + "{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p_demo01_0008\"}"
        + "]}";
  }

  private JsonNode openDraft(
      String workId, String actor, String key, String kind, String operation) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("kind", kind);
    if (operation != null) {
      body.put("operation", operation);
    }
    MvcResult result =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts",
            actor,
            key,
            null,
            mapper.writeValueAsString(body));
    assertEquals(200, result.getResponse().getStatus(), raw(result));
    return json(result);
  }

  private MvcResult saveDraft(
      String workId, String actor, String draftId, String key, String body) throws Exception {
    Draft draft = store.draft(draftId);
    return mvc.perform(
            put("/api/v1/annotation/works/" + workId + "/drafts/" + draftId)
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .header("If-Match", draft.etag())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();
  }

  private MvcResult submitDraft(
      String workId, String actor, String key, String draftId, Integer graphRevision)
      throws Exception {
    Draft draft = store.draft(draftId);
    String body =
        graphRevision == null
            ? "{\"draftId\":\"" + draftId + "\"}"
            : "{\"draftId\":\"" + draftId + "\",\"graphRevision\":" + graphRevision + "}";
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        draft.etag(),
        body);
  }

  private String splitToGold(
      String workId,
      String actor,
      String cRev,
      String workEtag,
      JsonNode gold,
      String reasoningText,
      int rStart,
      String suffix)
      throws Exception {
    List<Integer> cuts = new ArrayList<>(internalCuts(gold.path("unifiedCut"), reasoningText));
    int index = 0;
    for (int localCut : cuts) {
      int absCut = rStart + localCut;
      JsonNode cutsView = getJson("/api/v1/annotation/works/" + workId + "/cuts", actor);
      int ordinal = findContainingUnitOrdinal(cutsView.path("myLatestCut"), absCut);
      if (ordinal > 0) {
        MvcResult split =
            postJson(
                "/api/v1/annotation/works/" + workId + "/cuts/" + cRev + "/split",
                actor,
                "e2e-" + suffix + "-split-" + actor + "-" + index,
                workEtag,
                "{\"ordinal\":" + ordinal + ",\"splitOffset16\":" + absCut + "}");
        assertEquals(200, split.getResponse().getStatus(), raw(split));
        workEtag = json(split).path("etag").asText();
      }
      index++;
    }
    return workEtag;
  }

  private static int findContainingUnitOrdinal(JsonNode cutRevision, int cutPos) {
    for (JsonNode unit : cutRevision.path("units")) {
      int start = unit.path("interval").path("start16").asInt();
      int end = unit.path("interval").path("end16").asInt();
      if (cutPos > start && cutPos < end) {
        return unit.path("ordinal").asInt();
      }
    }
    return -1;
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

  private String elementsBody(JsonNode frozen) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("elements", elementMaps(frozen));
    return mapper.writeValueAsString(body);
  }

  private static List<Map<String, Object>> elementMaps(JsonNode frozen) {
    List<Map<String, Object>> elements = new ArrayList<>();
    for (JsonNode el : frozen.path("elements")) {
      Map<String, Object> element = new LinkedHashMap<>();
      element.put("elementId", el.path("elementId").asText());
      element.put("displayNo", el.path("displayNo").asInt());
      element.put("start16", el.path("start16").asInt());
      element.put("end16", el.path("end16").asInt());
      element.put("typeCode", el.path("typeCode").asText());
      element.put("quoteHash", el.path("quoteHash").asText());
      elements.add(element);
    }
    return elements;
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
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

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult result) throws Exception {
    return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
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
