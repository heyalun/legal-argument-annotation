package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 个人草稿提交与轮次推进（FR-F15-03/07、states.json T05/T07、BR04）：
 * 首份提交设 ADJUDICATION_DRAFT；AUTO 全部提交即推进，MANUAL（默认）由对应轮次裁定者 advance-confirm 确认推进。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformSubmissionFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    store.putActor(new Actor("u_p1", new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.putActor(new Actor("u_p2", new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.putActor(
        new Actor("u_pa", new LinkedHashSet<>(Set.of("PROPOSITION_ADJUDICATOR")), null));
    store.putActor(new Actor("u_r1", new LinkedHashSet<>(Set.of("RELATION_ANNOTATOR")), null));
    store.putActor(new Actor("u_r2", new LinkedHashSet<>(Set.of("RELATION_ANNOTATOR")), null));
    store.putActor(new Actor("u_ra", new LinkedHashSet<>(Set.of("RELATION_ADJUDICATOR")), null));
  }

  private WorkItem propositionWork(String id, String advanceMode) {
    WorkItem work = new WorkItem(id, "PENDING_ELEMENT_ANNOTATION");
    work.advanceMode = advanceMode;
    work.requiredProposition = 2;
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p1");
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p2");
    work.assigned("PROPOSITION_ADJUDICATOR").add("u_pa");
    store.putWork(work);
    store.putDraft(
        new Draft("d_p1", id, "u_p1", "PROPOSITION", "ANNOTATE_PROPOSITION"));
    store.putDraft(
        new Draft("d_p2", id, "u_p2", "PROPOSITION", "ANNOTATE_PROPOSITION"));
    return work;
  }

  private static void markGraphReviewed(Draft draft) {
    draft.graphRefreshedRevision = draft.graphRevision;
    draft.graphReviewedRevision = draft.graphRevision;
    draft.graphReviewedBy = draft.ownerId;
    draft.graphReviewedAt = "2026-12-22T00:00:00Z";
  }

  private MvcResult submit(String workId, String actor, String key, String draftId)
      throws Exception {
    Draft draft = store.draft(draftId);
    String body =
        "RELATION".equals(draft.kind)
            ? "{\"draftId\":\""
                + draftId
                + "\",\"graphRevision\":"
                + draft.graphRevision
                + ",\"noRelationConfirmed\":true}"
            : "{\"draftId\":\"" + draftId + "\"}";
    return mvc.perform(
            post("/api/v1/annotation/works/" + workId + "/submissions")
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .header("If-Match", draft.etag())
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk())
        .andReturn();
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  @Test
  void autoModeAdvancesWhenAllSubmittedAndFirstSetsAdjudicationDraft() throws Exception {
    propositionWork("w_auto", "AUTO");

    JsonNode first = json(submit("w_auto", "u_p1", "s-1", "d_p1"));
    assertEquals("PENDING_ELEMENT_ANNOTATION", first.path("state").asText());
    assertEquals(1, first.path("submitted").asInt());
    assertEquals(2, first.path("required").asInt());
    assertTrue(first.path("subFlags").toString().contains("ADJUDICATION_DRAFT"));
    String submissionId = first.path("submissionId").asText();
    assertTrue(submissionId.startsWith("sub_"));

    // 幂等重放：同键同摘要返回同一回执，不重复累计提交数、不重复写审计
    int auditsAfterFirst = store.auditEvents().size();
    long revisionsAfterFirst = store.work("w_auto").revision;
    JsonNode replay =
        json(
            mvc.perform(
                    post("/api/v1/annotation/works/w_auto/submissions")
                        .header("X-Actor-Id", "u_p1")
                        .header("Idempotency-Key", "s-1")
                        .header("If-Match", "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"draftId\":\"d_p1\"}"))
                .andExpect(status().isOk())
                .andReturn());
    assertEquals(submissionId, replay.path("submissionId").asText());
    assertEquals(1, store.work("w_auto").submittedProposition, "重放不得重复累计提交");
    assertEquals(auditsAfterFirst, store.auditEvents().size(), "重放不得重复写审计");
    assertEquals(revisionsAfterFirst, store.work("w_auto").revision, "重放不得推进修订号");

    JsonNode second = json(submit("w_auto", "u_p2", "s-2", "d_p2"));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", second.path("state").asText());
    assertEquals(2, second.path("submitted").asInt());
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals("T05")
                        && t.fromState().equals("PENDING_ELEMENT_ANNOTATION")
                        && t.toState().equals("PENDING_PROPOSITION_ADJUDICATION")),
        "AUTO 模式全部提交应自动走 T05");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(e -> e.action().equals("ALL_PROPOSITION_SUBMISSIONS_IN")),
        "推进应写入审计");
  }

  @Test
  void manualModeWaitsForAdjudicatorConfirm() throws Exception {
    propositionWork("w_manual", "MANUAL");

    json(submit("w_manual", "u_p1", "m-1", "d_p1"));
    JsonNode second = json(submit("w_manual", "u_p2", "m-2", "d_p2"));
    assertEquals(
        "PENDING_ELEMENT_ANNOTATION",
        second.path("state").asText(),
        "MANUAL 模式下全部提交后仍等待人工确认");
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work("w_manual").state);

    MvcResult confirmed =
        mvc.perform(
                post("/api/v1/annotation/works/w_manual/advance-confirm")
                    .header("X-Actor-Id", "u_pa")
                    .header("Idempotency-Key", "m-confirm")
                    .header("If-Match", store.work("w_manual").etag()))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode body = json(confirmed);
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", body.path("state").asText());
    assertEquals("ALL_PROPOSITION_SUBMISSIONS_IN", body.path("route").asText());
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals("T05")
                        && t.toState().equals("PENDING_PROPOSITION_ADJUDICATION")),
        "人工确认应写入 T05 迁移记录");
  }

  @Test
  void relationRoundManualConfirmAdvancesT07() throws Exception {
    WorkItem work = new WorkItem("w_rel", "PENDING_RELATION_ANNOTATION");
    work.activePRev = "P-03";
    work.advanceMode = "MANUAL";
    work.requiredRelation = 2;
    work.assigned("RELATION_ANNOTATOR").add("u_r1");
    work.assigned("RELATION_ANNOTATOR").add("u_r2");
    work.assigned("RELATION_ADJUDICATOR").add("u_ra");
    store.putWork(work);
    PropositionTestSupport.attach(store, work);
    Draft r1 = new Draft("d_r1", "w_rel", "u_r1", "RELATION", "ANNOTATE_RELATION");
    r1.boundPRev = "P-03";
    markGraphReviewed(r1);
    Draft r2 = new Draft("d_r2", "w_rel", "u_r2", "RELATION", "ANNOTATE_RELATION");
    r2.boundPRev = "P-03";
    markGraphReviewed(r2);
    store.putDraft(r1);
    store.putDraft(r2);

    json(submit("w_rel", "u_r1", "r-1", "d_r1"));
    JsonNode second = json(submit("w_rel", "u_r2", "r-2", "d_r2"));
    assertEquals("PENDING_RELATION_ANNOTATION", second.path("state").asText());
    assertTrue(store.work("w_rel").subFlags.contains("ADJUDICATION_DRAFT"));

    MvcResult confirmed =
        mvc.perform(
                post("/api/v1/annotation/works/w_rel/advance-confirm")
                    .header("X-Actor-Id", "u_ra")
                    .header("Idempotency-Key", "r-confirm")
                    .header("If-Match", store.work("w_rel").etag()))
            .andExpect(status().isOk())
            .andReturn();
    assertEquals("PENDING_RELATION_ADJUDICATION", json(confirmed).path("state").asText());
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals("T07")
                        && t.fromState().equals("PENDING_RELATION_ANNOTATION")
                        && t.toState().equals("PENDING_RELATION_ADJUDICATION")),
        "关系轮人工确认应写入 T07 迁移记录");
  }

  @Test
  void sameAnnotatorMultipleDraftsCountOnceAndAutoDoesNotAdvanceEarly() throws Exception {
    propositionWork("w_dedupe", "AUTO");
    store.putDraft(
        new Draft("d_p1b", "w_dedupe", "u_p1", "PROPOSITION", "ANNOTATE_PROPOSITION"));

    JsonNode first = json(submit("w_dedupe", "u_p1", "d-1", "d_p1"));
    assertEquals(1, first.path("submitted").asInt());

    // 同一标注员用另一份草稿、不同幂等键再次提交：补交保留历史但不增加人数，AUTO 不提前走 T05
    JsonNode dup = json(submit("w_dedupe", "u_p1", "d-1b", "d_p1b"));
    assertEquals("PENDING_ELEMENT_ANNOTATION", dup.path("state").asText(), "同人补交不得触发 AUTO 推进");
    assertEquals(1, dup.path("submitted").asInt(), "提交人数按有效标注员去重");
    assertEquals(
        List.of("d_p1", "d_p1b"),
        store.work("w_dedupe").propositionSubmissionDrafts,
        "补交应保留提交草稿历史");
    assertTrue(store.draft("d_p1b").submitted, "补交草稿应标记为已提交");
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.transitionId().equals("T05")),
        "不得因同人补交写入 T05");

    // 第二名有效标注员提交后才满足全部有效标注员条件，AUTO 自动推进
    JsonNode second = json(submit("w_dedupe", "u_p2", "d-2", "d_p2"));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", second.path("state").asText());
    assertEquals(2, second.path("submitted").asInt());
    assertTrue(store.transitions().stream().anyMatch(t -> t.transitionId().equals("T05")));
  }

  @Test
  void submittedDraftIsReadOnlyAndForeignDraftIsInvisible() throws Exception {
    propositionWork("w_ro", "MANUAL");
    json(submit("w_ro", "u_p1", "ro-1", "d_p1"));
    var before = store.snapshot();

    MvcResult readOnly =
        mvc.perform(
                put("/api/v1/annotation/works/w_ro/drafts/d_p1")
                    .header("X-Actor-Id", "u_p1")
                    .header("Idempotency-Key", "ro-2")
                    .header("If-Match", store.draft("d_p1").etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"content\":\"再改\"}"))
            .andReturn();
    assertEquals(409, readOnly.getResponse().getStatus(), readOnly.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("STAGE_CLOSED", json(readOnly).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "只读锁定拒绝不得产生持久化副作用");

    // 同轮另一标注员访问该草稿：与不存在同为 404 NOT_VISIBLE，不泄露存在性
    MvcResult foreign =
        mvc.perform(
                put("/api/v1/annotation/works/w_ro/drafts/d_p1")
                    .header("X-Actor-Id", "u_p2")
                    .header("Idempotency-Key", "ro-3")
                    .header("If-Match", store.draft("d_p1").etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"content\":\"越权\"}"))
            .andReturn();
    String foreignRaw = foreign.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertEquals(404, foreign.getResponse().getStatus(), foreignRaw);
    assertEquals("NOT_VISIBLE", json(foreign).path("error").path("code").asText());
    assertFalse(foreignRaw.contains("d_p1"), "错误响应不得泄露草稿存在性");
    assertEquals(before, store.snapshot(), "他人草稿访问不得产生持久化副作用");
  }

  @Test
  void staleRelationDraftBoundToOldPRevIsRejectedAndNewBaseDraftsAdvance() throws Exception {
    WorkItem work = new WorkItem("w_rebind", "PENDING_RELATION_ANNOTATION");
    work.activePRev = "P-04";
    work.advanceMode = "AUTO";
    work.requiredRelation = 2;
    work.assigned("RELATION_ANNOTATOR").add("u_r1");
    work.assigned("RELATION_ANNOTATOR").add("u_r2");
    work.assigned("RELATION_ADJUDICATOR").add("u_ra");
    work.pRevHistory.add("P-03");
    work.pRevHistory.add("P-04");
    store.putWork(work);
    PropositionTestSupport.attach(store, work);
    Draft old1 = new Draft("d_r1_old", "w_rebind", "u_r1", "RELATION", "ANNOTATE_RELATION");
    old1.boundPRev = "P-03";
    Draft old2 = new Draft("d_r2_old", "w_rebind", "u_r2", "RELATION", "ANNOTATE_RELATION");
    old2.boundPRev = "P-03";
    store.putDraft(old1);
    store.putDraft(old2);
    var before = store.snapshot();

    // ① 旧 pRev 草稿省略 basePRev 提交 → 409 BASE_CHANGED，不写入/不计数
    MvcResult omit =
        mvc.perform(
                post("/api/v1/annotation/works/w_rebind/submissions")
                    .header("X-Actor-Id", "u_r1")
                    .header("Idempotency-Key", "old-1")
                    .header("If-Match", old1.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"draftId\":\"d_r1_old\"}"))
            .andReturn();
    assertEquals(409, omit.getResponse().getStatus(), omit.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("BASE_CHANGED", json(omit).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "旧草稿省略 basePRev 被拒不得写入/计数/标记已提交");

    // ② 旧草稿在请求里改填当前基准 basePRev=P-04 → 仍 409 BASE_CHANGED（请求字段不能替代草稿绑定）
    MvcResult forged =
        mvc.perform(
                post("/api/v1/annotation/works/w_rebind/submissions")
                    .header("X-Actor-Id", "u_r1")
                    .header("Idempotency-Key", "old-2")
                    .header("If-Match", old1.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"draftId\":\"d_r1_old\",\"basePRev\":\"P-04\"}"))
            .andReturn();
    assertEquals(409, forged.getResponse().getStatus(), forged.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("BASE_CHANGED", json(forged).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "改填请求基准仍不得绕过草稿绑定");

    // ③ 旧草稿再写入（新增关系 / 保存草稿）→ 409 BASE_CHANGED，均无持久化副作用
    MvcResult addOld =
        mvc.perform(
                post("/api/v1/annotation/works/w_rebind/drafts/d_r1_old/relations")
                    .header("X-Actor-Id", "u_r1")
                    .header("Idempotency-Key", "old-3")
                    .header("If-Match", old1.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"pRev\":\"P-04\"}"))
            .andReturn();
    assertEquals(409, addOld.getResponse().getStatus(), addOld.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("BASE_CHANGED", json(addOld).path("error").path("code").asText());
    MvcResult saveOld =
        mvc.perform(
                put("/api/v1/annotation/works/w_rebind/drafts/d_r1_old")
                    .header("X-Actor-Id", "u_r1")
                    .header("Idempotency-Key", "old-4")
                    .header("If-Match", old1.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"content\":\"x\"}"))
            .andReturn();
    assertEquals(409, saveOld.getResponse().getStatus(), saveOld.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("BASE_CHANGED", json(saveOld).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "旧草稿写入被拒不得产生持久化副作用");

    // ④ 新 pRev 上新建/迁移草稿（绑定 P-04）正常提交；第二位有效标注员提交后才走 T07
    Draft new1 = new Draft("d_r1_new", "w_rebind", "u_r1", "RELATION", "ANNOTATE_RELATION");
    new1.boundPRev = "P-04";
    markGraphReviewed(new1);
    Draft new2 = new Draft("d_r2_new", "w_rebind", "u_r2", "RELATION", "ANNOTATE_RELATION");
    new2.boundPRev = "P-04";
    markGraphReviewed(new2);
    store.putDraft(new1);
    store.putDraft(new2);

    JsonNode first =
        json(
            mvc.perform(
                    post("/api/v1/annotation/works/w_rebind/submissions")
                        .header("X-Actor-Id", "u_r1")
                        .header("Idempotency-Key", "new-1")
                        .header("If-Match", new1.etag())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"draftId\":\"d_r1_new\",\"basePRev\":\"P-04\",\"graphRevision\":0,\"noRelationConfirmed\":true}"))
                .andExpect(status().isOk())
                .andReturn());
    assertEquals("PENDING_RELATION_ANNOTATION", first.path("state").asText(), "仅 1/2 不得提前推进");
    assertEquals(1, first.path("submitted").asInt());
    assertEquals(List.of("d_r1_new"), work.relationSubmissionDrafts, "本轮只含新基准提交");
    assertEquals(List.of("d_r1_new"), work.relationSubmissionHistory, "旧草稿被拒未进入提交历史");

    JsonNode second = json(submit("w_rebind", "u_r2", "new-2", "d_r2_new"));
    assertEquals("PENDING_RELATION_ADJUDICATION", second.path("state").asText(), "2/2 齐备后 AUTO 推进");
    assertEquals(2, second.path("submitted").asInt());
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t -> t.transitionId().equals("T07")
                    && t.toState().equals("PENDING_RELATION_ADJUDICATION")),
        "应写入 T07 迁移记录");
  }
}
