package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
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

  private void replaceBinding(WorkItem work, String docId, String cRev) {
    PropositionBinding old = store.propositionBinding(work.id);
    PropositionBinding replacement =
        new PropositionBinding(
            old.workId,
            old.taskId,
            docId,
            old.dRev,
            old.gRev,
            cRev,
            old.text,
            old.cutUnits,
            old.enabledLabelCodes);
    replacement.draft = old.draft;
    replacement.decisionDraft = old.decisionDraft;
    replacement.versions = old.versions;
    replacement.receipts = old.receipts;
    replacement.revision = old.revision;
    store.putPropositionBinding(replacement);
  }

  private void assertBaseChanged(MvcResult result) throws Exception {
    String text = raw(result);
    assertEquals(409, result.getResponse().getStatus(), text);
    assertEquals("BASE_CHANGED", json(result).path("error").path("code").asText(), text);
  }

  @Test
  void openDraftReusesOwnDraftAndFrozenPropositionsAreReadOnly() throws Exception {
    relationWork("w_open");
    JsonNode first = openRelationDraft("w_open");
    String draftId = first.path("draftId").asText();
    assertEquals("ANNOTATE_RELATION", first.path("operation").asText());
    assertTrue(first.path("graphDirty").asBoolean(), "新开通关系草稿初始即为待刷新");
    assertTrue(first.path("graphRefreshedRevision").isNull(), "新草稿尚无刷新成功证据");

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

  @Test
  void openDraftCreatesNewEditableDraftAfterSubmitAndAfterNewActivePRev() throws Exception {
    WorkItem work = relationWork("w_reuse");
    JsonNode first = openRelationDraft("w_reuse");
    String firstId = first.path("draftId").asText();
    assertTrue(first.path("graphDirty").asBoolean());
    assertTrue(first.path("graphRefreshedRevision").isNull());

    // 刷新 → 核查 → 提交首个空关系草稿
    assertEquals(
        200,
        postJson(
                "/api/v1/annotation/works/w_reuse/drafts/" + firstId + "/graph-refresh",
                "r1",
                "reuse-refresh",
                store.draft(firstId).etag(),
                "{\"graphRevision\":0}")
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        postJson(
                "/api/v1/annotation/works/w_reuse/drafts/" + firstId + "/graph-review",
                "r1",
                "reuse-review",
                store.draft(firstId).etag(),
                "{\"graphRevision\":0,\"reviewed\":true}")
            .getResponse()
            .getStatus());
    MvcResult submitted =
        postJson(
            "/api/v1/annotation/works/w_reuse/submissions",
            "r1",
            "reuse-submit",
            store.draft(firstId).etag(),
            "{\"draftId\":\"" + firstId + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}");
    assertEquals(200, submitted.getResponse().getStatus(), raw(submitted));
    assertEquals(1, json(submitted).path("submitted").asInt());
    assertTrue(store.draft(firstId).submitted);

    // 已提交后再次开通：不得复用已提交草稿，应新建可编辑草稿并保留旧草稿与提交历史
    MvcResult reopened =
        postJson(
            "/api/v1/annotation/works/w_reuse/drafts",
            "r1",
            "open-after-submit",
            null,
            "{\"kind\":\"RELATION\"}");
    assertEquals(200, reopened.getResponse().getStatus(), raw(reopened));
    JsonNode second = json(reopened);
    assertTrue(second.path("created").asBoolean(), raw(reopened));
    String secondId = second.path("draftId").asText();
    assertFalse(firstId.equals(secondId), "应新建草稿而非复用已提交草稿");
    assertEquals("P-03", second.path("boundPRev").asText());
    assertFalse(second.path("submitted").asBoolean());
    assertTrue(second.path("graphDirty").asBoolean());
    assertTrue(second.path("graphRefreshedRevision").isNull());
    assertTrue(store.draft(firstId).submitted, "旧草稿提交记录应保留");
    assertEquals(1, store.work("w_reuse").submittedRelation, "旧提交计数应保留");
    assertEquals(
        2,
        json(getReq("/api/v1/annotation/works/w_reuse/drafts", "r1")).path("drafts").size(),
        "草稿列表应同时保留新旧草稿");
    // 同键重放仍返回原回执
    MvcResult replay =
        postJson(
            "/api/v1/annotation/works/w_reuse/drafts",
            "r1",
            "open-after-submit",
            null,
            "{\"kind\":\"RELATION\"}");
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(secondId, json(replay).path("draftId").asText());

    // 新 ACTIVE pRev 下，旧 pRev 的未提交草稿同样不可复用；新建草稿绑定当前 pRev
    PropositionBinding binding = store.propositionBinding(work.id);
    Map<String, Integer> counts = new LinkedHashMap<>();
    for (PropositionElement e : binding.draft) {
      counts.merge(e.typeCode(), 1, Integer::sum);
    }
    binding.versions.add(
        new PropositionWorkspace.FrozenVersion(
            "P-04",
            work.id,
            work.taskId,
            work.dRev,
            work.gRev,
            binding.cRev,
            2,
            "ACTIVE",
            "2026-12-23T00:00:00Z",
            "u_adj_prop",
            List.of("u_ann_2", "u_ann_3"),
            List.of("sub_seed_1", "sub_seed_2"),
            "dec_seed",
            PropositionTestSupport.REASON,
            PropositionTestSupport.GUIDE_CLAUSES,
            binding.draft,
            counts,
            0.0,
            "1.0"));
    work.activePRev = "P-04";
    MvcResult newRev =
        postJson(
            "/api/v1/annotation/works/w_reuse/drafts",
            "r1",
            "open-p04",
            null,
            "{\"kind\":\"RELATION\"}");
    assertEquals(200, newRev.getResponse().getStatus(), raw(newRev));
    JsonNode third = json(newRev);
    assertTrue(third.path("created").asBoolean(), raw(newRev));
    String thirdId = third.path("draftId").asText();
    assertEquals("P-04", third.path("boundPRev").asText());
    assertFalse(secondId.equals(thirdId), "旧 pRev 的未提交草稿不得在新 pRev 下复用");
    assertFalse(firstId.equals(thirdId));
    assertEquals(
        3, json(getReq("/api/v1/annotation/works/w_reuse/drafts", "r1")).path("drafts").size());
  }

  @Test
  void newEmptyRelationDraftRequiresRealRefreshBeforeReviewAndSubmit() throws Exception {
    relationWork("w_empty");
    JsonNode opened = openRelationDraft("w_empty");
    String draftId = opened.path("draftId").asText();
    assertEquals(0, opened.path("graphRevision").asInt());
    assertTrue(opened.path("graphDirty").asBoolean(), "新开通关系草稿应为待刷新");
    assertTrue(opened.path("graphRefreshedRevision").isNull());

    // 首次未刷新：人工核查直接拒绝 409 STAGE_CLOSED（graphDirty），零写入
    var before = store.snapshot();
    MvcResult reviewUnrefreshed =
        postJson(
            "/api/v1/annotation/works/w_empty/drafts/" + draftId + "/graph-review",
            "r1",
            "empty-review",
            store.draft(draftId).etag(),
            "{\"graphRevision\":0,\"reviewed\":true}");
    assertEquals(409, reviewUnrefreshed.getResponse().getStatus(), raw(reviewUnrefreshed));
    assertEquals("STAGE_CLOSED", json(reviewUnrefreshed).path("error").path("code").asText());
    assertTrue(
        json(reviewUnrefreshed).path("error").path("details").toString().contains("graphDirty"),
        raw(reviewUnrefreshed));
    assertEquals(before, store.snapshot(), "未刷新核查拒绝须零写入");

    // 首次未刷新直接提交（空关系显式确认）：同样拒绝 409 STAGE_CLOSED，零写入
    MvcResult submitUnrefreshed =
        postJson(
            "/api/v1/annotation/works/w_empty/submissions",
            "r1",
            "empty-sub-unrefreshed",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}");
    assertEquals(409, submitUnrefreshed.getResponse().getStatus(), raw(submitUnrefreshed));
    assertEquals("STAGE_CLOSED", json(submitUnrefreshed).path("error").path("code").asText());
    assertTrue(
        json(submitUnrefreshed).path("error").path("details").toString().contains("graphDirty"),
        raw(submitUnrefreshed));
    assertEquals(before, store.snapshot(), "未刷新提交拒绝须零写入");

    // 历史/旧草稿 graphDirty=false 但无刷新成功证据：不得以默认 false 代替刷新证据
    Draft legacy = new Draft("d_legacy", "w_empty", "r2", "RELATION", "ANNOTATE_RELATION");
    legacy.boundPRev = "P-03";
    legacy.content = "legacy";
    legacy.graphRevision = 0;
    legacy.graphDirty = false;
    store.putDraft(legacy);
    var beforeLegacy = store.snapshot();
    MvcResult legacyReview =
        postJson(
            "/api/v1/annotation/works/w_empty/drafts/d_legacy/graph-review",
            "r2",
            "legacy-review",
            store.draft("d_legacy").etag(),
            "{\"graphRevision\":0,\"reviewed\":true}");
    assertEquals(409, legacyReview.getResponse().getStatus(), raw(legacyReview));
    assertEquals("STAGE_CLOSED", json(legacyReview).path("error").path("code").asText());
    assertTrue(
        json(legacyReview)
            .path("error")
            .path("details")
            .toString()
            .contains("graphRefreshedRevision"),
        raw(legacyReview));
    MvcResult legacySubmit =
        postJson(
            "/api/v1/annotation/works/w_empty/submissions",
            "r2",
            "legacy-submit",
            store.draft("d_legacy").etag(),
            "{\"draftId\":\"d_legacy\",\"noRelationConfirmed\":true,\"graphRevision\":0}");
    assertEquals(409, legacySubmit.getResponse().getStatus(), raw(legacySubmit));
    assertTrue(
        json(legacySubmit)
            .path("error")
            .path("details")
            .toString()
            .contains("graphRefreshedRevision"),
        raw(legacySubmit));
    assertEquals(beforeLegacy, store.snapshot(), "无刷新证据拒绝须零写入");

    // 首次刷新成功：记录 graphRefreshedRevision，清 dirty；但未核查提交仍拒绝
    MvcResult refreshed =
        postJson(
            "/api/v1/annotation/works/w_empty/drafts/" + draftId + "/graph-refresh",
            "r1",
            "empty-refresh",
            store.draft(draftId).etag(),
            "{\"graphRevision\":0}");
    assertEquals(200, refreshed.getResponse().getStatus(), raw(refreshed));
    JsonNode rb = json(refreshed);
    assertFalse(rb.path("graphDirty").asBoolean());
    assertEquals(0, rb.path("graphRefreshedRevision").asInt());
    var afterRefresh = store.snapshot();
    MvcResult submitUnreviewed =
        postJson(
            "/api/v1/annotation/works/w_empty/submissions",
            "r1",
            "empty-sub-unreviewed",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}");
    assertEquals(409, submitUnreviewed.getResponse().getStatus(), raw(submitUnreviewed));
    assertEquals("STAGE_CLOSED", json(submitUnreviewed).path("error").path("code").asText());
    assertTrue(
        json(submitUnreviewed)
            .path("error")
            .path("details")
            .toString()
            .contains("graphReviewedRevision"),
        raw(submitUnreviewed));
    assertEquals(afterRefresh, store.snapshot(), "刷新未核查提交拒绝须零写入");

    // 刷新后核查成功 → 提交成功
    MvcResult reviewed =
        postJson(
            "/api/v1/annotation/works/w_empty/drafts/" + draftId + "/graph-review",
            "r1",
            "empty-review-ok",
            store.draft(draftId).etag(),
            "{\"graphRevision\":0,\"reviewed\":true}");
    assertEquals(200, reviewed.getResponse().getStatus(), raw(reviewed));
    assertEquals(0, json(reviewed).path("graphReviewedRevision").asInt());
    MvcResult submitted =
        postJson(
            "/api/v1/annotation/works/w_empty/submissions",
            "r1",
            "empty-sub-ok",
            store.draft(draftId).etag(),
            "{\"draftId\":\"" + draftId + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}");
    assertEquals(200, submitted.getResponse().getStatus(), raw(submitted));
    assertEquals(1, json(submitted).path("submitted").asInt());
    assertTrue(store.draft(draftId).submitted);
  }

  @Test
  void unifiedBindingAndActiveFrozenGuardRejectsMismatchAcrossReadPreviewReviewSubmitAndWrite()
      throws Exception {
    String addS =
        "{\"pRev\":\"P-03\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}";

    // 场景 A：绑定 docId/cRev 与工作项不一致
    WorkItem workA = relationWork("w_guard_a");
    JsonNode openedA = openRelationDraft("w_guard_a");
    String draftA = openedA.path("draftId").asText();
    MvcResult refreshedA =
        postJson(
            "/api/v1/annotation/works/w_guard_a/drafts/" + draftA + "/graph-refresh",
            "r1",
            "ga-refresh",
            store.draft(draftA).etag(),
            "{\"graphRevision\":0}");
    assertEquals(200, refreshedA.getResponse().getStatus(), raw(refreshedA));
    replaceBinding(workA, "another-doc", "another-cut");
    var beforeA = store.snapshot();
    assertBaseChanged(getReq("/api/v1/annotation/works/w_guard_a/frozen-propositions?rev=P-03", "r1"));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_a/drafts/" + draftA + "/graph-refresh",
            "r1",
            "ga-refresh-2",
            store.draft(draftA).etag(),
            "{\"graphRevision\":0}"));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_a/drafts/" + draftA + "/graph-review",
            "r1",
            "ga-review",
            store.draft(draftA).etag(),
            "{\"graphRevision\":0,\"reviewed\":true}"));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_a/submissions",
            "r1",
            "ga-submit",
            store.draft(draftA).etag(),
            "{\"draftId\":\"" + draftA + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}"));
    assertBaseChanged(
        addRelation("w_guard_a", draftA, "ga-add", store.draft(draftA).etag(), addS));
    assertEquals(beforeA, store.snapshot(), "场景 A 绑定不一致拒绝须零写入");

    // 场景 B：仅绑定 cRev 与活跃冻结快照不一致
    WorkItem workB = relationWork("w_guard_b");
    JsonNode openedB = openRelationDraft("w_guard_b");
    String draftB = openedB.path("draftId").asText();
    MvcResult refreshedB =
        postJson(
            "/api/v1/annotation/works/w_guard_b/drafts/" + draftB + "/graph-refresh",
            "r1",
            "gb-refresh",
            store.draft(draftB).etag(),
            "{\"graphRevision\":0}");
    assertEquals(200, refreshedB.getResponse().getStatus(), raw(refreshedB));
    replaceBinding(workB, "doc_001", "cRev_other");
    var beforeB = store.snapshot();
    MvcResult frozenB = getReq("/api/v1/annotation/works/w_guard_b/frozen-propositions?rev=P-03", "r1");
    assertBaseChanged(frozenB);
    assertTrue(
        json(frozenB).path("error").path("details").toString().contains("cRev"), raw(frozenB));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_b/drafts/" + draftB + "/graph-refresh",
            "r1",
            "gb-refresh-2",
            store.draft(draftB).etag(),
            "{\"graphRevision\":0}"));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_b/drafts/" + draftB + "/graph-review",
            "r1",
            "gb-review",
            store.draft(draftB).etag(),
            "{\"graphRevision\":0,\"reviewed\":true}"));
    assertBaseChanged(
        postJson(
            "/api/v1/annotation/works/w_guard_b/submissions",
            "r1",
            "gb-submit",
            store.draft(draftB).etag(),
            "{\"draftId\":\"" + draftB + "\",\"noRelationConfirmed\":true,\"graphRevision\":0}"));
    assertBaseChanged(
        addRelation("w_guard_b", draftB, "gb-add", store.draft(draftB).etag(), addS));
    assertEquals(beforeB, store.snapshot(), "场景 B cRev 不一致拒绝须零写入");
  }
}
