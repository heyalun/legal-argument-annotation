package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F7 正式多方比对平台接线（platform v1.18；FR-F5-01/02/03/14、FR-F7-01/02/04、设计 §7.2.1、NC-P-11/12）：
 *
 * <ol>
 *   <li>命题轮：2~5 份已提交快照两两比对；未匹配率超过 30% 时顶层给出 UPSTREAM_CUT_TOO_LARGE 与固定建议文案
 *       （NC-P-12），blocked=false；无法解析的快照 422 VALIDATION_FAILED 定位且零副作用；
 *   <li>关系轮：按当前活跃 pRev 的冻结命题快照校验每份关系结构/表达式，再输出三类差异与 2~5 份版本的
 *       规范签名 presence（严格多数，平票 null）；结构/表达式失败时 422 VALIDATION_FAILED 固定文案并定位
 *       关系稳定 ID（NC-P-11 语义）；
 *   <li>只读派生不要求 Idempotency-Key / If-Match，授权、状态门禁与载荷失败均零持久化副作用。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformCompareFlowTest {

  private static final String WARNING_MESSAGE =
      "上游切割差异过大，建议先退回 F3 重新对齐再回到裁定";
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

  private MvcResult compare(String url, String actor) throws Exception {
    return mvc.perform(postReq(url, actor)).andReturn();
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
  }

  private String publishWork(String keyPrefix) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"正式比对任务\","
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

  private String toRelationAnnotation(String workId, String keyPrefix) throws Exception {
    toElementAnnotation(workId, keyPrefix);
    String p1 =
        "{\"elements\":[{\"elementId\":\"p1\",\"displayNo\":1,\"start16\":0,\"end16\":4,\"typeCode\":\"SF\",\"quoteHash\":\"h1\"},{\"elementId\":\"p2\",\"displayNo\":2,\"start16\":4,\"end16\":8,\"typeCode\":\"SF\",\"quoteHash\":\"h2\"}]}";
    propositionDraft("d_prop_" + workId + "_p1", workId, "p1", p1);
    propositionDraft("d_prop_" + workId + "_p2", workId, "p2", p1);
    assertEquals(
        200,
        submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200,
        submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    MvcResult frozen = freeze(workId, "pa", keyPrefix + "-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    return pRev;
  }

  private static StoredRelation s(String relationId, String pRev, int seq, String source, String target) {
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

  /** 1）NC-P-12：命题比对未匹配率超阈值 → 顶层固定告警文案且 blocked=false；只读零副作用。 */
  @Test
  void propositionCompareWarnsOnUpstreamCutDifference() throws Exception {
    String workId = publishWork("k-pwarn");
    toElementAnnotation(workId, "k-pwarn");
    String left =
        "{\"elements\":[{\"elementId\":\"p1\",\"displayNo\":1,\"start16\":0,\"end16\":4,\"typeCode\":\"SF\",\"quoteHash\":\"h1\"},{\"elementId\":\"p2\",\"displayNo\":2,\"start16\":4,\"end16\":8,\"typeCode\":\"SF\",\"quoteHash\":\"h2\"}]}";
    String right =
        "{\"elements\":[{\"elementId\":\"p1\",\"displayNo\":1,\"start16\":0,\"end16\":1,\"typeCode\":\"SF\",\"quoteHash\":\"h1\"}]}";
    propositionDraft("d_prop_p1", workId, "p1", left);
    propositionDraft("d_prop_p2", workId, "p2", right);
    assertEquals(200, submit(workId, "p1", "k-pwarn-sp1", "d_prop_p1").getResponse().getStatus());
    assertEquals(200, submit(workId, "p2", "k-pwarn-sp2", "d_prop_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    var before = store.snapshot();
    MvcResult result =
        compare("/api/v1/annotation/works/" + workId + "/proposition-compare", "pa");
    assertEquals(200, result.getResponse().getStatus(), raw(result));
    JsonNode body = json(result);
    assertEquals(workId, body.path("workId").asText());
    assertEquals("UPSTREAM_CUT_TOO_LARGE", body.path("warningCode").asText(), raw(result));
    assertEquals(WARNING_MESSAGE, body.path("message").asText(), raw(result));
    assertFalse(body.path("blocked").asBoolean(true), "blocked=false：" + raw(result));
    assertEquals(2, body.path("versions").size());
    assertEquals("p1", body.path("versions").get(0).path("userId").asText());
    assertEquals("p2", body.path("versions").get(1).path("userId").asText());
    assertEquals(1, body.path("comparisons").size());
    JsonNode pair = body.path("comparisons").get(0);
    assertEquals("p1", pair.path("leftUserId").asText());
    assertEquals("p2", pair.path("rightUserId").asText());
    assertEquals("UPSTREAM_CUT_TOO_LARGE", pair.path("warningCode").asText(), raw(result));
    assertEquals(WARNING_MESSAGE, pair.path("message").asText());
    assertTrue(pair.path("unmatchedRate").asDouble() > 0.30, raw(result));
    assertEquals(2, pair.path("unmatchedLeft").size());
    assertEquals(1, pair.path("unmatchedRight").size());
    assertEquals(0.50, body.path("parameters").path("alignmentScoreThreshold").asDouble());
    assertEquals(2, body.path("parameters").path("boundaryToleranceChars").asInt());
    assertEquals(0.30, body.path("parameters").path("unmatchedAlertRate").asDouble());
    assertEquals(before, store.snapshot(), "只读比对不得产生任何持久化副作用");
  }

  /** 2）命题比对：无告警时正常返回逐对差异；不可解析快照 422 定位且零副作用；权限/状态门禁顺序正确。 */
  @Test
  void propositionCompareRejectsMalformedSnapshotAndEnforcesScopeAndState() throws Exception {
    String workId = publishWork("k-pbad");
    toElementAnnotation(workId, "k-pbad");
    String url = "/api/v1/annotation/works/" + workId + "/proposition-compare";

    // 状态门禁先于载荷，仅在待命题裁定可调用
    var beforeState = store.snapshot();
    MvcResult wrongState = compare(url, "pa");
    assertEquals(409, wrongState.getResponse().getStatus(), raw(wrongState));
    assertEquals("STAGE_CLOSED", json(wrongState).path("error").path("code").asText());
    assertEquals(beforeState, store.snapshot());

    String valid =
        "{\"elements\":[{\"elementId\":\"p1\",\"displayNo\":1,\"start16\":0,\"end16\":4,\"typeCode\":\"SF\",\"quoteHash\":\"h1\"},{\"elementId\":\"p2\",\"displayNo\":2,\"start16\":4,\"end16\":8,\"typeCode\":\"SM\",\"quoteHash\":\"h2\"}]}";
    propositionDraft("d_bad_p1", workId, "p1", valid);
    propositionDraft("d_bad_p2", workId, "p2", "seed");
    assertEquals(200, submit(workId, "p1", "k-pbad-sp1", "d_bad_p1").getResponse().getStatus());
    assertEquals(200, submit(workId, "p2", "k-pbad-sp2", "d_bad_p2").getResponse().getStatus());

    // 已分配命题标注员无 ADJUDICATE_PROPOSITION 权限 → 403 零副作用（无请求头/幂等键也可判定）
    var beforeDeny = store.snapshot();
    MvcResult denied = compare(url, "p1");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeDeny, store.snapshot());

    // 未认证 → 401
    MvcResult anonymous = compare(url, null);
    assertEquals(401, anonymous.getResponse().getStatus(), raw(anonymous));
    assertEquals("UNAUTHENTICATED", json(anonymous).path("error").path("code").asText());

    // 不可见主体 → 404，不泄露存在性
    putActor("outsider", "PROPOSITION_ADJUDICATOR");
    MvcResult notVisible = compare(url, "outsider");
    assertEquals(404, notVisible.getResponse().getStatus(), raw(notVisible));
    assertEquals("NOT_VISIBLE", json(notVisible).path("error").path("code").asText());

    // 载荷不可解析 → 422 VALIDATION_FAILED 定位 submissions[p2]，零副作用
    var beforeMalformed = store.snapshot();
    MvcResult malformed = compare(url, "pa");
    assertEquals(422, malformed.getResponse().getStatus(), raw(malformed));
    JsonNode body = json(malformed);
    assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText(), raw(malformed));
    String details = body.path("error").path("details").toString();
    assertTrue(details.contains("submissions[p2]"), "details 应定位提交快照：" + details);
    assertTrue(details.contains("d_bad_p2"), "details 应定位草稿：" + details);
    assertEquals(beforeMalformed, store.snapshot(), "解析失败不得产生任何持久化副作用");
  }

  /** 3）关系比对：规范化签名、三类差异与 2 份版本 presence 严格多数（平票 null）；只读零副作用。 */
  @Test
  void relationCompareReportsDifferencesAndPresence() throws Exception {
    String workId = publishWork("k-rcmp");
    String pRev = toRelationAnnotation(workId, "k-rcmp");
    relationDraft("d_rel_r1", workId, "r1", pRev, List.of(s("R-01", pRev, 1, "p1", "p2")));
    relationDraft("d_rel_r2", workId, "r2", pRev, List.of(s("R-01", pRev, 1, "p2", "p1")));
    assertEquals(200, submit(workId, "r1", "k-rcmp-sr1", "d_rel_r1").getResponse().getStatus());
    assertEquals(200, submit(workId, "r2", "k-rcmp-sr2", "d_rel_r2").getResponse().getStatus());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    var before = store.snapshot();
    MvcResult result = compare("/api/v1/annotation/works/" + workId + "/relation-compare", "ra");
    assertEquals(200, result.getResponse().getStatus(), raw(result));
    JsonNode body = json(result);
    assertEquals(workId, body.path("workId").asText());
    assertEquals(pRev, body.path("pRev").asText());
    assertEquals(2, body.path("versions").size());
    assertEquals(1, body.path("comparisons").size());
    JsonNode pair = body.path("comparisons").get(0);
    assertEquals("r1", pair.path("leftUserId").asText());
    assertEquals("r2", pair.path("rightUserId").asText());
    JsonNode differences = pair.path("differences");
    assertEquals(1, differences.size(), raw(result));
    assertEquals("DIRECTION_OR_TARGET_MISMATCH", differences.get(0).path("code").asText(), raw(result));
    assertEquals("S(p1, p2)", differences.get(0).path("left").path("expression").asText());
    assertEquals("S(p2, p1)", differences.get(0).path("right").path("expression").asText());
    assertEquals("S", differences.get(0).path("left").path("signature").path("type").asText());
    assertEquals(2, body.path("presence").size(), raw(result));
    for (JsonNode presence : body.path("presence")) {
      assertEquals(1, presence.path("presentVersionIds").size());
      assertEquals(1, presence.path("absentVersionIds").size());
      assertTrue(presence.path("majorityPresent").isNull(), "2 份版本 1/1 平票应为 null：" + presence);
    }
    assertEquals(before, store.snapshot(), "只读比对不得产生任何持久化副作用");
  }

  /** 4）NC-P-11 语义：关系表达式与结构不一致/不能解析 → 422 固定文案、定位 expression/稳定 ID、零副作用。 */
  @Test
  void relationCompareBlocksOnUnparsableExpressionWithFixedMessage() throws Exception {
    String workId = publishWork("k-rbad");
    String pRev = toRelationAnnotation(workId, "k-rbad");
    StoredRelation good = s("R-01", pRev, 1, "p1", "p2");
    relationDraft("d_rel_r1", workId, "r1", pRev, List.of(good));
    StoredRelation broken =
        new StoredRelation(
            "R-01",
            "S",
            pRev,
            good.operands,
            "S(p1, p2",
            List.of(),
            null,
            null,
            1);
    relationDraft("d_rel_r2", workId, "r2", pRev, List.of(broken));
    assertEquals(200, submit(workId, "r1", "k-rbad-sr1", "d_rel_r1").getResponse().getStatus());
    assertEquals(200, submit(workId, "r2", "k-rbad-sr2", "d_rel_r2").getResponse().getStatus());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    var before = store.snapshot();
    MvcResult result = compare("/api/v1/annotation/works/" + workId + "/relation-compare", "ra");
    assertEquals(422, result.getResponse().getStatus(), raw(result));
    JsonNode body = json(result);
    assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText(), raw(result));
    assertEquals(RELATION_PARSE_MESSAGE, body.path("error").path("message").asText(), raw(result));
    assertTrue(body.path("comparisons").isMissingNode(), "失败响应不得输出部分比对结果：" + raw(result));
    JsonNode details = body.path("error").path("details");
    assertTrue(details.isArray() && !details.isEmpty(), raw(result));
    JsonNode detail = details.get(0);
    assertEquals("expression", detail.path("field").asText());
    assertEquals("R-01", detail.path("objectId").asText());
    assertEquals("修正后重新提交", detail.path("expected").asText());
    String reason = detail.path("reason").asText();
    assertTrue(reason.contains("S(p1, p2"), "reason 应包含已存表达式原串：" + reason);
    assertTrue(reason.contains("FN-06"), "reason 应包含校验编号与原因：" + reason);
    assertEquals(before, store.snapshot(), "解析失败不得产生任何持久化副作用");
  }

  /** 5）关系比对状态门禁：仅在待关系裁定可调用，且权限/状态失败零副作用。 */
  @Test
  void relationCompareEnforcesStateGate() throws Exception {
    String workId = publishWork("k-rstate");
    toRelationAnnotation(workId, "k-rstate");
    var before = store.snapshot();
    MvcResult wrongState =
        compare("/api/v1/annotation/works/" + workId + "/relation-compare", "ra");
    assertEquals(409, wrongState.getResponse().getStatus(), raw(wrongState));
    assertEquals("STAGE_CLOSED", json(wrongState).path("error").path("code").asText());
    assertEquals(before, store.snapshot());

    MvcResult denied =
        compare("/api/v1/annotation/works/" + workId + "/relation-compare", "r1");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(before, store.snapshot());
  }
}
