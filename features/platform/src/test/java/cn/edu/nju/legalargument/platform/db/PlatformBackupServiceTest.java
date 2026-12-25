package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * PlatformBackupService 单元测试（v1.28）：读回失败回滚 + 失败审计保留原状态、迁移前缀与跨侧拒绝。
 */
class PlatformBackupServiceTest {

  private PlatformStore store;
  private PlatformStateCodec codec;
  private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    mapper = JsonMapper.builder().findAndAddModules().build();
    codec = new PlatformStateCodec(mapper);
    store = new PlatformStore();
    store.putActor(
        new Actor(
            "u_admin",
            new LinkedHashSet<>(),
            null,
            new LinkedHashSet<>(Set.of("BACKUP_RESTORE", "AUDIT_READ"))));
    Task task = new Task("t_1");
    task.name = "服务测试任务";
    task.status = "PUBLISHED";
    task.createdBy = "u_admin";
    task.workIds = new ArrayList<>(List.of("w_1"));
    store.putTask(task);
    WorkItem work = new WorkItem("w_1", "PENDING_ELEMENT_ANNOTATION");
    work.taskId = "t_1";
    work.docId = "doc_1";
    work.dRev = "D-01";
    work.gRev = "G-01";
    work.unifiedCutVersion = "c_1";
    store.putWork(work);
    store.appendAudit(
        new AuditEvent(
            "evt_1",
            "u_admin",
            "SEED",
            "w_1",
            "初始事件",
            "2026-12-24T00:00:00Z",
            "OTHER",
            null,
            null));
  }

  private static IsolationGuard guard(String side) {
    MockEnvironment env = new MockEnvironment();
    if (side != null) {
      env.setProperty(IsolationGuard.SIDE_PROPERTY, side);
    }
    return new IsolationGuard(env);
  }

  @Test
  void readbackFailureRollsBackOriginalStateAndKeepsFailureAudit() {
    PlatformBackupService normal =
        new PlatformBackupService(store, codec, guard(null), null, mapper);
    Map<String, Object> backupMap = normal.createBackup("u_admin");
    JsonNode backup = mapper.valueToTree(backupMap);
    String currentSha = normal.currentStateSha256();

    PlatformStore.Snapshot beforeSnapshot = store.snapshot();
    int auditsBefore = store.auditEvents().size();
    long seqBefore = store.exportState().sequence();

    // 模拟应用后读回不一致（工作项被破坏）
    PlatformBackupService failing =
        new PlatformBackupService(
            store,
            codec,
            guard(null),
            null,
            mapper,
            state -> {
              store.restoreState(state);
              store.work("w_1").state = "CORRUPTED_BY_READBACK_TEST";
            });
    ApiException error =
        assertThrows(
            ApiException.class, () -> failing.restore(backup, currentSha, "u_admin"));
    assertEquals("WRITE_UNAVAILABLE", error.code());
    assertTrue(error.messageOverride() != null && error.messageOverride().contains("读回核验"));
    assertNotNull(error.details());
    assertFalse(error.details().isEmpty());
    assertEquals("backup.state", error.details().get(0).field());

    // 回滚保留恢复前可靠状态（业务快照一致；仅追加失败审计与序号）
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work("w_1").state);
    assertEquals(beforeSnapshot.works(), store.snapshot().works());
    assertEquals(beforeSnapshot.drafts(), store.snapshot().drafts());
    assertEquals(beforeSnapshot.receipts(), store.snapshot().receipts());
    assertEquals(beforeSnapshot.finalSnapshots(), store.snapshot().finalSnapshots());
    assertEquals(auditsBefore + 1, store.auditEvents().size());

    AuditEvent failure = store.auditEvents().get(store.auditEvents().size() - 1);
    assertEquals("SYSTEM_RESTORE_FAILED", failure.action());
    assertEquals("u_admin", failure.actor());
    assertEquals("system", failure.objectId());
    assertEquals("OTHER", failure.category());
    assertTrue(failure.detail().contains("回滚"));
    assertTrue(failure.before() instanceof Map);
    assertEquals(currentSha, ((Map<?, ?>) failure.before()).get("stateSha256"));
    assertEquals(null, failure.after());
    assertTrue(store.auditEvents().stream().noneMatch(e -> "SYSTEM_RESTORE".equals(e.action())));

    // 序号含失败事件且不回退，后续事件 ID 不冲突
    assertTrue(store.exportState().sequence() > seqBefore);
    String nextId = store.nextId("evt");
    assertFalse(nextId.equals(failure.id()));
    assertTrue(store.auditEvents().stream().noneMatch(e -> nextId.equals(e.id())));
  }

  @Test
  void teachingBackupCarriesTeachingMigrationsAndCrossSideOrMigrationMismatchIsRejected() {
    PlatformBackupService formal =
        new PlatformBackupService(store, codec, guard(null), null, mapper);
    PlatformBackupService teaching =
        new PlatformBackupService(store, codec, guard("TEACHING"), null, mapper);

    Map<String, Object> envelope = teaching.createBackup("u_admin");
    assertEquals("TEACHING", envelope.get("side"));
    assertEquals(4, ((List<?>) envelope.get("migrations")).size());
    assertEquals(1, teaching.validateBackup(mapper.valueToTree(envelope)).works().size());

    // 跨侧备份拒绝
    ApiException sideError =
        assertThrows(
            ApiException.class, () -> formal.validateBackup(mapper.valueToTree(envelope)));
    assertEquals("VALIDATION_FAILED", sideError.code());
    assertTrue(sideError.details().stream().anyMatch(d -> "backup.side".equals(d.field())));

    // 旧迁移前缀（缺少最新迁移）可被当前部署接受（模拟部署升级后恢复旧备份）
    ObjectNode oldPrefix = mapper.valueToTree(envelope);
    ((ArrayNode) oldPrefix.get("migrations")).remove(3);
    assertEquals(1, teaching.validateBackup(oldPrefix).works().size());

    // 迁移清单超前/多出条目被拒绝
    ObjectNode ahead = mapper.valueToTree(envelope);
    ArrayNode ms = (ArrayNode) ahead.get("migrations");
    ms.add(ms.get(0).deepCopy());
    ApiException aheadError =
        assertThrows(ApiException.class, () -> teaching.validateBackup(ahead));
    assertEquals("VALIDATION_FAILED", aheadError.code());
    assertTrue(aheadError.details().stream().anyMatch(d -> "backup.migrations".equals(d.field())));

    // 迁移校验和变化被拒绝
    ObjectNode changed = mapper.valueToTree(envelope);
    ((ObjectNode) changed.get("migrations").get(1)).put("checksum", "0".repeat(64));
    ApiException changedError =
        assertThrows(ApiException.class, () -> teaching.validateBackup(changed));
    assertEquals("VALIDATION_FAILED", changedError.code());
    assertTrue(changedError.details().stream().anyMatch(d -> "backup.migrations[1]".equals(d.field())));
  }
}
