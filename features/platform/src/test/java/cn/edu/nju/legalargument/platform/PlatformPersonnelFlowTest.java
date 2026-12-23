package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PersonnelChange;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 人员变更与有效人员重算（platform v1.9；FR-F2-06/07/08/09、R-TASK-08/11/13、FR-F14-08、FR-F16-02、
 * BR04、设计 §3.1.1/§3.7.2、issue #2 丙 2026-12-20 复核意见 1–3）：
 *
 * <ol>
 *   <li>T01 发布持久化 taskId/docId 外键并返回；关系轮暂缺时 requiredRelation=0；
 *   <li>T01 关系轮暂缺 → 人员变更补齐 → 冻结 → AUTO/MANUAL 下第一人/零人不得提前 T07、齐备才推进；
 *   <li>人员变更规则：命题轮已开始只增不减（新增后应提交人数动态重算）、关系轮未开始可调整、
 *       兼任标记与 before/after 进入 PERSONNEL_CHANGE 强制审计、幂等重放、版本/权限顺序。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformPersonnelFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("creator", "TASK_CREATOR");
    putActor("other_creator", "TASK_CREATOR");
    putActor("p1", "PROPOSITION_ANNOTATOR");
    putActor("p2", "PROPOSITION_ANNOTATOR");
    putActor("p3", "PROPOSITION_ANNOTATOR");
    putActor("pa", "PROPOSITION_ADJUDICATOR");
    putActor("r1", "RELATION_ANNOTATOR");
    putActor("r2", "RELATION_ANNOTATOR");
    putActor("r3", "RELATION_ANNOTATOR");
    putActor("ra", "RELATION_ADJUDICATOR");
    putActor("ra2", "RELATION_ADJUDICATOR");
    putActor("bothR", "RELATION_ANNOTATOR", "RELATION_ADJUDICATOR");
    putActor("bothP", "PROPOSITION_ANNOTATOR", "PROPOSITION_ADJUDICATOR");
    putActor("bothA", "PROPOSITION_ANNOTATOR", "RELATION_ADJUDICATOR");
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
    var req = postReq(url, actor, key, etag);
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mvc.perform(req).andReturn();
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder postReq(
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

  private String taskBody(String advanceMode, String relationRoundJson) {
    return "{"
        + "\"name\":\"合同纠纷文书标注任务\","
        + "\"guideRevisionId\":\"G-01\","
        + "\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\",\"title\":\"文书一\",\"caseNo\":\"(2023)苏0106民初18909号\"}],"
        + "\"diffThreshold\":0.10,"
        + "\"cutToleranceChars\":2,"
        + "\"advanceMode\":\""
        + advanceMode
        + "\","
        + "\"rounds\":{"
        + "\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},"
        + "\"relation\":"
        + relationRoundJson
        + "}}";
  }

  /** 创建并发布任务；返回 taskId。关系轮默认暂缺。 */
  private String createAndPublish(String advanceMode, String relationRoundJson, String keyPrefix)
      throws Exception {
    MvcResult created =
        postJson(
            "/api/v1/annotation/tasks",
            "creator",
            keyPrefix + "-create",
            null,
            taskBody(advanceMode, relationRoundJson));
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
    // v1.11：发布生成的工作项绑定命题工作区（T06 真实冻结与关系校验需要）
    for (String workId : store.task(taskId).workIds) {
      PropositionTestSupport.attach(store, store.work(workId));
    }
    return taskId;
  }

  private String workIdOf(String taskId) {
    Task task = store.task(taskId);
    assertEquals(1, task.workIds.size());
    return task.workIds.get(0);
  }

  private void draft(String draftId, String workId, String owner, String kind, String pRev) {
    Draft d =
        new Draft(
            draftId,
            workId,
            owner,
            kind,
            kind.equals("PROPOSITION") ? "ANNOTATE_PROPOSITION" : "ANNOTATE_RELATION");
    d.content = "seed";
    if (pRev != null) {
      d.boundPRev = pRev;
    }
    if ("RELATION".equals(kind)) {
      PropositionTestSupport.markGraphReviewed(d);
    }
    store.putDraft(d);
  }

  private MvcResult submit(String workId, String actor, String key, String draftId)
      throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        store.draft(draftId).etag(),
        PropositionTestSupport.submissionBody(store.draft(draftId)));
  }

  /** 发布后推进到待要素标注（切割校验通过），并为两轮准备草稿提交路径。 */
  private void toElementAnnotation(String workId) throws Exception {
    WorkItem w = store.work(workId);
    w.state = "CUT_VERIFYING";
    MvcResult passed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            "cut-" + workId,
            w.etag(),
            "{}");
    assertEquals(200, passed.getResponse().getStatus(), raw(passed));
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work(workId).state);
  }

  /** 命题轮 p1/p2 提交（并视推进方式人工确认）→ 待命题裁定。 */
  private void toPropositionAdjudication(String workId, boolean auto) throws Exception {
    toElementAnnotation(workId);
    draft("d_prop_" + workId + "_p1", workId, "p1", "PROPOSITION", null);
    draft("d_prop_" + workId + "_p2", workId, "p2", "PROPOSITION", null);
    assertEquals(
        200, submit(workId, "p1", "sub-p1-" + workId, "d_prop_" + workId + "_p1").getResponse().getStatus());
    MvcResult second = submit(workId, "p2", "sub-p2-" + workId, "d_prop_" + workId + "_p2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    if (!auto) {
      WorkItem w = store.work(workId);
      assertEquals("PENDING_ELEMENT_ANNOTATION", w.state);
      MvcResult confirmed =
          postJson(
              "/api/v1/annotation/works/" + workId + "/advance-confirm",
              "pa",
              "confirm-prop-" + workId,
              w.etag(),
              "{}");
      assertEquals(200, confirmed.getResponse().getStatus(), raw(confirmed));
    }
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
  }

  private MvcResult fillRelationStaff(
      String workId, String actor, String key, String annotatorsJson, String adjudicator,
      boolean ack, String reason) throws Exception {
    String body =
        "{\"round\":\"RELATION\",\"annotatorIds\":"
            + annotatorsJson
            + ",\"adjudicatorId\":"
            + (adjudicator == null ? "null" : "\"" + adjudicator + "\"")
            + ",\"coAssignmentAcknowledged\":"
            + ack
            + ",\"reason\":\""
            + reason
            + "\"}";
    return postJson(
        "/api/v1/annotation/works/" + workId + "/assignments",
        actor,
        key,
        store.work(workId).etag(),
        body);
  }

  private MvcResult freeze(String workId, String actor, String key) throws Exception {
    // v1.12：冻结必须携带客户端经 GET /works/{w} 读取的当前 submissionDigest（FZ-10），
    // 且默认种子命题集无 IS，须显式 noIssueAcknowledged=true（FZ-12）
    MvcResult view =
        mvc.perform(get("/api/v1/annotation/works/" + workId).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, view.getResponse().getStatus(), raw(view));
    String digest = json(view).path("submissionDigest").asText();
    return postJson(
        "/api/v1/annotation/works/" + workId + "/freeze",
        actor,
        key,
        store.work(workId).etag(),
        "{\"confirm\":true,\"submissionDigest\":\""
            + digest
            + "\",\"noIssueAcknowledged\":true}");
  }

  // ---------- 测试 ----------

  @Test
  void publishPersistsTaskAndDocIdsAndWorkViewExposesThem() throws Exception {
    String taskId = createAndPublish("MANUAL", "{\"annotatorIds\":[]}", "k-ids");
    String workId = workIdOf(taskId);
    WorkItem work = store.work(workId);
    assertEquals(taskId, work.taskId, "T01 应持久化 taskId 外键");
    assertEquals("doc_001", work.docId, "T01 应持久化 docId 外键");
    assertEquals("D-01", work.dRev);
    assertEquals("G-01", work.gRev);
    assertEquals(2, work.requiredProposition, "命题轮有效标注员 2 人");
    assertEquals(0, work.requiredRelation, "关系轮暂缺时 requiredRelation 为 0");
    assertTrue(work.relationStaffRequired);

    MvcResult view = mvc.perform(get("/api/v1/annotation/works/" + workId).header("X-Actor-Id", "p1")).andReturn();
    assertEquals(200, view.getResponse().getStatus(), raw(view));
    JsonNode v = json(view);
    assertEquals(taskId, v.path("taskId").asText());
    assertEquals("doc_001", v.path("docId").asText());
    assertEquals(2, v.path("requiredProposition").asInt());
    assertEquals(0, v.path("requiredRelation").asInt());
    assertEquals(0, v.path("submittedRelation").asInt());

    MvcResult taskView =
        mvc.perform(get("/api/v1/annotation/tasks/" + taskId).header("X-Actor-Id", "creator"))
            .andReturn();
    JsonNode tv = json(taskView);
    assertEquals(taskId, tv.path("works").get(0).path("taskId").asText());
    assertEquals("doc_001", tv.path("works").get(0).path("docId").asText());

    // 有效人员校验：u_pa 只持裁定者角色，配置为命题标注员被拒 422 VALIDATION_FAILED（一次列出）
    MvcResult badStaff =
        postJson(
            "/api/v1/annotation/tasks",
            "creator",
            "k-bad-staff",
            null,
            "{\"name\":\"无效人员\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"p1\",\"pa\"]}}}");
    assertEquals(422, badStaff.getResponse().getStatus(), raw(badStaff));
    assertEquals("VALIDATION_FAILED", json(badStaff).path("error").path("code").asText());
    assertTrue(raw(badStaff).contains("pa") && raw(badStaff).contains("PROPOSITION_ANNOTATOR"));
    assertEquals(1, store.tasks().size(), "无效人员不得创建任务");
  }

  @Test
  void autoModeAfterFillFreezeFirstSubmitDoesNotAdvanceSecondDoes() throws Exception {
    String taskId = createAndPublish("AUTO", "{\"annotatorIds\":[]}", "k-auto");
    String workId = workIdOf(taskId);
    toPropositionAdjudication(workId, true);

    // 未补齐关系轮人员：冻结被拒 409 STAGE_CLOSED（不是 0/0 放行）
    MvcResult denied = freeze(workId, "pa", "fz-before-fill");
    assertEquals(409, denied.getResponse().getStatus(), raw(denied));
    assertEquals("STAGE_CLOSED", json(denied).path("error").path("code").asText());
    assertTrue(raw(denied).contains("关系轮人员已补齐"));
    assertNull(store.work(workId).activePRev, "被拒冻结不得生成 pRev");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    // 人员变更补齐：关系轮 2 标注员 + 1 裁定者
    MvcResult filled = fillRelationStaff(workId, "creator", "fill-rel-1", "[\"r1\",\"r2\"]", "ra", false, "补齐关系轮");
    assertEquals(200, filled.getResponse().getStatus(), raw(filled));
    JsonNode fillBody = json(filled);
    assertEquals(2, fillBody.path("requiredRelation").asInt());
    assertEquals(0, fillBody.path("submittedRelation").asInt());
    assertFalse(fillBody.path("changeId").asText().isBlank());
    WorkItem work = store.work(workId);
    assertEquals(2, work.requiredRelation, "补齐后应提交人数须重算为 2");
    assertEquals(1, work.personnelChanges.size());
    PersonnelChange change = work.personnelChanges.get(0);
    assertEquals(taskId, change.taskId);
    assertEquals(workId, change.workId);
    assertEquals("RELATION", change.round);
    assertEquals(List.of(), change.beforeAnnotators);
    assertEquals(List.of("r1", "r2"), change.afterAnnotators);
    assertNull(change.beforeAdjudicator);
    assertEquals("ra", change.afterAdjudicator);
    assertFalse(change.coAssignmentAcknowledged);
    AuditEvent audit =
        store.auditEvents().stream()
            .filter(e -> e.action().equals("PERSONNEL_CHANGE") && e.objectId().equals(workId))
            .findFirst()
            .orElseThrow();
    assertEquals("PERSONNEL_CHANGE", audit.category());
    assertNotNull(audit.before());
    assertNotNull(audit.after());
    assertTrue(audit.detail().contains("r1") && audit.detail().contains("ra"));

    // 冻结成功：pRev 生成，requiredRelation 仍为 2，关系提交计数清零
    MvcResult frozen = freeze(workId, "pa", "fz-after-fill");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    assertEquals(2, store.work(workId).requiredRelation, "冻结不得把补齐后的 requiredRelation 归零");
    assertEquals(0, store.work(workId).submittedRelation);

    // AUTO：第一人提交 1/2 不推进 T07
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", pRev);
    MvcResult first = submit(workId, "r1", "sub-r1-" + workId, "d_rel_" + workId + "_r1");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    assertEquals("PENDING_RELATION_ANNOTATION", json(first).path("state").asText(), "1/2 不得推进 T07");
    assertEquals(1, json(first).path("submitted").asInt());
    assertEquals(2, json(first).path("required").asInt());
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.transitionId().equals("T07")),
        "第一人提交不得写入 T07");

    // 第二人提交 2/2 → AUTO 推进 T07
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", pRev);
    MvcResult second = submit(workId, "r2", "sub-r2-" + workId, "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ADJUDICATION", json(second).path("state").asText());
    assertEquals(2, json(second).path("submitted").asInt());
    assertTrue(
        store.transitions().stream()
            .anyMatch(t -> t.transitionId().equals("T07") && t.toState().equals("PENDING_RELATION_ADJUDICATION")),
        "齐备后 AUTO 应写 T07");
  }

  @Test
  void manualModeZeroSubmitCannotConfirmAndPartialCannotAdvance() throws Exception {
    String taskId = createAndPublish("MANUAL", "{\"annotatorIds\":[]}", "k-man");
    String workId = workIdOf(taskId);
    toPropositionAdjudication(workId, false);

    // 关系轮未开始（待命题裁定、未冻结）允许暂缺与不足 2 人；冻结前须补齐
    MvcResult partial = fillRelationStaff(workId, "creator", "fill-rel-partial", "[\"r1\"]", "ra", false, "先配 1 人");
    assertEquals(200, partial.getResponse().getStatus(), raw(partial));
    assertEquals(1, store.work(workId).requiredRelation);
    MvcResult deniedFreeze = freeze(workId, "pa", "fz-partial");
    assertEquals(409, deniedFreeze.getResponse().getStatus(), raw(deniedFreeze));
    assertTrue(raw(deniedFreeze).contains("关系轮人员已补齐"));

    MvcResult filled = fillRelationStaff(workId, "creator", "fill-rel-full", "[\"r1\",\"r2\"]", "ra", false, "补齐 2 人");
    assertEquals(200, filled.getResponse().getStatus(), raw(filled));
    assertEquals(2, store.work(workId).requiredRelation);
    MvcResult frozen = freeze(workId, "pa", "fz-man");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;

    // MANUAL 零人提交时裁定者确认 → 409（不能 0/2 或 0/0 提前进待关系裁定）
    MvcResult zeroConfirm =
        postJson(
            "/api/v1/annotation/works/" + workId + "/advance-confirm",
            "ra",
            "cf-zero",
            store.work(workId).etag(),
            "{}");
    assertEquals(409, zeroConfirm.getResponse().getStatus(), raw(zeroConfirm));
    assertEquals("STAGE_CLOSED", json(zeroConfirm).path("error").path("code").asText());
    assertTrue(raw(zeroConfirm).contains("0/2"));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);

    // 第一人提交 → 1/2，人工确认仍 409
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", pRev);
    assertEquals(
        200, submit(workId, "r1", "sub-r1-" + workId, "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult partialConfirm =
        postJson(
            "/api/v1/annotation/works/" + workId + "/advance-confirm",
            "ra",
            "cf-partial",
            store.work(workId).etag(),
            "{}");
    assertEquals(409, partialConfirm.getResponse().getStatus(), raw(partialConfirm));
    assertTrue(raw(partialConfirm).contains("1/2"));

    // 第二人提交（MANUAL 不自动推进）→ 裁定者确认后推进 T07
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", pRev);
    MvcResult second = submit(workId, "r2", "sub-r2-" + workId, "d_rel_" + workId + "_r2");
    assertEquals(200, second.getResponse().getStatus(), raw(second));
    assertEquals("PENDING_RELATION_ANNOTATION", json(second).path("state").asText());
    MvcResult confirmed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/advance-confirm",
            "ra",
            "cf-full",
            store.work(workId).etag(),
            "{}");
    assertEquals(200, confirmed.getResponse().getStatus(), raw(confirmed));
    assertEquals("PENDING_RELATION_ADJUDICATION", json(confirmed).path("state").asText());
  }

  @Test
  void personnelChangeRecomputesPropositionCountsAuditAndIdempotency() throws Exception {
    String taskId = createAndPublish("MANUAL", "{\"annotatorIds\":[]}", "k-prop");
    String workId = workIdOf(taskId);
    toElementAnnotation(workId);

    // p1 提交 1/2
    draft("d_prop_" + workId + "_p1", workId, "p1", "PROPOSITION", null);
    MvcResult first = submit(workId, "p1", "sub-p1-" + workId, "d_prop_" + workId + "_p1");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    assertEquals(1, json(first).path("submitted").asInt());

    // 命题轮已开始：增加第 3 名标注员允许，应提交人数 2→3（已提交 1 人仍计入）
    String addP3Body =
        "{\"round\":\"PROPOSITION\",\"annotatorIds\":[\"p1\",\"p2\",\"p3\"],\"adjudicatorId\":\"pa\",\"coAssignmentAcknowledged\":false,\"reason\":\"增加第三名标注员\"}";
    MvcResult added =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "pc-add-p3",
            store.work(workId).etag(),
            addP3Body);
    assertEquals(200, added.getResponse().getStatus(), raw(added));
    JsonNode addedBody = json(added);
    assertEquals(3, addedBody.path("requiredProposition").asInt());
    assertEquals(1, addedBody.path("submittedProposition").asInt());
    assertEquals("PENDING_ELEMENT_ANNOTATION", addedBody.path("state").asText());
    assertEquals(3, store.work(workId).requiredProposition);

    // 幂等重放：同键同摘要返回同一 changeId / 回执，不重复追加人员变更或审计
    int changesBefore = store.work(workId).personnelChanges.size();
    int auditsBefore = store.auditEvents().size();
    MvcResult replay =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "pc-add-p3",
            store.work(workId).etag(),
            addP3Body);
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(addedBody.path("changeId").asText(), json(replay).path("changeId").asText());
    assertEquals(changesBefore, store.work(workId).personnelChanges.size());
    assertEquals(auditsBefore, store.auditEvents().size());

    // 过期 ETag → 412；缺 If-Match → 428；非法 round → 422 INVALID_OPERAND；兼任未确认 → 422 VALIDATION_FAILED
    MvcResult stale =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "pc-stale",
            "\"99\"",
            "{\"round\":\"RELATION\",\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}");
    assertEquals(412, stale.getResponse().getStatus(), raw(stale));
    assertEquals("REV_CONFLICT", json(stale).path("error").path("code").asText());

    MvcResult noEtag =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "pc-no-etag",
            null,
            "{\"round\":\"RELATION\",\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}");
    assertEquals(428, noEtag.getResponse().getStatus(), raw(noEtag));

    MvcResult badRound =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "pc-bad-round",
            store.work(workId).etag(),
            "{\"round\":\"OTHER\",\"annotatorIds\":[\"r1\"]}");
    assertEquals(422, badRound.getResponse().getStatus(), raw(badRound));
    assertEquals("INVALID_OPERAND", json(badRound).path("error").path("code").asText());

    // 关系轮未开始（待要素标注，命题轮已开始但关系轮未开始）可整份调整；兼任需显式确认
    MvcResult coUnack =
        fillRelationStaff(workId, "creator", "pc-co-unack", "[\"bothR\",\"r2\"]", "bothR", false, "兼任未确认");
    assertEquals(422, coUnack.getResponse().getStatus(), raw(coUnack));
    assertEquals("VALIDATION_FAILED", json(coUnack).path("error").path("code").asText());
    assertTrue(raw(coUnack).contains("兼任"));

    MvcResult coAck =
        fillRelationStaff(workId, "creator", "pc-co-ack", "[\"bothR\",\"r2\"]", "bothR", true, "兼任已确认");
    assertEquals(200, coAck.getResponse().getStatus(), raw(coAck));
    assertEquals("bothR", json(coAck).path("adjudicatorId").asText());
    assertTrue(json(coAck).path("coAssignmentAcknowledged").asBoolean());
    PersonnelChange coChange =
        store.work(workId).personnelChanges.get(store.work(workId).personnelChanges.size() - 1);
    assertTrue(coChange.coAssignmentAcknowledged, "兼任标记须随人员变更记录保存");
    AuditEvent coAudit =
        store.auditEvents().stream()
            .filter(e -> e.action().equals("PERSONNEL_CHANGE"))
            .reduce((a, b) -> b)
            .orElseThrow();
    assertEquals("PERSONNEL_CHANGE", coAudit.category());
    assertTrue(coAudit.detail().contains("兼任标记=false → true"));
    assertTrue(String.valueOf(coAudit.before()).contains("coAssignmentAcknowledged=false"));
    assertTrue(String.valueOf(coAudit.after()).contains("coAssignmentAcknowledged=true"));

    // 命题轮 p2/p3 提交：2/3 不推进，3/3 齐备；MANUAL 由 pa 确认推进
    draft("d_prop_" + workId + "_p2", workId, "p2", "PROPOSITION", null);
    MvcResult p2 = submit(workId, "p2", "sub-p2-" + workId, "d_prop_" + workId + "_p2");
    assertEquals(200, p2.getResponse().getStatus(), raw(p2));
    assertEquals(2, json(p2).path("submitted").asInt());
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(p2).path("state").asText());
    draft("d_prop_" + workId + "_p3", workId, "p3", "PROPOSITION", null);
    MvcResult p3 = submit(workId, "p3", "sub-p3-" + workId, "d_prop_" + workId + "_p3");
    assertEquals(200, p3.getResponse().getStatus(), raw(p3));
    assertEquals(3, json(p3).path("required").asInt());
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(p3).path("state").asText());
    MvcResult confirm =
        postJson(
            "/api/v1/annotation/works/" + workId + "/advance-confirm",
            "pa",
            "confirm-prop3",
            store.work(workId).etag(),
            "{}");
    assertEquals(200, confirm.getResponse().getStatus(), raw(confirm));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);

    // 任务视图仍为原配置摘要；人员变更单独保存在工作项（不改阶段一配置锁）
    Task task = store.task(taskId);
    assertEquals("PUBLISHED", task.status);
    assertTrue(task.configLocked);
  }

  @Test
  void relationRoundStartedOnlyAddsAnnotatorsAndAdjudicatorReplacementIsAudited() throws Exception {
    String taskId = createAndPublish("AUTO", "{\"annotatorIds\":[]}", "k-rel-staff");
    String workId = workIdOf(taskId);
    toPropositionAdjudication(workId, true);

    MvcResult filled = fillRelationStaff(workId, "creator", "fill-1", "[\"r1\",\"r2\"]", "ra", false, "补齐");
    assertEquals(200, filled.getResponse().getStatus(), raw(filled));
    MvcResult frozen = freeze(workId, "pa", "fz-1");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;

    // 已开始（待关系标注，activePRev 非空）：移除已分配关系标注员 → 409 STAGE_CLOSED，无写入
    var before = store.snapshot();
    MvcResult removeAttempt =
        fillRelationStaff(workId, "creator", "rm-rel", "[\"r1\"]", "ra", false, "试图移除 r2");
    assertEquals(409, removeAttempt.getResponse().getStatus(), raw(removeAttempt));
    assertEquals("STAGE_CLOSED", json(removeAttempt).path("error").path("code").asText());
    assertTrue(raw(removeAttempt).contains("只可增不可减"));
    assertTrue(raw(removeAttempt).contains("当前状态"));
    assertEquals(before, store.snapshot(), "被拒变更不得产生持久化副作用");

    // 增加第 3 名关系标注员允许：应提交人数 2→3（此前 0 提交）
    MvcResult addThird = fillRelationStaff(workId, "creator", "add-r3", "[\"r1\",\"r2\",\"r3\"]", "ra", false, "增加第三人");
    assertEquals(200, addThird.getResponse().getStatus(), raw(addThird));
    assertEquals(3, json(addThird).path("requiredRelation").asInt());
    assertEquals(0, json(addThird).path("submittedRelation").asInt());
    assertEquals(3, store.work(workId).requiredRelation);

    // 替换裁定者（单裁定者语义整份替换）：旧裁定者失去本轮权限，新裁定者 ra2 可确认推进
    MvcResult replaceAdj = fillRelationStaff(workId, "creator", "swap-ra", "[\"r1\",\"r2\",\"r3\"]", "ra2", false, "更换裁定者");
    assertEquals(200, replaceAdj.getResponse().getStatus(), raw(replaceAdj));
    assertEquals("ra2", json(replaceAdj).path("adjudicatorId").asText());
    assertEquals(List.of("ra2"), new java.util.ArrayList<>(store.work(workId).assigned("RELATION_ADJUDICATOR")));

    // 旧裁定者 ra 已非本轮有效裁定者（失去分配即不可见）→ 404 NOT_VISIBLE，不泄露存在性
    MvcResult oldAdj =
        postJson(
            "/api/v1/annotation/works/" + workId + "/advance-confirm",
            "ra",
            "old-adj-confirm",
            store.work(workId).etag(),
            "{}");
    assertEquals(404, oldAdj.getResponse().getStatus(), raw(oldAdj));
    assertEquals("NOT_VISIBLE", json(oldAdj).path("error").path("code").asText());

    // 3 人提交：1/3、2/3 不推进，3/3 齐备 AUTO 推进 T07
    for (int i = 1; i <= 3; i++) {
      String r = "r" + i;
      draft("d_rel_" + workId + "_" + r, workId, r, "RELATION", pRev);
      MvcResult sub = submit(workId, r, "sub-" + r + "-" + workId, "d_rel_" + workId + "_" + r);
      assertEquals(200, sub.getResponse().getStatus(), raw(sub));
      if (i < 3) {
        assertEquals("PENDING_RELATION_ANNOTATION", json(sub).path("state").asText(), i + "/3 不得提前推进");
      } else {
        assertEquals("PENDING_RELATION_ADJUDICATION", json(sub).path("state").asText(), "3/3 才推进 T07");
      }
    }
    assertEquals(3, store.work(workId).personnelChanges.size(), "三次成功人员变更各留一条记录");
  }

  /** v1.10 辅助：按文书数量创建并发布任务。 */
  private String createAndPublishDocs(
      int docCount, String advanceMode, String relationRoundJson, String keyPrefix)
      throws Exception {
    StringBuilder docs = new StringBuilder();
    for (int i = 1; i <= docCount; i++) {
      if (i > 1) {
        docs.append(',');
      }
      docs.append(
          "{\"docId\":\"doc_00"
              + i
              + "\",\"dRev\":\"D-0"
              + i
              + "\",\"title\":\"文书"
              + i
              + "\",\"caseNo\":\"案号"
              + i
              + "\"}");
    }
    String body =
        "{\"name\":\"多文书任务\",\"guideRevisionId\":\"G-01\",\"documents\":["
            + docs
            + "],\"diffThreshold\":0.10,\"cutToleranceChars\":2,\"advanceMode\":\""
            + advanceMode
            + "\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},\"relation\":"
            + relationRoundJson
            + "}}";
    return createAndPublishCustom(body, keyPrefix);
  }

  private String createAndPublishCustom(String body, String keyPrefix) throws Exception {
    MvcResult created =
        postJson("/api/v1/annotation/tasks", "creator", keyPrefix + "-create", null, body);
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
    // v1.11：发布生成的工作项绑定命题工作区（T06 真实冻结与关系校验需要）
    for (String workId : store.task(taskId).workIds) {
      PropositionTestSupport.attach(store, store.work(workId));
    }
    return taskId;
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private int getStatus(String url, String actor) throws Exception {
    return mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn().getResponse().getStatus();
  }

  /** v1.10（丙复核意见 1）：发布后任务可见性与明细按当前有效工作项分配派生，rounds 保留快照。 */
  @Test
  void taskVisibilityFollowsCurrentWorkAssignmentsSingleAndMultiCase() throws Exception {
    String taskId =
        createAndPublish(
            "MANUAL",
            "{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}",
            "k-vis-single");
    String workId = workIdOf(taskId);
    MvcResult changed =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "k-vis-single-chg",
            store.work(workId).etag(),
            "{\"round\":\"RELATION\",\"annotatorIds\":[\"r1\",\"r2\",\"r3\"],\"adjudicatorId\":\"ra2\",\"coAssignmentAcknowledged\":false,\"reason\":\"更换裁定者\"}");
    assertEquals(200, changed.getResponse().getStatus(), raw(changed));

    // 单案：新裁定者可见工作项与任务；旧裁定者失去分配即 404
    assertEquals(200, getStatus("/api/v1/annotation/works/" + workId, "ra2"));
    assertEquals(404, getStatus("/api/v1/annotation/works/" + workId, "ra"));
    JsonNode byNew = getJson("/api/v1/annotation/tasks/" + taskId, "ra2");
    assertEquals(1, byNew.path("works").size());
    assertEquals("ra2", byNew.path("works").get(0).path("currentAssignments").path("relation").path("adjudicatorId").asText());
    assertEquals(3, byNew.path("works").get(0).path("currentAssignments").path("relation").path("annotatorIds").size());
    assertEquals("ra", byNew.path("rounds").path("relation").path("adjudicatorId").asText(), "rounds 应保留发布配置快照");
    assertEquals(404, getStatus("/api/v1/annotation/tasks/" + taskId, "ra"));
    JsonNode err =
        mapper.readTree(
            mvc.perform(get("/api/v1/annotation/tasks/" + taskId).header("X-Actor-Id", "ra"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    assertEquals("NOT_VISIBLE", err.path("error").path("code").asText());

    // 多案：只换一案裁定者；旧裁定者因仍持另一案分配可读任务，但只能看到那一案明细
    String multiTaskId =
        createAndPublishDocs(
            2,
            "MANUAL",
            "{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}",
            "k-vis-multi");
    List<String> workIds = store.task(multiTaskId).workIds;
    assertEquals(2, workIds.size());
    MvcResult changedOne =
        postJson(
            "/api/v1/annotation/works/" + workIds.get(0) + "/assignments",
            "creator",
            "k-vis-multi-chg",
            store.work(workIds.get(0)).etag(),
            "{\"round\":\"RELATION\",\"annotatorIds\":[\"r1\",\"r2\",\"r3\"],\"adjudicatorId\":\"ra2\",\"coAssignmentAcknowledged\":false}");
    assertEquals(200, changedOne.getResponse().getStatus(), raw(changedOne));

    JsonNode oldView = getJson("/api/v1/annotation/tasks/" + multiTaskId, "ra");
    assertEquals(1, oldView.path("works").size(), "旧裁定者仅应看到未变更的 doc_002");
    assertEquals("doc_002", oldView.path("works").get(0).path("docId").asText());
    assertEquals(
        "ra",
        oldView.path("works").get(0).path("currentAssignments").path("relation").path("adjudicatorId").asText());
    JsonNode newView = getJson("/api/v1/annotation/tasks/" + multiTaskId, "ra2");
    assertEquals(1, newView.path("works").size(), "新裁定者仅应看到被分配的 doc_001");
    assertEquals("doc_001", newView.path("works").get(0).path("docId").asText());
    assertEquals(
        "ra2",
        newView.path("works").get(0).path("currentAssignments").path("relation").path("adjudicatorId").asText());
    JsonNode creatorView = getJson("/api/v1/annotation/tasks/" + multiTaskId, "creator");
    assertEquals(2, creatorView.path("works").size());
    assertEquals(
        "ra2",
        creatorView.path("works").get(0).path("currentAssignments").path("relation").path("adjudicatorId").asText());
    assertEquals(
        "ra",
        creatorView.path("works").get(1).path("currentAssignments").path("relation").path("adjudicatorId").asText());
    assertEquals(
        "ra", creatorView.path("rounds").path("relation").path("adjudicatorId").asText(), "任务初始配置快照保持不变");

    assertEquals(200, getStatus("/api/v1/annotation/works/" + workIds.get(1), "ra"));
    assertEquals(404, getStatus("/api/v1/annotation/works/" + workIds.get(0), "ra"));
    assertEquals(200, getStatus("/api/v1/annotation/works/" + workIds.get(0), "ra2"));
    assertEquals(404, getStatus("/api/v1/annotation/works/" + workIds.get(1), "ra2"));
  }

  /** v1.10（丙复核意见 2）：进入裁定阶段后追加人员并补交，不写 T05/T07 自环迁移，置待重新审核。 */
  @Test
  void resubmissionAfterAdjudicationDoesNotWriteSelfLoopTransition() throws Exception {
    String taskId =
        createAndPublish(
            "AUTO",
            "{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}",
            "k-loop");
    String workId = workIdOf(taskId);
    toPropositionAdjudication(workId, true);
    assertEquals(1, t05Count(), "首次推进应写一条 T05");

    // 待命题裁定阶段追加第三名命题标注员：2/3，冻结被拒，置 PENDING_RECHECK
    MvcResult addedP3 =
        postJson(
            "/api/v1/annotation/works/" + workId + "/assignments",
            "creator",
            "loop-add-p3",
            store.work(workId).etag(),
            "{\"round\":\"PROPOSITION\",\"annotatorIds\":[\"p1\",\"p2\",\"p3\"],\"adjudicatorId\":\"pa\",\"coAssignmentAcknowledged\":false}");
    assertEquals(200, addedP3.getResponse().getStatus(), raw(addedP3));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", json(addedP3).path("state").asText());
    assertEquals(3, json(addedP3).path("requiredProposition").asInt());
    assertEquals(2, json(addedP3).path("submittedProposition").asInt());
    assertTrue(store.work(workId).subFlags.contains("PENDING_RECHECK"));
    MvcResult blockedFreeze = freeze(workId, "pa", "loop-freeze-1");
    assertEquals(409, blockedFreeze.getResponse().getStatus(), raw(blockedFreeze));

    // 第三人补交：集合/计数更新、主状态保持待命题裁定，不产生第二条 T05 或自环
    draft("d_prop_" + workId + "_p3", workId, "p3", "PROPOSITION", null);
    MvcResult p3sub = submit(workId, "p3", "loop-sub-p3", "d_prop_" + workId + "_p3");
    assertEquals(200, p3sub.getResponse().getStatus(), raw(p3sub));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", json(p3sub).path("state").asText());
    assertEquals(3, json(p3sub).path("submitted").asInt());
    assertEquals(1, t05Count(), "裁定阶段补交不得再写 T05");
    assertTrue(store.work(workId).subFlags.contains("PENDING_RECHECK"));
    assertNoSelfLoop();

    MvcResult frozen = freeze(workId, "pa", "loop-freeze-2");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);

    // 关系轮 AUTO 两人提交进入待关系裁定
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", pRev);
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", pRev);
    assertEquals(200, submit(workId, "r1", "loop-sub-r1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult r2sub = submit(workId, "r2", "loop-sub-r2", "d_rel_" + workId + "_r2");
    assertEquals("PENDING_RELATION_ADJUDICATION", json(r2sub).path("state").asText());
    assertEquals(1, transitionsOf("T07").stream().filter(t -> t.fromState() != null).count());

    // 待关系裁定阶段追加第三人：2/3，定稿 409，置 PENDING_RECHECK
    MvcResult addedR3 =
        fillRelationStaff(workId, "creator", "loop-add-r3", "[\"r1\",\"r2\",\"r3\"]", "ra", false, "补第三人");
    assertEquals(200, addedR3.getResponse().getStatus(), raw(addedR3));
    assertEquals("PENDING_RELATION_ADJUDICATION", json(addedR3).path("state").asText());
    assertEquals(3, json(addedR3).path("requiredRelation").asInt());
    assertEquals(2, json(addedR3).path("submittedRelation").asInt());
    assertTrue(store.work(workId).subFlags.contains("PENDING_RECHECK"));
    MvcResult blockedFinalize =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "loop-finalize-1",
            store.work(workId).etag(),
            "{}");
    assertEquals(409, blockedFinalize.getResponse().getStatus(), raw(blockedFinalize));

    draft("d_rel_" + workId + "_r3", workId, "r3", "RELATION", pRev);
    MvcResult r3sub = submit(workId, "r3", "loop-sub-r3", "d_rel_" + workId + "_r3");
    assertEquals(200, r3sub.getResponse().getStatus(), raw(r3sub));
    assertEquals("PENDING_RELATION_ADJUDICATION", json(r3sub).path("state").asText());
    assertEquals(3, json(r3sub).path("submitted").asInt());
    assertEquals(1, transitionsOf("T07").stream().filter(t -> t.fromState() != null).count(), "不得再写 T07");
    assertNoSelfLoop();

    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "loop-finalize-2",
            store.work(workId).etag(),
            finalizeBody(workId, "ra"));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);
    assertTrue(
        store.work(workId).subFlags.isEmpty(),
        "v1.13：FINALIZED 应清除 ADJUDICATION_DRAFT / PENDING_RECHECK：" + store.work(workId).subFlags);
  }

  /** v1.17：定稿请求体——显式 confirm=true 与 GET /works/{w} 的 relationSubmissionDigest。 */
  private String finalizeBody(String workId, String actor) throws Exception {
    JsonNode view = getJson("/api/v1/annotation/works/" + workId, actor);
    return "{\"confirm\":true,\"submissionDigest\":\""
        + view.path("relationSubmissionDigest").asText()
        + "\"}";
  }

  private long t05Count() {
    return transitionsOf("T05").stream().filter(t -> t.fromState() != null).count();
  }

  private List<cn.edu.nju.legalargument.platform.kernel.TransitionRecord> transitionsOf(String id) {
    return store.transitions().stream().filter(t -> t.transitionId().equals(id)).toList();
  }

  private void assertNoSelfLoop() {
    assertTrue(
        store.transitions().stream()
            .noneMatch(t -> t.fromState() != null && t.fromState().equals(t.toState())),
        "状态迁移不得自环：" + store.transitions());
  }

  /** v1.10（丙复核意见 3）：被拒写命令零副作用；PERSONNEL_CHANGE 审计 before 含真实兼任标记。 */
  @Test
  void rejectedWriteDoesNotMutateSnapshotAndAuditRecordsRealBeforeAck() throws Exception {
    // 越权定稿 403：bothA 仅为命题标注员，虽持 RELATION_ADJUDICATOR 角色但未分配 → 拒绝且快照不变
    String taskId =
        createAndPublishCustom(
            "{\"name\":\"越权\",\"guideRevisionId\":\"G-01\",\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\"}],\"advanceMode\":\"MANUAL\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"p1\",\"bothA\"],\"adjudicatorId\":\"pa\"},\"relation\":{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}}}",
            "k-nowrite");
    String workId = workIdOf(taskId);
    var before = store.snapshot();
    MvcResult denied =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "bothA",
            "k-nowrite-finalize",
            store.work(workId).etag(),
            "{}");
    assertEquals(403, denied.getResponse().getStatus(), raw(denied));
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "被拒写命令不得创建空分配集合等副作用");

    // 兼任确认 before 值：发布配置 true → 人员变更 false，审计 before/after 均为真实值
    String coTaskId =
        createAndPublishCustom(
            "{\"name\":\"兼任\",\"guideRevisionId\":\"G-01\",\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\"}],\"advanceMode\":\"MANUAL\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"p1\",\"bothP\"],\"adjudicatorId\":\"bothP\",\"coAssignmentAcknowledged\":true},\"relation\":{\"annotatorIds\":[]}}}",
            "k-ack");
    String coWorkId = workIdOf(coTaskId);
    assertTrue(store.work(coWorkId).roundCoAssignmentAck.get("PROPOSITION"));
    MvcResult changedAck =
        postJson(
            "/api/v1/annotation/works/" + coWorkId + "/assignments",
            "creator",
            "k-ack-chg",
            store.work(coWorkId).etag(),
            "{\"round\":\"PROPOSITION\",\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\",\"coAssignmentAcknowledged\":false,\"reason\":\"解除兼任\"}");
    assertEquals(200, changedAck.getResponse().getStatus(), raw(changedAck));
    assertFalse(store.work(coWorkId).roundCoAssignmentAck.get("PROPOSITION"));
    PersonnelChange change =
        store.work(coWorkId).personnelChanges.get(store.work(coWorkId).personnelChanges.size() - 1);
    assertTrue(change.beforeCoAssignmentAcknowledged, "变更前兼任标记应继承发布配置 true");
    assertFalse(change.coAssignmentAcknowledged);
    AuditEvent audit =
        store.auditEvents().stream()
            .filter(e -> e.action().equals("PERSONNEL_CHANGE") && e.objectId().equals(coWorkId))
            .reduce((a, b) -> b)
            .orElseThrow();
    assertTrue(String.valueOf(audit.before()).contains("coAssignmentAcknowledged=true"));
    assertTrue(String.valueOf(audit.after()).contains("coAssignmentAcknowledged=false"));
    assertTrue(audit.detail().contains("兼任标记=true → false"));

    JsonNode view = getJson("/api/v1/annotation/tasks/" + coTaskId, "creator");
    assertFalse(view.path("works").get(0).path("currentAssignments").path("proposition").path("coAssignmentAcknowledged").asBoolean());
    assertTrue(view.path("rounds").path("proposition").path("coAssignmentAcknowledged").asBoolean(), "初始配置快照仍为 true");
  }

  /**
   * v1.13（issue #15 意见 1/2）：非创建者读取任务时 documents 按可见工作项过滤（创建者保留全量）；
   * 可见性按当前有效分配判定——角色被撤销即 404，仍持另一有效职责者仍可见。
   */
  @Test
  void taskDocumentsFilteredToVisibleWorksAndRevokedRoleLosesVisibility() throws Exception {
    String taskId =
        createAndPublishDocs(
            2,
            "MANUAL",
            "{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}",
            "k-docf");
    List<String> workIds = store.task(taskId).workIds;
    assertEquals(2, workIds.size());
    String w0 = workIds.get(0);
    String w1 = workIds.get(1);

    // 第一案关系裁定者 ra → ra2：ra2 仅可见第一案；ra 仅可见第二案
    MvcResult changed =
        postJson(
            "/api/v1/annotation/works/" + w0 + "/assignments",
            "creator",
            "k-docf-chg",
            store.work(w0).etag(),
            "{\"round\":\"RELATION\",\"annotatorIds\":[\"r1\",\"r2\",\"r3\"],\"adjudicatorId\":\"ra2\",\"coAssignmentAcknowledged\":false,\"reason\":\"更换裁定者\"}");
    assertEquals(200, changed.getResponse().getStatus(), raw(changed));

    JsonNode ra2View = getJson("/api/v1/annotation/tasks/" + taskId, "ra2");
    assertEquals(1, ra2View.path("works").size());
    assertEquals("doc_001", ra2View.path("works").get(0).path("docId").asText());
    assertEquals(1, ra2View.path("documents").size(), "非创建者 documents 应按可见工作项过滤");
    assertEquals("doc_001", ra2View.path("documents").get(0).path("docId").asText());
    assertTrue(ra2View.path("works").get(0).path("subFlags").isArray(), "works[] 应附现行 subFlags");

    JsonNode raView = getJson("/api/v1/annotation/tasks/" + taskId, "ra");
    assertEquals(1, raView.path("works").size(), "ra 仅可见未变更的第二案");
    assertEquals("doc_002", raView.path("works").get(0).path("docId").asText());
    assertEquals(1, raView.path("documents").size(), "ra 的 documents 不得包含不可见的 doc_001");
    assertEquals("doc_002", raView.path("documents").get(0).path("docId").asText());

    JsonNode creatorView = getJson("/api/v1/annotation/tasks/" + taskId, "creator");
    assertEquals(2, creatorView.path("works").size());
    assertEquals(2, creatorView.path("documents").size(), "创建者保留全量文书/发布快照");

    // 角色被撤销：r1 仅剩 STUDENT，历史分配仍在但工作项与任务均不可见（404 NOT_VISIBLE）
    putActor("r1", "STUDENT");
    assertTrue(store.work(w0).assignedIds("RELATION_ANNOTATOR").contains("r1"), "历史分配仍留在工作项");
    assertEquals(404, getStatus("/api/v1/annotation/works/" + w0, "r1"), "角色撤销后工作项不可见");
    assertEquals(404, getStatus("/api/v1/annotation/tasks/" + taskId, "r1"), "角色撤销后任务不可见");
    assertEquals(200, getStatus("/api/v1/annotation/works/" + w0, "r2"), "未撤销的关系标注员不受影响");

    // 正向：仍持另一有效职责（bothR 兼关系标注员与关系裁定者）时，撤销其一仍可见
    String coTaskId =
        createAndPublishCustom(
            "{\"name\":\"兼任可见性\",\"guideRevisionId\":\"G-01\",\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\",\"title\":\"文书一\",\"caseNo\":\"案号一\"}],\"diffThreshold\":0.10,\"cutToleranceChars\":2,\"advanceMode\":\"MANUAL\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},\"relation\":{\"annotatorIds\":[\"bothR\",\"r2\"],\"adjudicatorId\":\"bothR\",\"coAssignmentAcknowledged\":true}}}",
            "k-docf-co");
    String coWorkId = workIdOf(coTaskId);
    putActor("bothR", "RELATION_ANNOTATOR");
    assertEquals(200, getStatus("/api/v1/annotation/works/" + coWorkId, "bothR"), "仍持关系标注员职责应可见");
    JsonNode coView = getJson("/api/v1/annotation/tasks/" + coTaskId, "bothR");
    assertEquals(1, coView.path("works").size());
    assertEquals(1, coView.path("documents").size());
  }

  /**
   * v1.13（issue #15 意见 3/4）：关系轮裁定阶段同一标注员补交置 PENDING_RECHECK（不重复计数、不写 T07 自环），
   * GET /works/{w} 暴露现行 subFlags；定稿成功清除已结束子标记。
   */
  @Test
  void relationSamePersonResubmitInAdjudicationSetsPendingRecheckAndFinalizeClearsFlags()
      throws Exception {
    String taskId =
        createAndPublish(
            "AUTO",
            "{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}",
            "k-recheck-rel");
    String workId = workIdOf(taskId);
    toPropositionAdjudication(workId, true);
    MvcResult frozen = freeze(workId, "pa", "fz-recheck");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    assertTrue(
        store.work(workId).subFlags.isEmpty(),
        "冻结成功进入关系轮应清除命题轮子标记：" + store.work(workId).subFlags);

    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", pRev);
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", pRev);
    assertEquals(
        200,
        submit(workId, "r1", "rr-sub-r1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    MvcResult r2 = submit(workId, "r2", "rr-sub-r2", "d_rel_" + workId + "_r2");
    assertEquals(200, r2.getResponse().getStatus(), raw(r2));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work(workId).state);
    assertTrue(store.work(workId).subFlags.contains("ADJUDICATION_DRAFT"));

    // 同人 r1 另一份草稿（新幂等键）在待关系裁定补交：计数仍 2/2、置 PENDING_RECHECK、不写 T07 自环
    draft("d_rel_" + workId + "_r1b", workId, "r1", "RELATION", pRev);
    MvcResult resub = submit(workId, "r1", "rr-sub-r1b", "d_rel_" + workId + "_r1b");
    assertEquals(200, resub.getResponse().getStatus(), raw(resub));
    assertEquals("PENDING_RELATION_ADJUDICATION", json(resub).path("state").asText());
    assertEquals(2, json(resub).path("submitted").asInt(), "同人补交不得重复计数");
    assertTrue(
        store.work(workId).subFlags.contains("PENDING_RECHECK"),
        "裁定阶段同人补交应置 PENDING_RECHECK：" + store.work(workId).subFlags);
    assertEquals(
        1,
        transitionsOf("T07").stream().filter(t -> t.fromState() != null).count(),
        "裁定阶段补交不得再写 T07");
    assertNoSelfLoop();

    // GET /works/{w} 暴露现行 subFlags（含 PENDING_RECHECK；仅提示，不作为独立门禁）
    JsonNode view = getJson("/api/v1/annotation/works/" + workId, "r1");
    assertTrue(
        view.path("subFlags").toString().contains("PENDING_RECHECK"),
        "GET 工作项应返回现行 subFlags：" + view);

    // 定稿成功：清除已结束子标记，FINALIZED 不保留 ADJUDICATION_DRAFT / PENDING_RECHECK
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            "rr-finalize",
            store.work(workId).etag(),
            finalizeBody(workId, "ra"));
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);
    assertTrue(
        store.work(workId).subFlags.isEmpty(),
        "FINALIZED 不得保留已结束轮次子标记：" + store.work(workId).subFlags);
    assertEquals(0, json(finalized).path("subFlags").size(), "定稿响应 subFlags 应为空：" + raw(finalized));
    JsonNode afterFinalize = getJson("/api/v1/annotation/works/" + workId, "r1");
    assertEquals(0, afterFinalize.path("subFlags").size(), "GET 工作项 subFlags 应为空：" + afterFinalize);
  }
}
