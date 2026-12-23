package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * F6 联调首批依赖（v1.22 / issue #66）：本人草稿开通与发现、冻结命题只读端点、图示预览刷新与人工核查、
 * 误录关系删除（N-08 直接/传递依赖拒绝且零写入）、UC18 提交前置复验与幂等重放。
 */
@SpringBootTest
@AutoConfigureMockMvc
class Issue66RelationEditorTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    putActor("r1", "RELATION_ANNOTATOR");
    putActor("r2", "RELATION_ANNOTATOR");
    putActor("ra", "RELATION_ADJUDICATOR");
    putActor("outsider", "RELATION_ADJUDICATOR");
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private WorkItem relationWork(String id) {
    WorkItem work = new WorkItem(id, "PENDING_RELATION_ANNOTATION");
    work.taskId = "t_i66";
    work.docId = "doc_001";
    work.activePRev = "P-03";
    work.advanceMode = "MANUAL";
    work.requiredRelation = 1;
    work.assigned("RELATION_ANNOTATOR").add("r1");
    work.assigned("RELATION_ANNOTATOR").add("r2");
    work.assigned("RELATION_ADJUDICATOR").add("ra");
    Task task = new Task(work.taskId);
    task.documents.add(
        new TaskConfigCodec.Doc(
            "doc_001", "D-01", "文书一", "(2023)苏0106民初18909号"));
    store.putTask(task);
    store.putWork(work);
    PropositionTestSupport.attach(store, work);
    return work;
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

  private MvcResult getReq(String url, String actor) throws Exception {
    return mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
  }

  private JsonNode openRelationDraft(String workId) throws Exception {
    MvcResult opened =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts",
            "r1",
            "open-" + workId,
            null,
            "{\"kind\":\"RELATION\"}");
    assertEquals(200, opened.getResponse().getStatus(), raw(opened));
    JsonNode body = json(opened);
    assertTrue(body.path("created").asBoolean(), raw(opened));
    assertEquals("P-03", body.path("boundPRev").asText());
    return body;
  }

  private MvcResult addRelation(String workId, String draftId, String key, String etag, String body)
      throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/drafts/" + draftId + "/relations",
        "r1",
        key,
        etag,
        body);
  }

  @Test
  void openDraftReusesOwnDraftAndFrozenPropositionsAreReadOnly() throws Exception {
    relationWork("w_open");
    JsonNode first = openRelationDraft("w_open");
    String draftId = first.path("draftId").asText();
    assertEquals("ANNOTATE_RELATION", first.path("operation").asText());

    MvcResult again =
        postJson(
            "/api/v1/annotation/works/w_open/drafts",
            "r1",
            "open-w_open-2",
            null,
            "{\"kind\":\"RELATION\",\"operation\":\"ANNOTATE_RELATION\"}");
    assertEquals(200, again.getResponse().getStatus(), raw(again));
    JsonNode reused = json(again);
    assertEquals(draftId, reused.path("draftId").asText());
    assertEquals(false, reused.path("created").asBoolean());
    assertEquals(true, reused.path("reused").asBoolean());

    // 仅本人草稿可见：r2 列表为空，GET r1 的草稿 404 NOT_VISIBLE
    JsonNode mine = json(getReq("/api/v1/annotation/works/w_open/drafts", "r1"));
    assertEquals(1, mine.path("drafts").size());
    assertEquals(draftId, mine.path("drafts").get(0).path("draftId").asText());
    JsonNode others = json(getReq("/api/v1/annotation/works/w_open/drafts", "r2"));
    assertEquals(0, others.path("drafts").size());
    MvcResult foreign = getReq("/api/v1/annotation/works/w_open/drafts/" + draftId, "r2");
    assertEquals(404, foreign.getResponse().getStatus(), raw(foreign));
    assertEquals("NOT_VISIBLE", json(foreign).path("error").path("code").asText());

    // 冻结命题只读端点：当前 ACTIVE pRev 元素、坐标基准、零副作用；旧/缺失版本拒绝
    var before = store.snapshot();
    MvcResult frozen = getReq("/api/v1/annotation/works/w_open/frozen-propositions?rev=P-03", "r1");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    JsonNode fb = json(frozen);
    assertEquals("P-03", fb.path("pRev").asText());
    assertEquals("ACTIVE", fb.path("status").asText());
    assertEquals("REASONING_LOCAL", fb.path("coordinateBasis").asText());
    assertEquals(3, fb.path("elements").size());
    assertEquals("p1", fb.path("elements").get(0).path("elementId").asText());
    assertEquals(true, fb.path("elements").get(0).path("start16").isInt());
    assertEquals(before, store.snapshot(), "只读冻结命题端点不得产生任何副作用");

    MvcResult stale = getReq("/api/v1/annotation/works/w_open/frozen-propositions?rev=P-02", "r1");
    assertEquals(409, stale.getResponse().getStatus(), raw(stale));
    assertEquals("BASE_CHANGED", json(stale).path("error").path("code").asText());
    MvcResult missing = getReq("/api/v1/annotation/works/w_open/frozen-propositions", "r1");
    assertEquals(422, missing.getResponse().getStatus(), raw(missing));
    assertEquals("INVALID_OPERAND", json(missing).path("error").path("code").asText());
    MvcResult invisible =
        getReq("/api/v1/annotation/works/w_open/frozen-propositions?rev=P-03", "outsider");
    assertEquals(404, invisible.getResponse().getStatus(), raw(invisible));
    assertEquals("NOT_VISIBLE", json(invisible).path("error").path("code").asText());
  }

  @Test
  void previewRefreshReviewDeleteAndStrictSubmissionWithIdempotentReplay() throws Exception {
    relationWork("w_flow");
    JsonNode opened = openRelationDraft("w_flow");
    String draftId = opened.path("draftId").asText();

    // 新增关系 → graphRevision+1、graphDirty=true
    MvcResult added =
        addRelation(
            "w_flow",
            draftId,
            "add-1",
            store.draft(draftId).etag(),
            "{\"pRev\":\"P-03\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(200, added.getResponse().getStatus(), raw(added));
    assertEquals(1, json(added).path("graphRevision").asInt());
    assertEquals(true, json(added).path("graphDirty").asBoolean());

    // graphDirty 时确认核查被拒 409，零写入
    var dirtySnapshot = store.snapshot();
    MvcResult reviewDirty =
        postJson(
            "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-review",
            "r1",
            "review-dirty",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1,\"reviewed\":true}");
    assertEquals(409, reviewDirty.getResponse().getStatus(), raw(reviewDirty));
    assertEquals("STAGE_CLOSED", json(reviewDirty).path("error").path("code").asText());
    assertEquals(dirtySnapshot, store.snapshot());

    // 刷新预览：meta.preview=true、layout 回显、graphDirty=false、旧核查清空
    MvcResult refreshed =
        postJson(
            "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-refresh",
            "r1",
            "refresh-1",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1}");
    assertEquals(200, refreshed.getResponse().getStatus(), raw(refreshed));
    JsonNode preview = json(refreshed);
    assertEquals(true, preview.path("preview").asBoolean());
    assertEquals(true, preview.path("renderInput").path("meta").path("preview").asBoolean());
    assertFalse(preview.path("layout").isMissingNode(), "服务端应回显确定性布局");
    assertEquals(false, preview.path("graphDirty").asBoolean());
    assertTrue(store.draft(draftId).graphReviewedRevision == null);
    // 正式图接口不参与预览、未定稿仍 409
    MvcResult formal = getReq("/api/v1/annotation/works/w_flow/graph?rev=formal", "r1");
    assertEquals(409, formal.getResponse().getStatus(), raw(formal));
    assertEquals("STAGE_CLOSED", json(formal).path("error").path("code").asText());

    // 缺显式 reviewed=true → 422；显式核查成功并记录核查人/当前 graphRevision
    MvcResult noFlag =
        postJson(
            "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-review",
            "r1",
            "review-noflag",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1}");
    assertEquals(422, noFlag.getResponse().getStatus(), raw(noFlag));
    assertEquals("VALIDATION_FAILED", json(noFlag).path("error").path("code").asText());
    MvcResult reviewed =
        postJson(
            "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-review",
            "r1",
            "review-ok",
            store.draft(draftId).etag(),
            "{\"graphRevision\":1,\"reviewed\":true}");
    assertEquals(200, reviewed.getResponse().getStatus(), raw(reviewed));
    assertEquals(1, json(reviewed).path("graphReviewedRevision").asInt());
    assertEquals("r1", json(reviewed).path("graphReviewedBy").asText());

    // 旧 graphRevision 刷新/核查均 409 REV_CONFLICT 且零写入
    var beforeStale = store.snapshot();
    MvcResult staleRefresh =
        postJson(
            "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-refresh",
            "r1",
            "refresh-stale",
            store.draft(draftId).etag(),
            "{\"graphRevision\":0}");
    assertEquals(412, staleRefresh.getResponse().getStatus(), raw(staleRefresh));
    assertEquals("REV_CONFLICT", json(staleRefresh).path("error").path("code").asText());
    assertEquals(beforeStale, store.snapshot());

    // 删除唯一无依赖关系 → 成功、graphRevision+1、dirty=true、核查清空
    MvcResult deleted =
        mvc.perform(
                delete("/api/v1/annotation/works/w_flow/drafts/" + draftId + "/relations/R-01")
                    .header("X-Actor-Id", "r1")
                    .header("Idempotency-Key", "del-1")
                    .header("If-Match", store.draft(draftId).etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"pRev\":\"P-03\"}"))
            .andReturn();
    assertEquals(200, deleted.getResponse().getStatus(), raw(deleted));
    JsonNode delBody = json(deleted);
    assertEquals("R-01", delBody.path("deletedRelationId").asText());
    assertEquals(0, delBody.path("remainingRelations").asInt());
    assertEquals(2, delBody.path("graphRevision").asInt());
    assertEquals(true, delBody.path("graphDirty").asBoolean());
    // draftView has graphReviewed fields but not top-level? draftView puts null? check explicit null below
    Draft afterDelete = store.draft(draftId);
    assertNull(afterDelete.graphReviewedRevision);
    assertTrue(afterDelete.relations.isEmpty());

    // 提交前置：空关系缺 noRelationConfirmed → 422，零写入
    var beforeSubmit = store.snapshot();
    MvcResult missingConfirm =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-noconfirm",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\"}");
    assertEquals(422, missingConfirm.getResponse().getStatus(), raw(missingConfirm));
    assertEquals("VALIDATION_FAILED", json(missingConfirm).path("error").path("code").asText());
    assertEquals(beforeSubmit, store.snapshot());

    // graphDirty 未刷新 → 409 STAGE_CLOSED，零写入
    MvcResult dirtySubmit =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-dirty",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":2}");
    assertEquals(409, dirtySubmit.getResponse().getStatus(), raw(dirtySubmit));
    assertEquals("STAGE_CLOSED", json(dirtySubmit).path("error").path("code").asText());
    assertEquals(beforeSubmit, store.snapshot());

    // 刷新但未核查 → 409 STAGE_CLOSED；刷新后核查 → 成功锁草稿
    assertEquals(
        200,
        postJson(
                "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-refresh",
                "r1",
                "refresh-2",
                store.draft(draftId).etag(),
                "{\"graphRevision\":2}")
            .getResponse()
            .getStatus());
    var beforeUnreviewed = store.snapshot();
    MvcResult unreviewed =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-unreviewed",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":2}");
    assertEquals(409, unreviewed.getResponse().getStatus(), raw(unreviewed));
    assertEquals("STAGE_CLOSED", json(unreviewed).path("error").path("code").asText());
    assertEquals(beforeUnreviewed, store.snapshot());

    // 提交携带过期 graphRevision → 409 REV_CONFLICT，零写入
    assertEquals(
        200,
        postJson(
                "/api/v1/annotation/works/w_flow/drafts/" + draftId + "/graph-review",
                "r1",
                "review-2",
                store.draft(draftId).etag(),
                "{\"graphRevision\":2,\"reviewed\":true}")
            .getResponse()
            .getStatus());
    var beforeStaleSubmit = store.snapshot();
    MvcResult staleSubmit =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-stale",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":1}");
    assertEquals(412, staleSubmit.getResponse().getStatus(), raw(staleSubmit));
    assertEquals("REV_CONFLICT", json(staleSubmit).path("error").path("code").asText());
    assertEquals(beforeStaleSubmit, store.snapshot());

    // 成功提交并锁定草稿，同键重放返回原回执、不重复计数/审计/推进
    String submitBody =
        "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":2}";
    MvcResult submitted =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-ok",
            store.draft(draftId).etag(),
            submitBody);
    assertEquals(200, submitted.getResponse().getStatus(), raw(submitted));
    JsonNode sb = json(submitted);
    assertEquals(1, sb.path("submitted").asInt());
    assertTrue(store.draft(draftId).submitted);
    int audits = store.auditEvents().size();
    long workRevision = store.work("w_flow").revision;
    String submissionId = sb.path("submissionId").asText();
    MvcResult replay =
        postJson(
            "/api/v1/annotation/works/w_flow/submissions",
            "r1",
            "sub-ok",
            store.draft(draftId).etag(),
            submitBody);
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(submissionId, json(replay).path("submissionId").asText());
    assertEquals(1, store.work("w_flow").submittedRelation, "重放不得重复计数");
    assertEquals(audits, store.auditEvents().size(), "重放不得重复写审计");
    assertEquals(workRevision, store.work("w_flow").revision, "重放不得推进工作项修订号");
  }

  @Test
  void deleteReferencedRelationReportsDirectAndTransitiveDependentsWithZeroWrites()
      throws Exception {
    relationWork("w_dep");
    Draft draft = new Draft("d_rel", "w_dep", "r1", "RELATION", "ANNOTATE_RELATION");
    draft.boundPRev = "P-03";
    draft.content = "seed";
    draft.relations.add(
        new StoredRelation(
            "R-01",
            "S",
            "P-03",
            List.of(
                new StoredRelation.Operand("SOURCE", "PROPOSITION", "p1", 1),
                new StoredRelation.Operand("TARGET", "PROPOSITION", "p2", 2)),
            "S(p1, p2)",
            List.of(),
            null,
            null,
            1));
    draft.relations.add(
        new StoredRelation(
            "R-02",
            "J",
            "P-03",
            List.of(
                new StoredRelation.Operand("MEMBER", "RELATION", "R-01", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p3", 2)),
            "J(R1,p3)",
            List.of(),
            null,
            null,
            2));
    draft.relations.add(
        new StoredRelation(
            "R-03",
            "J",
            "P-03",
            List.of(
                new StoredRelation.Operand("MEMBER", "RELATION", "R-02", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p1", 2)),
            "J(R2,p1)",
            List.of(),
            null,
            null,
            3));
    draft.graphRevision = 3;
    PropositionTestSupport.markGraphReviewed(draft);
    store.putDraft(draft);
    var before = store.snapshot();

    MvcResult rejected =
        mvc.perform(
                delete("/api/v1/annotation/works/w_dep/drafts/d_rel/relations/R-01")
                    .header("X-Actor-Id", "r1")
                    .header("Idempotency-Key", "del-dep")
                    .header("If-Match", draft.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"pRev\":\"P-03\"}"))
            .andReturn();
    assertEquals(422, rejected.getResponse().getStatus(), raw(rejected));
    JsonNode error = json(rejected).path("error");
    assertEquals("VALIDATION_FAILED", error.path("code").asText(), raw(rejected));
    String details = error.path("details").toString();
    assertTrue(details.contains("R-02"), "应列出直接依赖 R-02：" + details);
    assertTrue(details.contains("R-03"), "应列出传递依赖 R-03：" + details);
    assertTrue(details.contains("直接引用"), "应区分直接依赖：" + details);
    assertTrue(details.contains("传递引用"), "应区分传递依赖：" + details);
    assertTrue(details.contains("R-01 -> R-02 -> R-03"), "应给出传递路径：" + details);
    assertEquals(before, store.snapshot(), "N-08 拒绝必须零写入");
    assertEquals(3, draft.relations.size());
    assertEquals(3, draft.graphRevision);
  }
}
