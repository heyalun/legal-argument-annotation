package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * F7 正式比对报告持久化与回读（platform v1.19；FR-F5-12、FR-F7-13、设计 §7.2.1/§7.5.1/§7.5.3）：
 *
 * <ol>
 *   <li>命题轮/关系轮报告保存：同只读比对校验与派生，写不可变报告（固定版本/算法/参数/摘要）与
 *       OTHER 审计、幂等回执；不改工作项状态、修订号、草稿与绑定；
 *   <li>幂等：缺 Idempotency-Key 400；同键同摘要重放原回执（同一 reportId、零新增）；同键异摘要 409 KEY_REUSED；
 *   <li>门禁顺序：401 → 404 → 幂等 400/409 → 403 → 状态 409 → 载荷 422；被拒请求零副作用；
 *   <li>关系报告含对齐证据 alignment（SNAPSHOT_ELEMENT_ID + 冻结命题快照映射）与 parameters={}；
 *   <li>回读仅对应轮次当前有效裁定者可见；新有效提交使旧报告 current=false，历史报告仍可回读。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformCompareReportTest {

  private static final String RELATION_PARSE_MESSAGE =
      "解析失败项定位，要求标注员修正后重新提交";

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

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private MockHttpServletRequestBuilder postReq(String url, String actor) {
    var req = post(url);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    return req;
  }

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    var req = postReq(url, actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult putJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    var req = put(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return mvc.perform(req.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private static String hash(int start, int end) {
    return PropositionWorkspace.hash(PropositionTestSupport.TEXT.substring(start, end));
  }

  private static String el(
      String id, int displayNo, int start, int end, String typeCode, String extra) {
    return "{"
        + "\"elementId\":\"" + id + "\","
        + "\"displayNo\":" + displayNo + ","
        + "\"start16\":" + start + ","
        + "\"end16\":" + end + ","
        + "\"typeCode\":\"" + typeCode + "\","
        + "\"quoteHash\":\"" + hash(start, end) + "\""
        + (extra == null ? "" : "," + extra)
        + "}";
  }

  private static String elements(String... items) {
    return "{\"elements\":[" + String.join(",", items) + "]}";
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
  }

  private String publishWork(String keyPrefix) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"比对报告任务\","
            + "\"guideRevisionId\":\"G-01\","
            + "\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\",\"title\":\"文书一\",\"caseNo\":\"(2023)苏0106民初18909号\"}],"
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
    Task publishedTask = store.task(taskId);
    String workId = publishedTask.workIds.get(0);
    PropositionTestSupport.attach(store, store.work(workId));
    return workId;
  }

  private void toElementAnnotation(String workId, String keyPrefix) throws Exception {
    WorkItem w = store.work(workId);
    w.state = "CUT_VERIFYING";
    MvcResult passed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            keyPrefix + "-cut",
            w.etag(),
            "{}");
    assertEquals(200, passed.getResponse().getStatus(), raw(passed));
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work(workId).state);
  }

  private void propositionDraft(String draftId, String workId, String owner, String content) {
    Draft d = new Draft(draftId, workId, owner, "PROPOSITION", "ANNOTATE_PROPOSITION");
    d.content = content;
    store.putDraft(d);
  }

  private void relationDraft(
      String draftId, String workId, String owner, String pRev, List<StoredRelation> relations) {
    Draft d = new Draft(draftId, workId, owner, "RELATION", "ANNOTATE_RELATION");
    d.content = "seed";
    d.boundPRev = pRev;
    d.relations.addAll(relations);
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

  private MvcResult freeze(String workId, String actor, String key) throws Exception {
    String digest =
        getJson("/api/v1/annotation/works/" + workId, actor).path("submissionDigest").asText();
    return postJson(
        "/api/v1/annotation/works/" + workId + "/freeze",
        actor,
        key,
        store.work(workId).etag(),
        "{\"confirm\":true,\"submissionDigest\":\""
            + digest
            + "\",\"noIssueAcknowledged\":true}");
  }

  private String preparePropositionAdjudication(String keyPrefix) throws Exception {
    String workId = publishWork(keyPrefix);
    toElementAnnotation(workId, keyPrefix);
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    return workId;
  }

  private String prepareRelationAdjudication(
      String keyPrefix, List<StoredRelation> r1Relations, List<StoredRelation> r2Relations)
      throws Exception {
    String workId = publishWork(keyPrefix);
    toElementAnnotation(workId, keyPrefix);
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    MvcResult frozen = freeze(workId, "pa", keyPrefix + "-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    relationDraft("d_rel_" + workId + "_r1", workId, "r1", pRev, r1Relations);
    relationDraft("d_rel_" + workId + "_r2", workId, "r2", pRev, r2Relations);
    assertEquals(
        200,
        submit(workId, "r1", keyPrefix + "-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second = submit(workId, "r2", keyPrefix + "-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    return workId;
  }

  private static StoredRelation s(
      String relationId, String pRev, int seq, String source, String target) {
    return new StoredRelation(
        relationId,
        "S",
        pRev,
        List.of(
            new StoredRelation.Operand("SOURCE", "PROPOSITION", source, 1),
            new StoredRelation.Operand("TARGET", "PROPOSITION", target, 2)),
        "S(" + source + ", " + target + ")",
        List.of(),
        null,
        null,
        seq);
  }

  private AuditEvent lastAudit(String action) {
    List<AuditEvent> events = store.auditEvents();
    for (int i = events.size() - 1; i >= 0; i--) {
      if (action.equals(events.get(i).action())) {
        return events.get(i);
      }
    }
    return null;
  }

  private long auditCount(String action) {
    return store.auditEvents().stream().filter(e -> action.equals(e.action())).count();
  }

  /** 1）命题轮报告保存与回读：固定版本/算法/参数/摘要，写 OTHER 审计与回执，不改工作项与草稿。 */
  @Test
  void savePropositionReportPersistsImmutableReportAndReadsBack() throws Exception {
    String workId = preparePropositionAdjudication("k-prep");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";
    WorkItem work = store.work(workId);
    String workEtag = work.etag();
    String p1Etag = store.draft("d_prop_" + workId + "_p1").etag();
    int receiptsBefore = store.receiptCount();

    MvcResult saved = postJson(url, "pa", "k-prep-report-1", null, "{}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    JsonNode report = json(saved);
    String reportId = report.path("reportId").asText();
    assertTrue(reportId.startsWith("cr_"), "reportId 前缀应为 cr_：" + reportId);
    assertEquals(workId, report.path("workId").asText());
    assertEquals(work.taskId, report.path("taskId").asText());
    assertEquals(work.docId, report.path("docId").asText());
    assertEquals("D-01", report.path("dRev").asText());
    assertEquals("G-01", report.path("gRev").asText());
    assertEquals("cRev_unified_auto", report.path("cRev").asText());
    assertTrue(report.path("pRev").isNull(), "命题轮报告 pRev 应为 null：" + report);
    assertEquals("PROPOSITION", report.path("round").asText());
    assertEquals("proposition-compare-v1", report.path("algorithmVersion").asText());
    assertEquals(0.50, report.path("parameters").path("alignmentScoreThreshold").asDouble());
    assertEquals(2, report.path("parameters").path("boundaryToleranceChars").asInt());
    assertEquals(0.30, report.path("parameters").path("unmatchedAlertRate").asDouble());
    assertEquals(2, report.path("versions").size(), raw(saved));
    assertEquals(1, report.path("comparisons").size(), raw(saved));
    assertFalse(report.path("blocked").asBoolean(true), raw(saved));
    String digest = report.path("submissionSetDigest").asText();
    assertTrue(digest.matches("[0-9a-f]{64}"), "submissionSetDigest 应为 SHA-256：" + digest);
    assertFalse(report.path("createdAt").asText().isBlank());
    assertEquals("pa", report.path("createdBy").asText());
    assertTrue(report.path("current").asBoolean(false), raw(saved));

    AuditEvent audit = lastAudit("PROPOSITION_COMPARE_REPORT");
    assertNotNull(audit, "应写 PROPOSITION_COMPARE_REPORT 审计");
    assertEquals("OTHER", audit.category());
    assertEquals(workId, audit.objectId());
    JsonNode after = mapper.valueToTree(audit.after());
    assertEquals(reportId, after.path("reportId").asText());
    assertEquals("proposition-compare-v1", after.path("algorithmVersion").asText());
    assertEquals(digest, after.path("submissionSetDigest").asText());
    assertEquals(2, after.path("versionCount").asInt());
    assertEquals(receiptsBefore + 1, store.receiptCount());

    WorkItem afterSave = store.work(workId);
    assertEquals(workEtag, afterSave.etag(), "报告保存不得改变工作项修订号或状态");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", afterSave.state);
    assertEquals(p1Etag, store.draft("d_prop_" + workId + "_p1").etag(), "不得改动草稿");

    // 回读：当前有效命题裁定者可读、内容一致、实时 current=true，且只读零副作用
    var beforeRead = store.snapshot();
    JsonNode listed = getJson(url, "pa");
    assertEquals(workId, listed.path("workId").asText());
    assertEquals("PROPOSITION", listed.path("round").asText());
    assertEquals(1, listed.path("total").asInt());
    assertEquals(1, listed.path("reports").size());
    JsonNode read = listed.path("reports").get(0);
    assertEquals(reportId, read.path("reportId").asText());
    assertEquals(digest, read.path("submissionSetDigest").asText());
    assertEquals("proposition-compare-v1", read.path("algorithmVersion").asText());
    assertTrue(read.path("current").asBoolean(false), raw(saved));
    assertEquals(2, read.path("versions").size());
    assertEquals(beforeRead, store.snapshot(), "报告回读不得产生任何持久化副作用");
  }

  /** 2）幂等：缺键 400、同键同摘要重放同一 reportId 且零新增、同键异摘要 409 KEY_REUSED。 */
  @Test
  void propositionReportIdempotencyReplayAndKeyReuse() throws Exception {
    String workId = preparePropositionAdjudication("k-rep-idem");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";

    var beforeNoKey = store.snapshot();
    MvcResult noKey = postJson(url, "pa", null, null, "{}");
    assertEquals(400, noKey.getResponse().getStatus(), raw(noKey));
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(noKey).path("error").path("code").asText());
    assertEquals(beforeNoKey, store.snapshot(), "缺幂等键不得产生任何副作用");

    MvcResult first = postJson(url, "pa", "k-rep-idem-key", null, "{}");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    String reportId = json(first).path("reportId").asText();
    long auditsAfterFirst = auditCount("PROPOSITION_COMPARE_REPORT");
    int receiptsAfterFirst = store.receiptCount();
    var afterFirst = store.snapshot();

    MvcResult replay = postJson(url, "pa", "k-rep-idem-key", null, "{}");
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(reportId, json(replay).path("reportId").asText(), "同键重放应返回同一报告");
    assertEquals(afterFirst, store.snapshot(), "重放不得新增报告、审计或回执");
    assertEquals(auditsAfterFirst, auditCount("PROPOSITION_COMPARE_REPORT"));
    assertEquals(receiptsAfterFirst, store.receiptCount());

    var beforeReuse = store.snapshot();
    MvcResult reused = postJson(url, "pa", "k-rep-idem-key", null, "{\"different\":true}");
    assertEquals(409, reused.getResponse().getStatus(), raw(reused));
    assertEquals("KEY_REUSED", json(reused).path("error").path("code").asText());
    assertEquals(beforeReuse, store.snapshot(), "同键异摘要不得产生任何副作用");

    JsonNode listed = getJson(url, "pa");
    assertEquals(1, listed.path("total").asInt(), "重放与拒绝不得产生额外报告：" + listed);
  }

  /** 3）门禁顺序与零副作用：401 → 404 → 幂等 → 403 → 状态 409 → 载荷 422。 */
  @Test
  void propositionReportGatesAndInvalidBodyLeaveNoSideEffects() throws Exception {
    String workId = publishWork("k-rep-gate");
    toElementAnnotation(workId, "k-rep-gate");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";

    MvcResult anonymous = postJson(url, null, "g-anon", null, "{}");
    assertEquals(401, anonymous.getResponse().getStatus(), raw(anonymous));
    assertEquals("UNAUTHENTICATED", json(anonymous).path("error").path("code").asText());

    putActor("outsider", "PROPOSITION_ADJUDICATOR");
    var beforeAll = store.snapshot();
    MvcResult notVisible = postJson(url, "outsider", "g-out", null, "{}");
    assertEquals(404, notVisible.getResponse().getStatus(), raw(notVisible));
    assertEquals("NOT_VISIBLE", json(notVisible).path("error").path("code").asText());
    assertEquals(beforeAll, store.snapshot());

    // 状态门禁 409：命题标注阶段不可保存报告
    MvcResult wrongState = postJson(url, "pa", "g-state", null, "{}");
    assertEquals(409, wrongState.getResponse().getStatus(), raw(wrongState));
    assertEquals("STAGE_CLOSED", json(wrongState).path("error").path("code").asText());
    assertEquals(beforeAll, store.snapshot(), "状态门禁拒绝不得产生任何副作用");

    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", "k-rep-gate-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-rep-gate-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    // 已分配命题标注员无 ADJUDICATE_PROPOSITION 权限 → 403
    var beforeDeny = store.snapshot();
    MvcResult denied = postJson(url, "p1", "g-deny", null, "{}");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());

    // 载荷不是合法 JSON → 422 INVALID_OPERAND（在状态/快照校验通过后）
    var beforeBadBody = store.snapshot();
    MvcResult badBody = postJson(url, "pa", "g-bad", null, "{not-json");
    assertEquals(422, badBody.getResponse().getStatus(), raw(badBody));
    assertEquals("INVALID_OPERAND", json(badBody).path("error").path("code").asText());
    assertEquals(beforeBadBody, store.snapshot(), "非法请求体不得产生任何副作用");
    assertEquals(0, auditCount("PROPOSITION_COMPARE_REPORT"));
  }

  /** 4）关系轮报告：对齐证据 alignment 固定冻结快照映射、parameters={}、审计与按轮次权限回读。 */
  @Test
  void saveRelationReportPersistsAlignmentEvidenceAndReadsBack() throws Exception {
    String workId = publishWork("k-rel-rep");
    toElementAnnotation(workId, "k-rel-rep");
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", "k-rel-rep-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-rel-rep-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    MvcResult frozen = freeze(workId, "pa", "k-rel-rep-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    relationDraft(
        "d_rel_" + workId + "_r1", workId, "r1", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    relationDraft(
        "d_rel_" + workId + "_r2", workId, "r2", pRev, List.of(s("R-01", pRev, 1, "p2", "p1")));
    assertEquals(
        200,
        submit(workId, "r1", "k-rel-rep-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second =
        submit(workId, "r2", "k-rel-rep-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    String url = "/api/v1/annotation/works/" + workId + "/relation-compare-reports";
    WorkItem work = store.work(workId);
    String workEtag = work.etag();
    int receiptsBefore = store.receiptCount();

    MvcResult saved = postJson(url, "ra", "k-rel-rep-report-1", null, "{}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    JsonNode report = json(saved);
    String reportId = report.path("reportId").asText();
    assertTrue(reportId.startsWith("cr_"), "reportId 前缀应为 cr_：" + reportId);
    assertEquals(workId, report.path("workId").asText());
    assertEquals(work.taskId, report.path("taskId").asText());
    assertEquals(work.docId, report.path("docId").asText());
    assertEquals("D-01", report.path("dRev").asText());
    assertEquals("G-01", report.path("gRev").asText());
    assertEquals("cRev_unified_auto", report.path("cRev").asText());
    assertEquals(pRev, report.path("pRev").asText());
    assertEquals("RELATION", report.path("round").asText());
    assertEquals("relation-compare-v1", report.path("algorithmVersion").asText());
    assertTrue(report.path("parameters").isObject(), raw(saved));
    assertEquals(0, report.path("parameters").size(), "关系轮报告 parameters 应为空对象：" + raw(saved));
    JsonNode alignment = report.path("alignment");
    assertEquals("SNAPSHOT_ELEMENT_ID", alignment.path("basis").asText());
    assertEquals(pRev, alignment.path("pRev").asText());
    JsonNode mapping = alignment.path("mapping");
    assertEquals(3, mapping.size(), "对齐映射应覆盖冻结命题快照全部要素：" + raw(saved));
    assertEquals("p1", mapping.get(0).path("elementId").asText());
    assertEquals(1, mapping.get(0).path("displayNo").asInt());
    assertEquals("SF", mapping.get(0).path("typeCode").asText());
    assertEquals("p2", mapping.get(1).path("elementId").asText());
    assertEquals(2, mapping.get(1).path("displayNo").asInt());
    assertEquals("SF", mapping.get(1).path("typeCode").asText());
    assertEquals("p3", mapping.get(2).path("elementId").asText());
    assertEquals(3, mapping.get(2).path("displayNo").asInt());
    assertEquals("SM", mapping.get(2).path("typeCode").asText());
    assertEquals(2, report.path("versions").size(), raw(saved));
    assertEquals(1, report.path("comparisons").size(), raw(saved));
    assertEquals(
        "DIRECTION_OR_TARGET_MISMATCH",
        report.path("comparisons").get(0).path("differences").get(0).path("code").asText());
    assertEquals(2, report.path("presence").size(), raw(saved));
    String digest = report.path("submissionSetDigest").asText();
    assertTrue(digest.matches("[0-9a-f]{64}"), "submissionSetDigest 应为 SHA-256：" + digest);
    assertFalse(report.path("createdAt").asText().isBlank());
    assertEquals("ra", report.path("createdBy").asText());
    assertTrue(report.path("current").asBoolean(false), raw(saved));

    AuditEvent audit = lastAudit("RELATION_COMPARE_REPORT");
    assertNotNull(audit, "应写 RELATION_COMPARE_REPORT 审计");
    assertEquals("OTHER", audit.category());
    assertEquals(workId, audit.objectId());
    JsonNode after = mapper.valueToTree(audit.after());
    assertEquals(reportId, after.path("reportId").asText());
    assertEquals("relation-compare-v1", after.path("algorithmVersion").asText());
    assertEquals(digest, after.path("submissionSetDigest").asText());
    assertEquals(2, after.path("versionCount").asInt());
    assertEquals(receiptsBefore + 1, store.receiptCount());
    assertEquals(workEtag, store.work(workId).etag(), "关系报告保存不得改变工作项状态或修订号");

    // 回读权限：仅当前有效关系裁定者；其他角色/未分配/未认证分别 403/404/401
    var beforeRead = store.snapshot();
    JsonNode listed = getJson(url, "ra");
    assertEquals("RELATION", listed.path("round").asText());
    assertEquals(1, listed.path("total").asInt());
    JsonNode read = listed.path("reports").get(0);
    assertEquals(reportId, read.path("reportId").asText());
    assertEquals(pRev, read.path("alignment").path("pRev").asText());
    assertTrue(read.path("current").asBoolean(false), raw(saved));
    assertEquals(beforeRead, store.snapshot(), "报告回读不得产生任何持久化副作用");

    MvcResult byAnnotator = mvc.perform(get(url).header("X-Actor-Id", "r1")).andReturn();
    assertEquals(403, byAnnotator.getResponse().getStatus(), raw(byAnnotator));
    assertEquals("SCOPE_DENIED", json(byAnnotator).path("error").path("code").asText());
    MvcResult byPropAdj = mvc.perform(get(url).header("X-Actor-Id", "pa")).andReturn();
    assertEquals(403, byPropAdj.getResponse().getStatus(), raw(byPropAdj));
    assertEquals("SCOPE_DENIED", json(byPropAdj).path("error").path("code").asText());
    putActor("outsider", "RELATION_ADJUDICATOR");
    MvcResult outsider = mvc.perform(get(url).header("X-Actor-Id", "outsider")).andReturn();
    assertEquals(404, outsider.getResponse().getStatus(), raw(outsider));
    assertEquals("NOT_VISIBLE", json(outsider).path("error").path("code").asText());
    MvcResult anonymous = mvc.perform(get(url)).andReturn();
    assertEquals(401, anonymous.getResponse().getStatus(), raw(anonymous));
    assertEquals("UNAUTHENTICATED", json(anonymous).path("error").path("code").asText());

    // 命题报告列表不可被关系裁定者读取
    String propUrl = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";
    MvcResult crossRound = mvc.perform(get(propUrl).header("X-Actor-Id", "ra")).andReturn();
    assertEquals(403, crossRound.getResponse().getStatus(), raw(crossRound));
    assertEquals("SCOPE_DENIED", json(crossRound).path("error").path("code").asText());
  }

  /** 5）命题轮新有效提交使旧报告 current=false，历史报告保持可回读；再保存生成新现行报告。 */
  @Test
  void propositionReportBecomesHistoricalAfterNewSubmission() throws Exception {
    String workId = preparePropositionAdjudication("k-rep-hist");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";
    MvcResult first = postJson(url, "pa", "k-rep-hist-r1", null, "{}");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    JsonNode firstReport = json(first);
    String firstId = firstReport.path("reportId").asText();
    String firstDigest = firstReport.path("submissionSetDigest").asText();
    assertEquals("d_prop_" + workId + "_p1", firstReport.path("versions").get(0).path("draftId").asText());

    // p1 在待命题裁定阶段新建草稿并补交 → 提交集合摘要变化、状态不变
    String revised =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SM", null));
    propositionDraft("d_prop2_" + workId + "_p1", workId, "p1", revised);
    MvcResult resubmitted =
        submit(workId, "p1", "k-rep-hist-sp2", "d_prop2_" + workId + "_p1");
    assertEquals(200, resubmitted.getResponse().getStatus(), raw(resubmitted));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    assertTrue(store.work(workId).subFlags.contains("PENDING_RECHECK"));

    JsonNode listed = getJson(url, "pa");
    assertEquals(1, listed.path("total").asInt());
    JsonNode old = listed.path("reports").get(0);
    assertEquals(firstId, old.path("reportId").asText());
    assertFalse(old.path("current").asBoolean(true), "新有效提交后旧报告应成为历史：" + listed);
    assertEquals(firstDigest, old.path("submissionSetDigest").asText(), "历史报告摘要不得被改写");
    assertEquals(
        "d_prop_" + workId + "_p1",
        old.path("versions").get(0).path("draftId").asText(),
        "历史报告不得随新提交重算版本快照：" + listed);

    // 重新保存报告 → 新现行报告，旧报告仍为历史
    MvcResult second = postJson(url, "pa", "k-rep-hist-r2", null, "{}");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    JsonNode secondReport = json(second);
    assertNotEquals(firstId, secondReport.path("reportId").asText());
    assertNotEquals(firstDigest, secondReport.path("submissionSetDigest").asText());
    assertEquals(
        "d_prop2_" + workId + "_p1",
        secondReport.path("versions").get(0).path("draftId").asText());
    assertTrue(secondReport.path("current").asBoolean(false), raw(second));

    JsonNode after = getJson(url, "pa");
    assertEquals(2, after.path("total").asInt());
    assertEquals(firstId, after.path("reports").get(0).path("reportId").asText());
    assertFalse(after.path("reports").get(0).path("current").asBoolean(true));
    assertEquals(
        secondReport.path("reportId").asText(),
        after.path("reports").get(1).path("reportId").asText());
    assertTrue(after.path("reports").get(1).path("current").asBoolean(false), after.toString());
    assertEquals(2, auditCount("PROPOSITION_COMPARE_REPORT"));
  }

  /** 6）关系轮新有效提交使旧报告 current=false；历史报告保留原对齐证据与版本。 */
  @Test
  void relationReportBecomesHistoricalAfterNewSubmission() throws Exception {
    String workId = publishWork("k-rel-hist");
    toElementAnnotation(workId, "k-rel-hist");
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", "k-rel-hist-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-rel-hist-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    MvcResult frozen = freeze(workId, "pa", "k-rel-hist-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    relationDraft(
        "d_rel_" + workId + "_r1", workId, "r1", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    relationDraft(
        "d_rel_" + workId + "_r2", workId, "r2", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    assertEquals(
        200,
        submit(workId, "r1", "k-rel-hist-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second =
        submit(workId, "r2", "k-rel-hist-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    String url = "/api/v1/annotation/works/" + workId + "/relation-compare-reports";
    MvcResult first = postJson(url, "ra", "k-rel-hist-r1", null, "{}");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    JsonNode firstReport = json(first);
    String firstId = firstReport.path("reportId").asText();
    String firstDigest = firstReport.path("submissionSetDigest").asText();

    // r1 补交新关系草稿（引用合法）→ 摘要变化、状态仍为待关系裁定
    relationDraft(
        "d_rel2_" + workId + "_r1",
        workId,
        "r1",
        pRev,
        List.of(s("R-01", pRev, 1, "p1", "p2"), s("R-02", pRev, 2, "p2", "p1")));
    MvcResult resubmitted =
        submit(workId, "r1", "k-rel-hist-sr3", "d_rel2_" + workId + "_r1");
    assertEquals(200, resubmitted.getResponse().getStatus(), raw(resubmitted));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    JsonNode listed = getJson(url, "ra");
    assertEquals(1, listed.path("total").asInt());
    JsonNode old = listed.path("reports").get(0);
    assertEquals(firstId, old.path("reportId").asText());
    assertFalse(old.path("current").asBoolean(true), "新关系提交后旧报告应成为历史：" + listed);
    assertEquals(firstDigest, old.path("submissionSetDigest").asText());
    assertEquals(
        "d_rel_" + workId + "_r1",
        old.path("versions").get(0).path("draftId").asText(),
        "历史关系报告应保留原版本草稿：" + listed);
    assertEquals(pRev, old.path("alignment").path("pRev").asText());
    assertEquals(3, old.path("alignment").path("mapping").size());

    MvcResult newReport = postJson(url, "ra", "k-rel-hist-r2", null, "{}");
    assertEquals(200, newReport.getResponse().getStatus(), raw(newReport));
    JsonNode newBody = json(newReport);
    assertTrue(newBody.path("current").asBoolean(false), raw(newReport));
    assertEquals(
        "d_rel2_" + workId + "_r1",
        newBody.path("versions").get(0).path("draftId").asText());
    assertEquals(2, newBody.path("versions").size());
    JsonNode after = getJson(url, "ra");
    assertEquals(2, after.path("total").asInt());
    assertFalse(after.path("reports").get(0).path("current").asBoolean(true));
    assertTrue(after.path("reports").get(1).path("current").asBoolean(false), after.toString());
  }

  /** 7）关系报告校验失败（不可解析表达式）→ 422 固定文案与定位且零副作用（不落盘报告/审计/回执）。 */
  @Test
  void relationReportValidationFailureLeavesNoSideEffects() throws Exception {
    String workId = publishWork("k-rel-bad");
    toElementAnnotation(workId, "k-rel-bad");
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", "k-rel-bad-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-rel-bad-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    MvcResult frozen = freeze(workId, "pa", "k-rel-bad-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    StoredRelation good = s("R-01", pRev, 1, "p1", "p2");
    StoredRelation broken =
        new StoredRelation(
            "R-01", "S", pRev, good.operands, "S(p1, p2", List.of(), null, null, 1);
    relationDraft("d_rel_" + workId + "_r1", workId, "r1", pRev, List.of(broken));
    relationDraft("d_rel_" + workId + "_r2", workId, "r2", pRev, List.of(broken));
    assertEquals(
        200,
        submit(workId, "r1", "k-rel-bad-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second =
        submit(workId, "r2", "k-rel-bad-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    String url = "/api/v1/annotation/works/" + workId + "/relation-compare-reports";
    var before = store.snapshot();
    MvcResult failed = postJson(url, "ra", "k-rel-bad-report", null, "{}");
    assertEquals(422, failed.getResponse().getStatus(), raw(failed));
    JsonNode error = json(failed).path("error");
    assertEquals("VALIDATION_FAILED", error.path("code").asText(), raw(failed));
    assertEquals(RELATION_PARSE_MESSAGE, error.path("message").asText(), raw(failed));
    assertEquals(before, store.snapshot(), "关系报告校验失败不得产生任何持久化副作用");
    assertEquals(0, auditCount("RELATION_COMPARE_REPORT"));
    assertEquals(0, getJson(url, "ra").path("total").asInt(), "校验失败不得落盘报告");

    // 已分配关系标注员无 ADJUDICATE_RELATION 权限 → 403 零副作用
    var beforeDeny = store.snapshot();
    MvcResult denied = postJson(url, "r1", "k-rel-bad-deny", null, "{}");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());

    // 状态门禁：关系标注前的阶段保存关系报告 → 409 零副作用
    String earlyWorkId = publishWork("k-rel-early");
    assertNull(store.work(earlyWorkId).activePRev);
    String earlyUrl = "/api/v1/annotation/works/" + earlyWorkId + "/relation-compare-reports";
    var beforeEarly = store.snapshot();
    MvcResult wrongState = postJson(earlyUrl, "ra", "k-rel-early-report", null, "{}");
    assertEquals(409, wrongState.getResponse().getStatus(), raw(wrongState));
    assertEquals("STAGE_CLOSED", json(wrongState).path("error").path("code").asText());
    assertEquals(beforeEarly, store.snapshot());
  }
}
