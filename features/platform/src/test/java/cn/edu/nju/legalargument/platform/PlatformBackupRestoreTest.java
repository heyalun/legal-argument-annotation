package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.platform.db.PlatformBackupService;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.FinalSnapshot;
import cn.edu.nju.legalargument.platform.kernel.Notification;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.TeachingGrant;
import cn.edu.nju.legalargument.platform.kernel.TransitionRecord;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 平台整场备份与恢复（v1.28，FR-F16-08、UC31、R-ROLE-08、V-12）：
 * 系统权限、只读备份、恢复权限与幂等、显式确认、全局状态摘要前置、迁移/摘要/计数/引用闭合校验、
 * 成功恢复与审计/版本记录只追加合并、幂等重放与拒绝零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformBackupRestoreTest {

  private static final String ADMIN = "u_admin";
  private static final String AUDITOR = "u_auditor";
  private static final String CREATOR = "u_creator";
  private static final String ANNOT = "u_ann";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;
  @Autowired private PlatformBackupService backupService;

  @BeforeEach
  void seed() {
    store.reset();
    store.putActor(
        new Actor(
            ADMIN,
            new LinkedHashSet<>(),
            null,
            new LinkedHashSet<>(Set.of("BACKUP_RESTORE", "AUDIT_READ"))));
    store.putActor(
        new Actor(
            AUDITOR,
            new LinkedHashSet<>(Set.of("TASK_CREATOR")),
            null,
            new LinkedHashSet<>(Set.of("AUDIT_READ"))));
    store.putActor(
        new Actor(CREATOR, new LinkedHashSet<>(Set.of("TASK_CREATOR")), null));
    store.putActor(
        new Actor(ANNOT, new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));

    Task task = new Task("t_1");
    task.name = "备份测试任务";
    task.guideRevisionId = "G-01";
    task.publishedAt = "2026-12-24T00:00:00Z";
    task.status = "PUBLISHED";
    task.configLocked = true;
    task.createdBy = CREATOR;
    task.revision = 2;
    task.documents =
        new ArrayList<>(
            List.of(
                new TaskConfigCodec.Doc("doc_1", "D-01", "文书一", "案号一"),
                new TaskConfigCodec.Doc("doc_2", "D-02", "文书二", "案号二")));
    task.proposition = new TaskConfigCodec.Round(List.of(ANNOT, "u_ann2"), "u_pa", false);
    task.relation = new TaskConfigCodec.Round(List.of("u_rel1", "u_rel2"), "u_ra", false);
    task.workIds = new ArrayList<>(List.of("sw1", "sw2"));
    store.putTask(task);

    WorkItem pending = new WorkItem("sw1", "PENDING_ELEMENT_ANNOTATION");
    pending.taskId = "t_1";
    pending.docId = "doc_1";
    pending.dRev = "D-01";
    pending.gRev = "G-01";
    pending.unifiedCutVersion = "c_1";
    pending.revision = 1;
    pending.assignments.put("PROPOSITION_ANNOTATOR", new LinkedHashSet<>(List.of(ANNOT)));
    store.putWork(pending);

    WorkItem finalized = new WorkItem("sw2", "FINALIZED");
    finalized.taskId = "t_1";
    finalized.docId = "doc_2";
    finalized.dRev = "D-02";
    finalized.gRev = "G-02";
    finalized.unifiedCutVersion = "c_2";
    finalized.activePRev = "pRev-1";
    finalized.rRev = "R-01";
    finalized.finalId = "final_1";
    finalized.revision = 6;
    store.putWork(finalized);

    store.putFinalSnapshot(
        new FinalSnapshot(
            "final_1",
            "sw2",
            "t_1",
            "doc_2",
            "pRev-1",
            "R-01",
            "G-02",
            "D-02",
            "c_2",
            "2026-12-24T00:00:00Z",
            "u_ra",
            "digest-1",
            0,
            false,
            List.of(),
            List.of("u_ra"),
            List.of(),
            null,
            List.of()));

    Draft draft = new Draft("d_1", "sw1", ANNOT, "PROPOSITION", "ANNOTATE_PROPOSITION");
    draft.content = "原始草稿";
    draft.revision = 2;
    store.putDraft(draft);

    store.putPropositionBinding(
        new PropositionBinding(
            "sw1",
            "t_1",
            "doc_1",
            "D-01",
            "G-01",
            "c_1",
            "正文内容",
            List.of(),
            Set.of("SF", "SM-C")));

    ReopenRequest reopen =
        new ReopenRequest(
            "reopen_1",
            "sw1",
            "u_ra",
            "需回退",
            "sw1",
            "pRev-old",
            "影响预览",
            1);
    store.putReopenRequest(reopen);

    store.putClassGroup(new ClassGroup("g_1", "一班", "u_teacher"));
    store.putClassMember(new ClassMember("g_1", "u_student", true));
    store.putGrant(
        new TeachingGrant(
            "grant_1",
            "g_1",
            "u_student",
            "CLASS_MEMBER",
            "u_teacher",
            "2026-12-24T00:00:00Z",
            true,
            null,
            null,
            "初始授予",
            null,
            1));
    store.putRelease(new Release("rel_1", "g_1", "练习一"));

    store.putReceipt(
        new Receipt(
            CREATOR, "CREATE_TASK", "tasks", "seed-key", "seed-hash", 200, "{}", "tasks", 1));
    store.appendAudit(
        new AuditEvent(
            "evt_1",
            CREATOR,
            "CREATE_TASK",
            "t_1",
            "新建任务",
            "2026-12-24T00:00:00Z",
            "OTHER",
            null,
            null));
    store.appendAudit(
        new AuditEvent(
            "evt_2",
            CREATOR,
            "FINALIZE_RELATION",
            "sw2",
            "关系定稿",
            "2026-12-24T01:00:00Z",
            "FINALIZE",
            null,
            null));
    store.appendTransition(
        new TransitionRecord(
            "tr_1",
            "ALL_RELATION_SUBMISSIONS_IN",
            "PENDING_RELATION_ANNOTATION",
            "PENDING_RELATION_ADJUDICATION",
            ANNOT,
            "初始"));
    store.appendNotification(
        new Notification(
            "n_1",
            ANNOT,
            "STAGE_ADVANCED",
            "t_1",
            "sw1",
            "tr_1",
            "阶段推进",
            "2026-12-24T00:00:00Z"));
    store.nextId("seed");
  }

  private static String body(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(body(r));
  }

  private MvcResult getBackup(String actor) throws Exception {
    var req = get("/api/v1/annotation/system/backup");
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult postRestore(String actor, String key, String rawBody) throws Exception {
    var req = post("/api/v1/annotation/system/restore");
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (rawBody != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(rawBody);
    }
    return mvc.perform(req).andReturn();
  }

  private String restoreBody(JsonNode backup, String expectedSha, boolean confirm) throws Exception {
    ObjectNode root = mapper.createObjectNode();
    root.put("confirm", confirm);
    root.put("expectedStateSha256", expectedSha);
    root.set("backup", backup);
    return mapper.writeValueAsString(root);
  }

  private String currentStateSha() throws Exception {
    MvcResult r = getBackup(ADMIN);
    assertEquals(200, r.getResponse().getStatus(), body(r));
    return json(r).path("stateSha256").asText();
  }

  @Test
  void backupRequiresSystemPermissionAndIsReadOnly() throws Exception {
    PlatformStore.Snapshot snapshot = store.snapshot();

    MvcResult unauth = getBackup(null);
    assertEquals(401, unauth.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(unauth).path("error").path("code").asText());

    for (String actor : List.of(AUDITOR, CREATOR, ANNOT)) {
      MvcResult denied = getBackup(actor);
      assertEquals(403, denied.getResponse().getStatus(), body(denied));
      assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
      assertFalse(body(denied).contains("legal-argument-platform-backup"));
      assertFalse(body(denied).contains("stateSha256"));
    }

    MvcResult ok = getBackup(ADMIN);
    assertEquals(200, ok.getResponse().getStatus(), body(ok));
    String disposition = ok.getResponse().getHeader("Content-Disposition");
    assertNotNull(disposition);
    assertTrue(disposition.startsWith("attachment; filename=\"system-backup-"));
    assertTrue(disposition.endsWith(".json\""));
    JsonNode env = json(ok);
    assertEquals("legal-argument-platform-backup", env.path("format").asText());
    assertEquals("1.0", env.path("formatVersion").asText());
    assertEquals("v1.30", env.path("contractVersion").asText());
    assertEquals("FORMAL", env.path("side").asText());
    assertEquals(2, env.path("migrations").size());
    assertEquals(ADMIN, env.path("createdBy").asText());
    assertFalse(env.path("createdAt").asText().isBlank());
    String sha = env.path("stateSha256").asText();
    assertEquals(64, sha.length());
    assertEquals(sha, ok.getResponse().getHeader("X-Backup-Sha256"));
    assertEquals(sha, backupService.canonicalStateSha256(env.path("state")));
    assertEquals(2, env.path("state").path("works").size());
    assertEquals(2, env.path("counts").path("works").asInt());
    assertEquals(2, env.path("counts").path("auditEvents").asInt());
    assertEquals(1, env.path("counts").path("receipts").asInt());
    assertEquals(1, env.path("counts").path("grants").asInt());
    assertEquals(store.snapshot(), snapshot, "GET 备份必须只读且零副作用");
  }

  @Test
  void restoreRejectsUnauthenticatedForbiddenMissingKeyAndMalformedPayloadsWithZeroSideEffects()
      throws Exception {
    JsonNode backup = json(getBackup(ADMIN));
    String sha = backup.path("stateSha256").asText();
    String valid = restoreBody(backup, sha, true);
    PlatformStore.Snapshot snapshot = store.snapshot();

    MvcResult unauth = postRestore(null, "k-auth", valid);
    assertEquals(401, unauth.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(unauth).path("error").path("code").asText());

    MvcResult noKey = postRestore(ADMIN, null, valid);
    assertEquals(400, noKey.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", json(noKey).path("error").path("code").asText());

    MvcResult forbidden = postRestore(AUDITOR, "k-forbidden", valid);
    assertEquals(403, forbidden.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(forbidden).path("error").path("code").asText());

    MvcResult forbiddenCreator = postRestore(CREATOR, "k-forbidden-2", valid);
    assertEquals(403, forbiddenCreator.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(forbiddenCreator).path("error").path("code").asText());

    MvcResult malformed = postRestore(ADMIN, "k-malformed", "{not json");
    assertEquals(422, malformed.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(malformed).path("error").path("code").asText());

    ObjectNode missingExpected = mapper.createObjectNode();
    missingExpected.put("confirm", true);
    missingExpected.set("backup", backup);
    MvcResult missingExpectedResult =
        postRestore(ADMIN, "k-missing-sha", mapper.writeValueAsString(missingExpected));
    assertEquals(422, missingExpectedResult.getResponse().getStatus());
    assertEquals(
        "INVALID_OPERAND", json(missingExpectedResult).path("error").path("code").asText());
    assertTrue(body(missingExpectedResult).contains("expectedStateSha256"));

    MvcResult staleSha = postRestore(ADMIN, "k-stale", restoreBody(backup, "0".repeat(64), true));
    assertEquals(412, staleSha.getResponse().getStatus());
    assertEquals("REV_CONFLICT", json(staleSha).path("error").path("code").asText());
    assertTrue(body(staleSha).contains("expectedStateSha256"));

    MvcResult notConfirmed =
        postRestore(ADMIN, "k-confirm-false", restoreBody(backup, sha, false));
    assertEquals(422, notConfirmed.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", json(notConfirmed).path("error").path("code").asText());
    assertTrue(body(notConfirmed).contains("confirm"));

    ObjectNode noBackup = mapper.createObjectNode();
    noBackup.put("confirm", true);
    noBackup.put("expectedStateSha256", sha);
    MvcResult noBackupResult =
        postRestore(ADMIN, "k-no-backup", mapper.writeValueAsString(noBackup));
    assertEquals(422, noBackupResult.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(noBackupResult).path("error").path("code").asText());
    assertTrue(body(noBackupResult).contains("backup"));

    assertEquals(snapshot, store.snapshot(), "所有被拒请求必须零副作用");
  }

  @Test
  void restoreRejectsIncompatibleTamperedOrBrokenReferenceBackups() throws Exception {
    JsonNode original = json(getBackup(ADMIN));
    String sha = original.path("stateSha256").asText();
    PlatformStore.Snapshot snapshot = store.snapshot();

    ObjectNode side = original.deepCopy();
    side.put("side", "TEACHING");
    assertBackupRejected(side, sha, "backup.side", "VALIDATION_FAILED");

    ObjectNode format = original.deepCopy();
    format.put("format", "other-backup");
    assertBackupRejected(format, sha, "backup.format", "VALIDATION_FAILED");

    ObjectNode formatVersion = original.deepCopy();
    formatVersion.put("formatVersion", "2.0");
    assertBackupRejected(formatVersion, sha, "backup.formatVersion", "VALIDATION_FAILED");

    ObjectNode migrations = original.deepCopy();
    ((ObjectNode) migrations.get("migrations").get(0)).put("checksum", "0".repeat(64));
    assertBackupRejected(migrations, sha, "backup.migrations[0]", "VALIDATION_FAILED");

    ObjectNode counts = original.deepCopy();
    ((ObjectNode) counts.get("counts")).put("works", 99);
    assertBackupRejected(counts, sha, "backup.counts.works", "VALIDATION_FAILED");

    ObjectNode tamperedState = original.deepCopy();
    ((ObjectNode) tamperedState.get("state").get("works").get("sw1")).put("state", "BROKEN");
    assertBackupRejected(
        tamperedState, sha, "backup.stateSha256", "VALIDATION_FAILED");

    ObjectNode badDraftRef = original.deepCopy();
    ((ObjectNode) badDraftRef.get("state").get("drafts").get("d_1"))
        .put("workId", "w_missing");
    recomputeStateSha(badDraftRef);
    assertBackupRejected(
        badDraftRef, sha, "backup.state.drafts.d_1.workId", "VALIDATION_FAILED");

    ObjectNode badFinal = original.deepCopy();
    ((ObjectNode) badFinal.get("state").get("finalSnapshots").get("final_1"))
        .put("rRev", "R-OTHER");
    recomputeStateSha(badFinal);
    assertBackupRejected(
        badFinal, sha, "backup.state.works.sw2.rRev", "VALIDATION_FAILED");

    ObjectNode duplicateAudit = original.deepCopy();
    ((ObjectNode) duplicateAudit.get("state").get("auditEvents").get(1)).put("id", "evt_1");
    recomputeStateSha(duplicateAudit);
    assertBackupRejected(
        duplicateAudit, sha, "backup.state.auditEvents[1]", "VALIDATION_FAILED");

    ObjectNode oldPrefix = original.deepCopy();
    ((com.fasterxml.jackson.databind.node.ArrayNode) oldPrefix.get("migrations")).remove(1);
    // 旧前缀迁移（缺最新迁移）应被接受；但本用例只走校验不应真正恢复，因此仅验证校验不报迁移错。
    PlatformStore.State validated = backupService.validateBackup(oldPrefix);
    assertEquals(2, validated.works().size());

    assertEquals(snapshot, store.snapshot(), "所有被拒请求必须零副作用");
  }

  private void assertBackupRejected(
      JsonNode backup, String expectedSha, String detailField, String errorCode) throws Exception {
    MvcResult result =
        postRestore(ADMIN, "k-" + detailField, restoreBody(backup, expectedSha, true));
    assertEquals(422, result.getResponse().getStatus(), body(result));
    assertEquals(errorCode, json(result).path("error").path("code").asText(), body(result));
    assertTrue(body(result).contains(detailField), body(result));
  }

  private void recomputeStateSha(ObjectNode backup) {
    backup.put("stateSha256", backupService.canonicalStateSha256(backup.get("state")));
  }

  @Test
  void restoreRollsBackToBackupPreservesAuditsAndVersionRecordsAndReplaysIdempotently()
      throws Exception {
    JsonNode backup = json(getBackup(ADMIN));
    String backupSha = backup.path("stateSha256").asText();
    PlatformStore.Snapshot beforeRestoreSnapshot;

    // 备份后继续写入：新增工作项、改草稿、追加审计与版本记录
    WorkItem temp = new WorkItem("w_temp", "PENDING_CUT");
    temp.taskId = "t_1";
    store.putWork(temp);
    store.task("t_1").workIds.add("w_temp");
    store.draft("d_1").content = "备份后修改的草稿";
    store.appendAudit(
        new AuditEvent(
            "evt_10",
            ANNOT,
            "SAVE_DRAFT",
            "d_1",
            "备份后保存草稿",
            "2026-12-24T02:00:00Z",
            "OTHER",
            null,
            null));
    store.appendTransition(
        new TransitionRecord(
            "tr_2", "SAVE_DRAFT", "PENDING_ELEMENT_ANNOTATION", "PENDING_ELEMENT_ANNOTATION", ANNOT, "备份后"));
    beforeRestoreSnapshot = store.snapshot();

    String currentSha = currentStateSha();
    assertNotEquals(backupSha, currentSha);

    String body = restoreBody(backup, currentSha, true);
    MvcResult restored = postRestore(ADMIN, "restore-1", body);
    assertEquals(200, restored.getResponse().getStatus(), body(restored));
    JsonNode resp = json(restored);
    assertTrue(resp.path("restored").asBoolean());
    assertEquals("FORMAL", resp.path("side").asText());
    assertEquals(currentSha, resp.path("previousStateSha256").asText());
    assertEquals(backupSha, resp.path("backup").path("stateSha256").asText());
    assertEquals("1.0", resp.path("backup").path("formatVersion").asText());
    assertEquals("v1.30", resp.path("backup").path("contractVersion").asText());
    String auditEventId = resp.path("auditEventId").asText();
    assertEquals("evt_11", auditEventId);
    assertEquals(2, resp.path("counts").path("works").asInt());
    assertEquals(4, resp.path("counts").path("auditEvents").asInt());
    assertEquals(2, resp.path("counts").path("transitions").asInt());
    assertNotEquals(beforeRestoreSnapshot, store.snapshot());

    // 业务状态回到备份时点，锁定/版本标识/授予保持一致
    assertNull(store.work("w_temp"));
    assertEquals("原始草稿", store.draft("d_1").content);
    assertEquals("FINALIZED", store.work("sw2").state);
    assertEquals("R-01", store.work("sw2").rRev);
    assertEquals("final_1", store.work("sw2").finalId);
    assertEquals("pRev-1", store.work("sw2").activePRev);
    assertNotNull(store.finalSnapshot("final_1"));
    assertEquals("pRev-1", store.finalSnapshot("final_1").pRev);
    assertEquals("R-01", store.finalSnapshot("final_1").rRev);
    assertTrue(store.grant("grant_1").active());
    assertTrue(store.isActiveClassMember("g_1", "u_student"));
    assertEquals("g_1", store.release("rel_1").classId());

    // 审计与状态变更版本记录只追加合并：备份内 + 恢复前，按 id 去重且备份顺序在前
    List<String> auditIds = store.auditEvents().stream().map(AuditEvent::id).toList();
    assertTrue(auditIds.containsAll(List.of("evt_1", "evt_2", "evt_10", "evt_11")));
    assertEquals(List.of("evt_1", "evt_2", "evt_10", "evt_11"), auditIds);
    assertEquals(
        List.of("tr_1", "tr_2"), store.transitions().stream().map(TransitionRecord::transitionId).toList());

    AuditEvent restoreEvent =
        store.auditEvents().stream()
            .filter(e -> "SYSTEM_RESTORE".equals(e.action()))
            .findFirst()
            .orElseThrow();
    assertEquals(ADMIN, restoreEvent.actor());
    assertEquals("system", restoreEvent.objectId());
    assertEquals("OTHER", restoreEvent.category());
    assertTrue(restoreEvent.before() instanceof Map);
    assertTrue(restoreEvent.after() instanceof Map);
    assertEquals(currentSha, ((Map<?, ?>) restoreEvent.before()).get("stateSha256"));
    assertEquals(backupSha, ((Map<?, ?>) restoreEvent.after()).get("stateSha256"));

    // 幂等重放：同键同摘要返回同一回执且不再恢复/不增审计
    PlatformStore.Snapshot afterRestore = store.snapshot();
    MvcResult replay = postRestore(ADMIN, "restore-1", body);
    assertEquals(200, replay.getResponse().getStatus(), body(replay));
    assertEquals(resp, json(replay));
    assertEquals(afterRestore, store.snapshot());

    // 同键异摘要 409 KEY_REUSED
    String newSha = currentStateSha();
    MvcResult reused =
        postRestore(ADMIN, "restore-1", restoreBody(backup, newSha, true));
    assertEquals(409, reused.getResponse().getStatus(), body(reused));
    assertEquals("KEY_REUSED", json(reused).path("error").path("code").asText());

    // 新键但旧摘要 412 REV_CONFLICT；状态不变
    PlatformStore.Snapshot stable = store.snapshot();
    MvcResult stale = postRestore(ADMIN, "restore-2", restoreBody(backup, currentSha, true));
    assertEquals(412, stale.getResponse().getStatus(), body(stale));
    assertEquals("REV_CONFLICT", json(stale).path("error").path("code").asText());
    assertEquals(stable, store.snapshot());

    // 恢复后再次取备份可读回当前合并状态
    MvcResult fresh = getBackup(ADMIN);
    assertEquals(200, fresh.getResponse().getStatus(), body(fresh));
    JsonNode freshEnv = json(fresh);
    assertEquals(2, freshEnv.path("counts").path("works").asInt());
    assertEquals(4, freshEnv.path("counts").path("auditEvents").asInt());
    assertEquals(2, freshEnv.path("counts").path("transitions").asInt());
    assertEquals(afterRestore, store.snapshot());
  }
}
