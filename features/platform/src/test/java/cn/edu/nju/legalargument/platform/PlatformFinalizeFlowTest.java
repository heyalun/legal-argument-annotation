package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
 * T08 关系定稿接线（platform v1.17；FR-F7-08、设计 §3.5.2、设计 §3.6.3）：
 *
 * <ol>
 *   <li>定稿请求须 confirm=true 且携带当前 relationSubmissionDigest（过期 409 BASE_CHANGED、未确认 422）；
 *       以裁定者本人的关系定稿草稿（operation=ADJUDICATE_RELATION、boundPRev=activePRev）为权威关系集，
 *       经 HTTP 新增关系（J 成员规范化）保存并通过 RelationFinalizeCheck → 写 rRev、T08、FINALIZE 审计；
 *   <li>权威关系集结构完整性校验未通过（表达式与结构不一致 FN-06）→ 422 VALIDATION_FAILED 定位且零副作用，
 *       修正后同键重试成功；
 *   <li>零关系定稿仍须显式确认（manualConfirmationRequired=true，审计记录零关系人工确认）；
 *       同一裁定者在活跃 pRev 上多于一份关系定稿草稿 → 409 STAGE_CLOSED；
 *   <li>v1.18：先新增引用 p1 的 S(p1,p3) 再新增 I(p1,p2)，定稿保留两条历史关系；
 *       I 组成立后新建关系仍不得引用非最大显示号旧成员（422 INVALID_OPERAND）。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformFinalizeFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private PlatformKernel kernel;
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

  private MockHttpServletRequestBuilder postReq(
      String url, String actor, String key, String etag) {
    var req = post(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return req;
  }

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    var req = postReq(url, actor, key, etag);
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
    return mvc
        .perform(req.contentType(MediaType.APPLICATION_JSON).content(body))
        .andReturn();
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
  }

  /** 创建并发布（两轮人员齐备，AUTO），绑定默认命题工作区，返回 workId。 */
  private String publishWork(String keyPrefix) throws Exception {
    String taskBody =
        "{"
            + "\"name\":\"定稿接线任务\","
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
    assertEquals(1, publishedTask.workIds.size());
    String workId = publishedTask.workIds.get(0);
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

  private MvcResult freeze(String workId, String actor, String key) throws Exception {
    String digest = getJson("/api/v1/annotation/works/" + workId, actor).path("submissionDigest").asText();
    return postJson(
        "/api/v1/annotation/works/" + workId + "/freeze",
        actor,
        key,
        store.work(workId).etag(),
        "{\"confirm\":true,\"submissionDigest\":\""
            + digest
            + "\",\"noIssueAcknowledged\":true}");
  }

  /** 推进到待关系标注（命题两人提交 → 冻结 → 准备 r1/r2 关系草稿，尚未提交），返回 activePRev。 */
  private String toRelationAnnotation(String workId, String keyPrefix) throws Exception {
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
    draft("d_prop_" + workId + "_p1", workId, "p1", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    draft("d_prop_" + workId + "_p2", workId, "p2", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    assertEquals(200, submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(200, submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    MvcResult frozen = freeze(workId, "pa", keyPrefix + "-freeze");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", "ANNOTATE_RELATION", pRev);
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", "ANNOTATE_RELATION", pRev);
    return pRev;
  }

  /** 推进到待关系裁定：r1、r2 提交齐备（AUTO 进入 T07），返回 activePRev。 */
  private String toRelationAdjudication(String workId, String keyPrefix) throws Exception {
    String pRev = toRelationAnnotation(workId, keyPrefix);
    assertEquals(200, submit(workId, "r1", keyPrefix + "-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult second = submit(workId, "r2", keyPrefix + "-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    assertEquals(pRev, store.work(workId).activePRev);
    return pRev;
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

  private static String finalizeBody(String digest) {
    return "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}";
  }

  /** 1）摘要/确认门禁 + 裁定者关系定稿草稿经 HTTP 保存（J 成员规范化）+ RelationFinalizeCheck 通过 + 重放。 */
  @Test
  void finalizeChecksAuthoritativeRelationDraftWithDigestAndConfirm() throws Exception {
    String workId = publishWork("k-fin");
    String pRev = toRelationAnnotation(workId, "k-fin");

    // 摘要随当前活跃 pRev 的提交集合变化：r1 提交后（1/2）与 r2 提交后（2/2）不同
    assertEquals(200, submit(workId, "r1", "k-fin-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    String beforeSecond = relationDigest(workId, "ra");
    assertFalse(beforeSecond.isBlank(), "GET /works/{w} 应暴露 relationSubmissionDigest");
    MvcResult secondSubmit = submit(workId, "r2", "k-fin-sr2", "d_rel_" + workId + "_r2");
    assertEquals(200, secondSubmit.getResponse().getStatus(), raw(secondSubmit));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    // 关系裁定者本人建立关系定稿草稿（operation=ADJUDICATE_RELATION），首次写入服务端绑定活跃 pRev
    draft("d_adjud_rel", workId, "ra", "RELATION", "ADJUDICATE_RELATION", null);
    MvcResult saved =
        putJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_rel",
            "ra",
            "k-fin-adj-save",
            store.draft("d_adjud_rel").etag(),
            "{\"note\":\"最终关系选择\"}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    assertEquals(pRev, store.draft("d_adjud_rel").boundPRev, "裁定草稿首次写入应绑定活跃 pRev");

    // 新增 S(p1, p2) 与 J 成员简写 [p2,p1]（成功后按显示号规范化为 J(p1, p2)）
    MvcResult first =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_rel/relations",
            "ra",
            "k-fin-adj-r1",
            store.draft("d_adjud_rel").etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    assertEquals("R-01", json(first).path("relationId").asText());
    assertEquals("S(p1, p2)", json(first).path("expression").asText(), raw(first));
    MvcResult second =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_rel/relations",
            "ra",
            "k-fin-adj-r2",
            store.draft("d_adjud_rel").etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"J\",\"members\":[\"p2\",\"p1\"]}");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("R-02", json(second).path("relationId").asText());
    assertEquals("J(p1, p2)", json(second).path("expression").asText(), raw(second));

    JsonNode draftView = getJson("/api/v1/annotation/works/" + workId + "/drafts/d_adjud_rel", "ra");
    assertEquals(2, draftView.path("relations").size());
    assertEquals("S(p1, p2)", draftView.path("relations").get(0).path("expression").asText());
    assertEquals(1, draftView.path("relations").get(0).path("seq").asInt());
    assertEquals("J(p1, p2)", draftView.path("relations").get(1).path("expression").asText());
    assertEquals(2, draftView.path("graphRevision").asInt());

    String digest = relationDigest(workId, "ra");
    assertNotEquals(beforeSecond, digest, "提交集合变化后 relationSubmissionDigest 应随之变化");

    var beforeRejected = store.snapshot();

    // 过期摘要（r1 提交后 1/2 时的摘要）→ 409 BASE_CHANGED，零副作用
    MvcResult stale = finalize(workId, "k-fin-stale", finalizeBody(beforeSecond));
    assertEquals(409, stale.getResponse().getStatus(), raw(stale));
    assertEquals("BASE_CHANGED", json(stale).path("error").path("code").asText());
    assertEquals(beforeRejected, store.snapshot(), "摘要过期不得产生任何副作用");

    // 未显式确认（confirm=false）→ 422 VALIDATION_FAILED，零副作用
    MvcResult unconfirmed =
        finalize(
            workId,
            "k-fin-unconfirmed",
            "{\"confirm\":false,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(422, unconfirmed.getResponse().getStatus(), raw(unconfirmed));
    assertEquals("VALIDATION_FAILED", json(unconfirmed).path("error").path("code").asText());
    assertTrue(
        json(unconfirmed).path("error").path("details").toString().contains("confirm"),
        "details 应定位 confirm：" + raw(unconfirmed));
    assertEquals(beforeRejected, store.snapshot(), "未确认定稿不得产生任何副作用");

    // 合法定稿：权威关系集通过 RelationFinalizeCheck，写 rRev、T08 与 FINALIZE 审计
    MvcResult finalized = finalize(workId, "k-fin-final", finalizeBody(digest));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    JsonNode body = json(finalized);
    assertEquals("FINALIZED", body.path("state").asText());
    assertEquals("R-01", body.path("rRev").asText());
    assertEquals(2, body.path("relationCount").asInt(), raw(finalized));
    assertFalse(body.path("manualConfirmationRequired").asBoolean(), "非零关系无需零关系人工确认标记");
    assertEquals(0, body.path("warnings").size(), "两条合法关系应无告警：" + raw(finalized));
    assertEquals(0, body.path("subFlags").size());
    WorkItem work = store.work(workId);
    assertEquals("FINALIZED", work.state);
    assertEquals("R-01", work.rRev);
    assertTrue(work.subFlags.isEmpty(), "FINALIZED 不得保留子标记：" + work.subFlags);
    assertTrue(
        store.transitions().stream()
            .anyMatch(t -> t.transitionId().equals("T08") && "FINALIZED".equals(t.toState())),
        "应写入 T08 迁移");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals("FINALIZE_RELATION")
                        && "FINALIZE".equals(e.category())
                        && e.objectId().equals(workId)
                        && e.detail() != null
                        && e.detail().contains("权威关系 2 条")),
        "应写入 FINALIZE 强制审计并记录权威关系条数：" + store.auditEvents());

    // 同键同摘要重放：原回执原样返回，不再执行
    var afterFinalize = store.snapshot();
    MvcResult replay = finalize(workId, "k-fin-final", finalizeBody(digest));
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(raw(finalized), raw(replay), "重放应原样返回既有成功回执");
    assertEquals(afterFinalize, store.snapshot(), "重放不得重复写入");
  }

  /** 2）权威关系集结构完整性校验未通过 → 422 VALIDATION_FAILED 定位且零副作用；修正后同键可成功。 */
  @Test
  void structuralIntegrityFailureBlocksFinalizeWith422AndZeroSideEffects() throws Exception {
    String workId = publishWork("k-bad");
    String pRev = toRelationAdjudication(workId, "k-bad");

    // 关系定稿草稿：R-01 合法；R-02 结构为 J(p1, p2) 但持久化表达式原串写反为 J(p2, p1) → FN-06
    Draft adj = new Draft("d_adjud_rel", workId, "ra", "RELATION", "ADJUDICATE_RELATION");
    adj.content = "seed";
    adj.boundPRev = pRev;
    adj.relations.add(
        new StoredRelation(
            "R-01",
            "S",
            pRev,
            List.of(
                new StoredRelation.Operand("SOURCE", "PROPOSITION", "p1", 1),
                new StoredRelation.Operand("TARGET", "PROPOSITION", "p2", 2)),
            "S(p1, p2)",
            List.of(),
            null,
            null,
            1));
    adj.relations.add(
        new StoredRelation(
            "R-02",
            "J",
            pRev,
            List.of(
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p1", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p2", 2)),
            "J(p2, p1)",
            List.of(),
            null,
            null,
            2));
    adj.graphRevision = 2;
    store.putDraft(adj);

    String digest = relationDigest(workId, "ra");
    var before = store.snapshot();
    int auditsBefore = store.auditEvents().size();

    MvcResult blocked = finalize(workId, "k-bad-final", finalizeBody(digest));
    assertEquals(422, blocked.getResponse().getStatus(), raw(blocked));
    JsonNode body = json(blocked);
    assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText(), raw(blocked));
    String details = body.path("error").path("details").toString();
    assertTrue(details.contains("FN-06"), "details 应含 FN 编号：" + details);
    assertTrue(details.contains("R-02"), "details 应定位关系稳定 ID：" + details);
    assertTrue(details.contains("relations[2]"), "details 应按显示号定位：" + details);
    assertTrue(details.contains("J(p2, p1)"), "details 应带已持久化表达式原串：" + details);
    assertTrue(body.path("error").path("message").asText().contains("FR-F7-08"), raw(blocked));
    assertEquals(before, store.snapshot(), "结构校验失败不得产生任何持久化副作用");

    WorkItem work = store.work(workId);
    assertEquals("PENDING_RELATION_ADJUDICATION", work.state, "被拒后主状态保持待关系裁定");
    assertNull(work.rRev, "被拒不得签发 rRev");
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.transitionId().equals("T08")),
        "被拒不得写 T08 迁移");
    assertEquals(auditsBefore, store.auditEvents().size(), "被拒不得写审计");

    // 修正持久化表达式后，使用同一幂等键重试成功（失败请求不落回执）
    List<StoredRelation> fixed = new ArrayList<>(adj.relations);
    fixed.set(
        1,
        new StoredRelation(
            "R-02",
            "J",
            pRev,
            List.of(
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p1", 1),
                new StoredRelation.Operand("MEMBER", "PROPOSITION", "p2", 2)),
            "J(p1, p2)",
            List.of(),
            null,
            null,
            2));
    adj.relations.clear();
    adj.relations.addAll(fixed);

    MvcResult fixedResult = finalize(workId, "k-bad-final", finalizeBody(digest));
    assertEquals(200, fixedResult.getResponse().getStatus(), raw(fixedResult));
    assertEquals("FINALIZED", store.work(workId).state);
    assertEquals(2, json(fixedResult).path("relationCount").asInt(), raw(fixedResult));
  }

  /** 3）零关系定稿仍须显式确认并标记 manualConfirmationRequired；多份定稿草稿 → 409 STAGE_CLOSED。 */
  @Test
  void zeroRelationRequiresConfirmAndMultipleAdjudicatorDraftsAreRejected() throws Exception {
    // 零关系：裁定者无关系定稿草稿
    String workId = publishWork("k-zero");
    toRelationAdjudication(workId, "k-zero");
    String digest = relationDigest(workId, "ra");

    MvcResult unconfirmed =
        finalize(
            workId,
            "k-zero-unconfirmed",
            "{\"confirm\":false,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(422, unconfirmed.getResponse().getStatus(), raw(unconfirmed));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    MvcResult finalized = finalize(workId, "k-zero-final", finalizeBody(digest));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    JsonNode body = json(finalized);
    assertEquals("FINALIZED", body.path("state").asText());
    assertEquals(0, body.path("relationCount").asInt(), "无权威关系定稿草稿 → 零关系：" + raw(finalized));
    assertTrue(body.path("manualConfirmationRequired").asBoolean(), "零关系须人工确认：" + raw(finalized));
    assertEquals(0, body.path("warnings").size());
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals("FINALIZE_RELATION")
                        && "FINALIZE".equals(e.category())
                        && e.detail() != null
                        && e.detail().contains("零关系人工确认")),
        "零关系定稿审计应记录零关系人工确认：" + store.auditEvents());

    // 同一裁定者在活跃 pRev 上存在两份关系定稿草稿 → 无法确定权威关系集 → 409 STAGE_CLOSED，零副作用
    String multiWorkId = publishWork("k-multi");
    String pRev = toRelationAdjudication(multiWorkId, "k-multi");
    draft("d_adjud_a", multiWorkId, "ra", "RELATION", "ADJUDICATE_RELATION", pRev);
    draft("d_adjud_b", multiWorkId, "ra", "RELATION", "ADJUDICATE_RELATION", pRev);
    String multiDigest = relationDigest(multiWorkId, "ra");
    var before = store.snapshot();
    MvcResult multi =
        finalize(multiWorkId, "k-multi-final", finalizeBody(multiDigest));
    assertEquals(409, multi.getResponse().getStatus(), raw(multi));
    JsonNode err = json(multi);
    assertEquals("STAGE_CLOSED", err.path("error").path("code").asText(), raw(multi));
    String combined =
        err.path("error").path("message").asText() + " " + err.path("error").path("details");
    assertTrue(combined.contains("当前状态"), "拒绝应报告当前状态：" + raw(multi));
    assertTrue(combined.contains("缺失的前置条件"), "拒绝应报告缺失前置条件：" + raw(multi));
    assertTrue(combined.contains("可执行的下一步"), "拒绝应报告可执行的下一步：" + raw(multi));
    assertTrue(combined.contains("无法确定权威关系集"), "拒绝应说明多份草稿原因：" + raw(multi));
    assertEquals(before, store.snapshot(), "多份定稿草稿拒绝不得产生任何副作用");
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(multiWorkId).state);
  }

  /**
   * 5）v1.26（issue #102）：关系认定记录与权威关系集对照守卫——
   * 采纳项签名匹配权威草稿时放行；不匹配或权威草稿缺失且有采纳项 → 422 零副作用；
   * 零关系仅 REDRAW 认定须显式 noRelationConfirmed=true，非布尔 true 同样拒绝。
   */
  @Test
  void relationAdjudicationRecordMustMatchAuthoritativeDraftAtFinalize() throws Exception {
    // 采纳签名与权威草稿一致 → 200
    String matchedWork = publishWork("k-adj-match");
    String matchedPRev = toRelationAdjudication(matchedWork, "k-adj-match");
    Draft matchedDraft = adjudicatorDraft(matchedWork, matchedPRev);
    matchedDraft.relations.add(
        storedRelation(
            "R-01", "S", matchedPRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    relationAdjudicationRecord(matchedWork, "ADOPT_ANNOTATOR", "R-01", "S", List.of("Pp1", "Pp2"));
    MvcResult matched =
        finalize(matchedWork, "k-adj-match-final", finalizeBody(relationDigest(matchedWork, "ra")));
    assertEquals(200, matched.getResponse().getStatus(), raw(matched));
    assertEquals(1, json(matched).path("relationCount").asInt());
    assertEquals("FINALIZED", store.work(matchedWork).state);

    // 采纳签名（方向相反）未出现在权威草稿 → 422 VALIDATION_FAILED 定位且零副作用
    String mismatchWork = publishWork("k-adj-mismatch");
    String mismatchPRev = toRelationAdjudication(mismatchWork, "k-adj-mismatch");
    Draft mismatchDraft = adjudicatorDraft(mismatchWork, mismatchPRev);
    mismatchDraft.relations.add(
        storedRelation(
            "R-01", "S", mismatchPRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    relationAdjudicationRecord(mismatchWork, "ADOPT_ANNOTATOR", "R-01", "S", List.of("Pp2", "Pp1"));
    String mismatchDigest = relationDigest(mismatchWork, "ra");
    var before = store.snapshot();
    MvcResult mismatch =
        finalize(mismatchWork, "k-adj-mismatch-final", finalizeBody(mismatchDigest));
    assertEquals(422, mismatch.getResponse().getStatus(), raw(mismatch));
    JsonNode mismatchBody = json(mismatch);
    assertEquals("VALIDATION_FAILED", mismatchBody.path("error").path("code").asText(), raw(mismatch));
    String details = mismatchBody.path("error").path("details").toString();
    assertTrue(details.contains("adjudicationRecord.items[0]"), "details 应定位认定项：" + details);
    assertTrue(details.contains("S(Pp2,Pp1)"), "details 应给出采纳签名：" + details);
    assertEquals(before, store.snapshot(), "认定对照拒绝不得产生副作用");
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(mismatchWork).state);

    // 权威草稿缺失但存在 ADOPT_ANNOTATOR → 即使 noRelationConfirmed=true 也拒绝
    String adoptZeroWork = publishWork("k-adj-adopt-zero");
    toRelationAdjudication(adoptZeroWork, "k-adj-adopt-zero");
    relationAdjudicationRecord(adoptZeroWork, "ADOPT_ANNOTATOR", "R-01", "S", List.of("Pp1", "Pp2"));
    String adoptZeroDigest = relationDigest(adoptZeroWork, "ra");
    var adoptBefore = store.snapshot();
    MvcResult adoptZero =
        finalize(
            adoptZeroWork,
            "k-adj-adopt-zero-final",
            "{\"confirm\":true,\"submissionDigest\":\""
                + adoptZeroDigest
                + "\",\"noRelationConfirmed\":true}");
    assertEquals(422, adoptZero.getResponse().getStatus(), raw(adoptZero));
    String adoptDetails = json(adoptZero).path("error").path("details").toString();
    assertTrue(adoptDetails.contains("adjudicationRecord.items[0]"), adoptDetails);
    assertTrue(adoptDetails.contains("R-01"), adoptDetails);
    assertEquals(adoptBefore, store.snapshot(), "零关系含采纳项拒绝不得产生副作用");
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(adoptZeroWork).state);

    // 零关系仅 REDRAW 认定：未带/非布尔 true → 422；显式 noRelationConfirmed=true → 200 零关系定稿
    String redrawWork = publishWork("k-adj-redraw");
    toRelationAdjudication(redrawWork, "k-adj-redraw");
    relationAdjudicationRecord(redrawWork, "REDRAW", "R-01", "S", List.of("Pp1", "Pp2"));
    String redrawDigest = relationDigest(redrawWork, "ra");
    var redrawBefore = store.snapshot();
    for (String body :
        new String[] {
          finalizeBody(redrawDigest),
          "{\"confirm\":true,\"submissionDigest\":\"" + redrawDigest + "\",\"noRelationConfirmed\":\"true\"}",
          "{\"confirm\":true,\"submissionDigest\":\"" + redrawDigest + "\",\"noRelationConfirmed\":false}"
        }) {
      MvcResult rejected = finalize(redrawWork, "k-adj-redraw-final", body);
      assertEquals(422, rejected.getResponse().getStatus(), raw(rejected));
      assertTrue(
          json(rejected).path("error").path("details").toString().contains("noRelationConfirmed"),
          raw(rejected));
      assertEquals(redrawBefore, store.snapshot(), "未显式确认零关系不得产生副作用");
      assertEquals("PENDING_RELATION_ADJUDICATION", store.work(redrawWork).state);
    }
    MvcResult redrawFinal =
        finalize(
            redrawWork,
            "k-adj-redraw-final",
            "{\"confirm\":true,\"submissionDigest\":\""
                + redrawDigest
                + "\",\"noRelationConfirmed\":true}");
    assertEquals(200, redrawFinal.getResponse().getStatus(), raw(redrawFinal));
    assertEquals("FINALIZED", json(redrawFinal).path("state").asText());
    assertEquals(0, json(redrawFinal).path("relationCount").asInt());
    assertTrue(json(redrawFinal).path("manualConfirmationRequired").asBoolean());
  }

  /**
   * v1.26（issue #102 / PR #108 review）：同 pRev 下提交集合或版本已更新时，认定记录关联的旧报告已过期，
   * 进入对照守卫前须明确 422 要求重新比对并复核，不得按当前草稿直接放行。
   */
  @Test
  void staleSamePRevAdjudicationReportRequiresReconfirmationBeforeFinalize() throws Exception {
    String workId = publishWork("k-adj-stale");
    String pRev = toRelationAdjudication(workId, "k-adj-stale");
    Draft adj = adjudicatorDraft(workId, pRev);
    adj.relations.add(
        storedRelation(
            "R-01", "S", pRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    String staleReportId =
        relationAdjudicationRecord(
            workId,
            "ADOPT_ANNOTATOR",
            "R-01",
            "S",
            List.of("Pp1", "Pp2"),
            "stale-digest");
    String digest = relationDigest(workId, "ra");
    var before = store.snapshot();

    MvcResult rejected = finalize(workId, "k-adj-stale-final", finalizeBody(digest));
    assertEquals(422, rejected.getResponse().getStatus(), raw(rejected));
    JsonNode error = json(rejected);
    assertEquals("VALIDATION_FAILED", error.path("error").path("code").asText(), raw(rejected));
    String details = error.path("error").path("details").toString();
    assertTrue(details.contains("adjudicationRecord.reportId"), details);
    assertTrue(details.contains(staleReportId), details);
    assertTrue(details.contains("过期"), details);
    assertEquals(before, store.snapshot(), "过期报告拒绝不得产生副作用");
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
  }

  /**
   * v1.26（issue #102 / PR #108 review）：T09 回退 → 重冻结生成新 pRev → 新一轮两人提交零关系 → T08，
   * 旧 pRev 的正式报告与 ADOPT 认定记录继续保留供复核，但不得被当成本轮认定误阻断定稿。
   */
  @Test
  void historicalPRevAdjudicationRecordDoesNotBlockNewRoundFinalize() throws Exception {
    String workId = publishWork("k-adj-reopen");
    String oldPRev = toRelationAnnotation(workId, "k-adj-reopen");
    Draft oldR1 = store.draft("d_rel_" + workId + "_r1");
    oldR1.relations.add(
        storedRelation(
            "R-01", "S", oldPRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    assertEquals(
        200,
        submit(workId, "r1", "k-adj-reopen-sr1", "d_rel_" + workId + "_r1")
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        submit(workId, "r2", "k-adj-reopen-sr2", "d_rel_" + workId + "_r2")
            .getResponse()
            .getStatus());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);

    String oldDigest = CompareBridge.relationReportDigest(kernel, store, store.work(workId));
    String oldReportId = "cr_old_" + workId;
    seedRelationReport(workId, oldReportId, oldPRev, oldDigest);
    putRelationAdjudicationRecord(
        workId,
        "ADOPT_ANNOTATOR",
        "R-01",
        "S",
        List.of("Pp1", "Pp2"),
        oldReportId,
        oldDigest);

    String reopenUrl = "/api/v1/annotation/works/" + workId + "/reopen-requests";
    MvcResult submittedReopen =
        postJson(
            reopenUrl,
            "ra",
            "k-adj-reopen-req1",
            store.work(workId).etag(),
            "{\"reason\":\"关系认定需随命题修订复核\",\"impactPreview\":\"旧 pRev 认定仅保留历史\"}");
    assertEquals(200, submittedReopen.getResponse().getStatus(), raw(submittedReopen));
    String requestId = json(submittedReopen).path("requestId").asText();
    MvcResult approved =
        postJson(
            reopenUrl + "/" + requestId + "/approve",
            "creator",
            "k-adj-reopen-req2",
            store.work(workId).etag(),
            null);
    assertEquals(200, approved.getResponse().getStatus(), raw(approved));
    MvcResult executed =
        postJson(
            reopenUrl + "/" + requestId + "/execute",
            "pa",
            "k-adj-reopen-req3",
            store.work(workId).etag(),
            null);
    assertEquals(200, executed.getResponse().getStatus(), raw(executed));
    assertEquals(oldPRev, store.work(workId).archivedPRev);
    assertNull(store.work(workId).activePRev);

    store.work(workId).propositionSubmitters.add("p1");
    store.work(workId).propositionSubmitters.add("p2");
    MvcResult refrozen = freeze(workId, "pa", "k-adj-reopen-freeze2");
    assertEquals(200, refrozen.getResponse().getStatus(), raw(refrozen));
    String newPRev = store.work(workId).activePRev;
    assertNotNull(newPRev);
    assertNotEquals(oldPRev, newPRev);

    draft("d_rel2_" + workId + "_r1", workId, "r1", "RELATION", "ANNOTATE_RELATION", newPRev);
    draft("d_rel2_" + workId + "_r2", workId, "r2", "RELATION", "ANNOTATE_RELATION", newPRev);
    assertEquals(
        200,
        submit(workId, "r1", "k-adj-reopen-nr1", "d_rel2_" + workId + "_r1")
            .getResponse()
            .getStatus());
    MvcResult secondSubmit = submit(workId, "r2", "k-adj-reopen-nr2", "d_rel2_" + workId + "_r2");
    assertEquals(200, secondSubmit.getResponse().getStatus(), raw(secondSubmit));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    assertEquals(newPRev, store.work(workId).activePRev);

    String newDigest = relationDigest(workId, "ra");
    MvcResult finalized =
        finalize(
            workId,
            "k-adj-reopen-final",
            "{\"confirm\":true,\"submissionDigest\":\""
                + newDigest
                + "\",\"noRelationConfirmed\":true}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", json(finalized).path("state").asText());
    assertEquals(0, json(finalized).path("relationCount").asInt());
    assertTrue(json(finalized).path("manualConfirmationRequired").asBoolean());
  }

  private String relationAdjudicationRecord(
      String workId, String method, String relationId, String type, List<String> operands) {
    return relationAdjudicationRecord(workId, method, relationId, type, operands, null);
  }

  private String relationAdjudicationRecord(
      String workId,
      String method,
      String relationId,
      String type,
      List<String> operands,
      String reportDigest) {
    WorkItem work = store.work(workId);
    String digest =
        reportDigest != null
            ? reportDigest
            : CompareBridge.relationReportDigest(kernel, store, work);
    String reportId = "cr_" + workId;
    seedRelationReport(workId, reportId, work.activePRev, digest);
    putRelationAdjudicationRecord(workId, method, relationId, type, operands, reportId, digest);
    return reportId;
  }

  private void seedRelationReport(String workId, String reportId, String pRev, String digest) {
    WorkItem work = store.work(workId);
    var binding = store.propositionBinding(workId);
    store.putCompareReport(
        new CompareReport(
            reportId,
            work.id,
            work.taskId,
            work.docId,
            "RELATION",
            work.dRev,
            work.gRev,
            binding == null ? "cRev_unified_auto" : binding.cRev,
            pRev,
            "rel-compare-v1",
            digest,
            "2026-12-24T00:00:00Z",
            "ra",
            new java.util.LinkedHashMap<>()));
  }

  private void putRelationAdjudicationRecord(
      String workId,
      String method,
      String relationId,
      String type,
      List<String> operands,
      String reportId,
      String digest) {
    AdjudicationRecord.Target target =
        new AdjudicationRecord.Target(
            "RELATION",
            "DIRECTION_OR_TARGET_MISMATCH",
            null,
            relationId,
            type,
            operands,
            List.of("r2"));
    AdjudicationRecord.Item item =
        new AdjudicationRecord.Item(
            "adj_item_1",
            target,
            method,
            "ADOPT_ANNOTATOR".equals(method) ? "sub_r2" : null,
            null,
            List.of("指南 §5.1"),
            "对照认定",
            "ra",
            "2026-12-24T00:00:00Z");
    store.putAdjudicationRecord(
        new AdjudicationRecord(
            "adr_rel_test",
            workId,
            "RELATION",
            "ra",
            1,
            reportId,
            digest,
            List.of(item),
            List.of(),
            "2026-12-24T00:00:00Z"));
  }

  private static StoredRelation storedRelation(
      String relationId,
      String kind,
      String pRev,
      String sourceRole,
      String sourceKind,
      String targetRole,
      String targetKind,
      String expression) {
    return new StoredRelation(
        relationId,
        kind,
        pRev,
        List.of(
            new StoredRelation.Operand(sourceRole, sourceKind, "p1", 1),
            new StoredRelation.Operand(targetRole, targetKind, "p2", 2)),
        expression,
        List.of(),
        null,
        null,
        1);
  }

  private Draft adjudicatorDraft(String workId, String pRev) {
    Draft adj = new Draft("d_adjud_rel", workId, "ra", "RELATION", "ADJUDICATE_RELATION");
    adj.content = "seed";
    adj.boundPRev = pRev;
    store.putDraft(adj);
    return adj;
  }

  /**
   * 4）（issue #31 第 ② 项）：已存关系的基准 pRev 缺失或非当前活跃 pRev 不得被当前版本重解释——
   * 以 FN-05 定位 422 VALIDATION_FAILED 且零副作用；同版修正后同键重试成功。
   */
  @Test
  void storedRelationWithMissingOrWrongPRevIsRejectedByFN05WithZeroSideEffects() throws Exception {
    String workId = publishWork("k-prev");
    String pRev = toRelationAdjudication(workId, "k-prev");
    Draft adj = adjudicatorDraft(workId, pRev);
    String digest = relationDigest(workId, "ra");

    for (String badPRev : new String[] {"P-HISTORICAL", null}) {
      adj.relations.clear();
      adj.relations.add(
          storedRelation(
              "R-01", "S", badPRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
      var before = store.snapshot();
      int auditsBefore = store.auditEvents().size();

      MvcResult blocked = finalize(workId, "k-prev-final", finalizeBody(digest));
      assertEquals(422, blocked.getResponse().getStatus(), raw(blocked));
      JsonNode body = json(blocked);
      assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText(), raw(blocked));
      String details = body.path("error").path("details").toString();
      assertTrue(details.contains("FN-05"), "details 应含 FN-05：" + details);
      assertTrue(details.contains("R-01"), "details 应定位关系稳定 ID：" + details);
      assertTrue(details.contains("relations[1]"), "details 应按显示号定位：" + details);
      assertTrue(details.contains("冻结版本"), "details 应说明版本归属不符：" + details);
      assertEquals(before, store.snapshot(), "基准版本异常被拒不得产生任何副作用");
      WorkItem work = store.work(workId);
      assertEquals("PENDING_RELATION_ADJUDICATION", work.state, "被拒后主状态保持待关系裁定");
      assertNull(work.rRev, "被拒不得签发 rRev");
      assertFalse(
          store.transitions().stream().anyMatch(t -> t.transitionId().equals("T08")),
          "被拒不得写 T08 迁移");
      assertEquals(auditsBefore, store.auditEvents().size(), "被拒不得写审计");
    }

    // 同版正向：改为当前活跃 pRev 后，同一幂等键重试成功
    adj.relations.clear();
    adj.relations.add(
        storedRelation(
            "R-01", "S", pRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    MvcResult finalized = finalize(workId, "k-prev-final", finalizeBody(digest));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);
    assertEquals("R-01", store.work(workId).rRev);
    assertEquals(1, json(finalized).path("relationCount").asInt(), raw(finalized));
  }

  /**
   * 5）（issue #31 第 ③ 项）：已存未知关系类型 / 操作数角色 / 操作数类型编码不得跳过错误外壳返回 500，
   * 应经现有 422 VALIDATION_FAILED（FN-04 定位显示号、关系 ID 与未知编码）拒绝且零副作用。
   */
  @Test
  void unknownStoredEncodingsAreRejectedAsStructured422InsteadOf500() throws Exception {
    String workId = publishWork("k-code");
    String pRev = toRelationAdjudication(workId, "k-code");
    Draft adj = adjudicatorDraft(workId, pRev);
    String digest = relationDigest(workId, "ra");

    List<StoredRelation> corrupted =
        List.of(
            storedRelation(
                "R-01", "UNKNOWN", pRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"),
            storedRelation(
                "R-01", "S", pRev, "OWNER", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"),
            storedRelation(
                "R-01", "S", pRev, "SOURCE", "ENTITY", "TARGET", "PROPOSITION", "S(p1, p2)"));
    List<String> codes = List.of("UNKNOWN", "OWNER", "ENTITY");

    for (int i = 0; i < corrupted.size(); i++) {
      adj.relations.clear();
      adj.relations.add(corrupted.get(i));
      var before = store.snapshot();
      int auditsBefore = store.auditEvents().size();

      MvcResult blocked = finalize(workId, "k-code-final", finalizeBody(digest));
      assertEquals(422, blocked.getResponse().getStatus(), raw(blocked));
      JsonNode body = json(blocked);
      assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText(), raw(blocked));
      String details = body.path("error").path("details").toString();
      assertTrue(details.contains("FN-04"), "details 应含 FN-04：" + details);
      assertTrue(details.contains("R-01"), "details 应定位关系稳定 ID：" + details);
      assertTrue(details.contains("relations[1]"), "details 应按显示号定位：" + details);
      assertTrue(details.contains(codes.get(i)), "details 应带未知编码 " + codes.get(i) + "：" + details);
      assertEquals(before, store.snapshot(), "损坏编码被拒不得产生任何副作用");
      assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
      assertFalse(
          store.transitions().stream().anyMatch(t -> t.transitionId().equals("T08")),
          "被拒不得写 T08 迁移");
      assertEquals(auditsBefore, store.auditEvents().size(), "被拒不得写审计");
    }

    // 修正为合法编码后同一幂等键重试成功
    adj.relations.clear();
    adj.relations.add(
        storedRelation(
            "R-01", "S", pRev, "SOURCE", "PROPOSITION", "TARGET", "PROPOSITION", "S(p1, p2)"));
    MvcResult finalized = finalize(workId, "k-code-final", finalizeBody(digest));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);
    assertEquals(1, json(finalized).path("relationCount").asInt(), raw(finalized));
  }

  /** 4）先 S(p1,p3) 后 I(p1,p2)：定稿保留两条历史关系；I 组成立后新建关系仍受最大显示号约束。 */
  @Test
  void finalizePreservesEarlierSupportAfterIdenticalGroupCreatedOverHttp() throws Exception {
    String workId = publishWork("k-hist");
    String pRev = toRelationAdjudication(workId, "k-hist");
    draft("d_adjud_hist", workId, "ra", "RELATION", "ADJUDICATE_RELATION", null);
    MvcResult bound =
        putJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_hist",
            "ra",
            "k-hist-bind",
            store.draft("d_adjud_hist").etag(),
            "{\"note\":\"历史引用顺序回归\"}");
    assertEquals(200, bound.getResponse().getStatus(), raw(bound));

    MvcResult support =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_hist/relations",
            "ra",
            "k-hist-r1",
            store.draft("d_adjud_hist").etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p3\"}]}");
    assertEquals(200, support.getResponse().getStatus(), raw(support));
    assertEquals("R-01", json(support).path("relationId").asText());
    assertEquals("S(p1, p3)", json(support).path("expression").asText(), raw(support));

    MvcResult identical =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_hist/relations",
            "ra",
            "k-hist-r2",
            store.draft("d_adjud_hist").etag(),
            "{\"pRev\":\"" + pRev + "\",\"kind\":\"I\",\"members\":[\"p1\",\"p2\"]}");
    assertEquals(200, identical.getResponse().getStatus(), raw(identical));
    assertEquals("R-02", json(identical).path("relationId").asText());
    assertEquals("I(p1, p2)", json(identical).path("expression").asText(), raw(identical));

    // I 组成立后，新建关系引用旧成员 p1 仍被拒绝且零副作用
    var beforeOldMember = store.snapshot();
    MvcResult oldMember =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_hist/relations",
            "ra",
            "k-hist-old",
            store.draft("d_adjud_hist").etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p3\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"}]}");
    assertEquals(422, oldMember.getResponse().getStatus(), raw(oldMember));
    assertEquals(
        "INVALID_OPERAND", json(oldMember).path("error").path("code").asText(), raw(oldMember));
    assertTrue(
        json(oldMember).path("error").path("details").toString().contains("请引用同一组内显示序号最大的命题"),
        "details 应说明旧成员引用限制：" + raw(oldMember));
    assertEquals(beforeOldMember, store.snapshot(), "旧成员引用被拒不得产生任何副作用");

    // 定稿应保留先建的 S(p1,p3) 与后建的 I(p1,p2)
    String digest = relationDigest(workId, "ra");
    MvcResult finalized = finalize(workId, "k-hist-final", finalizeBody(digest));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    JsonNode body = json(finalized);
    assertEquals("FINALIZED", body.path("state").asText(), raw(finalized));
    assertEquals("R-01", body.path("rRev").asText());
    assertEquals(2, body.path("relationCount").asInt(), raw(finalized));
    assertEquals(0, body.path("warnings").size(), "历史引用与 I 组应无告警：" + raw(finalized));
    Draft finalizedDraft = store.draft("d_adjud_hist");
    assertEquals(2, finalizedDraft.relations.size());
    assertEquals("S(p1, p3)", finalizedDraft.relations.get(0).expression);
    assertEquals("I(p1, p2)", finalizedDraft.relations.get(1).expression);
  }
}
