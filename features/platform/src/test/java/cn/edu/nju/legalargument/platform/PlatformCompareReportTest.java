package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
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
    PropositionTestSupport.markGraphReviewed(d);
    store.putDraft(d);
  }

  private void sealRelationSubmissions(String workId, String... draftIds) {
    WorkItem work = store.work(workId);
    for (String draftId : draftIds) {
      Draft draft = store.draft(draftId);
      draft.submitted = true;
      work.relationSubmissionDrafts.add(draftId);
      work.relationSubmissionHistory.add(draftId);
      work.relationSubmitters.add(draft.ownerId);
    }
    work.state = "PENDING_RELATION_ADJUDICATION";
    work.submittedRelation = work.relationSubmitters.size();
  }

  private MvcResult submit(String workId, String actor, String key, String draftId) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        store.draft(draftId).etag(),
        PropositionTestSupport.submissionBody(store.draft(draftId)));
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

  /** 关系轮待裁定工作项：冻结后 r1/r2 提交相同合法关系，供并发/基准异常回归复用。 */
  private String prepareRelationWork(String keyPrefix) throws Exception {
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
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    relationDraft(
        "d_rel_" + workId + "_r1", workId, "r1", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    relationDraft(
        "d_rel_" + workId + "_r2", workId, "r2", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    assertEquals(
        200,
        submit(workId, "r1", keyPrefix + "-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second = submit(workId, "r2", keyPrefix + "-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    return workId;
  }

  /** 复制命题绑定并按需替换 workId/taskId/docId/dRev/gRev/cRev 或冻结历史，模拟持久化绑定异常。 */
  private PropositionBinding copyBinding(
      PropositionBinding base,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      List<PropositionWorkspace.FrozenVersion> versions) {
    PropositionBinding copy =
        new PropositionBinding(
            base.workId,
            base.taskId,
            docId,
            dRev,
            gRev,
            cRev,
            base.text,
            base.cutUnits,
            base.enabledLabelCodes);
    copy.draft.addAll(base.draft);
    copy.decisionDraft = base.decisionDraft;
    if (versions != null) {
      copy.versions.addAll(versions);
    }
    copy.receipts.addAll(base.receipts);
    copy.revision = base.revision;
    return copy;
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
    JsonNode lanes = report.path("lanes");
    assertEquals(2, lanes.size(), "关系报告应附 F8 授权对照通道：" + raw(saved));
    Set<String> laneVersionIds = new HashSet<>();
    for (JsonNode version : report.path("versions")) {
      JsonNode lane = null;
      for (JsonNode candidate : lanes) {
        if (version.path("userId").asText().equals(candidate.path("userId").asText())) {
          lane = candidate;
          break;
        }
      }
      assertNotNull(lane, "每个提交版本都应有对应 lane：" + version);
      String versionId = lane.path("versionId").asText();
      assertTrue(versionId.matches("v_[0-9a-f]{24}"), "versionId 应为匿名稳定键：" + versionId);
      assertTrue(laneVersionIds.add(versionId), "versionId 不得重复：" + versionId);
      assertEquals(version.path("draftId").asText(), lane.path("draftId").asText());
      assertEquals(version.path("revision").asLong(), lane.path("revision").asLong());
      assertTrue(lane.path("submissionId").asText().startsWith("sub_"), lane.toString());
      assertEquals("cRev_unified_auto", lane.path("cRev").asText());
      assertEquals(work.docId, lane.path("docId").asText());
      JsonNode renderInput = lane.path("renderInput");
      assertEquals("COMPARISON", renderInput.path("view").asText());
      assertEquals(workId, renderInput.path("meta").path("workId").asText());
      assertEquals(pRev, renderInput.path("meta").path("pRev").asText());
      assertTrue(renderInput.path("meta").path("rRev").isNull());
      assertTrue(renderInput.path("meta").path("finalId").isNull());
      assertFalse(renderInput.path("meta").path("exportReady").asBoolean(true));
      assertTrue(renderInput.path("meta").path("preview").asBoolean(false));
      JsonNode layout = lane.path("layout");
      assertEquals("2.0", layout.path("algorithmVersion").asText());
      assertTrue(layout.path("preview").asBoolean(false));
      assertFalse(layout.path("exportReady").asBoolean(true));
      Map<String, String> relationNodes = new LinkedHashMap<>();
      for (JsonNode node : renderInput.path("nodes")) {
        if ("RELATION".equals(node.path("kind").asText())) {
          relationNodes.put(node.path("id").asText(), node.path("expression").asText());
        }
      }
      assertEquals(version.path("relations").size(), relationNodes.size(), lane.toString());
      for (JsonNode relation : version.path("relations")) {
        assertEquals(
            relation.path("expression").asText(),
            relationNodes.get(relation.path("relationId").asText()),
            lane.toString());
      }
    }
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
    assertEquals(report.path("lanes"), read.path("lanes"), "回读应原样保留授权对照通道");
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

  /** 4b）授权对照通道的稳定匿名版本键不随重复保存改变，且可供前端按当前权限投影。 */
  @Test
  void relationReportLanesKeepStableAnonymousVersionKeysAcrossRepeatedReports() throws Exception {
    String workId = prepareRelationWork("k-lane-stable");
    String url = "/api/v1/annotation/works/" + workId + "/relation-compare-reports";
    MvcResult first = postJson(url, "ra", "k-lane-stable-r1", null, "{}");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    JsonNode firstReport = json(first);
    assertEquals(2, firstReport.path("lanes").size(), raw(first));
    Map<String, String> keysByUser = new LinkedHashMap<>();
    for (JsonNode lane : firstReport.path("lanes")) {
      String userId = lane.path("userId").asText();
      String versionId = lane.path("versionId").asText();
      assertTrue(versionId.matches("v_[0-9a-f]{24}"), "versionId 应为匿名稳定键：" + versionId);
      assertFalse(versionId.contains(userId), "versionId 不得泄露标注员 ID：" + versionId);
      keysByUser.put(userId, versionId);
    }
    assertEquals(Set.of("r1", "r2"), keysByUser.keySet());

    MvcResult second = postJson(url, "ra", "k-lane-stable-r2", null, "{}");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    JsonNode secondReport = json(second);
    for (JsonNode lane : secondReport.path("lanes")) {
      assertEquals(
          keysByUser.get(lane.path("userId").asText()),
          lane.path("versionId").asText(),
          "同一提交版本的授权版本键应保持稳定：" + lane);
    }
    JsonNode listed = getJson(url, "ra");
    assertEquals(2, listed.path("total").asInt());
    assertEquals(2, listed.path("reports").get(0).path("lanes").size());
    assertEquals(2, listed.path("reports").get(1).path("lanes").size());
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
    // v1.22：不可解析关系在提交阶段即被 UC18 前置校验拒绝，此处直接封存为已提交以测试报告端兜底。
    sealRelationSubmissions(
        workId, "d_rel_" + workId + "_r1", "d_rel_" + workId + "_r2");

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

  /** 8）保存与 current 复用完整绑定 + ACTIVE 冻结快照校验（issue #49 场景 2）。 */
  @Test
  void reportCurrentAndSaveShareFullBindingAndFrozenSnapshotValidation() throws Exception {
    // 命题轮：绑定 docId 异常
    String propWorkId = preparePropositionAdjudication("k-guard-prop");
    String propUrl =
        "/api/v1/annotation/works/" + propWorkId + "/proposition-compare-reports";
    MvcResult propSaved = postJson(propUrl, "pa", "k-guard-prop-r1", null, "{}");
    assertEquals(200, propSaved.getResponse().getStatus(), raw(propSaved));
    JsonNode propReport = json(propSaved);
    String propReportId = propReport.path("reportId").asText();
    String propDigest = propReport.path("submissionSetDigest").asText();
    PropositionBinding propBinding = store.propositionBinding(propWorkId);
    store.putPropositionBinding(
        copyBinding(
            propBinding,
            "wrong-doc",
            propBinding.dRev,
            propBinding.gRev,
            propBinding.cRev,
            null));

    JsonNode propListed = getJson(propUrl, "pa");
    assertEquals(1, propListed.path("total").asInt());
    JsonNode oldProp = propListed.path("reports").get(0);
    assertEquals(propReportId, oldProp.path("reportId").asText());
    assertEquals(propDigest, oldProp.path("submissionSetDigest").asText());
    assertEquals(
        "d_prop_" + propWorkId + "_p1",
        oldProp.path("versions").get(0).path("draftId").asText());
    assertFalse(
        oldProp.path("current").asBoolean(true),
        "绑定 docId 异常时历史命题报告应非现行：" + propListed);

    MvcResult propCompare =
        postJson(
            "/api/v1/annotation/works/" + propWorkId + "/proposition-compare",
            "pa",
            null,
            null,
            null);
    assertEquals(409, propCompare.getResponse().getStatus(), raw(propCompare));
    assertEquals("BASE_CHANGED", json(propCompare).path("error").path("code").asText());

    var beforePropReject = store.snapshot();
    MvcResult propRejected = postJson(propUrl, "pa", "k-guard-prop-r2", null, "{}");
    assertEquals(409, propRejected.getResponse().getStatus(), raw(propRejected));
    assertEquals("BASE_CHANGED", json(propRejected).path("error").path("code").asText());
    assertEquals(beforePropReject, store.snapshot(), "绑定异常时新保存不得产生副作用");
    assertEquals(1, auditCount("PROPOSITION_COMPARE_REPORT"));
    assertEquals(1, getJson(propUrl, "pa").path("total").asInt());

    // 关系轮：dRev/gRev 异常、ACTIVE 冻结快照缺失、绑定 cRev 与冻结快照不一致
    String relWorkId = prepareRelationWork("k-guard-rel");
    String relUrl = "/api/v1/annotation/works/" + relWorkId + "/relation-compare-reports";
    MvcResult relSaved = postJson(relUrl, "ra", "k-guard-rel-r1", null, "{}");
    assertEquals(200, relSaved.getResponse().getStatus(), raw(relSaved));
    JsonNode relReport = json(relSaved);
    String relReportId = relReport.path("reportId").asText();
    String relDigest = relReport.path("submissionSetDigest").asText();
    PropositionBinding relBinding = store.propositionBinding(relWorkId);

    // 场景 A：绑定 dRev/gRev 错误
    store.putPropositionBinding(
        copyBinding(
            relBinding,
            relBinding.docId,
            "wrong-dRev",
            "wrong-gRev",
            relBinding.cRev,
            null));
    assertRelationHistoryNotCurrentAndSaveRejected(
        relWorkId, relUrl, relReportId, relDigest, "k-guard-rel-a");

    // 场景 B：ACTIVE 冻结快照缺失（work.activePRev 仍存在）
    store.putPropositionBinding(
        copyBinding(
            relBinding,
            relBinding.docId,
            relBinding.dRev,
            relBinding.gRev,
            relBinding.cRev,
            List.of()));
    assertNotNull(store.work(relWorkId).activePRev);
    assertRelationHistoryNotCurrentAndSaveRejected(
        relWorkId, relUrl, relReportId, relDigest, "k-guard-rel-b");

    // 场景 C：绑定 cRev 与活跃冻结快照 cRev 不一致 → 409 BASE_CHANGED，绝不写入 another cRev
    store.putPropositionBinding(
        copyBinding(
            relBinding,
            relBinding.docId,
            relBinding.dRev,
            relBinding.gRev,
            "different-cut",
            relBinding.versions));
    MvcResult badCut =
        assertRelationHistoryNotCurrentAndSaveRejected(
            relWorkId, relUrl, relReportId, relDigest, "k-guard-rel-c");
    assertEquals(
        "cRev",
        json(badCut).path("error").path("details").get(0).path("field").asText(),
        raw(badCut));
    JsonNode relAfter = getJson(relUrl, "ra");
    assertEquals(1, relAfter.path("total").asInt());
    assertEquals(relReportId, relAfter.path("reports").get(0).path("reportId").asText());
    assertEquals("cRev_unified_auto", relAfter.path("reports").get(0).path("cRev").asText());
    assertEquals(3, relAfter.path("reports").get(0).path("alignment").path("mapping").size());
    assertEquals(1, auditCount("RELATION_COMPARE_REPORT"));

    // 恢复绑定后历史报告重新成为现行：current 完全按当前基准与提交集合实时计算
    store.putPropositionBinding(relBinding);
    JsonNode restored = getJson(relUrl, "ra");
    assertTrue(
        restored.path("reports").get(0).path("current").asBoolean(false),
        "恢复绑定后历史关系报告应重新成为现行：" + restored);
  }

  private MvcResult assertRelationHistoryNotCurrentAndSaveRejected(
      String workId, String url, String reportId, String digest, String keyPrefix)
      throws Exception {
    JsonNode listed = getJson(url, "ra");
    assertEquals(1, listed.path("total").asInt());
    JsonNode old = listed.path("reports").get(0);
    assertEquals(reportId, old.path("reportId").asText());
    assertEquals(digest, old.path("submissionSetDigest").asText());
    assertEquals("cRev_unified_auto", old.path("cRev").asText());
    assertEquals(3, old.path("alignment").path("mapping").size());
    assertFalse(
        old.path("current").asBoolean(true), "基准异常时历史关系报告应非现行：" + listed);

    MvcResult compare =
        postJson(
            "/api/v1/annotation/works/" + workId + "/relation-compare",
            "ra",
            null,
            null,
            null);
    assertEquals(409, compare.getResponse().getStatus(), raw(compare));
    assertEquals("BASE_CHANGED", json(compare).path("error").path("code").asText());

    var before = store.snapshot();
    MvcResult rejected = postJson(url, "ra", keyPrefix + "-report", null, "{}");
    assertEquals(409, rejected.getResponse().getStatus(), raw(rejected));
    assertEquals("BASE_CHANGED", json(rejected).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "基准异常时新保存不得产生副作用");
    return rejected;
  }

  /** 9）报告深度不可变：嵌套版本/要素写入不影响回读，同一 reportId 不可覆盖（issue #49 场景 3）。 */
  @Test
  @SuppressWarnings({"unchecked", "rawtypes"})
  void storedCompareReportIsDeeplyImmutableAndRejectsOverwrite() throws Exception {
    // 构造入参中的嵌套结构后续被外部修改，不得影响报告快照
    Map<String, Object> nested = new LinkedHashMap<>();
    nested.put("userId", "p1");
    Map<String, Object> listItem = new LinkedHashMap<>();
    listItem.put("title", "orig");
    List<Object> list = new ArrayList<>();
    list.add(listItem);
    Map<String, Object> source = new LinkedHashMap<>();
    source.put("nested", nested);
    source.put("items", list);
    source.put("nullable", null);
    CompareReport direct =
        new CompareReport(
            "cr_probe",
            "w",
            "t",
            "doc",
            "PROPOSITION",
            "D-01",
            "G-01",
            "c",
            "p",
            "alg",
            "dig",
            "at",
            "by",
            source);
    nested.put("userId", "mutated");
    listItem.put("title", "mutated");
    list.add("extra");
    source.put("newKey", "x");
    assertEquals("p1", ((Map<?, ?>) direct.body.get("nested")).get("userId"));
    assertEquals("orig", ((Map<?, ?>) ((List<?>) direct.body.get("items")).get(0)).get("title"));
    assertEquals(1, ((List<?>) direct.body.get("items")).size());
    assertTrue(direct.body.containsKey("nullable"));
    assertNull(direct.body.get("nullable"));
    assertFalse(direct.body.containsKey("newKey"));
    assertThrows(
        UnsupportedOperationException.class,
        () -> ((Map) direct.body.get("nested")).put("userId", "changed"));
    assertThrows(
        UnsupportedOperationException.class, () -> ((List) direct.body.get("items")).add("x"));

    // 经存储对象改写嵌套 versions[0]/elements[0] 必须失败，回读保持原样
    String workId = preparePropositionAdjudication("k-immut");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare-reports";
    MvcResult saved = postJson(url, "pa", "k-immut-r1", null, "{}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    String reportId = json(saved).path("reportId").asText();
    CompareReport stored = store.compareReport(reportId);
    assertNotNull(stored);
    assertThrows(
        UnsupportedOperationException.class, () -> ((Map) stored.body).put("reportId", "changed"));
    List<?> versions = (List<?>) stored.body.get("versions");
    Map<?, ?> firstVersion = (Map<?, ?>) versions.get(0);
    assertThrows(
        UnsupportedOperationException.class,
        () -> ((Map) firstVersion).put("userId", "changed"));
    assertThrows(UnsupportedOperationException.class, () -> ((List) versions).clear());
    Map<?, ?> firstElement = (Map<?, ?>) ((List<?>) firstVersion.get("elements")).get(0);
    assertThrows(
        UnsupportedOperationException.class,
        () -> ((Map) firstElement).put("elementId", "changed"));

    // 同 reportId 再写必须被拒绝且不覆盖原报告
    CompareReport duplicate =
        new CompareReport(
            reportId,
            "other-work",
            "other-task",
            "other-doc",
            "PROPOSITION",
            "D-01",
            "G-01",
            "C",
            "P",
            "alg",
            "dig",
            "at",
            "by",
            new LinkedHashMap<>());
    assertThrows(IllegalStateException.class, () -> store.putCompareReport(duplicate));
    assertEquals(stored, store.compareReport(reportId));

    JsonNode listed = getJson(url, "pa");
    assertEquals(1, listed.path("total").asInt());
    JsonNode read = listed.path("reports").get(0);
    assertEquals(reportId, read.path("reportId").asText());
    assertEquals("p1", read.path("versions").get(0).path("userId").asText());
    assertEquals("p1", read.path("versions").get(0).path("elements").get(0).path("elementId").asText());
    assertEquals(1, auditCount("PROPOSITION_COMPARE_REPORT"));
  }

  /** 10）并发同键保存原子性：同摘要同 reportId 唯一报告/审计/回执；异摘要仅 1 成功其余 409（issue #49 场景 1）。 */
  @Test
  void concurrentSameKeyCompareReportSavesAreAtomic() throws Exception {
    String propWorkId = preparePropositionAdjudication("k-race-prop");
    String propUrl =
        "/api/v1/annotation/works/" + propWorkId + "/proposition-compare-reports";
    List<String> sameBodies = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      sameBodies.add("{}");
    }
    List<MvcResult> sameKey =
        postConcurrently(propUrl, "pa", "race-same-key", sameBodies);
    Set<String> reportIds = new HashSet<>();
    for (MvcResult r : sameKey) {
      assertEquals(200, r.getResponse().getStatus(), raw(r));
      reportIds.add(json(r).path("reportId").asText());
    }
    assertEquals(1, reportIds.size(), "同键并发应全部返回同一 reportId：" + reportIds);
    assertEquals(1, store.compareReports(propWorkId, "PROPOSITION").size());
    int propAudits = 1;
    assertEquals(propAudits, auditCount("PROPOSITION_COMPARE_REPORT"));
    long auditsAfterSame = auditCount("PROPOSITION_COMPARE_REPORT");

    // 同键异摘要并发：仅 1 个成功，其余 409 KEY_REUSED，零多余报告/审计/回执
    String diffWorkId = preparePropositionAdjudication("k-race-prop-diff");
    String diffUrl =
        "/api/v1/annotation/works/" + diffWorkId + "/proposition-compare-reports";
    int receiptsBeforeDiff = store.receiptCount();
    List<String> diffBodies = new ArrayList<>();
    for (int i = 0; i < 12; i++) {
      diffBodies.add(i % 2 == 0 ? "{}" : "{\"variant\":1}");
    }
    List<MvcResult> diffKey =
        postConcurrently(diffUrl, "pa", "race-diff-key", diffBodies);
    int ok = 0;
    int reused = 0;
    Set<String> diffReportIds = new HashSet<>();
    for (MvcResult r : diffKey) {
      int status = r.getResponse().getStatus();
      if (status == 200) {
        ok++;
        diffReportIds.add(json(r).path("reportId").asText());
      } else {
        assertEquals(409, status, raw(r));
        assertEquals("KEY_REUSED", json(r).path("error").path("code").asText(), raw(r));
        reused++;
      }
    }
    // 胜出载荷的 6 个请求（首个写入 + 5 次同摘要重放）均 200 且同一 reportId，另一载荷 6 个均 409
    assertEquals(6, ok, "同键异摘要并发：胜出载荷请求应全部成功/重放");
    assertEquals(6, reused, "同键异摘要并发：另一载荷请求应全部 409 KEY_REUSED");
    assertEquals(1, diffReportIds.size(), "同键异摘要并发只允许一份报告：" + diffReportIds);
    assertEquals(1, store.compareReports(diffWorkId, "PROPOSITION").size());
    assertEquals(auditsAfterSame + 1, auditCount("PROPOSITION_COMPARE_REPORT"));
    assertEquals(receiptsBeforeDiff + 1, store.receiptCount());

    // 关系轮同键并发同样只在同一原子区写入 1 份报告/审计/回执
    String relWorkId = prepareRelationWork("k-race-rel");
    String relUrl = "/api/v1/annotation/works/" + relWorkId + "/relation-compare-reports";
    long relAuditsBefore = auditCount("RELATION_COMPARE_REPORT");
    int relReceiptsBefore = store.receiptCount();
    List<MvcResult> relResults =
        postConcurrently(relUrl, "ra", "race-rel-key", sameBodies);
    Set<String> relReportIds = new HashSet<>();
    for (MvcResult r : relResults) {
      assertEquals(200, r.getResponse().getStatus(), raw(r));
      relReportIds.add(json(r).path("reportId").asText());
    }
    assertEquals(1, relReportIds.size(), "关系轮同键并发应返回同一 reportId：" + relReportIds);
    assertEquals(1, store.compareReports(relWorkId, "RELATION").size());
    assertEquals(relAuditsBefore + 1, auditCount("RELATION_COMPARE_REPORT"));
    assertEquals(relReceiptsBefore + 1, store.receiptCount());
  }

  private List<MvcResult> postConcurrently(
      String url, String actor, String key, List<String> bodies) throws Exception {
    int threads = bodies.size();
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<MvcResult>> futures = new ArrayList<>();
      for (String body : bodies) {
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  start.await();
                  return mvc.perform(
                          post(url)
                              .header("X-Actor-Id", actor)
                              .header("Idempotency-Key", key)
                              .contentType(MediaType.APPLICATION_JSON)
                              .content(body))
                      .andReturn();
                }));
      }
      assertTrue(ready.await(10, TimeUnit.SECONDS), "并发线程未就绪");
      start.countDown();
      List<MvcResult> results = new ArrayList<>();
      for (Future<MvcResult> future : futures) {
        results.add(future.get(60, TimeUnit.SECONDS));
      }
      return results;
    } finally {
      pool.shutdownNow();
    }
  }
}
