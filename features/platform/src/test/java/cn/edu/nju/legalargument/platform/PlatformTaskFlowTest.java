package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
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
 * 任务配置与发布（v1.8 / T01；FR-F2-01~10、R-TASK-13、UC03）：
 * 草稿新建/整份更新/发布生成每案 PENDING_CUT 工作项与分配、发布幂等重放、已发布锁定、
 * 缺项 422 全部列出、非法配置 422 INVALID_OPERAND、未确认业务规则 422 VALIDATION_FAILED、
 * 权限与版本顺序（403 / 428 / 412）、任务可见性（404）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformTaskFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    store.putActor(new Actor("u_creator", roles("TASK_CREATOR"), null));
    store.putActor(new Actor("u_other_creator", roles("TASK_CREATOR"), null));
    store.putActor(new Actor("u_a1", roles("PROPOSITION_ANNOTATOR"), null));
    store.putActor(new Actor("u_a2", roles("PROPOSITION_ANNOTATOR"), null));
    store.putActor(new Actor("u_pa", roles("PROPOSITION_ADJUDICATOR"), null));
    store.putActor(new Actor("u_r1", roles("RELATION_ANNOTATOR"), null));
    store.putActor(new Actor("u_ra", roles("RELATION_ADJUDICATOR"), null));
  }

  private static Set<String> roles(String... roles) {
    return new LinkedHashSet<>(java.util.Arrays.asList(roles));
  }

  private static String fullConfig(int docCount) {
    StringBuilder docs = new StringBuilder();
    for (int i = 1; i <= docCount; i++) {
      if (i > 1) {
        docs.append(',');
      }
      docs.append(
          "{\"docId\":\"doc_00")
          .append(i)
          .append("\",\"dRev\":\"D-0")
          .append(i)
          .append("\",\"title\":\"文书")
          .append(i)
          .append("\",\"caseNo\":\"(2023)苏0106民初1890")
          .append(i)
          .append("号\"}");
    }
    return "{"
        + "\"name\":\"合同纠纷文书标注任务\","
        + "\"description\":\"软工二示例任务\","
        + "\"course\":\"软件工程（二）\","
        + "\"guideRevisionId\":\"G-01\","
        + "\"documents\":["
        + docs
        + "],"
        + "\"diffThreshold\":0.10,"
        + "\"cutToleranceChars\":2,"
        + "\"advanceMode\":\"MANUAL\","
        + "\"rounds\":{"
        + "\"proposition\":{\"annotatorIds\":[\"u_a1\",\"u_a2\"],\"adjudicatorId\":\"u_pa\",\"coAssignmentAcknowledged\":false},"
        + "\"relation\":{\"annotatorIds\":[]}"
        + "}}";
  }

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    var req = post(url).header("X-Actor-Id", actor);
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
    var req = put(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return mvc.perform(req.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  @Test
  void draftLifecyclePublishAssignmentsReplayAndLock() throws Exception {
    // 1) 新建草稿（缺项允许）
    MvcResult created =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-create-1",
            null,
            "{\"name\":\"合同纠纷文书标注任务\"}");
    assertEquals(200, created.getResponse().getStatus(), created.getResponse().getContentAsString());
    JsonNode c1 = json(created);
    String taskId = c1.path("taskId").asText();
    assertFalse(taskId.isBlank(), "应返回 taskId");
    assertEquals("DRAFT", c1.path("taskStatus").asText());
    assertTrue(c1.path("missingForPublish").toString().contains("指南版本未绑定"));
    assertTrue(c1.path("missingForPublish").toString().contains("命题轮标注员少于 2 人"));
    assertEquals("\"1\"", c1.path("etag").asText());

    // 同键同摘要重放：返回同一任务，不重复建任务
    MvcResult replayCreate =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-create-1",
            null,
            "{\"name\":\"合同纠纷文书标注任务\"}");
    assertEquals(200, replayCreate.getResponse().getStatus());
    assertEquals(taskId, json(replayCreate).path("taskId").asText(), "重放应返回同一任务");
    assertEquals(1, store.tasks().size(), "重放不得重复建任务");

    // 2) 整份更新草稿配置（If-Match=当前 ETag）
    MvcResult updated =
        putJson(
            "/api/v1/annotation/tasks/" + taskId,
            "u_creator",
            "k-upd-1",
            c1.path("etag").asText(),
            fullConfig(2));
    assertEquals(200, updated.getResponse().getStatus(), updated.getResponse().getContentAsString());
    JsonNode u1 = json(updated);
    assertEquals(0, u1.path("missingForPublish").size(), "配置齐备后缺失项应为空：" + u1);
    assertEquals("\"2\"", u1.path("etag").asText());

    // 3) 发布（T01）：2 份文书 → 2 个 PENDING_CUT 工作项 + 分配
    MvcResult published =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_creator",
            "k-pub-1",
            u1.path("etag").asText(),
            "{\"confirm\":true}");
    assertEquals(
        200, published.getResponse().getStatus(), published.getResponse().getContentAsString());
    JsonNode p1 = json(published);
    assertEquals("PUBLISHED", p1.path("taskStatus").asText());
    assertTrue(p1.path("configLocked").asBoolean());
    assertFalse(p1.path("publishedAt").asText().isBlank());
    assertEquals("T01", p1.path("transition").asText());
    assertEquals(2, p1.path("works").size());
    for (JsonNode w : p1.path("works")) {
      assertEquals("PENDING_CUT", w.path("state").asText());
      assertFalse(w.path("dRev").asText().isBlank());
    }

    Task task = store.task(taskId);
    assertNotNull(task);
    assertEquals("PUBLISHED", task.status);
    assertTrue(task.configLocked);
    assertEquals(2, store.works().size());
    WorkItem work = store.work("w_" + taskId + "_doc_001");
    assertNotNull(work, "应按 (taskId, docId) 生成稳定工作项");
    assertEquals("PENDING_CUT", work.state);
    assertEquals("G-01", work.gRev);
    assertEquals("D-01", work.dRev);
    assertEquals(2, work.requiredProposition, "命题轮标注员 2 人");
    assertEquals(0, work.requiredRelation, "关系轮人员允许暂缺");
    assertTrue(work.assigned("PROPOSITION_ANNOTATOR").contains("u_a1"));
    assertTrue(work.assigned("PROPOSITION_ANNOTATOR").contains("u_a2"));
    assertTrue(work.assigned("PROPOSITION_ADJUDICATOR").contains("u_pa"));
    assertTrue(work.assigned("TASK_CREATOR").contains("u_creator"));
    assertTrue(work.assigned("RELATION_ANNOTATOR").isEmpty(), "关系轮暂缺不得凭空分配");

    // 4) 同键同摘要重放发布：返回原回执，不重复生成工作项/迁移/审计
    long t01Before =
        store.transitions().stream().filter(t -> t.transitionId().equals("T01")).count();
    long auditBefore =
        store.auditEvents().stream().filter(e -> e.action().equals("PUBLISH_TASK")).count();
    MvcResult replayPublish =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_creator",
            "k-pub-1",
            u1.path("etag").asText(),
            "{\"confirm\":true}");
    assertEquals(200, replayPublish.getResponse().getStatus());
    assertEquals(
        published.getResponse().getContentAsString(StandardCharsets.UTF_8),
        replayPublish.getResponse().getContentAsString(StandardCharsets.UTF_8),
        "重放应返回同一成功回执");
    assertEquals(2, store.works().size(), "重放不得重复生成工作项");
    assertEquals(
        t01Before,
        store.transitions().stream().filter(t -> t.transitionId().equals("T01")).count(),
        "重放不得重复写 T01 迁移");
    assertEquals(
        auditBefore,
        store.auditEvents().stream().filter(e -> e.action().equals("PUBLISH_TASK")).count(),
        "重放不得重复写 PUBLISH_TASK 审计");

    // 5) 已发布：阶段一配置锁定（再配置 / 再次发布 409 STAGE_CLOSED）
    MvcResult putLocked =
        putJson(
            "/api/v1/annotation/tasks/" + taskId,
            "u_creator",
            "k-upd-2",
            task.etag(),
            fullConfig(1));
    assertEquals(409, putLocked.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(putLocked).path("error").path("code").asText());

    MvcResult republish =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_creator",
            "k-pub-2",
            task.etag(),
            "{\"confirm\":true}");
    assertEquals(409, republish.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(republish).path("error").path("code").asText());
    assertEquals(2, store.works().size(), "再次发布不得重复生成工作项");

    // 6) 任务可见性：创建者与已分配人员可见，其他 404 NOT_VISIBLE
    MvcResult getByCreator =
        mvc.perform(get("/api/v1/annotation/tasks/" + taskId).header("X-Actor-Id", "u_creator"))
            .andReturn();
    assertEquals(200, getByCreator.getResponse().getStatus());
    JsonNode view = json(getByCreator);
    assertEquals("PUBLISHED", view.path("taskStatus").asText());
    assertTrue(view.path("configLocked").asBoolean());
    assertEquals(2, view.path("works").size());
    assertEquals(2, view.path("rounds").path("proposition").path("annotatorIds").size());

    MvcResult getByAssigned =
        mvc.perform(get("/api/v1/annotation/tasks/" + taskId).header("X-Actor-Id", "u_a1"))
            .andReturn();
    assertEquals(200, getByAssigned.getResponse().getStatus(), "已分配命题标注员应可见任务");

    MvcResult getByStranger =
        mvc.perform(get("/api/v1/annotation/tasks/" + taskId).header("X-Actor-Id", "u_r1"))
            .andReturn();
    assertEquals(404, getByStranger.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(getByStranger).path("error").path("code").asText());
    assertFalse(
        getByStranger.getResponse().getContentAsString(StandardCharsets.UTF_8).contains(taskId),
        "不可见时不得泄露任务是否存在");
  }

  @Test
  void listTasksReturnsOnlyVisibleSummariesNewestFirstWithoutSideEffects() throws Exception {
    MvcResult noAuth = mvc.perform(get("/api/v1/annotation/tasks")).andReturn();
    assertEquals(401, noAuth.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(noAuth).path("error").path("code").asText());

    String draftId =
        json(
                postJson(
                    "/api/v1/annotation/tasks",
                    "u_creator",
                    "k-list-draft",
                    null,
                    "{\"name\":\"缺项草稿\"}"))
            .path("taskId")
            .asText();
    MvcResult fullDraft =
        postJson("/api/v1/annotation/tasks", "u_creator", "k-list-full", null, fullConfig(2));
    assertEquals(200, fullDraft.getResponse().getStatus(), fullDraft.getResponse().getContentAsString());
    JsonNode fullJson = json(fullDraft);
    String taskId = fullJson.path("taskId").asText();

    // DRAFT 按草稿配置可见（仍持对应角色），非创建者尚无可见工作项与文书
    MvcResult draftByAssigned =
        mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_a1")).andReturn();
    assertEquals(200, draftByAssigned.getResponse().getStatus());
    JsonNode draftAssignedBody = json(draftByAssigned);
    assertEquals(1, draftAssignedBody.path("total").asInt());
    JsonNode draftAssigned = draftAssignedBody.path("tasks").get(0);
    assertEquals(taskId, draftAssigned.path("taskId").asText());
    assertEquals("DRAFT", draftAssigned.path("taskStatus").asText());
    assertEquals(0, draftAssigned.path("workCount").asInt());
    assertEquals(0, draftAssigned.path("documentCount").asInt());
    assertEquals(0, draftAssigned.path("missingForPublish").size());

    // 发布后可见性改按当前有效工作项分配派生，计数只含可见工作项与对应文书
    MvcResult published =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_creator",
            "k-list-pub",
            fullJson.path("etag").asText(),
            "{\"confirm\":true}");
    assertEquals(200, published.getResponse().getStatus(), published.getResponse().getContentAsString());

    MvcResult publishedByAssigned =
        mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_a1")).andReturn();
    JsonNode publishedAssignedBody = json(publishedByAssigned);
    assertEquals(1, publishedAssignedBody.path("total").asInt());
    JsonNode publishedAssigned = publishedAssignedBody.path("tasks").get(0);
    assertEquals("PUBLISHED", publishedAssigned.path("taskStatus").asText());
    assertEquals(2, publishedAssigned.path("workCount").asInt());
    assertEquals(2, publishedAssigned.path("documentCount").asInt());
    assertEquals(0, publishedAssigned.path("missingForPublish").size());
    assertTrue(publishedAssigned.path("configLocked").asBoolean());

    // 其他创建者任务不进入 u_creator 列表
    String otherId =
        json(
                postJson(
                    "/api/v1/annotation/tasks",
                    "u_other_creator",
                    "k-list-other",
                    null,
                    "{\"name\":\"他人任务\"}"))
            .path("taskId")
            .asText();

    long auditBefore = store.auditEvents().size();
    MvcResult listCreator =
        mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_creator")).andReturn();
    assertEquals(200, listCreator.getResponse().getStatus());
    JsonNode creatorBody = json(listCreator);
    assertEquals(2, creatorBody.path("total").asInt());
    assertEquals(2, creatorBody.path("tasks").size());
    JsonNode first = creatorBody.path("tasks").get(0);
    JsonNode second = creatorBody.path("tasks").get(1);
    assertEquals(taskId, first.path("taskId").asText(), "应按数字后缀新→旧排序");
    assertEquals(draftId, second.path("taskId").asText());
    assertEquals("PUBLISHED", first.path("taskStatus").asText());
    assertEquals("u_creator", first.path("createdBy").asText());
    assertEquals(2, first.path("documentCount").asInt(), "创建者统计任务全量文书");
    assertEquals(2, first.path("workCount").asInt(), "创建者统计任务全量工作项");
    assertEquals("DRAFT", second.path("taskStatus").asText());
    assertEquals(0, second.path("documentCount").asInt());
    assertTrue(second.path("missingForPublish").size() > 0, "DRAFT 应返回发布前缺项");
    assertFalse(second.path("configLocked").asBoolean());
    assertFalse(first.path("etag").asText().isBlank());

    MvcResult listOther =
        mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_other_creator"))
            .andReturn();
    JsonNode otherBody = json(listOther);
    assertEquals(1, otherBody.path("total").asInt());
    assertEquals(otherId, otherBody.path("tasks").get(0).path("taskId").asText());
    assertFalse(otherBody.toString().contains("\"" + taskId + "\""));
    assertFalse(otherBody.toString().contains("\"" + draftId + "\""));

    MvcResult listStranger =
        mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_r1")).andReturn();
    JsonNode strangerBody = json(listStranger);
    assertEquals(200, listStranger.getResponse().getStatus());
    assertEquals(0, strangerBody.path("total").asInt());
    assertEquals(0, strangerBody.path("tasks").size());
    assertEquals(auditBefore, store.auditEvents().size(), "任务列表只读，不得追加审计");
  }

  @Test
  void publishReportsAllMissingItemsAtOnce() throws Exception {
    MvcResult created =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-create-min",
            null,
            "{\"name\":\"空草稿\"}");
    String taskId = json(created).path("taskId").asText();

    MvcResult publish =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_creator",
            "k-pub-min",
            "\"1\"",
            "{\"confirm\":true}");
    assertEquals(422, publish.getResponse().getStatus());
    JsonNode body = json(publish);
    assertEquals("VALIDATION_FAILED", body.path("error").path("code").asText());
    String text = body.path("error").toString();
    assertTrue(text.contains("指南版本未绑定"), "应一次列出全部缺项：" + text);
    assertTrue(text.contains("至少选入 1 份有效文书"), "应一次列出全部缺项：" + text);
    assertTrue(text.contains("命题轮标注员少于 2 人"), "应一次列出全部缺项：" + text);
    assertTrue(text.contains("命题轮未指定裁定者"), "应一次列出全部缺项：" + text);
    assertEquals("DRAFT", store.task(taskId).status, "被拒后任务保持草稿");
    assertTrue(store.works().isEmpty(), "被拒后不得生成工作项");
  }

  @Test
  void createRejectsInvalidOperandsAndUnacknowledgedRules() throws Exception {
    // 阈值越界 → 422 INVALID_OPERAND
    MvcResult badThreshold =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-bad-1",
            null,
            "{\"name\":\"阈值越界\",\"diffThreshold\":0.9}");
    assertEquals(422, badThreshold.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(badThreshold).path("error").path("code").asText());

    // 自造编码（不存在 GM-C）→ 422 INVALID_OPERAND
    MvcResult badCode =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-bad-2",
            null,
            "{\"name\":\"非法编码\",\"enabledLabelCodes\":[\"IS\",\"GM-C\"]}");
    assertEquals(422, badCode.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(badCode).path("error").path("code").asText());

    // 取消必备子类 SM-C 未二次确认 → 422 VALIDATION_FAILED
    MvcResult noAck =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-bad-3",
            null,
            "{\"name\":\"取消SM-C\",\"enabledLabelCodes\":[\"IS\",\"AS\",\"SM\"]}");
    assertEquals(422, noAck.getResponse().getStatus());
    JsonNode noAckBody = json(noAck);
    assertEquals("VALIDATION_FAILED", noAckBody.path("error").path("code").asText());
    assertTrue(noAckBody.path("error").toString().contains("SM-C"));

    // 同轮兼任未记录兼任标记 → 422 VALIDATION_FAILED
    MvcResult noCoAck =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-bad-4",
            null,
            "{\"name\":\"兼任\",\"rounds\":{\"proposition\":{\"annotatorIds\":[\"u_a1\",\"u_pa\"],\"adjudicatorId\":\"u_pa\"}}}");
    assertEquals(422, noCoAck.getResponse().getStatus());
    JsonNode noCoAckBody = json(noCoAck);
    assertEquals("VALIDATION_FAILED", noCoAckBody.path("error").path("code").asText());
    assertTrue(noCoAckBody.path("error").toString().contains("兼任"));

    assertTrue(store.tasks().isEmpty(), "被拒的新建请求不得留下任务记录");

    // 补齐二次确认/兼任标记后成功（兼任者须同时持有标注员与裁定者两个角色：v1.9 有效人员校验）
    store.putActor(
        new Actor(
            "u_both",
            roles("PROPOSITION_ANNOTATOR", "PROPOSITION_ADJUDICATOR"),
            null));
    MvcResult ok =
        postJson(
            "/api/v1/annotation/tasks",
            "u_creator",
            "k-ok-1",
            null,
            "{\"name\":\"已确认\",\"enabledLabelCodes\":[\"IS\",\"AS\",\"SM\"],"
                + "\"cancelRequiredSubclassAcknowledged\":true,"
                + "\"rounds\":{\"proposition\":{\"annotatorIds\":[\"u_a1\",\"u_both\"],\"adjudicatorId\":\"u_both\",\"coAssignmentAcknowledged\":true}}}");
    assertEquals(200, ok.getResponse().getStatus(), ok.getResponse().getContentAsString());
    assertEquals("DRAFT", json(ok).path("taskStatus").asText());
  }

  @Test
  void permissionAndVersionChecksFollowDecisionOrder() throws Exception {
    // 非 TASK_CREATOR 角色新建 → 403 SCOPE_DENIED
    MvcResult deniedCreate =
        postJson("/api/v1/annotation/tasks", "u_a1", "k-deny-1", null, "{\"name\":\"越权\"}");
    assertEquals(403, deniedCreate.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(deniedCreate).path("error").path("code").asText());

    // 缺幂等键 → 400 IDEMPOTENCY_KEY_REQUIRED
    MvcResult noKey =
        postJson("/api/v1/annotation/tasks", "u_creator", null, null, "{\"name\":\"缺键\"}");
    assertEquals(400, noKey.getResponse().getStatus());
    assertEquals(
        "IDEMPOTENCY_KEY_REQUIRED", json(noKey).path("error").path("code").asText());

    // 建一份草稿
    MvcResult created =
        postJson("/api/v1/annotation/tasks", "u_creator", "k-create-perm", null, fullConfig(1));
    String taskId = json(created).path("taskId").asText();

    // 另一位 TASK_CREATOR 既非本任务配置者也未被分配 → 404 NOT_VISIBLE
    MvcResult invisible =
        putJson(
            "/api/v1/annotation/tasks/" + taskId,
            "u_other_creator",
            "k-upd-x",
            "\"1\"",
            fullConfig(1));
    assertEquals(404, invisible.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(invisible).path("error").path("code").asText());

    // 缺 If-Match → 428 PRECONDITION_REQUIRED
    MvcResult noIfMatch =
        putJson("/api/v1/annotation/tasks/" + taskId, "u_creator", "k-upd-nomatch", null, fullConfig(1));
    assertEquals(428, noIfMatch.getResponse().getStatus());
    assertEquals("PRECONDITION_REQUIRED", json(noIfMatch).path("error").path("code").asText());

    // ETag 过期 → 412 REV_CONFLICT
    MvcResult stale =
        putJson("/api/v1/annotation/tasks/" + taskId, "u_creator", "k-upd-stale", "\"9\"", fullConfig(1));
    assertEquals(412, stale.getResponse().getStatus());
    assertEquals("REV_CONFLICT", json(stale).path("error").path("code").asText());

    // 被分配为命题标注员但非创建者（任务可见）尝试发布 → 403 SCOPE_DENIED
    MvcResult deniedPublish =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "u_a1",
            "k-pub-deny",
            "\"1\"",
            "{\"confirm\":true}");
    assertEquals(403, deniedPublish.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(deniedPublish).path("error").path("code").asText());
    Task task = store.task(taskId);
    assertEquals("DRAFT", task.status);
    assertNull(task.publishedAt, "被拒发布不得写发布时间");
    assertTrue(store.works().isEmpty());
  }
}
