package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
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
 * 逐条裁定认定记录（platform v1.24；FR-F5-05/06/12/13、FR-F7-07/13、ADJ-01~04/07）：
 *
 * <ol>
 *   <li>命题/关系两轮共用：GET 自动保存草稿回读；PUT 引用当前有效正式比对报告，认可标注员必须引用真实
 *       submissionId 与来源用户；服务端记录裁定者、时间、指南条款与理由；疑难问题 OPEN/RESOLVED；
 *   <li>幂等重放、If-Match/初始 ETag "0"、修订递增与已有 recordId/issueId 沿用；
 *   <li>判定顺序：401 → 404 → 幂等 → 403 → 状态/绑定 409 → If-Match 428/412 → 报告/载荷 422；
 *       过期报告 409 BASE_CHANGED；兼任裁定者回避本人提交争议项（422）；全部拒绝零副作用；
 *   <li>回读只读零副作用，保存写 OTHER 审计与回执、不改工作项/草稿/报告。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformAdjudicationRecordTest {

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
    putActor("pa2", "PROPOSITION_ADJUDICATOR");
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

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    MockHttpServletRequestBuilder req = post(url);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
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
    MockHttpServletRequestBuilder req = put(url);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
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

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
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

  private String publishWork(String keyPrefix) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"认定记录任务\","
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
    String workId = store.task(taskId).workIds.get(0);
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
    String p1Body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    String p2Body =
        elements(el("p1", 1, 0, 4, "SM", null), el("p2", 2, 1, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", p1Body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", p2Body);
    assertEquals(
        200,
        submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    return workId;
  }

  private String prepareRelationAdjudication(String keyPrefix) throws Exception {
    String workId = preparePropositionAdjudication(keyPrefix);
    MvcResult frozen = freeze(workId, "pa", keyPrefix + "-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    relationDraft(
        "d_rel_" + workId + "_r1",
        workId,
        "r1",
        pRev,
        List.of(s("R-01", pRev, 1, "p1", "p2")));
    relationDraft(
        "d_rel_" + workId + "_r2",
        workId,
        "r2",
        pRev,
        List.of(s("R-01", pRev, 1, "p2", "p1")));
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

  private JsonNode savePropositionReport(String workId, String key) throws Exception {
    MvcResult saved =
        postJson(
            "/api/v1/annotation/works/" + workId + "/proposition-compare-reports",
            "pa",
            key,
            null,
            "{}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    return json(saved);
  }

  private JsonNode saveRelationReport(String workId, String key) throws Exception {
    MvcResult saved =
        postJson(
            "/api/v1/annotation/works/" + workId + "/relation-compare-reports",
            "ra",
            key,
            null,
            "{}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    return json(saved);
  }

  private static JsonNode versionOf(JsonNode report, String userId) {
    for (JsonNode version : report.path("versions")) {
      if (userId.equals(version.path("userId").asText())) {
        return version;
      }
    }
    throw new AssertionError("报告缺少版本用户 " + userId + "：" + report);
  }

  private String propositionItemBody(
      String reportId,
      String recordId,
      String method,
      String sourceSubmissionId,
      String elementId,
      String clausesJson,
      String reason) {
    return propositionItemBody(
        reportId,
        recordId,
        method,
        sourceSubmissionId,
        elementId,
        "[\"p1\",\"p2\"]",
        clausesJson,
        reason);
  }

  private String propositionItemBody(
      String reportId,
      String recordId,
      String method,
      String sourceSubmissionId,
      String elementId,
      String versionUserIdsJson,
      String clausesJson,
      String reason) {
    return "{"
        + "\"reportId\":\"" + reportId + "\","
        + "\"items\":[{"
        + (recordId == null ? "" : "\"recordId\":\"" + recordId + "\",")
        + "\"targetKind\":\"ELEMENT\","
        + "\"differenceCode\":\"LABEL_MISMATCH\","
        + "\"elementId\":\"" + elementId + "\","
        + "\"versionUserIds\":" + versionUserIdsJson + ","
        + "\"method\":\"" + method + "\","
        + (sourceSubmissionId == null
            ? ""
            : "\"sourceSubmissionId\":\"" + sourceSubmissionId + "\",")
        + "\"guideClauses\":" + clausesJson + ","
        + "\"reason\":" + (reason == null ? "null" : "\"" + reason + "\"")
        + "}]}";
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

  /** 1）命题轮认定记录：真实 submissionId、保存/回读、幂等、修订递增与沿用 ID。 */
  @Test
  void propositionRecordSavesWithRealSubmissionReadsBackAndAutosaves() throws Exception {
    String workId = preparePropositionAdjudication("k-adj-prop");
    JsonNode report = savePropositionReport(workId, "k-adj-prop-report");
    String reportId = report.path("reportId").asText();
    String p1SubmissionId = versionOf(report, "p1").path("submissionId").asText();
    assertTrue(p1SubmissionId.startsWith("sub_"), "报告版本应回显真实 submissionId：" + report);
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/PROPOSITION";

    var beforeEmpty = store.snapshot();
    JsonNode empty = getJson(url, "pa");
    assertFalse(empty.path("exists").asBoolean(true));
    assertEquals(0, empty.path("revision").asInt());
    assertEquals("\"0\"", empty.path("etag").asText());
    assertEquals(0, empty.path("items").size());
    assertEquals(0, empty.path("difficultIssues").size());
    assertEquals(beforeEmpty, store.snapshot(), "认定记录回读不得产生任何副作用");

    WorkItem workBefore = store.work(workId);
    String workEtag = workBefore.etag();
    String p1DraftEtag = store.draft("d_prop_" + workId + "_p1").etag();
    String firstBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"items\":[{"
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"method\":\"ADOPT_ANNOTATOR\","
            + "\"sourceSubmissionId\":\"" + p1SubmissionId + "\","
            + "\"guideClauses\":[\"指南 §4.2\"],"
            + "\"reason\":\"p1 标签符合指南\""
            + "}],"
            + "\"difficultIssues\":[{"
            + "\"title\":\"SF 与 SM 标签之争\","
            + "\"description\":\"核心概念理解争议，线下登记专家裁决\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"OPEN\","
            + "\"guideClauses\":[\"指南 §4.3\"]"
            + "}]}";
    int receiptsBefore = store.receiptCount();
    long auditsBefore = auditCount("SAVE_ADJUDICATION_RECORD");

    MvcResult saved = putJson(url, "pa", "k-adj-prop-save1", "\"0\"", firstBody);
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    JsonNode rec = json(saved);
    String recordId = rec.path("recordId").asText();
    assertTrue(recordId.startsWith("adr_"), "recordId 前缀应为 adr_：" + recordId);
    String itemId = rec.path("items").get(0).path("recordId").asText();
    String issueId = rec.path("difficultIssues").get(0).path("issueId").asText();
    assertTrue(itemId.startsWith("adj_"), "认定条目 ID 前缀应为 adj_：" + rec);
    assertTrue(issueId.startsWith("adjq_"), "疑难问题 ID 前缀应为 adjq_：" + rec);
    assertEquals(true, rec.path("exists").asBoolean());
    assertEquals(1, rec.path("revision").asInt());
    assertEquals("\"1\"", rec.path("etag").asText());
    assertEquals(reportId, rec.path("reportId").asText());
    assertEquals(report.path("submissionSetDigest").asText(), rec.path("submissionSetDigest").asText());
    JsonNode item = rec.path("items").get(0);
    assertEquals("ADOPT_ANNOTATOR", item.path("method").asText());
    assertEquals(p1SubmissionId, item.path("sourceSubmissionId").asText());
    assertEquals("p1", item.path("sourceUserId").asText());
    assertEquals("pa", item.path("adjudicatorId").asText());
    assertFalse(item.path("decidedAt").asText().isBlank());
    assertEquals("指南 §4.2", item.path("guideClauses").get(0).asText());
    assertEquals("p1 标签符合指南", item.path("reason").asText());
    JsonNode issue = rec.path("difficultIssues").get(0);
    assertEquals("OPEN", issue.path("status").asText());
    assertTrue(issue.path("resolution").isNull());
    assertEquals("pa", issue.path("adjudicatorId").asText());
    assertFalse(issue.path("createdAt").asText().isBlank());
    assertEquals(1, rec.path("itemCount").asInt());
    assertEquals(1, rec.path("difficultIssueCount").asInt());
    assertEquals(1, rec.path("openDifficultIssueCount").asInt());
    assertFalse(rec.path("savedAt").asText().isBlank());

    AuditEvent audit = lastAudit("SAVE_ADJUDICATION_RECORD");
    assertNotNull(audit);
    assertEquals("OTHER", audit.category());
    assertEquals(workId, audit.objectId());
    assertTrue(audit.before() == null, "首次保存审计 before 应为 null");
    JsonNode after = mapper.valueToTree(audit.after());
    assertEquals(recordId, after.path("recordId").asText());
    assertEquals(1, after.path("revision").asInt());
    assertEquals(1, after.path("itemCount").asInt());
    assertEquals(auditsBefore + 1, auditCount("SAVE_ADJUDICATION_RECORD"));
    assertEquals(receiptsBefore + 1, store.receiptCount());
    assertEquals(workEtag, store.work(workId).etag(), "认定记录保存不得改变工作项修订号");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    assertEquals(p1DraftEtag, store.draft("d_prop_" + workId + "_p1").etag(), "不得改动草稿");

    var beforeRead = store.snapshot();
    JsonNode read = getJson(url, "pa");
    assertEquals(recordId, read.path("recordId").asText());
    assertEquals("\"1\"", read.path("etag").asText());
    assertEquals(itemId, read.path("items").get(0).path("recordId").asText());
    assertEquals(issueId, read.path("difficultIssues").get(0).path("issueId").asText());
    assertEquals(beforeRead, store.snapshot(), "认定记录回读零副作用");

    // 幂等重放：同键同摘要返回原回执（不再检查 If-Match），零新增
    var afterFirst = store.snapshot();
    MvcResult replay = putJson(url, "pa", "k-adj-prop-save1", null, firstBody);
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(recordId, json(replay).path("recordId").asText());
    assertEquals("\"1\"", json(replay).path("etag").asText());
    assertEquals(afterFirst, store.snapshot(), "幂等重放不得新增记录/审计/回执");
    MvcResult reused =
        putJson(
            url,
            "pa",
            "k-adj-prop-save1",
            "\"0\"",
            firstBody.replace("p1 标签符合指南", "不同摘要"));
    assertEquals(409, reused.getResponse().getStatus(), raw(reused));
    assertEquals("KEY_REUSED", json(reused).path("error").path("code").asText());
    assertEquals(afterFirst, store.snapshot(), "同键异摘要零副作用");

    // 自动保存第 2 版：沿用条目/疑难 ID，解决疑难问题，修订号与 ETag 递增
    String secondBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"items\":[{"
            + "\"recordId\":\"" + itemId + "\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"method\":\"ADOPT_ANNOTATOR\","
            + "\"sourceSubmissionId\":\"" + p1SubmissionId + "\","
            + "\"guideClauses\":[\"指南 §4.2\"],"
            + "\"reason\":\"p1 标签符合指南（复核）\""
            + "},{"
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"BOUNDARY_MISMATCH\","
            + "\"elementId\":\"p2\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"method\":\"REDRAW\","
            + "\"guideClauses\":[\"指南 §3.1\"],"
            + "\"reason\":\"裁定者自行重标边界，不回写个人提交\""
            + "}],"
            + "\"difficultIssues\":[{"
            + "\"issueId\":\"" + issueId + "\","
            + "\"title\":\"SF 与 SM 标签之争\","
            + "\"description\":\"核心概念理解争议，线下登记专家裁决\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"RESOLVED\","
            + "\"resolution\":\"专家结论：按 SF 标注\","
            + "\"guideClauses\":[\"指南 §4.3\",\"专家意见 2026-12-23\"]"
            + "}]}";
    MvcResult saved2 = putJson(url, "pa", "k-adj-prop-save2", "\"1\"", secondBody);
    assertEquals(200, saved2.getResponse().getStatus(), raw(saved2));
    JsonNode rec2 = json(saved2);
    assertEquals(recordId, rec2.path("recordId").asText());
    assertEquals(2, rec2.path("revision").asInt());
    assertEquals("\"2\"", rec2.path("etag").asText());
    assertEquals(2, rec2.path("items").size());
    assertEquals(itemId, rec2.path("items").get(0).path("recordId").asText());
    assertEquals("REDRAW", rec2.path("items").get(1).path("method").asText());
    assertTrue(rec2.path("items").get(1).path("sourceSubmissionId").isNull());
    assertTrue(rec2.path("items").get(1).path("sourceUserId").isNull());
    assertTrue(rec2.path("items").get(1).path("recordId").asText().startsWith("adj_"));
    JsonNode issue2 = rec2.path("difficultIssues").get(0);
    assertEquals(issueId, issue2.path("issueId").asText());
    assertEquals("RESOLVED", issue2.path("status").asText());
    assertEquals("专家结论：按 SF 标注", issue2.path("resolution").asText());
    assertEquals(issue.path("createdAt").asText(), issue2.path("createdAt").asText());
    assertEquals(0, rec2.path("openDifficultIssueCount").asInt());
    AuditEvent audit2 = lastAudit("SAVE_ADJUDICATION_RECORD");
    assertNotNull(audit2.before());
    assertEquals(1, mapper.valueToTree(audit2.before()).path("revision").asInt());
    assertEquals(2, mapper.valueToTree(audit2.after()).path("revision").asInt());

    var beforeVersionErrors = store.snapshot();
    MvcResult noMatch = putJson(url, "pa", "k-adj-prop-nomatch", null, secondBody);
    assertEquals(428, noMatch.getResponse().getStatus(), raw(noMatch));
    assertEquals("PRECONDITION_REQUIRED", json(noMatch).path("error").path("code").asText());
    MvcResult stale = putJson(url, "pa", "k-adj-prop-stale", "\"1\"", secondBody);
    assertEquals(412, stale.getResponse().getStatus(), raw(stale));
    assertEquals("REV_CONFLICT", json(stale).path("error").path("code").asText());
    assertEquals(beforeVersionErrors, store.snapshot(), "If-Match 拒绝零副作用");
  }

  /** 2）未决疑难（OPEN）阻断 T06 冻结（FZ-08）且零副作用；解决后可正常冻结。 */
  @Test
  void openDifficultIssueBlocksFreezeUntilResolved() throws Exception {
    String workId = preparePropositionAdjudication("k-adj-fz08");
    JsonNode report = savePropositionReport(workId, "k-adj-fz08-report");
    String reportId = report.path("reportId").asText();
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/PROPOSITION";
    String openBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"difficultIssues\":[{"
            + "\"title\":\"标签之争\","
            + "\"description\":\"未决疑难不得视为已决，阻断冻结\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"OPEN\","
            + "\"guideClauses\":[\"指南 §4.3\"]"
            + "}]}";
    MvcResult saved = putJson(url, "pa", "k-adj-fz08-save1", "\"0\"", openBody);
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    String issueId = json(saved).path("difficultIssues").get(0).path("issueId").asText();
    assertEquals(1, json(saved).path("openDifficultIssueCount").asInt());

    var beforeBlocked = store.snapshot();
    MvcResult blocked = freeze(workId, "pa", "k-adj-fz08-freeze-blocked");
    assertEquals(422, blocked.getResponse().getStatus(), raw(blocked));
    assertEquals("VALIDATION_FAILED", json(blocked).path("error").path("code").asText());
    assertTrue(raw(blocked).contains("未处理差异"), "应提示仍有未处理差异/疑难：" + raw(blocked));
    assertEquals(beforeBlocked, store.snapshot(), "未决疑难阻断冻结且零副作用");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    assertEquals(null, store.work(workId).activePRev);
    assertEquals(0, auditCount("FREEZE_PROPOSITION"));

    var beforeDrop = store.snapshot();
    MvcResult dropped =
        putJson(
            url,
            "pa",
            "k-adj-fz08-drop",
            "\"1\"",
            "{\"reportId\":\"" + reportId + "\",\"difficultIssues\":[]}");
    assertEquals(422, dropped.getResponse().getStatus(), raw(dropped));
    assertEquals("VALIDATION_FAILED", json(dropped).path("error").path("code").asText());
    assertEquals(beforeDrop, store.snapshot(), "不得通过删除未决疑难条目消除未决事实");

    MvcResult omitted =
        putJson(
            url,
            "pa",
            "k-adj-fz08-omit",
            "\"1\"",
            "{\"reportId\":\"" + reportId + "\"}");
    assertEquals(422, omitted.getResponse().getStatus(), raw(omitted));
    assertEquals("VALIDATION_FAILED", json(omitted).path("error").path("code").asText());
    assertEquals(beforeDrop, store.snapshot(), "缺省 difficultIssues 字段同样不得消除既有未决疑难");

    String resolvedBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"difficultIssues\":[{"
            + "\"issueId\":\"" + issueId + "\","
            + "\"title\":\"标签之争\","
            + "\"description\":\"未决疑难不得视为已决，阻断冻结\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"RESOLVED\","
            + "\"resolution\":\"专家结论：按 SF 标注\","
            + "\"guideClauses\":[\"指南 §4.3\"]"
            + "}]}";
    MvcResult resolved = putJson(url, "pa", "k-adj-fz08-save2", "\"1\"", resolvedBody);
    assertEquals(200, resolved.getResponse().getStatus(), raw(resolved));
    assertEquals(2, json(resolved).path("revision").asInt());
    assertEquals(0, json(resolved).path("openDifficultIssueCount").asInt());

    MvcResult frozen = freeze(workId, "pa", "k-adj-fz08-freeze-ok");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    assertNotNull(store.work(workId).activePRev);
  }

  /** 3）判定顺序与报告有效性：401 → 404 → 403 → 状态 409 → 载荷 422 → 过期报告 409 BASE_CHANGED。 */
  @Test
  void gatesOrderReportValidityAndStaleReportLeaveNoSideEffects() throws Exception {
    String workId = publishWork("k-adj-gate");
    toElementAnnotation(workId, "k-adj-gate");
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/proposition";
    String anyBody =
        "{\"reportId\":\"cr_999\",\"items\":[],\"difficultIssues\":[]}";

    var before = store.snapshot();
    MvcResult anonymous = putJson(url, null, "g-anon", "\"0\"", anyBody);
    assertEquals(401, anonymous.getResponse().getStatus(), raw(anonymous));
    assertEquals("UNAUTHENTICATED", json(anonymous).path("error").path("code").asText());
    putActor("outsider", "PROPOSITION_ADJUDICATOR");
    MvcResult notVisible = putJson(url, "outsider", "g-out", "\"0\"", anyBody);
    assertEquals(404, notVisible.getResponse().getStatus(), raw(notVisible));
    assertEquals("NOT_VISIBLE", json(notVisible).path("error").path("code").asText());
    MvcResult wrongState = putJson(url, "pa", "g-state", "\"0\"", anyBody);
    assertEquals(409, wrongState.getResponse().getStatus(), raw(wrongState));
    assertEquals("STAGE_CLOSED", json(wrongState).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "401/404/状态门禁拒绝零副作用");

    // 进入待命题裁定
    String body =
        elements(el("p1", 1, 0, 4, "SF", null), el("p2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", body);
    assertEquals(
        200,
        submit(workId, "p1", "k-adj-gate-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-adj-gate-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());

    var beforeDeny = store.snapshot();
    MvcResult denied = putJson(url, "p1", "g-deny", "\"0\"", anyBody);
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot(), "无裁定权限拒绝零副作用");

    // 缺 If-Match：版本步骤先于载荷
    MvcResult noMatch = putJson(url, "pa", "g-nomatch", null, "{not-json");
    assertEquals(428, noMatch.getResponse().getStatus(), raw(noMatch));
    assertEquals("PRECONDITION_REQUIRED", json(noMatch).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());

    // 载荷结构非法 422
    MvcResult badJson = putJson(url, "pa", "g-badjson", "\"0\"", "{not-json");
    assertEquals(422, badJson.getResponse().getStatus(), raw(badJson));
    assertEquals("INVALID_OPERAND", json(badJson).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());
    MvcResult missingReport = putJson(url, "pa", "g-noreport", "\"0\"", "{}");
    assertEquals(422, missingReport.getResponse().getStatus(), raw(missingReport));
    assertEquals("INVALID_OPERAND", json(missingReport).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());
    MvcResult unknownReport = putJson(url, "pa", "g-unknown-report", "\"0\"", anyBody);
    assertEquals(422, unknownReport.getResponse().getStatus(), raw(unknownReport));
    assertEquals("VALIDATION_FAILED", json(unknownReport).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());

    JsonNode report = savePropositionReport(workId, "k-adj-gate-report");
    String reportId = report.path("reportId").asText();
    String p1SubmissionId = versionOf(report, "p1").path("submissionId").asText();

    // 有效新提交使旧报告 current=false；引用旧报告保存认定记录 409 BASE_CHANGED 且零副作用
    propositionDraft(
        "d_prop_" + workId + "_p1b", workId, "p1", body);
    MvcResult resubmit = submit(workId, "p1", "k-adj-gate-sp1b", "d_prop_" + workId + "_p1b");
    assertEquals(200, resubmit.getResponse().getStatus(), raw(resubmit));
    String staleBody =
        propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", p1SubmissionId, "p1", "[\"指南 §4.2\"]", "旧报告认定");
    var beforeStale = store.snapshot();
    MvcResult staleReport = putJson(url, "pa", "g-stale-report", "\"0\"", staleBody);
    assertEquals(409, staleReport.getResponse().getStatus(), raw(staleReport));
    assertEquals("BASE_CHANGED", json(staleReport).path("error").path("code").asText());
    assertEquals(beforeStale, store.snapshot(), "过期报告引用拒绝零副作用");
    assertEquals(0, auditCount("SAVE_ADJUDICATION_RECORD"));
  }

  /** 4）校验细节：方式/来源提交/指南条款/理由/目标定位/疑难未决均为 422 且零副作用。 */
  @Test
  void invalidRecordPayloadsReturnValidationErrorsWithoutSideEffects() throws Exception {
    String workId = preparePropositionAdjudication("k-adj-val");
    JsonNode report = savePropositionReport(workId, "k-adj-val-report");
    String reportId = report.path("reportId").asText();
    String p1SubmissionId = versionOf(report, "p1").path("submissionId").asText();
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/PROPOSITION";

    String[] invalidBodies = {
      propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", null, "p1", "[\"指南 §4.2\"]", "缺来源提交"),
      propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", "sub_99999", "p1", "[\"指南 §4.2\"]", "伪造来源"),
      propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", p1SubmissionId, "p1", "[]", "缺指南条款"),
      propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", p1SubmissionId, "p1", "[\"指南 §4.2\"]", null),
      propositionItemBody(reportId, null, "ADOPT_ANNOTATOR", p1SubmissionId, "p_missing", "[\"指南 §4.2\"]", "目标不存在"),
      "{"
          + "\"reportId\":\"" + reportId + "\","
          + "\"items\":[{"
          + "\"targetKind\":\"ELEMENT\","
          + "\"differenceCode\":\"BOUNDARY_MISMATCH\","
          + "\"elementId\":\"p1\","
          + "\"versionUserIds\":[\"p1\",\"p2\"],"
          + "\"method\":\"REDRAW\","
          + "\"guideClauses\":[\"指南 §4.2\"],"
          + "\"reason\":\"p1 在报告中只有 LABEL_MISMATCH，不存在边界差异\""
          + "}]}",
      propositionItemBody(reportId, null, "REDRAW", p1SubmissionId, "p1", "[\"指南 §4.2\"]", "重标不得带来源"),
      "{"
          + "\"reportId\":\"" + reportId + "\","
          + "\"items\":[{"
          + "\"targetKind\":\"ELEMENT\","
          + "\"differenceCode\":\"RELATION_TYPE_MISMATCH\","
          + "\"elementId\":\"p1\","
          + "\"method\":\"REDRAW\","
          + "\"guideClauses\":[\"指南 §4.2\"],"
          + "\"reason\":\"关系差异用于命题轮\""
          + "}]}",
      "{"
          + "\"reportId\":\"" + reportId + "\","
          + "\"difficultIssues\":[{"
          + "\"title\":\"疑难\","
          + "\"description\":\"未决疑难不得填结论\","
          + "\"targetKind\":\"ELEMENT\","
          + "\"differenceCode\":\"LABEL_MISMATCH\","
          + "\"elementId\":\"p1\","
          + "\"status\":\"OPEN\","
          + "\"resolution\":\"不应存在的结论\""
          + "}]}",
      "{"
          + "\"reportId\":\"" + reportId + "\","
          + "\"difficultIssues\":[{"
          + "\"title\":\"疑难\","
          + "\"description\":\"已决疑难缺结论\","
          + "\"targetKind\":\"ELEMENT\","
          + "\"differenceCode\":\"LABEL_MISMATCH\","
          + "\"elementId\":\"p1\","
          + "\"status\":\"RESOLVED\","
          + "\"guideClauses\":[\"指南 §4.2\"]"
          + "}]}"
    };
    int index = 0;
    for (String invalidBody : invalidBodies) {
      index++;
      var before = store.snapshot();
      MvcResult r =
          putJson(url, "pa", "k-adj-val-bad-" + index, "\"0\"", invalidBody);
      assertEquals(422, r.getResponse().getStatus(), index + "：" + raw(r));
      assertEquals(422, r.getResponse().getStatus(), raw(r));
      assertFalse(json(r).path("error").path("details").isEmpty(), raw(r));
      assertEquals(before, store.snapshot(), "校验拒绝零副作用 #" + index);
    }
    assertEquals(0, auditCount("SAVE_ADJUDICATION_RECORD"));
    JsonNode after = getJson(url, "pa");
    assertFalse(after.path("exists").asBoolean(true), "拒绝后不得留下记录");
  }

  /** 5）兼任裁定者必须回避本人提交涉及的争议项与疑难问题（ADJ-04 / FR-F2-08）。 */
  @Test
  void dualRoleAdjudicatorMustAvoidOwnSubmissionDispute() throws Exception {
    putActor(
        "pa", "PROPOSITION_ADJUDICATOR", "PROPOSITION_ANNOTATOR");
    String workId = publishWork("k-adj-conflict");
    toElementAnnotation(workId, "k-adj-conflict");
    WorkItem work = store.work(workId);
    work.assignments
        .computeIfAbsent("PROPOSITION_ANNOTATOR", k -> new LinkedHashSet<>())
        .add("pa");
    String p1Body =
        elements(el("p1-el-1", 1, 0, 4, "SF", null), el("p1-el-2", 2, 4, 8, "SF", null));
    String p2Body =
        elements(el("p2-el-1", 1, 0, 4, "SF", null), el("p2-el-2", 2, 4, 8, "SM", null));
    String paBody =
        elements(el("pa-el-1", 1, 0, 4, "SM", null), el("pa-el-2", 2, 4, 8, "SF", null));
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", p1Body);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", p2Body);
    propositionDraft("d_prop_" + workId + "_pa", workId, "pa", paBody);
    assertEquals(
        200,
        submit(workId, "p1", "k-adj-conflict-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", "k-adj-conflict-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    MvcResult third = submit(workId, "pa", "k-adj-conflict-spa", "d_prop_" + workId + "_pa");
    assertEquals(200, third.getResponse().getStatus(), raw(third));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    JsonNode report = savePropositionReport(workId, "k-adj-conflict-report");
    String reportId = report.path("reportId").asText();
    String p1SubmissionId = versionOf(report, "p1").path("submissionId").asText();
    String paSubmissionId = versionOf(report, "pa").path("submissionId").asText();
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/PROPOSITION";

    // 稳定 ID 不同：p1 的 p1-el-1 与 pa 的 pa-el-1 构成真实 LABEL_MISMATCH，按实际差异参与版本回避
    String adoptOther = propositionItemBody(
        reportId,
        null,
        "ADOPT_ANNOTATOR",
        p1SubmissionId,
        "p1-el-1",
        "[\"p1\",\"pa\"]",
        "[\"指南 §4.2\"]",
        "认可 p1 标签");
    var before = store.snapshot();
    MvcResult conflict =
        putJson(url, "pa", "k-adj-conflict-1", "\"0\"", adoptOther);
    assertEquals(422, conflict.getResponse().getStatus(), raw(conflict));
    assertEquals("VALIDATION_FAILED", json(conflict).path("error").path("code").asText());
    String text = raw(conflict);
    assertTrue(text.contains("回避"), "应提示兼任裁定者回避本人提交争议项：" + text);
    assertEquals(before, store.snapshot(), "回避拒绝零副作用");

    String adoptSelf = propositionItemBody(
        reportId,
        null,
        "ADOPT_ANNOTATOR",
        paSubmissionId,
        "p1-el-1",
        "[\"p1\",\"pa\"]",
        "[\"指南 §4.2\"]",
        "认可本人提交");
    var beforeSelf = store.snapshot();
    MvcResult selfAdopt =
        putJson(url, "pa", "k-adj-conflict-2", "\"0\"", adoptSelf);
    assertEquals(422, selfAdopt.getResponse().getStatus(), raw(selfAdopt));
    assertEquals("VALIDATION_FAILED", json(selfAdopt).path("error").path("code").asText());
    assertEquals(beforeSelf, store.snapshot(), "本人提交认可拒绝零副作用");

    // 伪造参与范围：p1-el-1 的真实差异只存在于 p1/pa 比对，不能填 [p1,p2]
    String forgedScope = propositionItemBody(
        reportId,
        null,
        "REDRAW",
        null,
        "p1-el-1",
        "[\"p1\",\"p2\"]",
        "[\"指南 §4.2\"]",
        "伪造参与版本");
    var beforeForged = store.snapshot();
    MvcResult forged =
        putJson(url, "pa", "k-adj-conflict-3", "\"0\"", forgedScope);
    assertEquals(422, forged.getResponse().getStatus(), raw(forged));
    assertEquals("VALIDATION_FAILED", json(forged).path("error").path("code").asText());
    assertTrue(raw(forged).contains("versionUserIds"), "应提示 versionUserIds 与实际差异参与版本不一致：" + raw(forged));
    assertEquals(beforeForged, store.snapshot(), "伪造参与范围拒绝零副作用");

    // 正向：p1-el-2 的 LABEL_MISMATCH 仅涉及 p1/p2，不涉及兼任裁定者 pa，可正常保存
    String nonSelf = propositionItemBody(
        reportId,
        null,
        "ADOPT_ANNOTATOR",
        p1SubmissionId,
        "p1-el-2",
        "[\"p1\",\"p2\"]",
        "[\"指南 §4.2\"]",
        "非本人提交涉及的真实差异");
    MvcResult allowed = putJson(url, "pa", "k-adj-conflict-4", "\"0\"", nonSelf);
    assertEquals(200, allowed.getResponse().getStatus(), raw(allowed));
    assertEquals("p1", json(allowed).path("items").get(0).path("sourceUserId").asText());
  }

  /** 6）关系轮认定记录：关系目标定位、来源提交、疑难已决与回读；权限只认关系裁定者。 */
  @Test
  void relationRecordSavesResolvedIssueAndReadsBack() throws Exception {
    String workId = prepareRelationAdjudication("k-adj-rel");
    JsonNode report = saveRelationReport(workId, "k-adj-rel-report");
    String reportId = report.path("reportId").asText();
    String r1SubmissionId = versionOf(report, "r1").path("submissionId").asText();
    assertTrue(r1SubmissionId.startsWith("sub_"), "报告版本应回显关系提交的真实 submissionId：" + report);
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/relation";
    String workEtagBefore = store.work(workId).etag();

    var beforeDeny = store.snapshot();
    MvcResult denied = mvc.perform(get(url).header("X-Actor-Id", "r1")).andReturn();
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot(), "关系标注员不得读取关系认定记录");

    JsonNode empty = getJson(url, "ra");
    assertFalse(empty.path("exists").asBoolean(true));
    assertEquals(0, empty.path("revision").asInt());
    assertEquals("\"0\"", empty.path("etag").asText());

    String body =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"items\":[{"
            + "\"targetKind\":\"RELATION\","
            + "\"differenceCode\":\"DIRECTION_OR_TARGET_MISMATCH\","
            + "\"relationId\":\"R-01\","
            + "\"signature\":{\"type\":\"S\",\"operands\":[\"Pp1\",\"Pp2\"]},"
            + "\"versionUserIds\":[\"r1\",\"r2\"],"
            + "\"method\":\"ADOPT_ANNOTATOR\","
            + "\"sourceSubmissionId\":\"" + r1SubmissionId + "\","
            + "\"guideClauses\":[\"指南 §5.1.3\"],"
            + "\"reason\":\"支持关系方向以 p1 为支持者\""
            + "}],"
            + "\"difficultIssues\":[{"
            + "\"title\":\"支持方向争议\","
            + "\"description\":\"两版方向相反，登记专家裁决\","
            + "\"targetKind\":\"RELATION\","
            + "\"differenceCode\":\"DIRECTION_OR_TARGET_MISMATCH\","
            + "\"relationId\":\"R-01\","
            + "\"signature\":{\"type\":\"S\",\"operands\":[\"Pp1\",\"Pp2\"]},"
            + "\"versionUserIds\":[\"r1\",\"r2\"],"
            + "\"status\":\"RESOLVED\","
            + "\"resolution\":\"专家确认按 r1 方向定稿\","
            + "\"guideClauses\":[\"指南 §5.1.3\"]"
            + "}]}";
    int receiptsBefore = store.receiptCount();
    MvcResult saved = putJson(url, "ra", "k-adj-rel-save1", "\"0\"", body);
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    JsonNode rec = json(saved);
    assertEquals("RELATION", rec.path("round").asText());
    assertEquals(1, rec.path("revision").asInt());
    assertEquals("\"1\"", rec.path("etag").asText());
    assertEquals(reportId, rec.path("reportId").asText());
    assertEquals(report.path("submissionSetDigest").asText(), rec.path("submissionSetDigest").asText());
    JsonNode item = rec.path("items").get(0);
    assertEquals("RELATION", item.path("targetKind").asText());
    assertEquals("DIRECTION_OR_TARGET_MISMATCH", item.path("differenceCode").asText());
    assertEquals("R-01", item.path("relationId").asText());
    assertEquals("S", item.path("signature").path("type").asText());
    assertEquals("Pp1", item.path("signature").path("operands").get(0).asText());
    assertEquals("Pp2", item.path("signature").path("operands").get(1).asText());
    assertEquals(r1SubmissionId, item.path("sourceSubmissionId").asText());
    assertEquals("r1", item.path("sourceUserId").asText());
    assertEquals("ra", item.path("adjudicatorId").asText());
    assertFalse(item.path("decidedAt").asText().isBlank());
    JsonNode issue = rec.path("difficultIssues").get(0);
    assertEquals("RESOLVED", issue.path("status").asText());
    assertEquals("专家确认按 r1 方向定稿", issue.path("resolution").asText());
    assertEquals(0, rec.path("openDifficultIssueCount").asInt());
    assertEquals(receiptsBefore + 1, store.receiptCount());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    assertEquals(workEtagBefore, store.work(workId).etag(), "认定记录保存不得改变工作项修订号");

    var beforeRead = store.snapshot();
    JsonNode read = getJson(url, "ra");
    assertEquals("RELATION", read.path("round").asText());
    assertEquals("\"1\"", read.path("etag").asText());
    assertEquals(item.path("recordId").asText(), read.path("items").get(0).path("recordId").asText());
    assertEquals(beforeRead, store.snapshot(), "关系认定记录回读零副作用");

    // 目标必须对应报告实际关系差异码与规范化签名；不存在或签名不符 422 且零副作用
    String wrongCode = body.replace("DIRECTION_OR_TARGET_MISMATCH", "RELATION_TYPE_MISMATCH");
    var beforeWrongCode = store.snapshot();
    MvcResult wrongCodeResult = putJson(url, "ra", "k-adj-rel-wrong-code", "\"1\"", wrongCode);
    assertEquals(422, wrongCodeResult.getResponse().getStatus(), raw(wrongCodeResult));
    assertEquals(
        "VALIDATION_FAILED", json(wrongCodeResult).path("error").path("code").asText());
    assertEquals(beforeWrongCode, store.snapshot(), "不存在的差异码拒绝零副作用");
    String wrongSignature = body.replace("[\"Pp1\",\"Pp2\"]", "[\"Pp1\",\"Pp3\"]");
    var beforeWrongSig = store.snapshot();
    MvcResult wrongSigResult = putJson(url, "ra", "k-adj-rel-wrong-sig", "\"1\"", wrongSignature);
    assertEquals(422, wrongSigResult.getResponse().getStatus(), raw(wrongSigResult));
    assertEquals("VALIDATION_FAILED", json(wrongSigResult).path("error").path("code").asText());
    assertEquals(beforeWrongSig, store.snapshot(), "不匹配的规范化签名拒绝零副作用");

    // 关系轮引用命题报告（跨轮）→ 422 VALIDATION_FAILED 且零副作用
    String propositionReportId = "cr_bogus";
    String wrongRound =
        body.replace("\"" + reportId + "\"", "\"" + propositionReportId + "\"");
    var beforeWrong = store.snapshot();
    MvcResult crossRound = putJson(url, "ra", "k-adj-rel-wrong", "\"1\"", wrongRound);
    assertEquals(422, crossRound.getResponse().getStatus(), raw(crossRound));
    assertEquals("VALIDATION_FAILED", json(crossRound).path("error").path("code").asText());
    assertEquals(beforeWrong, store.snapshot(), "跨轮/不存在报告拒绝零副作用");
  }

  /** 7）合法更换裁定者：保留旧记录与真实 issueId，新裁定者可读取并承接解决原 OPEN 疑难，T06 放行。 */
  @Test
  void replacementAdjudicatorCanTakeOverAndResolveRevokedOpenIssue() throws Exception {
    String workId = preparePropositionAdjudication("k-adj-handover");
    JsonNode report = savePropositionReport(workId, "k-adj-handover-report");
    String reportId = report.path("reportId").asText();
    String url = "/api/v1/annotation/works/" + workId + "/adjudication-records/PROPOSITION";
    String openBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"difficultIssues\":[{"
            + "\"title\":\"标签之争\","
            + "\"description\":\"未决疑难须由接任裁定者承接解决\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"OPEN\","
            + "\"guideClauses\":[\"指南 §4.3\"]"
            + "}]}";
    MvcResult saved = putJson(url, "pa", "k-adj-handover-save1", "\"0\"", openBody);
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    JsonNode paRec = json(saved);
    String issueId = paRec.path("difficultIssues").get(0).path("issueId").asText();
    String paRecordId = paRec.path("recordId").asText();
    String createdAt = paRec.path("difficultIssues").get(0).path("createdAt").asText();

    // 更换前 OPEN 疑难阻断 T06 且零副作用
    var beforeBlocked = store.snapshot();
    MvcResult blocked = freeze(workId, "pa", "k-adj-handover-freeze-before");
    assertEquals(422, blocked.getResponse().getStatus(), raw(blocked));
    assertEquals("VALIDATION_FAILED", json(blocked).path("error").path("code").asText());
    assertEquals(beforeBlocked, store.snapshot(), "更换前 T06 阻断零副作用");

    // 创建者通过现有人员变更路由将命题裁定者 pa 合法替换为已注册的 pa2（保留 p1/p2）
    String assignmentBody =
        "{"
            + "\"round\":\"PROPOSITION\","
            + "\"annotatorIds\":[\"p1\",\"p2\"],"
            + "\"adjudicatorId\":\"pa2\","
            + "\"coAssignmentAcknowledged\":false,"
            + "\"reason\":\"原裁定者替换，承接未决疑难\""
            + "}";
    MvcResult changed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "k-adj-handover-assign",
            store.work(workId).etag(),
            assignmentBody);
    assertEquals(200, changed.getResponse().getStatus(), raw(changed));
    assertEquals(
        "pa2",
        store.work(workId).assignedIds("PROPOSITION_ADJUDICATOR").iterator().next());
    assertEquals(1, auditCount("PERSONNEL_CHANGE"));

    // 旧主体撤权后不可读写；其他无权主体仍拒绝；全部零副作用
    var beforeOldAccess = store.snapshot();
    MvcResult oldGet = mvc.perform(get(url).header("X-Actor-Id", "pa")).andReturn();
    assertEquals(404, oldGet.getResponse().getStatus(), raw(oldGet));
    MvcResult oldPut =
        putJson(url, "pa", "k-adj-handover-old-put", "\"1\"", openBody);
    assertEquals(404, oldPut.getResponse().getStatus(), raw(oldPut));
    MvcResult annotatorGet = mvc.perform(get(url).header("X-Actor-Id", "p1")).andReturn();
    assertEquals(403, annotatorGet.getResponse().getStatus(), raw(annotatorGet));
    assertEquals(
        "SCOPE_DENIED", json(annotatorGet).path("error").path("code").asText());
    assertEquals(beforeOldAccess, store.snapshot(), "撤权/无权主体拒绝零副作用");

    // 新 pa2 只读可见待承接 OPEN 疑难（exists=false 但 handoverOpenIssues 可读），GET 零副作用
    var beforeHandoverRead = store.snapshot();
    JsonNode pa2View = getJson(url, "pa2");
    assertFalse(pa2View.path("exists").asBoolean(true));
    assertEquals(0, pa2View.path("revision").asInt());
    assertEquals(0, pa2View.path("difficultIssues").size());
    assertEquals(1, pa2View.path("handoverOpenIssues").size());
    JsonNode handover = pa2View.path("handoverOpenIssues").get(0);
    assertEquals(issueId, handover.path("issueId").asText());
    assertEquals("OPEN", handover.path("status").asText());
    assertEquals("pa", handover.path("adjudicatorId").asText());
    assertEquals("pa", handover.path("sourceAdjudicatorId").asText());
    assertEquals(paRecordId, handover.path("sourceRecordId").asText());
    assertEquals(1, handover.path("sourceRevision").asInt());
    assertEquals(createdAt, handover.path("createdAt").asText());
    assertEquals(beforeHandoverRead, store.snapshot(), "承接前读取零副作用");

    // 新裁定者尚未承接解决时，T06 继续对同一未决事实阻断且零副作用
    var beforeBlockedPa2 = store.snapshot();
    MvcResult blockedPa2 = freeze(workId, "pa2", "k-adj-handover-freeze-pa2");
    assertEquals(422, blockedPa2.getResponse().getStatus(), raw(blockedPa2));
    assertEquals("VALIDATION_FAILED", json(blockedPa2).path("error").path("code").asText());
    assertEquals(beforeBlockedPa2, store.snapshot(), "交接前 T06 阻断零副作用");

    // 新 pa2 承接同一 issueId 并显式 RESOLVED（If-Match 首次 "0"）
    String resolvedBody =
        "{"
            + "\"reportId\":\"" + reportId + "\","
            + "\"difficultIssues\":[{"
            + "\"issueId\":\"" + issueId + "\","
            + "\"title\":\"标签之争\","
            + "\"description\":\"未决疑难须由接任裁定者承接解决\","
            + "\"targetKind\":\"ELEMENT\","
            + "\"differenceCode\":\"LABEL_MISMATCH\","
            + "\"elementId\":\"p1\","
            + "\"versionUserIds\":[\"p1\",\"p2\"],"
            + "\"status\":\"RESOLVED\","
            + "\"resolution\":\"接任裁定者复核：专家结论按 SF 标注\","
            + "\"guideClauses\":[\"指南 §4.3\",\"专家意见 2026-12-23\"]"
            + "}]}";
    MvcResult pa2Saved = putJson(url, "pa2", "k-adj-handover-save2", "\"0\"", resolvedBody);
    assertEquals(200, pa2Saved.getResponse().getStatus(), raw(pa2Saved));
    JsonNode pa2Rec = json(pa2Saved);
    assertEquals(issueId, pa2Rec.path("difficultIssues").get(0).path("issueId").asText());
    assertEquals(
        "RESOLVED", pa2Rec.path("difficultIssues").get(0).path("status").asText());
    assertEquals(
        "接任裁定者复核：专家结论按 SF 标注",
        pa2Rec.path("difficultIssues").get(0).path("resolution").asText());
    assertEquals("pa2", pa2Rec.path("difficultIssues").get(0).path("adjudicatorId").asText());
    assertEquals(
        "pa",
        pa2Rec.path("difficultIssues").get(0).path("handoverFromAdjudicatorId").asText());
    assertEquals(
        paRecordId,
        pa2Rec.path("difficultIssues").get(0).path("handoverFromRecordId").asText());
    assertEquals(createdAt, pa2Rec.path("difficultIssues").get(0).path("createdAt").asText());
    assertEquals(0, pa2Rec.path("openDifficultIssueCount").asInt());
    assertEquals(0, pa2Rec.path("handoverOpenIssues").size());

    // 旧记录与真实 issueId 保留（历史审计与旧记录均不删除）
    AdjudicationRecord oldRec = store.adjudicationRecord(workId, "PROPOSITION", "pa");
    assertNotNull(oldRec, "旧裁定者记录应保留用于历史追溯");
    assertEquals(issueId, oldRec.difficultIssues.get(0).issueId);
    assertEquals("OPEN", oldRec.difficultIssues.get(0).status);

    List<AuditEvent> saveAudits =
        store.auditEvents().stream()
            .filter(e -> "SAVE_ADJUDICATION_RECORD".equals(e.action()))
            .toList();
    assertEquals(2, saveAudits.size(), "旧记录保存与承接解决均应留痕");
    AuditEvent firstAudit = saveAudits.get(0);
    assertEquals("pa", firstAudit.actor());
    assertEquals(
        issueId,
        mapper.valueToTree(firstAudit.after()).path("openIssueIds").get(0).asText());
    AuditEvent secondAudit = saveAudits.get(1);
    assertEquals("pa2", secondAudit.actor());
    assertTrue(secondAudit.detail().contains("承接既有未决疑难 1 条"), secondAudit.detail());
    assertTrue(
        mapper.valueToTree(secondAudit.after()).path("handoverIssueIds").toString()
            .contains(issueId + "<-pa"),
        "承接审计应记录原 issueId 与来源裁定者");
    assertNotNull(lastAudit("PERSONNEL_CHANGE"));
    assertEquals(1, auditCount("PERSONNEL_CHANGE"));

    // 承接并显式解决后 T06 放行
    MvcResult frozen = freeze(workId, "pa2", "k-adj-handover-freeze-ok");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    assertNotNull(store.work(workId).activePRev);

    JsonNode pa2Read = getJson(url, "pa2");
    assertEquals(issueId, pa2Read.path("difficultIssues").get(0).path("issueId").asText());
    assertEquals("RESOLVED", pa2Read.path("difficultIssues").get(0).path("status").asText());
    assertEquals(0, pa2Read.path("handoverOpenIssues").size());
  }
}
