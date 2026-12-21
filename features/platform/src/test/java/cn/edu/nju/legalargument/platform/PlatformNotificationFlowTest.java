package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Notification;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 平台 v1.15（FR-F16-05 / IF-CM-04 / SR-F16-03 / FR-F15-11 站内通知）：
 *
 * <p>覆盖：发布 T01 向全部有效被分配者各写 1 条 TASK_ASSIGNED（草稿不通知、幂等重放不重复、未分配者不可见）、
 * 人员变更只通知新增有效被分配者、状态迁移向目标状态受影响有效角色写 STAGE_ADVANCED（被拒零通知）、
 * 临近截止在 [deadlineAt-24h, deadlineAt) 内由本人查询时幂等补投（每任务每人 1 条；窗口外/已过期/归档/未分配者不提醒）、
 * 通知仅本人可读与 401/422、deadlineAt 格式与过去时间校验。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformNotificationFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  private static final String CREATOR = "u_creator";
  private static final String PA1 = "u_pa1";
  private static final String PA2 = "u_pa2";
  private static final String PA3 = "u_pa3";
  private static final String PADJ = "u_padj";
  private static final String RA1 = "u_ra1";
  private static final String RA2 = "u_ra2";
  private static final String RADJ = "u_radj";
  private static final String OUTSIDER = "u_out";

  @BeforeEach
  void reset() {
    store.reset();
    reg(CREATOR, "TASK_CREATOR");
    reg(PA1, "PROPOSITION_ANNOTATOR");
    reg(PA2, "PROPOSITION_ANNOTATOR");
    reg(PA3, "PROPOSITION_ANNOTATOR");
    reg(PADJ, "PROPOSITION_ADJUDICATOR");
    reg(RA1, "RELATION_ANNOTATOR");
    reg(RA2, "RELATION_ANNOTATOR");
    reg(RADJ, "RELATION_ADJUDICATOR");
    reg(OUTSIDER, "PROPOSITION_ANNOTATOR");
  }

  private void reg(String id, String role) {
    store.putActor(new Actor(id, new LinkedHashSet<>(Set.of(role)), null));
  }

  private JsonNode json(MvcResult r) throws Exception {
    String raw = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    return raw.isBlank() ? mapper.nullNode() : mapper.readTree(raw);
  }

  private JsonNode getNotifications(String actor) throws Exception {
    MvcResult r =
        mvc.perform(get("/api/v1/annotation/notifications").header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString(StandardCharsets.UTF_8));
    return json(r);
  }

  private String taskBody(String name, String deadlineAt) {
    String dl = deadlineAt == null ? "" : ",\"deadlineAt\":\"" + deadlineAt + "\"";
    return "{"
        + "\"name\":\"" + name + "\","
        + "\"guideRevisionId\":\"G-01\","
        + "\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\",\"title\":\"文书一\",\"caseNo\":\"(2026)沪01民终1号\"}],"
        + "\"diffThreshold\":0.1,"
        + "\"advanceMode\":\"MANUAL\","
        + "\"rounds\":{"
        + "\"proposition\":{\"annotatorIds\":[\"" + PA1 + "\",\"" + PA2 + "\"],\"adjudicatorId\":\"" + PADJ + "\",\"coAssignmentAcknowledged\":false},"
        + "\"relation\":{\"annotatorIds\":[\"" + RA1 + "\",\"" + RA2 + "\"],\"adjudicatorId\":\"" + RADJ + "\",\"coAssignmentAcknowledged\":false}"
        + "}"
        + dl
        + "}";
  }

  private Task publishedTask(String taskId, String name, String deadlineAt) {
    Task task = new Task(taskId);
    task.name = name;
    task.status = "PUBLISHED";
    task.publishedAt = "2026-12-21T00:00:00Z";
    task.configLocked = true;
    task.createdBy = CREATOR;
    task.revision = 1;
    task.deadlineAt = deadlineAt;
    store.putTask(task);
    return task;
  }

  private WorkItem work(String workId, String taskId, String state) {
    WorkItem w = new WorkItem(workId, state);
    w.taskId = taskId;
    w.docId = "doc_001";
    w.dRev = "D-01";
    w.gRev = "G-01";
    w.advanceMode = "MANUAL";
    store.putWork(w);
    return w;
  }

  @Test
  void publishNotifiesAllEffectiveAssigneesAndReplayIsIdempotent() throws Exception {
    MvcResult created =
        mvc.perform(
                post("/api/v1/annotation/tasks")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-create")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(taskBody("发布通知任务", null)))
            .andReturn();
    assertEquals(200, created.getResponse().getStatus(), created.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode c = json(created);
    String taskId = c.path("taskId").asText();
    // 草稿不通知任何人
    assertEquals(0, getNotifications(PA1).path("total").asInt());
    assertEquals(0, store.notifications().size(), "草稿保存不得生成任何通知");

    MvcResult pub =
        mvc.perform(
                post("/api/v1/annotation/tasks/" + taskId + "/publish")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-pub")
                    .header("If-Match", c.path("etag").asText())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, pub.getResponse().getStatus(), pub.getResponse().getContentAsString(StandardCharsets.UTF_8));

    // 两轮有效标注员与裁定者共 6 人，各收到 1 条任务级 TASK_ASSIGNED；未分配者与未兼任的创建者无通知
    List<String> recipients = List.of(PA1, PA2, PADJ, RA1, RA2, RADJ);
    for (String u : recipients) {
      JsonNode body = getNotifications(u);
      assertEquals(1, body.path("total").asInt(), u + " 应收到 1 条任务分配通知：" + body);
      JsonNode n = body.path("notifications").get(0);
      assertEquals("TASK_ASSIGNED", n.path("kind").asText());
      assertEquals(taskId, n.path("taskId").asText());
      assertTrue(n.path("workId").isNull(), "任务级通知 workId 应为 null：" + n);
      assertEquals("T01", n.path("transitionId").asText());
      assertEquals(u, n.path("recipientId").asText());
    }
    assertEquals(0, getNotifications(OUTSIDER).path("total").asInt(), "未分配者不得收到该任务通知");
    assertEquals(0, getNotifications(CREATOR).path("total").asInt(), "未兼任的创建者不因发布收到任务分配通知");
    assertEquals(6, store.notifications().size());

    // 同键同摘要重放：即使 If-Match 已过期（任务修订已递增），仍回原回执且不重复通知
    var afterPublish = store.snapshot();
    MvcResult replay =
        mvc.perform(
                post("/api/v1/annotation/tasks/" + taskId + "/publish")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-pub")
                    .header("If-Match", c.path("etag").asText())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, replay.getResponse().getStatus(), replay.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals(6, store.notifications().size(), "幂等重放不得重复通知");
    assertEquals(afterPublish, store.snapshot(), "幂等重放不得产生任何持久化副作用");
  }

  @Test
  void assignmentChangeAndStageAdvanceNotifyOnlyAffectedRoles() throws Exception {
    Task task = publishedTask("t_flow", "通知流转任务", null);
    task.workIds.add("w_flow");
    WorkItem w = work("w_flow", "t_flow", "CUT_VERIFYING");
    w.assigned("PROPOSITION_ANNOTATOR").add(PA1);
    w.assigned("PROPOSITION_ANNOTATOR").add(PA2);
    w.assigned("PROPOSITION_ADJUDICATOR").add(PADJ);
    w.assigned("TASK_CREATOR").add(CREATOR);
    w.assigned("RELATION_ANNOTATOR").add(RA1);
    w.assigned("RELATION_ANNOTATOR").add(RA2);
    w.assigned("RELATION_ADJUDICATOR").add(RADJ);
    w.cut.cutCount = 1;

    // 人员变更：命题轮新增 PA3 → 仅 PA3 收到 1 条工作项级 TASK_ASSIGNED
    MvcResult ch =
        mvc.perform(
                post("/api/v1/annotation/works/w_flow/assignments")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-assign")
                    .header("If-Match", w.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"round\":\"PROPOSITION\",\"annotatorIds\":[\""
                            + PA1
                            + "\",\""
                            + PA2
                            + "\",\""
                            + PA3
                            + "\"],\"adjudicatorId\":\""
                            + PADJ
                            + "\",\"coAssignmentAcknowledged\":false,\"reason\":\"补充标注员\"}"))
            .andReturn();
    assertEquals(200, ch.getResponse().getStatus(), ch.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode pa3 = getNotifications(PA3);
    assertEquals(1, pa3.path("total").asInt(), pa3.toString());
    assertEquals("TASK_ASSIGNED", pa3.path("notifications").get(0).path("kind").asText());
    assertEquals("w_flow", pa3.path("notifications").get(0).path("workId").asText());
    assertTrue(pa3.path("notifications").get(0).path("transitionId").isNull());
    assertEquals(0, getNotifications(PA1).path("total").asInt(), "既有有效标注员不因新增人员再次收到任务分配通知");
    assertEquals(1, store.notifications().size());

    // 切割校验通过（T03）→ 当前有效命题标注员 PA1/PA2/PA3 各 1 条 STAGE_ADVANCED；裁定者不重复收
    MvcResult pass =
        mvc.perform(
                post("/api/v1/annotation/works/w_flow/cut-verify-pass")
                    .header("X-Actor-Id", PADJ)
                    .header("Idempotency-Key", "k-cut")
                    .header("If-Match", w.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, pass.getResponse().getStatus(), pass.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(pass).path("state").asText());
    for (String u : List.of(PA1, PA2, PA3)) {
      JsonNode body = getNotifications(u);
      List<JsonNode> stageNotifs = new ArrayList<>();
      for (JsonNode n : body.path("notifications")) {
        if ("STAGE_ADVANCED".equals(n.path("kind").asText())) {
          stageNotifs.add(n);
        }
      }
      assertEquals(1, stageNotifs.size(), u + " 应收到 1 条阶段推进通知：" + body);
      JsonNode n = stageNotifs.get(0);
      assertEquals("T03", n.path("transitionId").asText());
      assertEquals("w_flow", n.path("workId").asText());
      assertEquals("t_flow", n.path("taskId").asText());
    }
    assertEquals(0, getNotifications(PADJ).path("total").asInt(), "T03 目标状态不通知命题裁定者");
    assertEquals(4, store.notifications().size());

    // 被拒请求零通知：重复切割放行（状态已推进）→ 409 且快照不变
    var beforeReject = store.snapshot();
    MvcResult reject =
        mvc.perform(
                post("/api/v1/annotation/works/w_flow/cut-verify-pass")
                    .header("X-Actor-Id", PADJ)
                    .header("Idempotency-Key", "k-cut-2")
                    .header("If-Match", w.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(409, reject.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(reject).path("error").path("code").asText());
    assertEquals(beforeReject, store.snapshot(), "被拒状态迁移不得写通知或其他副作用");
  }

  @Test
  void deadlineReminderMaterializedOnceInWindowForEligibleRecipients() throws Exception {
    String soon = Instant.now().plus(Duration.ofHours(1)).toString();
    Task due = publishedTask("t_due", "临近截止任务", soon);
    due.workIds.add("w_due");
    WorkItem wDue = work("w_due", "t_due", "PENDING_ELEMENT_ANNOTATION");
    wDue.assigned("PROPOSITION_ANNOTATOR").add(PA1);
    wDue.assigned("TASK_CREATOR").add(CREATOR);

    // 本人在临近窗口内查询 → 幂等补投 1 条 DEADLINE_APPROACHING；再次查询不重复
    JsonNode first = getNotifications(PA1);
    assertEquals(1, first.path("total").asInt(), first.toString());
    JsonNode n = first.path("notifications").get(0);
    assertEquals("DEADLINE_APPROACHING", n.path("kind").asText());
    assertEquals("t_due", n.path("taskId").asText());
    assertTrue(n.path("workId").isNull());
    assertTrue(n.path("transitionId").isNull());
    JsonNode second = getNotifications(PA1);
    assertEquals(1, second.path("total").asInt(), "同一任务同一接收人至多 1 条截止提醒");
    assertEquals(1, store.notifications().size());

    // 创建者（持 TASK_CREATOR）也是接收人
    JsonNode creatorView = getNotifications(CREATOR);
    assertEquals(1, creatorView.path("total").asInt(), creatorView.toString());
    assertEquals("DEADLINE_APPROACHING", creatorView.path("notifications").get(0).path("kind").asText());

    // 未分配且非创建者：查询不产生通知、无副作用
    var beforeOut = store.snapshot();
    assertEquals(0, getNotifications(OUTSIDER).path("total").asInt());
    assertEquals(beforeOut, store.snapshot(), "不合格主体查询不得补投通知");

    // 窗口外（48 小时后）不提醒；已过期（1 小时前）不提醒；已归档任务不提醒
    Task far = publishedTask("t_far", "远期任务", Instant.now().plus(Duration.ofHours(48)).toString());
    far.workIds.add("w_far");
    work("w_far", "t_far", "PENDING_ELEMENT_ANNOTATION").assigned("PROPOSITION_ANNOTATOR").add(PA1);
    Task past = publishedTask("t_past", "已过期任务", Instant.now().minus(Duration.ofHours(1)).toString());
    past.workIds.add("w_past");
    work("w_past", "t_past", "PENDING_ELEMENT_ANNOTATION").assigned("PROPOSITION_ANNOTATOR").add(PA1);
    Task archived = publishedTask("t_arch", "归档任务", soon);
    archived.archived = true;
    archived.archivedAt = "2026-12-21T00:00:00Z";
    archived.archivedBy = CREATOR;
    archived.workIds.add("w_arch");
    work("w_arch", "t_arch", "PENDING_ELEMENT_ANNOTATION").assigned("PROPOSITION_ANNOTATOR").add(PA1);

    JsonNode afterOthers = getNotifications(PA1);
    assertEquals(1, afterOthers.path("total").asInt(), "窗口外/已过期/归档任务均不补投：" + afterOthers);
  }

  @Test
  void notificationsArePrivateAndDeadlineFormatIsValidated() throws Exception {
    // 未认证 → 401
    MvcResult unauth = mvc.perform(get("/api/v1/annotation/notifications")).andReturn();
    assertEquals(401, unauth.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(unauth).path("error").path("code").asText());

    // 通知仅本人可读：PA1 的通知对 PA2 不可见，附加 recipientId 查询参数也不得越权
    store.appendNotification(
        new Notification("ntf_seed", PA1, "TASK_ASSIGNED", "t_x", null, "T01", "任务分配通知：种子", Instant.now().toString()));
    MvcResult asOther =
        mvc.perform(
                get("/api/v1/annotation/notifications?recipientId=" + PA1)
                    .header("X-Actor-Id", PA2))
            .andReturn();
    assertEquals(200, asOther.getResponse().getStatus());
    assertEquals(0, json(asOther).path("total").asInt(), "他人通知不可见（不接受他人 recipient 查询）");
    assertEquals(1, getNotifications(PA1).path("total").asInt());

    // 非法 kind → 422 INVALID_OPERAND 且无副作用
    var beforeBadKind = store.snapshot();
    MvcResult badKind =
        mvc.perform(
                get("/api/v1/annotation/notifications?kind=UNKNOWN")
                    .header("X-Actor-Id", PA1))
            .andReturn();
    assertEquals(422, badKind.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(badKind).path("error").path("code").asText());
    assertEquals(beforeBadKind, store.snapshot());

    // deadlineAt 格式非法 → 422 INVALID_OPERAND（不建草稿）
    var beforeBadDl = store.snapshot();
    MvcResult badDl =
        mvc.perform(
                post("/api/v1/annotation/tasks")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-bad-dl")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(taskBody("非法截止", "not-a-date")))
            .andReturn();
    assertEquals(422, badDl.getResponse().getStatus(), badDl.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("INVALID_OPERAND", json(badDl).path("error").path("code").asText());
    assertEquals(beforeBadDl, store.snapshot(), "非法 deadlineAt 不得建任务草稿或写其他记录");

    // 过去时间：草稿可保存但 missingForPublish 列出截止时间问题（发布时阻断）
    MvcResult pastDraft =
        mvc.perform(
                post("/api/v1/annotation/tasks")
                    .header("X-Actor-Id", CREATOR)
                    .header("Idempotency-Key", "k-past-dl")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(taskBody("过去截止", "2020-01-01T00:00:00Z")))
            .andReturn();
    assertEquals(200, pastDraft.getResponse().getStatus(), pastDraft.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode draft = json(pastDraft);
    String missing = draft.path("missingForPublish").toString();
    assertTrue(missing.contains("截止时间"), "过去 deadlineAt 应进入 missingForPublish：" + missing);
    assertFalse(draft.path("taskId").asText().isBlank());
    assertNotNull(store.task(draft.path("taskId").asText()), "草稿任务仍应保存");
  }

  /**
   * v1.16（issue #26）：同一接收人并发查询临近截止任务时，DEADLINE_APPROACHING 仍满足每任务每人至多 1 条，
   * 不重复、无部分写入（30 个任务 × 12 线程同时 GET /notifications?kind=DEADLINE_APPROACHING）。
   */
  @Test
  void concurrentDeadlineQueriesWriteAtMostOneReminderPerTaskAndRecipient() throws Exception {
    String soon = Instant.now().plus(Duration.ofHours(1)).toString();
    int taskCount = 30;
    for (int i = 0; i < taskCount; i++) {
      String taskId = "t_conc_" + i;
      String workId = "w_conc_" + i;
      Task t = publishedTask(taskId, "并发截止任务" + i, soon);
      t.workIds.add(workId);
      work(workId, taskId, "PENDING_ELEMENT_ANNOTATION")
          .assigned("PROPOSITION_ANNOTATOR")
          .add(PA1);
    }
    int threads = 12;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch ready = new CountDownLatch(threads);
    CountDownLatch go = new CountDownLatch(1);
    List<Future<Integer>> futures = new ArrayList<>();
    for (int i = 0; i < threads; i++) {
      futures.add(
          pool.submit(
              () -> {
                ready.countDown();
                go.await(30, TimeUnit.SECONDS);
                MvcResult r =
                    mvc.perform(
                            get("/api/v1/annotation/notifications")
                                .param("kind", "DEADLINE_APPROACHING")
                                .header("X-Actor-Id", PA1))
                        .andReturn();
                return r.getResponse().getStatus();
              }));
    }
    assertTrue(ready.await(30, TimeUnit.SECONDS), "并发线程应就绪");
    go.countDown();
    for (Future<Integer> f : futures) {
      assertEquals(200, f.get(60, TimeUnit.SECONDS), "并发查询均应 200");
    }
    pool.shutdownNow();

    List<Notification> all = store.notifications();
    assertEquals(taskCount, all.size(), "并发查询也只应写入每任务每人 1 条（issue #26）：" + all.size());
    Set<String> taskIds = new java.util.HashSet<>();
    for (Notification n : all) {
      assertEquals(PA1, n.recipientId());
      assertEquals("DEADLINE_APPROACHING", n.kind());
      assertTrue(taskIds.add(n.taskId()), "同一任务同一接收人不得重复提醒：" + n);
    }
    assertEquals(taskCount, taskIds.size());
    // 并发结束后再次查询仍为 30 条：不新增、不重复
    assertEquals(taskCount, getNotifications(PA1).path("total").asInt());
    assertEquals(taskCount, store.notifications().size());
  }

  /** v1.16（issue #26）：存储层原子去重键 (recipientId, taskId, kind) 在高并发下只成功写入一次。 */
  @Test
  void storeAtomicDeadlineInsertWritesExactlyOnceUnderContention() throws Exception {
    int threads = 8;
    int perThread = 40;
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    CountDownLatch go = new CountDownLatch(1);
    AtomicInteger inserted = new AtomicInteger();
    List<Future<?>> futures = new ArrayList<>();
    for (int t = 0; t < threads; t++) {
      futures.add(
          pool.submit(
              () -> {
                go.await(30, TimeUnit.SECONDS);
                for (int i = 0; i < perThread; i++) {
                  Notification n =
                      new Notification(
                          "ntf_race_" + i,
                          PA1,
                          "DEADLINE_APPROACHING",
                          "t_race",
                          null,
                          null,
                          "截止提醒",
                          Instant.now().toString());
                  if (store.appendNotificationIfAbsent(n)) {
                    inserted.incrementAndGet();
                  }
                }
                return null;
              }));
    }
    go.countDown();
    for (Future<?> f : futures) {
      f.get(60, TimeUnit.SECONDS);
    }
    pool.shutdownNow();
    assertEquals(1, inserted.get(), "同一 (recipientId, taskId, kind) 只允许一次原子写入");
    assertEquals(1, store.notifications().size());
  }
}
