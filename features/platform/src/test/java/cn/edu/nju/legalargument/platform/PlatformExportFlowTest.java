package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 平台 F8 导出网关（FR-F8-10~15、FR-F15-06、CR-07、BR13、NC-03/04、NC-R-16~19）：
 * 定稿门禁、导出资格、三版本号/EX-01~04 校验、待确认格式拒绝、幂等重放、分卷下载与 EXPORT 审计；
 * 成功导出与下载均不改工作项状态、版本或草稿。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformExportFlowTest {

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
    putActor("outsider", "RELATION_ADJUDICATOR");
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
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

  private MvcResult putJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    MockHttpServletRequestBuilder req = put(url).header("X-Actor-Id", actor);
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

  private MvcResult getReq(String url, String actor) throws Exception {
    MockHttpServletRequestBuilder req = get(url);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    return mvc.perform(req).andReturn();
  }

  private String publishWork(String keyPrefix, String... docIds) throws Exception {
    StringBuilder docs = new StringBuilder();
    for (int i = 0; i < docIds.length; i++) {
      if (i > 0) {
        docs.append(',');
      }
      String id = docIds[i];
      String suffix = id.replace("doc_", "");
      docs.append("{\"docId\":\"")
          .append(id)
          .append("\",\"dRev\":\"D-01\",\"title\":\"文书")
          .append(suffix)
          .append("\",\"caseNo\":\"(2023)苏0106民初18909号\"}");
    }
    String taskBody =
        "{"
            + "\"name\":\"导出任务\","
            + "\"guideRevisionId\":\"G-01\","
            + "\"documents\":[" + docs + "],"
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
    String workId = store.task(taskId).workIds.get(0);
    PropositionTestSupport.attach(store, store.work(workId));
    return workId;
  }

  private void draft(String draftId, String workId, String owner, String kind, String operation, String pRev) {
    Draft d = new Draft(draftId, workId, owner, kind, operation);
    d.content = "seed";
    if (pRev != null) {
      d.boundPRev = pRev;
    }
    store.putDraft(d);
  }

  private MvcResult submit(String workId, String actor, String key, String draftId) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        store.draft(draftId).etag(),
        "{\"draftId\":\"" + draftId + "\"}");
  }

  private String relationDigest(String workId, String actor) throws Exception {
    return getJson("/api/v1/annotation/works/" + workId, actor).path("relationSubmissionDigest").asText();
  }

  private String toRelationAdjudication(String workId, String keyPrefix) throws Exception {
    WorkItem w = store.work(workId);
    w.state = "CUT_VERIFYING";
    MvcResult cut =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            keyPrefix + "-cut",
            w.etag(),
            "{}");
    assertEquals(200, cut.getResponse().getStatus(), raw(cut));
    draft("d_prop_" + workId + "_p1", workId, "p1", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    draft("d_prop_" + workId + "_p2", workId, "p2", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    assertEquals(200, submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(200, submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    String propDigest =
        getJson("/api/v1/annotation/works/" + workId, "pa").path("submissionDigest").asText();
    MvcResult frozen =
        postJson(
            "/api/v1/annotation/works/" + workId + "/freeze",
            "pa",
            keyPrefix + "-freeze",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\""
                + propDigest
                + "\",\"noIssueAcknowledged\":true}");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", "ANNOTATE_RELATION", pRev);
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", "ANNOTATE_RELATION", pRev);
    assertEquals(200, submit(workId, "r1", keyPrefix + "-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    assertEquals(200, submit(workId, "r2", keyPrefix + "-sr2", "d_rel_" + workId + "_r2").getResponse().getStatus());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    return pRev;
  }

  private void saveSupportRelation(String workId, String pRev, String keyPrefix) throws Exception {
    draft("d_adjud_" + workId, workId, "ra", "RELATION", "ADJUDICATE_RELATION", null);
    MvcResult saved =
        putJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_" + workId,
            "ra",
            keyPrefix + "-adj-save",
            store.draft("d_adjud_" + workId).etag(),
            "{\"note\":\"最终关系选择\"}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    MvcResult rel =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_" + workId + "/relations",
            "ra",
            keyPrefix + "-adj-rel",
            store.draft("d_adjud_" + workId).etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(200, rel.getResponse().getStatus(), raw(rel));
  }

  private String finalizedWork(String keyPrefix) throws Exception {
    String workId = publishWork(keyPrefix, "doc_001");
    String pRev = toRelationAdjudication(workId, keyPrefix);
    saveSupportRelation(workId, pRev, keyPrefix);
    String digest = relationDigest(workId, "ra");
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            keyPrefix + "-finalize",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    return workId;
  }

  private MvcResult exportReq(String workId, String actor, String key, String body) throws Exception {
    return postJson("/api/v1/annotation/exports", actor, key, null, body);
  }

  @Test
  void finalizedExportJsonReplayDownloadAndAudit() throws Exception {
    String workId = finalizedWork("exp-json");
    WorkItem work = store.work(workId);
    String pRev = work.activePRev;
    String finalId = work.finalId;
    String body =
        "{\"workId\":\""
            + workId
            + "\",\"format\":\"JSON\",\"contentItem\":\"RELATION_DATA\",\"range\":\"SINGLE_DOCUMENT\"}";

    var before = store.snapshot();
    int auditsBefore = store.auditEvents().size();
    MvcResult res = exportReq(workId, "creator", "exp-json-1", body);
    assertEquals(200, res.getResponse().getStatus(), raw(res));
    JsonNode job = json(res);
    String jobId = job.path("jobId").asText();
    assertTrue(jobId.startsWith("exp_"), jobId);
    assertEquals("COMPLETED", job.path("status").asText());
    assertEquals(workId, job.path("workId").asText());
    assertEquals("JSON", job.path("format").asText());
    assertEquals("RELATION_DATA", job.path("contentItem").asText());
    assertEquals("SINGLE_DOCUMENT", job.path("range").asText());
    assertEquals("G-01", job.path("gRev").asText());
    assertEquals(pRev, job.path("pRev").asText());
    assertEquals("R-01", job.path("rRev").asText());
    assertEquals(finalId, job.path("finalId").asText());
    assertFalse(job.path("partial").asBoolean());
    assertEquals(0, job.path("skippedCount").asInt());
    assertEquals(1, job.path("files").size(), raw(res));
    JsonNode file = job.path("files").get(0);
    assertEquals("1", file.path("part").asText());
    String filename = file.path("filename").asText();
    assertTrue(filename.endsWith("_R-01_RELATION_DATA.json"), filename);
    assertEquals(64, file.path("sha256").asText().length());
    assertTrue(file.path("sizeBytes").asInt() > 0);

    // 成功导出只追加审计、作业与回执；工作项状态/版本/草稿不变（BR13 / EX-A1）
    assertEquals(before.works(), store.snapshot().works(), "导出不得改变工作项状态或版本");
    assertEquals(before.drafts(), store.snapshot().drafts(), "导出不得改变草稿");
    assertEquals(auditsBefore + 1, store.auditEvents().size(), "成功导出写 1 条 EXPORT 审计");
    var lastAudit = store.auditEvents().get(store.auditEvents().size() - 1);
    assertEquals("EXPORT", lastAudit.action());
    assertEquals("EXPORT", lastAudit.category());
    assertEquals("creator", lastAudit.actor());
    assertEquals(workId, lastAudit.objectId());
    assertEquals(jobId, ((java.util.Map<?, ?>) lastAudit.after()).get("jobId"));

    // 下载分卷：复验资格，返回原字节与哈希；下载事件留痕
    MvcResult dl =
        getReq("/api/v1/annotation/exports/" + jobId + "/files/1", "creator");
    assertEquals(200, dl.getResponse().getStatus(), raw(dl));
    assertTrue(dl.getResponse().getContentType().startsWith("application/json"), dl.getResponse().getContentType());
    assertTrue(dl.getResponse().getHeader("Content-Disposition").startsWith("attachment"));
    assertEquals(file.path("sha256").asText(), dl.getResponse().getHeader("X-Export-File-Sha256"));
    byte[] bytes = dl.getResponse().getContentAsByteArray();
    assertEquals(file.path("sizeBytes").asInt(), bytes.length);
    JsonNode exported = mapper.readTree(bytes);
    assertEquals("1.0", exported.path("schemaVersion").asText());
    assertEquals("(2023)苏0106民初18909号", exported.path("caseNo").asText());
    assertEquals("D-01", exported.path("dRev").asText());
    assertEquals("G-01", exported.path("gRev").asText());
    assertEquals(pRev, exported.path("pRev").asText());
    assertEquals("R-01", exported.path("rRev").asText());
    assertEquals(finalId, exported.path("finalId").asText());
    assertTrue(
        exported.path("generatedAt").asText()
            .matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?Z"));
    assertEquals("SINGLE_DOCUMENT", exported.path("range").asText());
    JsonNode meta = exported.path("meta");
    assertEquals("(2023)苏0106民初18909号", meta.path("caseNo").asText());
    assertEquals("G-01", meta.path("gRev").asText());
    assertEquals(pRev, meta.path("pRev").asText());
    assertEquals("R-01", meta.path("rRev").asText());
    assertFalse(meta.path("exportedAt").asText().isBlank());
    assertEquals(3, exported.path("elements").size());
    JsonNode firstElement = exported.path("elements").get(0);
    assertEquals("p1", firstElement.path("elementId").asText());
    assertEquals(1, firstElement.path("displayNo").asInt());
    assertEquals("SF", firstElement.path("typeCode").asText());
    assertEquals(0, firstElement.path("start16").asInt());
    assertEquals(4, firstElement.path("end16").asInt());
    assertFalse(firstElement.path("quoteHash").asText().isBlank());
    assertEquals(1, exported.path("relations").size(), raw(res));
    JsonNode rel = exported.path("relations").get(0);
    assertEquals("S", rel.path("kind").asText());
    assertFalse(rel.path("expression").asText().isBlank());
    assertEquals(2, rel.path("operands").size());
    assertEquals("SOURCE", rel.path("operands").get(0).path("role").asText());
    assertEquals("p1", rel.path("operands").get(0).path("id").asText());
    assertTrue(rel.path("nestedRefs").isArray());
    assertTrue(exported.path("files").isArray());

    int afterDlAudits = store.auditEvents().size();
    assertEquals(auditsBefore + 2, afterDlAudits, "下载分卷写下载审计");

    // 同键同摘要重放：同一 jobId 与产物，不重复审计/回执
    MvcResult replay = exportReq(workId, "creator", "exp-json-1", body);
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(jobId, json(replay).path("jobId").asText());
    assertEquals(job.path("files"), json(replay).path("files"));
    assertEquals(afterDlAudits, store.auditEvents().size(), "幂等重放不得重复写审计");
    assertEquals(before.works(), store.snapshot().works());

    // 同键不同载荷 → 409 KEY_REUSED
    MvcResult reused =
        exportReq(
            workId,
            "creator",
            "exp-json-1",
            "{\"workId\":\"" + workId + "\",\"format\":\"CSV\",\"contentItem\":\"PROPOSITION_DATA\"}");
    assertEquals(409, reused.getResponse().getStatus(), raw(reused));
    assertEquals("KEY_REUSED", json(reused).path("error").path("code").asText());

    // 下载资格复验：非导出角色 403；不可见主体/未知作业 404；未认证 401
    MvcResult denied = getReq("/api/v1/annotation/exports/" + jobId + "/files/1", "p1");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    MvcResult invisible = getReq("/api/v1/annotation/exports/" + jobId + "/files/1", "outsider");
    assertEquals(404, invisible.getResponse().getStatus(), raw(invisible));
    assertEquals("NOT_VISIBLE", json(invisible).path("error").path("code").asText());
    assertFalse(raw(invisible).contains(jobId), "404 不得泄露作业存在性");
    MvcResult unknown = getReq("/api/v1/annotation/exports/exp_missing/files/1", "creator");
    assertEquals(404, unknown.getResponse().getStatus(), raw(unknown));
    assertEquals("NOT_VISIBLE", json(unknown).path("error").path("code").asText());
    MvcResult unauth = getReq("/api/v1/annotation/exports/" + jobId + "/files/1", null);
    assertEquals(401, unauth.getResponse().getStatus(), raw(unauth));
  }

  @Test
  void exportGateValidationAndZeroSideEffects() throws Exception {
    // 未定稿导出：409 STAGE_CLOSED 固定文案，零副作用（NC-03）
    String openWork = publishWork("exp-open", "doc_001");
    var beforeOpen = store.snapshot();
    MvcResult open =
        exportReq(openWork, "creator", "exp-open-1", "{\"workId\":\"" + openWork + "\"}");
    assertEquals(409, open.getResponse().getStatus(), raw(open));
    assertEquals("STAGE_CLOSED", json(open).path("error").path("code").asText());
    assertEquals("关系轮尚未定稿，暂不可导出", json(open).path("error").path("message").asText());
    assertEquals(beforeOpen, store.snapshot(), "未定稿导出被拒不得产生副作用");

    String workId = finalizedWork("exp-bad");
    WorkItem work = store.work(workId);
    var before = store.snapshot();
    String base = "\"workId\":\"" + workId + "\"";

    // 非导出角色（NC-04）→ 403 SCOPE_DENIED
    MvcResult scoped =
        exportReq(workId, "p1", "exp-bad-scope", "{\"workId\":\"" + workId + "\"}");
    assertEquals(403, scoped.getResponse().getStatus(), raw(scoped));
    assertEquals("SCOPE_DENIED", json(scoped).path("error").path("code").asText());

    // 待确认格式 JPG/XLSX → 422 FORMAT_UNSUPPORTED（NC-R-19）
    for (String fmt : List.of("JPG", "XLSX")) {
      MvcResult pending =
          exportReq(workId, "creator", "exp-bad-" + fmt, "{\"workId\":\"" + workId + "\",\"format\":\"" + fmt + "\"}");
      assertEquals(422, pending.getResponse().getStatus(), raw(pending));
      assertEquals("FORMAT_UNSUPPORTED", json(pending).path("error").path("code").asText());
    }
    MvcResult unknownFmt =
        exportReq(workId, "creator", "exp-bad-xml", "{\"workId\":\"" + workId + "\",\"format\":\"XML\"}");
    assertEquals(422, unknownFmt.getResponse().getStatus(), raw(unknownFmt));
    assertEquals("INVALID_OPERAND", json(unknownFmt).path("error").path("code").asText());
    MvcResult badContent =
        exportReq(
            workId,
            "creator",
            "exp-bad-content",
            "{\"workId\":\"" + workId + "\",\"format\":\"CSV\",\"contentItem\":\"DIAGRAM\"}");
    assertEquals(422, badContent.getResponse().getStatus(), raw(badContent));
    assertEquals("INVALID_OPERAND", json(badContent).path("error").path("code").asText());
    MvcResult badRange =
        exportReq(
            workId,
            "creator",
            "exp-bad-range",
            "{\"workId\":\"" + workId + "\",\"range\":\"PARTIAL\"}");
    assertEquals(422, badRange.getResponse().getStatus(), raw(badRange));
    assertEquals("INVALID_OPERAND", json(badRange).path("error").path("code").asText());

    // 三版本号不全：EX-03（NC-R-16），被拒零副作用
    String rRev = work.rRev;
    work.rRev = null;
    var beforeMissing = store.snapshot();
    MvcResult missing =
        exportReq(workId, "creator", "exp-bad-missing", "{\"workId\":\"" + workId + "\"}");
    assertEquals(422, missing.getResponse().getStatus(), raw(missing));
    assertEquals("VALIDATION_FAILED", json(missing).path("error").path("code").asText());
    String missingRaw = raw(missing);
    assertTrue(missingRaw.contains("EX-03") && missingRaw.contains("rRev"), missingRaw);
    assertEquals(beforeMissing, store.snapshot(), "EX-03 拒绝不得产生副作用");
    work.rRev = rRev;

    // 请求显式携带 versions 且 rRev 空 → 422 EX-03；版本与定稿快照不一致 → 409 BASE_CHANGED
    MvcResult blankVersion =
        exportReq(
            workId,
            "creator",
            "exp-bad-blank-ver",
            "{\"workId\":\""
                + workId
                + "\",\"versions\":{\"gRev\":\"G-01\",\"pRev\":\""
                + work.activePRev
                + "\",\"rRev\":\"\",\"finalId\":\""
                + work.finalId
                + "\"}}");
    assertEquals(422, blankVersion.getResponse().getStatus(), raw(blankVersion));
    assertEquals("VALIDATION_FAILED", json(blankVersion).path("error").path("code").asText());
    assertTrue(raw(blankVersion).contains("EX-03"), raw(blankVersion));
    MvcResult mismatch =
        exportReq(
            workId,
            "creator",
            "exp-bad-mismatch",
            "{\"workId\":\""
                + workId
                + "\",\"versions\":{\"gRev\":\"G-01\",\"pRev\":\""
                + work.activePRev
                + "\",\"rRev\":\"R-99\",\"finalId\":\""
                + work.finalId
                + "\"}}");
    assertEquals(409, mismatch.getResponse().getStatus(), raw(mismatch));
    assertEquals("BASE_CHANGED", json(mismatch).path("error").path("code").asText());

    // 完整性 EX-04：图中存在结构环 → 422 VALIDATION_FAILED，固定文案（NC-R-17），零副作用
    draft("d_adjud_" + workId, workId, "ra", "RELATION", "ADJUDICATE_RELATION", work.activePRev);
    Draft adjud = store.draft("d_adjud_" + workId);
    adjud.boundPRev = work.activePRev;
    adjud.relations.clear();
    adjud.relations.add(
        new StoredRelation(
            "R-01",
            "J",
            work.activePRev,
            List.of(
                new StoredRelation.Operand("MEMBER", "RELATION", "R-02", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p1", 2)),
            "J(R2,p1)",
            List.of(),
            null,
            null,
            1));
    adjud.relations.add(
        new StoredRelation(
            "R-02",
            "J",
            work.activePRev,
            List.of(
                new StoredRelation.Operand("MEMBER", "RELATION", "R-01", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p2", 2)),
            "J(R1,p2)",
            List.of(),
            null,
            null,
            2));
    var beforeCycle = store.snapshot();
    MvcResult cycle =
        exportReq(workId, "creator", "exp-bad-cycle", "{\"workId\":\"" + workId + "\"}");
    assertEquals(422, cycle.getResponse().getStatus(), raw(cycle));
    assertEquals("VALIDATION_FAILED", json(cycle).path("error").path("code").asText());
    assertEquals("结构存在循环，请检查关系方向", json(cycle).path("error").path("message").asText());
    assertEquals(beforeCycle, store.snapshot(), "EX-04 拒绝不得产生副作用");

    // 恢复合法关系草稿后确认上组请求均未写入审计/回执/作业等（工作项与草稿保持不变）
    assertEquals(before.works(), store.snapshot().works());
  }

  @Test
  void baselineFormatsProduceExpectedArtifacts() throws Exception {
    String workId = finalizedWork("exp-fmt");
    WorkItem work = store.work(workId);

    MvcResult csvRes =
        exportReq(
            workId,
            "creator",
            "exp-fmt-csv",
            "{\"workId\":\"" + workId + "\",\"format\":\"CSV\",\"contentItem\":\"PROPOSITION_DATA\"}");
    assertEquals(200, csvRes.getResponse().getStatus(), raw(csvRes));
    String csvJob = json(csvRes).path("jobId").asText();
    MvcResult csvDl = getReq("/api/v1/annotation/exports/" + csvJob + "/files/1", "creator");
    assertEquals(200, csvDl.getResponse().getStatus(), raw(csvDl));
    String csv = new String(csvDl.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    assertTrue(csv.startsWith("\uFEFF# caseNo=(2023)苏0106民初18909号"), csv);
    assertTrue(csv.contains("# gRev=G-01"), csv);
    assertTrue(csv.contains("# pRev=" + work.activePRev), csv);
    assertTrue(csv.contains("# rRev=R-01"), csv);
    assertTrue(csv.contains("elementId,displayNo,typeCode,start16,end16,quote"), csv);
    assertTrue(csv.contains("p1,1,SF,0,4,甲事实。"), csv);

    for (String fmt : List.of("SVG", "PNG", "PDF")) {
      String body =
          "{\"workId\":\""
              + workId
              + "\",\"format\":\""
              + fmt
              + "\",\"contentItem\":\""
              + ("PDF".equals(fmt) ? "SUMMARY_REPORT" : "DIAGRAM")
              + "\"}";
      MvcResult res = exportReq(workId, "creator", "exp-fmt-" + fmt, body);
      assertEquals(200, res.getResponse().getStatus(), raw(res));
      String jobId = json(res).path("jobId").asText();
      MvcResult dl = getReq("/api/v1/annotation/exports/" + jobId + "/files/1", "creator");
      assertEquals(200, dl.getResponse().getStatus(), raw(dl));
      byte[] bytes = dl.getResponse().getContentAsByteArray();
      assertTrue(bytes.length > 0, fmt + " 产物为空");
      String text = new String(bytes, StandardCharsets.UTF_8);
      if ("SVG".equals(fmt)) {
        assertTrue(text.startsWith("<?xml") && text.contains("<svg"), text.substring(0, Math.min(80, text.length())));
        assertTrue(text.contains("<metadata>") && text.contains("G-01"), text);
        assertTrue(text.contains(work.activePRev) && text.contains("R-01"), text);
        assertTrue(text.contains(">S(p1, p2)</text>"), "SVG 应绘制关系符号与表达式标签");
        assertTrue(text.contains("data-node=\"p1\""), "SVG 应保留命题节点");
      } else if ("PNG".equals(fmt)) {
        assertEquals((byte) 0x89, bytes[0]);
        assertEquals((byte) 'P', bytes[1]);
        assertEquals((byte) 'N', bytes[2]);
        assertEquals((byte) 'G', bytes[3]);
        JsonNode meta = pngMeta(bytes);
        assertEquals("(2023)苏0106民初18909号", meta.path("caseNo").asText(), "PNG iTXt 应以 UTF-8 保留中文案号");
        assertEquals("G-01", meta.path("gRev").asText());
        assertEquals(work.activePRev, meta.path("pRev").asText());
        assertEquals("R-01", meta.path("rRev").asText());
        assertEquals(work.finalId, meta.path("finalId").asText());
      } else {
        assertTrue(text.startsWith("%PDF-1.4"), text.substring(0, Math.min(20, text.length())));
        assertTrue(text.contains("Summary report"), text);
        assertTrue(text.contains("gRev: G-01"), text);
        assertTrue(text.contains("pRev: " + work.activePRev), text);
        assertTrue(text.contains("rRev: R-01"), text);
        assertTrue(text.contains("exportedAt:"), text);
        assertTrue(text.contains("/ToUnicode"), "含中文案号时应内嵌字形");
        String caseNoHex =
            HexFormat.of()
                .formatHex("caseNo=(2023)苏0106民初18909号".getBytes(StandardCharsets.UTF_16BE));
        assertTrue(text.contains(caseNoHex), "PDF 元信息应保留中文案号");
      }
    }
  }

  @Test
  void wholeTaskExportSkipsUnfinalizedAndPackagesZipManifest() throws Exception {
    String workId = publishWork("exp-whole", "doc_001", "doc_002");
    Task task = store.task(store.work(workId).taskId);
    assertEquals(2, task.workIds.size(), "发布应生成两份文书工作项");
    String sibling = task.workIds.get(1);
    assertNotEquals(workId, sibling);
    String pRev = toRelationAdjudication(workId, "exp-whole");
    saveSupportRelation(workId, pRev, "exp-whole");
    String digest = relationDigest(workId, "ra");
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "exp-whole-finalize",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));

    MvcResult res =
        exportReq(
            workId,
            "creator",
            "exp-whole-1",
            "{\"workId\":\"" + workId + "\",\"format\":\"JSON\",\"range\":\"WHOLE_TASK\"}");
    assertEquals(200, res.getResponse().getStatus(), raw(res));
    JsonNode job = json(res);
    assertTrue(job.path("partial").asBoolean());
    assertEquals(1, job.path("skippedCount").asInt());
    assertEquals("1 份未定稿将被跳过", job.path("message").asText());
    assertEquals(sibling, job.path("skipped").get(0).asText());
    String filename = job.path("files").get(0).path("filename").asText();
    assertTrue(filename.endsWith("_R-01_TASK.zip"), filename);

    MvcResult dl =
        getReq(
            "/api/v1/annotation/exports/" + job.path("jobId").asText() + "/files/1", "creator");
    assertEquals(200, dl.getResponse().getStatus(), raw(dl));
    assertTrue(dl.getResponse().getContentType().startsWith("application/zip"));
    List<String> entries = new ArrayList<>();
    JsonNode manifest = null;
    byte[] jsonBytes = null;
    String jsonName = null;
    try (ZipInputStream zip =
        new ZipInputStream(new ByteArrayInputStream(dl.getResponse().getContentAsByteArray()))) {
      ZipEntry e;
      while ((e = zip.getNextEntry()) != null) {
        entries.add(e.getName());
        byte[] content = zip.readAllBytes();
        if ("manifest.json".equals(e.getName())) {
          manifest = mapper.readTree(content);
        } else {
          jsonName = e.getName();
          jsonBytes = content;
        }
      }
    }
    assertTrue(entries.contains("manifest.json"), entries.toString());
    assertNotNull(manifest, "整任务 ZIP 应含 manifest.json");
    assertNotNull(jsonName);
    assertTrue(jsonName.endsWith("_R-01_RELATION_DATA.json"), jsonName);
    assertEquals("WHOLE_TASK", manifest.path("range").asText());
    assertEquals(1, manifest.path("skippedCount").asInt());
    assertEquals(sibling, manifest.path("skipped").get(0).asText());
    assertEquals(jsonName, manifest.path("files").get(0).path("filename").asText());
    assertEquals(workId, manifest.path("files").get(0).path("workId").asText());
    assertFalse(manifest.path("files").get(0).path("sha256").asText().isBlank());
    assertNotNull(jsonBytes);
    JsonNode inner = mapper.readTree(jsonBytes);
    assertEquals("(2023)苏0106民初18909号", inner.path("caseNo").asText());
    assertEquals(store.work(workId).finalId, inner.path("finalId").asText());
  }

  private JsonNode pngMeta(byte[] png) throws Exception {
    int pos = 8;
    while (pos + 12 <= png.length) {
      int len =
          ((png[pos] & 0xff) << 24)
              | ((png[pos + 1] & 0xff) << 16)
              | ((png[pos + 2] & 0xff) << 8)
              | (png[pos + 3] & 0xff);
      String type = new String(png, pos + 4, 4, StandardCharsets.ISO_8859_1);
      if ("iTXt".equals(type)) {
        byte[] data = java.util.Arrays.copyOfRange(png, pos + 8, pos + 8 + len);
        int i = 0;
        while (i < data.length && data[i] != 0) {
          i++;
        }
        String keyword = new String(data, 0, i, StandardCharsets.ISO_8859_1);
        i += 3;
        while (i < data.length && data[i] != 0) {
          i++;
        }
        i++;
        while (i < data.length && data[i] != 0) {
          i++;
        }
        i++;
        if ("Meta".equals(keyword)) {
          return mapper.readTree(new String(data, i, data.length - i, StandardCharsets.UTF_8));
        }
      }
      pos += 12 + len;
    }
    throw new AssertionError("PNG 缺少 iTXt Meta 元信息块");
  }
}
