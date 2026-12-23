package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 平台 F8 图示接线（FR-F8-01~04、FR-F8-07、NC-R-15）：T08 定稿同事务签发 finalId；
 * GET /works/{w}/graph?rev=formal 仅定稿可用（未定稿 409 STAGE_CLOSED「尚未定稿，暂无法生成正式图示」），
 * 以唯一权威关系定稿草稿与 ACTIVE 冻结命题快照投影为 RenderInput 并给出确定性布局，只读零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformGraphViewTest {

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

  private String publishWork(String keyPrefix) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"图示接线任务\","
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

  private void draft(String draftId, String workId, String owner, String kind, String operation, String pRev) {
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

  private String relationDigest(String workId, String actor) throws Exception {
    return getJson("/api/v1/annotation/works/" + workId, actor).path("relationSubmissionDigest").asText();
  }

  private MvcResult finalize(String workId, String key, String body) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/finalize",
        "ra",
        key,
        store.work(workId).etag(),
        body);
  }

  /** 推进到待关系裁定并准备裁定者关系定稿草稿，返回 activePRev。 */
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

  @Test
  void finalizeIssuesFinalIdAndFormalGraphProjectsReadOnlyLayout() throws Exception {
    String workId = publishWork("k-graph");
    String pRev = toRelationAdjudication(workId, "k-graph");
    saveSupportRelation(workId, pRev, "k-graph");

    String graphUrl = "/api/v1/annotation/works/" + workId + "/graph";

    // 未定稿：正式图示 409 STAGE_CLOSED（NC-R-15），零副作用
    var beforeGate = store.snapshot();
    MvcResult notYet = getReq(graphUrl + "?rev=formal", "ra");
    assertEquals(409, notYet.getResponse().getStatus(), raw(notYet));
    assertEquals("STAGE_CLOSED", json(notYet).path("error").path("code").asText());
    assertEquals("尚未定稿，暂无法生成正式图示", json(notYet).path("error").path("message").asText());
    assertEquals(beforeGate, store.snapshot(), "未定稿读正式图不得产生副作用");

    // 未知 rev 参数 → 422 INVALID_OPERAND
    MvcResult badRev = getReq(graphUrl + "?rev=preview", "ra");
    assertEquals(422, badRev.getResponse().getStatus(), raw(badRev));
    assertEquals("INVALID_OPERAND", json(badRev).path("error").path("code").asText());
    assertEquals(beforeGate, store.snapshot(), "非法版本参数不得产生副作用");

    // 定稿：同事务签发 finalId，并随 GET /works/{w} 暴露
    String digest = relationDigest(workId, "ra");
    MvcResult finalized =
        finalize(
            workId,
            "k-graph-finalize",
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    JsonNode fin = json(finalized);
    assertEquals("FINALIZED", fin.path("state").asText());
    assertEquals("R-01", fin.path("rRev").asText());
    String finalId = fin.path("finalId").asText();
    assertFalse(finalId.isBlank(), "T08 定稿应签发 finalId：" + raw(finalized));
    assertEquals(finalId, store.work(workId).finalId);
    JsonNode workView = getJson("/api/v1/annotation/works/" + workId, "ra");
    assertEquals(finalId, workView.path("finalId").asText());
    assertEquals("R-01", workView.path("rRev").asText());

    // 正式图示：RenderInput 投影 + 确定性布局；不写状态/审计/回执
    var afterFinalize = store.snapshot();
    MvcResult formal = getReq(graphUrl + "?rev=formal", "ra");
    assertEquals(200, formal.getResponse().getStatus(), raw(formal));
    JsonNode graph = json(formal);
    JsonNode input = graph.path("renderInput");
    assertEquals("1.0", input.path("schemaVersion").asText());
    assertEquals("FULL", input.path("view").asText());
    JsonNode meta = input.path("meta");
    assertEquals(workId, meta.path("workId").asText());
    assertEquals("(2023)苏0106民初18909号", meta.path("caseNo").asText());
    assertEquals(pRev, meta.path("pRev").asText());
    assertEquals("R-01", meta.path("rRev").asText());
    assertEquals(finalId, meta.path("finalId").asText());
    assertEquals("G-01", meta.path("gRev").asText());
    assertEquals("D-01", meta.path("dRev").asText());
    assertTrue(meta.path("exportReady").asBoolean(), "已定稿正式图应 exportReady：" + raw(formal));
    assertFalse(meta.path("preview").asBoolean());
    assertTrue(
        meta.path("generatedAt").asText().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?Z"),
        "generatedAt 须为 UTC ISO-8601：" + meta.path("generatedAt").asText());
    assertTrue(input.path("cycle").isNull(), "定稿关系集不应有环：" + raw(formal));
    assertEquals(4, input.path("nodes").size(), "三命题 + 一条关系节点：" + raw(formal));
    assertEquals(2, input.path("edges").size(), "S 的两条操作数边：" + raw(formal));
    JsonNode sourceEdge = null;
    JsonNode targetEdge = null;
    for (JsonNode e : input.path("edges")) {
      if ("SOURCE".equals(e.path("role").asText())) {
        sourceEdge = e;
      } else if ("TARGET".equals(e.path("role").asText())) {
        targetEdge = e;
      }
    }
    assertNotNull(sourceEdge);
    assertNotNull(targetEdge);
    assertEquals("p1", sourceEdge.path("from").asText());
    assertEquals(1, sourceEdge.path("ordinal").asInt());
    assertEquals("p2", targetEdge.path("from").asText());
    assertEquals(2, targetEdge.path("ordinal").asInt());

    JsonNode layout = graph.path("layout");
    assertEquals("2.0", layout.path("algorithmVersion").asText(), "PR #44 共用嵌套图布局算法版本 2.0");
    assertEquals("p2", layout.path("rootId").asText(), "S(p1,p2)：p2 为无外向支持结论：" + raw(formal));
    assertFalse(layout.path("preview").asBoolean());
    assertTrue(layout.path("exportReady").asBoolean());
    assertTrue(layout.path("cycle").isNull());

    // 重复读取确定性（除 generatedAt 外结构一致），且零副作用
    MvcResult again = getReq(graphUrl + "?rev=formal", "ra");
    assertEquals(200, again.getResponse().getStatus(), raw(again));
    assertEquals(json(formal).path("renderInput").path("nodes"), json(again).path("renderInput").path("nodes"));
    assertEquals(json(formal).path("layout").path("nodes"), json(again).path("layout").path("nodes"));
    assertEquals(afterFinalize, store.snapshot(), "读图不得写状态/审计/回执");

    // 任务创建者持 VIEW_GRAPH 也可读；未分配者 404；未认证 401
    assertEquals(200, getReq(graphUrl + "?rev=formal", "creator").getResponse().getStatus());
    MvcResult outsider = getReq(graphUrl + "?rev=formal", "outsider");
    assertEquals(404, outsider.getResponse().getStatus(), raw(outsider));
    assertEquals("NOT_VISIBLE", json(outsider).path("error").path("code").asText());
    MvcResult anon = getReq(graphUrl + "?rev=formal", null);
    assertEquals(401, anon.getResponse().getStatus(), raw(anon));
    assertEquals("UNAUTHENTICATED", json(anon).path("error").path("code").asText());
  }

  @Test
  void zeroRelationFinalizeStillProducesEmptyFormalGraph() throws Exception {
    String workId = publishWork("k-graph0");
    String pRev = toRelationAdjudication(workId, "k-graph0");
    String digest = relationDigest(workId, "ra");
    MvcResult finalized =
        finalize(
            workId,
            "k-graph0-finalize",
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertTrue(json(finalized).path("manualConfirmationRequired").asBoolean());

    MvcResult formal =
        getReq("/api/v1/annotation/works/" + workId + "/graph?rev=formal", "ra");
    assertEquals(200, formal.getResponse().getStatus(), raw(formal));
    JsonNode graph = json(formal);
    assertEquals(pRev, graph.path("renderInput").path("meta").path("pRev").asText());
    assertEquals(3, graph.path("renderInput").path("nodes").size(), "零关系仅三命题：" + raw(formal));
    assertEquals(0, graph.path("renderInput").path("edges").size());
    assertTrue(graph.path("renderInput").path("meta").path("exportReady").asBoolean());
    assertTrue(graph.path("layout").path("exportReady").asBoolean());
  }
}
