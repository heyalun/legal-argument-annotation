package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.platform.db.PlatformStateCodec;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.PasswordHasher;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.ArrayList;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 管理员账号创建与维护（v1.29，FR-F14-09、设计 §8.4.1；R-ROLE-09、V-13）：
 * ACCOUNT_MANAGE 系统权限、不提供自助注册、创建/整份维护/重置密码的判定顺序与幂等回执、
 * If-Match 账号 ETag、PBKDF2-HMAC-SHA256 加盐哈希与明文零回显、密码策略、停用即时 401 与权限即时生效。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformAccountManagementTest {

  private static final String ADMIN = "u_admin";
  private static final String BASE = "/api/v1/annotation/system/accounts";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    store.putActor(
        new Actor(
            ADMIN,
            new LinkedHashSet<>(),
            null,
            new LinkedHashSet<>(Set.of("AUDIT_READ", "BACKUP_RESTORE", "ACCOUNT_MANAGE"))));
  }

  // ---------- 1. 创建账号：加盐哈希、明文零回显、审计与幂等回执 ----------

  @Test
  void createAccountStoresSaltedHashAndNeverLeaksSecrets() throws Exception {
    String body =
        "{\"userId\":\"u_new\",\"password\":\"Secret#123\","
            + "\"roles\":[\"TEACHER\",\"STUDENT\",\"TEACHER\"],\"classId\":\"L-01\","
            + "\"systemPermissions\":[\"AUDIT_READ\",\"AUDIT_READ\"]}";
    MvcResult res = postAccount("create-1", body);
    assertEquals(200, res.getResponse().getStatus());
    String raw = res.getResponse().getContentAsString();
    assertFalse(raw.contains("Secret#123"));
    assertFalse(raw.contains("pbkdf2_sha256"));
    assertFalse(raw.contains("passwordHash"));

    JsonNode view = mapper.readTree(raw);
    assertEquals("u_new", view.get("userId").asText());
    assertEquals(List.of("STUDENT", "TEACHER"), texts(view.get("roles")));
    assertEquals(List.of("AUDIT_READ"), texts(view.get("systemPermissions")));
    assertEquals("L-01", view.get("classId").asText());
    assertTrue(view.get("active").asBoolean());
    assertEquals(1, view.get("revision").asInt());
    assertEquals("\"1\"", view.get("etag").asText());
    assertEquals(ADMIN, view.get("createdBy").asText());
    assertEquals(ADMIN, view.get("updatedBy").asText());
    assertNotNull(view.get("createdAt").asText());
    assertNotNull(view.get("updatedAt").asText());
    assertNotNull(view.get("passwordUpdatedAt").asText());
    assertTrue(view.get("passwordUpdatedAt").asText().equals(view.get("createdAt").asText()));

    Actor stored = store.findActor("u_new").orElseThrow();
    String encoded = stored.passwordHash();
    assertNotNull(encoded);
    assertTrue(encoded.startsWith("pbkdf2_sha256$120000$"));
    assertFalse(encoded.contains("Secret#123"));
    assertTrue(PasswordHasher.matches("Secret#123", encoded));
    assertFalse(PasswordHasher.matches("Secret#124", encoded));
    assertEquals("\"1\"", stored.etag());
    assertTrue(stored.enabled());

    List<AuditEvent> audits = store.auditEvents();
    assertEquals(1, audits.size());
    AuditEvent createAudit = audits.get(0);
    assertEquals(ADMIN, createAudit.actor());
    assertEquals("CREATE_ACCOUNT", createAudit.action());
    assertEquals("u_new", createAudit.objectId());
    assertEquals("PERSONNEL_CHANGE", createAudit.category());
    assertNull(createAudit.before());
    assertEquals("u_new", ((Map<?, ?>) createAudit.after()).get("userId"));
    String auditJson = mapper.writeValueAsString(createAudit);
    assertFalse(auditJson.contains("Secret#123"));
    assertFalse(auditJson.contains("pbkdf2_sha256"));

    assertEquals(1, store.receiptCount());
    String receiptJson =
        mapper.writeValueAsString(
            store.findReceipt(ADMIN, "CREATE_ACCOUNT", "accounts", "create-1"));
    assertFalse(receiptJson.contains("Secret#123"));
    assertFalse(receiptJson.contains("pbkdf2_sha256"));

    // 新账号凭启用状态即可通过认证
    assertEquals(
        200,
        mvc.perform(get("/api/v1/annotation/notifications").header("X-Actor-Id", "u_new"))
            .andReturn()
            .getResponse()
            .getStatus());

    // 同一口令因随机盐得到不同哈希；缺省 roles/systemPermissions 为空、active 默认 true
    MvcResult res2 =
        postAccount("create-2", "{\"userId\":\"u_new2\",\"password\":\"Secret#123\"}");
    assertEquals(200, res2.getResponse().getStatus());
    JsonNode view2 = mapper.readTree(res2.getResponse().getContentAsString());
    assertEquals(List.of(), texts(view2.get("roles")));
    assertEquals(List.of(), texts(view2.get("systemPermissions")));
    assertTrue(view2.get("active").asBoolean());
    Actor stored2 = store.findActor("u_new2").orElseThrow();
    assertNotEquals(encoded, stored2.passwordHash());
    assertTrue(PasswordHasher.matches("Secret#123", stored2.passwordHash()));
  }

  // ---------- 2. 权限与认证：ACCOUNT_MANAGE 单列，拒绝零副作用 ----------

  @Test
  void nonAdminIsDeniedWithoutSideEffects() throws Exception {
    store.putActor(
        new Actor(
            "u_auditor",
            new LinkedHashSet<>(Set.of("TASK_CREATOR", "PROPOSITION_ADJUDICATOR", "TEACHER")),
            null,
            new LinkedHashSet<>(Set.of("AUDIT_READ", "BACKUP_RESTORE"))));

    assertError(mvc.perform(get(BASE)).andReturn(), 401, "UNAUTHENTICATED");

    assertError(
        mvc.perform(get(BASE).header("X-Actor-Id", "u_auditor")).andReturn(),
        403,
        "SCOPE_DENIED");
    String deniedRaw =
        mvc.perform(get(BASE).header("X-Actor-Id", "u_auditor"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertFalse(deniedRaw.contains("u_auditor"));
    assertFalse(deniedRaw.contains("password"));
    assertError(
        postAccountAs(
            "u_auditor",
            "deny-1",
            "{\"userId\":\"u_x\",\"password\":\"Password#1\"}"),
        403,
        "SCOPE_DENIED");
    assertError(
        putAccountAs(
            "u_auditor",
            "u_auditor",
            "deny-2",
            "\"1\"",
            "{\"roles\":[],\"systemPermissions\":[],\"active\":true}"),
        403,
        "SCOPE_DENIED");
    assertError(
        resetPasswordAs(
            "u_auditor",
            "u_auditor",
            "deny-3",
            "\"1\"",
            "{\"password\":\"NewPass#1\"}"),
        403,
        "SCOPE_DENIED");

    // 管理员缺少 Idempotency-Key：400 且零副作用
    assertError(
        mvc.perform(
                post(BASE)
                    .header("X-Actor-Id", ADMIN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"userId\":\"u_x\",\"password\":\"Password#1\"}"))
            .andReturn(),
        400,
        "IDEMPOTENCY_KEY_REQUIRED");

    // 管理员可读列表
    assertEquals(
        200,
        mvc.perform(get(BASE).header("X-Actor-Id", ADMIN)).andReturn().getResponse().getStatus());

    assertTrue(store.auditEvents().isEmpty());
    assertEquals(0, store.receiptCount());
    assertEquals(2, store.actors().size());
    assertTrue(store.findActor("u_x").isEmpty());
    assertEquals(1, store.findActor("u_auditor").orElseThrow().revision());
  }

  // ---------- 3. 整份维护：列表、If-Match、即时生效、幂等重放 ----------

  @Test
  void updateAccountReplacesWholesaleWithImmediateEffect() throws Exception {
    JsonNode createdView = createAccount("u_target", "TargetPass#1", "[\"TEACHER\"]", "[]");
    String passwordUpdatedAt = createdView.get("passwordUpdatedAt").asText();
    String createdAt = createdView.get("createdAt").asText();

    MvcResult listRes = mvc.perform(get(BASE).header("X-Actor-Id", ADMIN)).andReturn();
    assertEquals(200, listRes.getResponse().getStatus());
    String listRaw = listRes.getResponse().getContentAsString();
    assertFalse(listRaw.contains("pbkdf2_sha256"));
    assertFalse(listRaw.contains("TargetPass#1"));
    assertFalse(listRaw.contains("passwordHash"));
    JsonNode list = mapper.readTree(listRaw);
    assertEquals(2, list.get("total").asInt());
    assertEquals("u_admin", list.get("accounts").get(0).get("userId").asText());
    assertEquals("u_target", list.get("accounts").get(1).get("userId").asText());

    String updateBody =
        "{\"roles\":[\"STUDENT\"],\"classId\":\"L-02\","
            + "\"systemPermissions\":[\"AUDIT_READ\"],\"active\":true}";

    // 缺少 If-Match → 428；过期 ETag → 412
    assertError(
        putAccount("u_target", "upd-0", null, updateBody), 428, "PRECONDITION_REQUIRED");
    assertError(
        putAccount(
            "u_target",
            "upd-00",
            "\"9\"",
            "{\"roles\":[],\"systemPermissions\":[],\"active\":true}"),
        412,
        "REV_CONFLICT");

    // 未知字段 password、非法角色 GM-C、缺必填字段 → 422 INVALID_OPERAND
    assertError(
        putAccount(
            "u_target",
            "upd-1",
            "\"1\"",
            "{\"roles\":[],\"systemPermissions\":[],\"active\":true,\"password\":\"Hack#1234\"}"),
        422,
        "INVALID_OPERAND");
    assertError(
        putAccount(
            "u_target", "upd-2", "\"1\"", "{\"roles\":[\"GM-C\"],\"systemPermissions\":[],\"active\":true}"),
        422,
        "INVALID_OPERAND");
    assertError(
        putAccount("u_target", "upd-3", "\"1\"", "{\"roles\":[]}"), 422, "INVALID_OPERAND");

    // 合法整份替换 → rev 2
    MvcResult ok = putAccount("u_target", "upd-4", "\"1\"", updateBody);
    assertEquals(200, ok.getResponse().getStatus());
    JsonNode updated = mapper.readTree(ok.getResponse().getContentAsString());
    assertEquals(List.of("STUDENT"), texts(updated.get("roles")));
    assertEquals("L-02", updated.get("classId").asText());
    assertEquals(List.of("AUDIT_READ"), texts(updated.get("systemPermissions")));
    assertTrue(updated.get("active").asBoolean());
    assertEquals(2, updated.get("revision").asInt());
    assertEquals("\"2\"", updated.get("etag").asText());
    assertEquals(createdAt, updated.get("createdAt").asText());
    assertEquals(ADMIN, updated.get("createdBy").asText());
    assertEquals(passwordUpdatedAt, updated.get("passwordUpdatedAt").asText());
    assertEquals(ADMIN, updated.get("updatedBy").asText());

    Actor stored = store.findActor("u_target").orElseThrow();
    assertEquals(2, stored.revision());
    assertEquals(passwordUpdatedAt, stored.passwordUpdatedAt());
    assertTrue(PasswordHasher.matches("TargetPass#1", stored.passwordHash()));

    // 权限变更立即生效（V-05）：获得 AUDIT_READ 后可读审计
    assertEquals(
        200,
        mvc.perform(get("/api/v1/annotation/audit-events").header("X-Actor-Id", "u_target"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(2, store.auditEvents().size());
    AuditEvent updateAudit = store.auditEvents().get(1);
    assertEquals("UPDATE_ACCOUNT", updateAudit.action());
    assertEquals("PERSONNEL_CHANGE", updateAudit.category());
    assertEquals("u_target", updateAudit.objectId());
    assertNotNull(updateAudit.before());
    assertNotNull(updateAudit.after());

    // 幂等重放：同一键同一请求体返回缓存响应、不新增审计
    MvcResult replay = putAccount("u_target", "upd-4", "\"1\"", updateBody);
    assertEquals(200, replay.getResponse().getStatus());
    assertEquals(
        2,
        mapper.readTree(replay.getResponse().getContentAsString()).get("revision").asInt());
    assertEquals(2, store.auditEvents().size());
    assertEquals(2, store.findActor("u_target").orElseThrow().revision());

    // 同一键不同请求体 → 409 KEY_REUSED
    assertError(
        putAccount(
            "u_target", "upd-4", "\"1\"", "{\"roles\":[],\"systemPermissions\":[],\"active\":true}"),
        409,
        "KEY_REUSED");

    // 新键 + 新 ETag 再次整份替换 → rev 3，权限撤销立即生效
    MvcResult rev3 =
        putAccount(
            "u_target", "upd-5", "\"2\"", "{\"roles\":[],\"systemPermissions\":[],\"active\":true}");
    assertEquals(200, rev3.getResponse().getStatus());
    assertEquals(
        3, mapper.readTree(rev3.getResponse().getContentAsString()).get("revision").asInt());
    assertEquals(
        403,
        mvc.perform(get("/api/v1/annotation/audit-events").header("X-Actor-Id", "u_target"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(3, store.auditEvents().size());
    assertNull(store.findActor("u_target").orElseThrow().classId());
  }

  // ---------- 4. 重置密码：策略、加盐换哈希、幂等、边界 ----------

  @Test
  void resetPasswordHashesNewSecretAndKeepsOtherFields() throws Exception {
    createAccount("u_pwd", "OldPass#1", "[\"TEACHER\"]", "[\"AUDIT_READ\"]");
    Actor before = store.findActor("u_pwd").orElseThrow();
    String oldHash = before.passwordHash();

    assertError(
        resetPassword("u_pwd", "r-0", null, "{\"password\":\"NewPass#2\"}"),
        428,
        "PRECONDITION_REQUIRED");
    assertError(
        resetPassword("u_pwd", "r-00", "\"7\"", "{\"password\":\"NewPass#2\"}"),
        412,
        "REV_CONFLICT");

    assertError(resetPassword("u_pwd", "r-1", "\"1\"", "{\"extra\":1}"), 422, "INVALID_OPERAND");
    assertError(
        resetPassword("u_pwd", "r-2", "\"1\"", "{\"password\":\"NewPass#2\",\"active\":false}"),
        422,
        "INVALID_OPERAND");
    assertError(
        resetPassword("u_pwd", "r-3", "\"1\"", "{\"password\":\"Abc1234\"}"),
        422,
        "VALIDATION_FAILED");
    assertError(
        resetPassword("u_pwd", "r-4", "\"1\"", "{\"password\":\"        \"}"),
        422,
        "VALIDATION_FAILED");
    assertError(
        resetPassword("u_pwd", "r-5", "\"1\"", "{\"password\":\"" + "x".repeat(129) + "\"}"),
        422,
        "VALIDATION_FAILED");
    assertEquals(oldHash, store.findActor("u_pwd").orElseThrow().passwordHash());
    assertEquals(1, store.auditEvents().size());

    String newBody = "{\"password\":\"NewPass#2\"}";
    MvcResult ok = resetPassword("u_pwd", "r-6", "\"1\"", newBody);
    assertEquals(200, ok.getResponse().getStatus());
    String raw = ok.getResponse().getContentAsString();
    assertFalse(raw.contains("NewPass#2"));
    assertFalse(raw.contains("pbkdf2_sha256"));
    JsonNode view = mapper.readTree(raw);
    assertEquals(2, view.get("revision").asInt());
    assertEquals("\"2\"", view.get("etag").asText());
    assertEquals(List.of("TEACHER"), texts(view.get("roles")));
    assertEquals(List.of("AUDIT_READ"), texts(view.get("systemPermissions")));
    assertTrue(view.get("active").asBoolean());
    assertEquals(ADMIN, view.get("updatedBy").asText());
    assertEquals(before.createdAt(), view.get("createdAt").asText());
    assertEquals(before.createdBy(), view.get("createdBy").asText());

    Actor after = store.findActor("u_pwd").orElseThrow();
    assertNotEquals(oldHash, after.passwordHash());
    assertTrue(PasswordHasher.matches("NewPass#2", after.passwordHash()));
    assertFalse(PasswordHasher.matches("OldPass#1", after.passwordHash()));
    assertTrue(after.passwordHash().startsWith("pbkdf2_sha256$120000$"));
    assertNotNull(after.passwordUpdatedAt());

    AuditEvent resetAudit = store.auditEvents().get(store.auditEvents().size() - 1);
    assertEquals("RESET_ACCOUNT_PASSWORD", resetAudit.action());
    assertEquals("PERSONNEL_CHANGE", resetAudit.category());
    assertEquals("u_pwd", resetAudit.objectId());
    assertNotNull(resetAudit.before());
    assertNotNull(resetAudit.after());
    String auditJson = mapper.writeValueAsString(resetAudit);
    assertFalse(auditJson.contains("NewPass#2"));
    assertFalse(auditJson.contains("OldPass#1"));
    assertFalse(auditJson.contains("pbkdf2_sha256"));
    assertFalse(
        mapper
            .writeValueAsString(store.findReceipt(ADMIN, "RESET_ACCOUNT_PASSWORD", "u_pwd", "r-6"))
            .contains("NewPass#2"));

    // 同密码再次重置：新随机盐得到不同哈希、revision 再增
    MvcResult ok2 = resetPassword("u_pwd", "r-7", "\"2\"", newBody);
    assertEquals(200, ok2.getResponse().getStatus());
    Actor second = store.findActor("u_pwd").orElseThrow();
    assertEquals(3, second.revision());
    assertNotEquals(after.passwordHash(), second.passwordHash());
    assertTrue(PasswordHasher.matches("NewPass#2", second.passwordHash()));

    // 边界：8 个码点（含 8 个 emoji）与 128 个码点可通过
    assertEquals(
        200,
        resetPassword("u_pwd", "r-8", "\"3\"", "{\"password\":\"Abcd1234\"}")
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        resetPassword(
                "u_pwd",
                "r-9",
                "\"4\"",
                "{\"password\":\"\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\"}")
            .getResponse()
            .getStatus());
    String unicodePwd =
        "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00";
    assertTrue(PasswordHasher.matches(unicodePwd, store.findActor("u_pwd").orElseThrow().passwordHash()));
    assertEquals(
        200,
        resetPassword("u_pwd", "r-10", "\"5\"", "{\"password\":\"" + "y".repeat(128) + "\"}")
            .getResponse()
            .getStatus());
    assertTrue(
        PasswordHasher.matches(
            "y".repeat(128), store.findActor("u_pwd").orElseThrow().passwordHash()));
    Actor finalActor = store.findActor("u_pwd").orElseThrow();
    assertEquals(6, finalActor.revision());

    // 旧幂等键重放仍返回原缓存响应（rev 2），不改动当前哈希与 revision
    MvcResult oldReplay = resetPassword("u_pwd", "r-6", "\"1\"", newBody);
    assertEquals(200, oldReplay.getResponse().getStatus());
    assertEquals(
        2,
        mapper.readTree(oldReplay.getResponse().getContentAsString()).get("revision").asInt());
    assertEquals(6, store.findActor("u_pwd").orElseThrow().revision());
    assertEquals(
        finalActor.passwordHash(), store.findActor("u_pwd").orElseThrow().passwordHash());
    // 1 次创建 + 5 次重置，共 6 条审计
    assertEquals(6, store.auditEvents().size());
    assertEquals(
        5,
        store.auditEvents().stream()
            .filter(e -> e.action().equals("RESET_ACCOUNT_PASSWORD"))
            .count());
  }

  // ---------- 5. 创建/维护的输入校验与 404 ----------

  @Test
  void validationErrorsAndMissingTargetsHaveNoSideEffects() throws Exception {
    createAccount("u_dup", "DupPass#12", "[]", "[]");
    int actorsAfterCreate = store.actors().size();
    int auditsAfterCreate = store.auditEvents().size();
    int receiptsAfterCreate = store.receiptCount();

    assertError(
        postAccount("dup-1", "{\"userId\":\"u_dup\",\"password\":\"DupPass#12\"}"),
        422,
        "VALIDATION_FAILED");
    assertError(
        postAccount("bad-id", "{\"userId\":\"bad id!\",\"password\":\"ValidPass#1\"}"),
        422,
        "INVALID_OPERAND");
    assertError(
        postAccount("no-id", "{\"password\":\"ValidPass#1\"}"), 422, "INVALID_OPERAND");
    assertError(
        postAccount(
            "bad-perm",
            "{\"userId\":\"u_zz\",\"password\":\"ValidPass#1\",\"systemPermissions\":[\"SUPER_ADMIN\"]}"),
        422,
        "INVALID_OPERAND");
    assertError(
        postAccount(
            "bad-field",
            "{\"userId\":\"u_zz\",\"password\":\"ValidPass#1\",\"email\":\"a@b.c\"}"),
        422,
        "INVALID_OPERAND");
    assertError(postAccount("no-pwd", "{\"userId\":\"u_zz\"}"), 422, "INVALID_OPERAND");
    assertError(
        postAccount("pwd-num", "{\"userId\":\"u_zz\",\"password\":12345678}"),
        422,
        "INVALID_OPERAND");
    assertError(
        postAccount("short-pwd", "{\"userId\":\"u_zz\",\"password\":\"Abc1234\"}"),
        422,
        "VALIDATION_FAILED");
    assertError(
        postAccount("blank-pwd", "{\"userId\":\"u_zz\",\"password\":\"         \"}"),
        422,
        "VALIDATION_FAILED");
    assertError(
        postAccount(
            "bad-active", "{\"userId\":\"u_zz\",\"password\":\"ValidPass#1\",\"active\":\"yes\"}"),
        422,
        "INVALID_OPERAND");

    // 不存在目标：404 NOT_VISIBLE（维护与重置）
    assertError(
        putAccount(
            "u_ghost", "ghost-1", "\"1\"", "{\"roles\":[],\"systemPermissions\":[],\"active\":true}"),
        404,
        "NOT_VISIBLE");
    assertError(
        resetPassword("u_ghost", "ghost-2", "\"1\"", "{\"password\":\"ValidPass#1\"}"),
        404,
        "NOT_VISIBLE");

    assertEquals(actorsAfterCreate, store.actors().size());
    assertEquals(auditsAfterCreate, store.auditEvents().size());
    assertEquals(receiptsAfterCreate, store.receiptCount());
    assertTrue(store.findActor("u_zz").isEmpty());
  }

  // ---------- 6. 停用即时 401、管理员维护自身与权限恢复 ----------

  @Test
  void deactivationAndSelfMaintenanceTakeEffectImmediately() throws Exception {
    createAccount("u_off", "OffPass#12", "[\"STUDENT\"]", "[]");
    assertEquals(
        200,
        mvc.perform(get("/api/v1/annotation/notifications").header("X-Actor-Id", "u_off"))
            .andReturn()
            .getResponse()
            .getStatus());

    MvcResult disabled =
        putAccount(
            "u_off",
            "off-1",
            "\"1\"",
            "{\"roles\":[\"STUDENT\"],\"systemPermissions\":[],\"active\":false}");
    assertEquals(200, disabled.getResponse().getStatus());
    assertFalse(
        mapper.readTree(disabled.getResponse().getContentAsString()).get("active").asBoolean());
    assertError(
        mvc.perform(get("/api/v1/annotation/notifications").header("X-Actor-Id", "u_off"))
            .andReturn(),
        401,
        "UNAUTHENTICATED");

    // 管理员维护自身：先授予第二个管理员，再移除自己的 ACCOUNT_MANAGE
    createAccount("u_admin2", "Admin2Pass#1", "[]", "[\"ACCOUNT_MANAGE\"]");
    MvcResult selfRemove =
        putAccount(
            ADMIN,
            "self-1",
            "\"1\"",
            "{\"roles\":[],\"systemPermissions\":[\"AUDIT_READ\",\"BACKUP_RESTORE\"],\"active\":true}");
    assertEquals(200, selfRemove.getResponse().getStatus());
    assertEquals(
        2, mapper.readTree(selfRemove.getResponse().getContentAsString()).get("revision").asInt());
    assertError(
        mvc.perform(get(BASE).header("X-Actor-Id", ADMIN)).andReturn(), 403, "SCOPE_DENIED");

    // 另一管理员把 ACCOUNT_MANAGE 加回，立即恢复
    MvcResult restore =
        putAccountAs(
            "u_admin2",
            ADMIN,
            "admin2-1",
            "\"2\"",
            "{\"roles\":[],\"systemPermissions\":[\"AUDIT_READ\",\"BACKUP_RESTORE\",\"ACCOUNT_MANAGE\"],\"active\":true}");
    assertEquals(200, restore.getResponse().getStatus());
    assertEquals(
        200,
        mvc.perform(get(BASE).header("X-Actor-Id", ADMIN)).andReturn().getResponse().getStatus());

    // 停用目标重新启用后可再次认证
    assertEquals(
        200,
        putAccount(
                "u_off", "off-2", "\"2\"", "{\"roles\":[],\"systemPermissions\":[],\"active\":true}")
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        mvc.perform(get("/api/v1/annotation/notifications").header("X-Actor-Id", "u_off"))
            .andReturn()
            .getResponse()
            .getStatus());
  }

  // ---------- 7. 旧持久化状态兼容：缺省字段按启用、revision 1 处理 ----------

  @Test
  void legacyPersistedActorDefaultsToEnabledRevisionOne() {
    ObjectMapper om = JsonMapper.builder().findAndAddModules().build();
    PlatformStateCodec codec = new PlatformStateCodec(om);
    String legacyState = "{\"actors\":{\"u_old\":{\"id\":\"u_old\",\"roles\":[\"TEACHER\"]}}}";
    PlatformStore restored = new PlatformStore();
    restored.restoreState(codec.decode(legacyState));
    Actor legacy = restored.findActor("u_old").orElseThrow();
    assertTrue(legacy.enabled());
    assertEquals(1, legacy.revision());
    assertEquals("\"1\"", legacy.etag());
    assertNull(legacy.passwordHash());
  }

  // ---------- helpers ----------

  private JsonNode createAccount(String userId, String password, String roles, String perms)
      throws Exception {
    String json =
        "{\"userId\":\""
            + userId
            + "\",\"password\":\""
            + password
            + "\",\"roles\":"
            + roles
            + ",\"systemPermissions\":"
            + perms
            + "}";
    MvcResult res = postAccount("create-" + userId, json);
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString());
    return mapper.readTree(res.getResponse().getContentAsString());
  }

  private MvcResult postAccount(String key, String body) throws Exception {
    return postAccountAs(ADMIN, key, body);
  }

  private MvcResult postAccountAs(String actor, String key, String body) throws Exception {
    return mvc.perform(
            post(BASE)
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();
  }

  private MvcResult putAccount(String userId, String key, String ifMatch, String body)
      throws Exception {
    return putAccountAs(ADMIN, userId, key, ifMatch, body);
  }

  private MvcResult putAccountAs(
      String actor, String userId, String key, String ifMatch, String body) throws Exception {
    MockHttpServletRequestBuilder req =
        put(BASE + "/" + userId)
            .header("X-Actor-Id", actor)
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (ifMatch != null) {
      req.header("If-Match", ifMatch);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult resetPassword(String userId, String key, String ifMatch, String body)
      throws Exception {
    return resetPasswordAs(ADMIN, userId, key, ifMatch, body);
  }

  private MvcResult resetPasswordAs(
      String actor, String userId, String key, String ifMatch, String body) throws Exception {
    MockHttpServletRequestBuilder req =
        post(BASE + "/" + userId + "/password-resets")
            .header("X-Actor-Id", actor)
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (ifMatch != null) {
      req.header("If-Match", ifMatch);
    }
    return mvc.perform(req).andReturn();
  }

  private void assertError(MvcResult res, int status, String code) throws Exception {
    String raw = res.getResponse().getContentAsString();
    assertEquals(status, res.getResponse().getStatus(), raw);
    JsonNode body = mapper.readTree(raw);
    assertEquals(code, body.path("error").path("code").asText(), raw);
  }

  private static List<String> texts(JsonNode array) {
    List<String> out = new ArrayList<>();
    for (JsonNode n : array) {
      out.add(n.asText());
    }
    return out;
  }
}
