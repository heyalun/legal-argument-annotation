package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.TeachingGrant;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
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
 * 教学班级成员授予管理（v1.27，设计 §6.4 授权与恢复、UC V1.1 §5.3 UC04、FR-F14-08、FR-F16-01）：
 * 仅目标班级任课教师且当前持 TEACHER 角色可授予；原授予人可撤回且只影响指定 grantId；独立授予并存；
 * 有效成员资格即时生效；授予/撤回写 PERSONNEL_CHANGE 审计（before/after 含 classMemberActive）；拒绝零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformTeachingGrantTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("u_teacher_a", null, "TEACHER");
    putActor("u_teacher_b", null, "TEACHER");
    putActor("u_student_a", "CLASS_A", "STUDENT");
    putActor("u_student_out", "CLASS_A", "STUDENT");
    putActor("u_student_baseline_off", "CLASS_A", "STUDENT");
    putActor("u_student_other", "CLASS_B", "STUDENT");
    putActor("u_annotator_a", "CLASS_A", "PROPOSITION_ANNOTATOR");
    putActor("u_teacher_student", "CLASS_A", "TEACHER", "STUDENT");

    store.putClassGroup(new ClassGroup("CLASS_A", "班级A", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_B", "班级B", "u_teacher_b"));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_baseline_off", false));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_other", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_annotator_a", true));

    store.putRelease(new Release("l_a_01", "CLASS_A", "班级A练习"));
    store.putRelease(new Release("l_b_01", "CLASS_B", "班级B练习"));
  }

  private void putActor(String id, String classId, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), classId));
  }

  private MvcResult createGrant(String actor, String key, String body) throws Exception {
    var req = post("/api/v1/teaching/grants").contentType(MediaType.APPLICATION_JSON).content(body);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult revokeGrant(String actor, String grantId, String key, String body)
      throws Exception {
    var req =
        post("/api/v1/teaching/grants/" + grantId + "/revoke")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult getRelease(String releaseId, String actor) throws Exception {
    return mvc.perform(get("/api/v1/teaching/releases/" + releaseId).header("X-Actor-Id", actor))
        .andReturn();
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String errorCode(MvcResult result) throws Exception {
    return json(result).path("error").path("code").asText();
  }

  private static String createBody(String groupId, String userId, String reason) {
    StringBuilder sb = new StringBuilder("{\"groupId\":\"").append(groupId).append("\",\"userId\":\"")
        .append(userId).append("\"");
    if (reason != null) {
      sb.append(",\"reason\":\"").append(reason).append("\"");
    }
    return sb.append("}").toString();
  }

  @Test
  void teacherGrantsIndependentGrantsAndRevocationOnlyAffectsSelected() throws Exception {
    PlatformStore.Snapshot baseline = store.snapshot();
    assertEquals(404, getRelease("l_a_01", "u_student_out").getResponse().getStatus());

    MvcResult first = createGrant("u_teacher_a", "k-g1", createBody("CLASS_A", "u_student_out", "补录"));
    assertEquals(200, first.getResponse().getStatus(), first.getResponse().getContentAsString());
    JsonNode g1 = json(first);
    String grant1 = g1.path("grantId").asText();
    assertTrue(grant1.startsWith("grant_"), grant1);
    assertEquals("CLASS_A", g1.path("groupId").asText());
    assertEquals("u_student_out", g1.path("userId").asText());
    assertEquals("CLASS_MEMBER", g1.path("scope").asText());
    assertEquals("u_teacher_a", g1.path("grantedBy").asText());
    assertTrue(g1.path("active").asBoolean());
    assertTrue(g1.path("revokedBy").isNull());
    assertTrue(g1.path("revokedAt").isNull());
    assertEquals("补录", g1.path("reason").asText());
    assertTrue(g1.path("revocationReason").isNull());
    assertEquals(1, g1.path("revision").asInt());
    assertEquals("\"1\"", g1.path("etag").asText());
    assertTrue(g1.path("classMemberActive").asBoolean());
    assertEquals(200, getRelease("l_a_01", "u_student_out").getResponse().getStatus(), "授予即时生效");

    MvcResult second =
        createGrant("u_teacher_a", "k-g2", createBody("CLASS_A", "u_student_out", "再次授予"));
    assertEquals(200, second.getResponse().getStatus(), second.getResponse().getContentAsString());
    String grant2 = json(second).path("grantId").asText();
    assertFalse(grant1.equals(grant2), "同一 (groupId,userId,scope) 可并存独立授予");

    MvcResult revoke1 =
        revokeGrant("u_teacher_a", grant1, "k-r1", "{\"reason\":\"撤回第一条\"}");
    assertEquals(200, revoke1.getResponse().getStatus(), revoke1.getResponse().getContentAsString());
    JsonNode revoked1 = json(revoke1);
    assertEquals(grant1, revoked1.path("grantId").asText());
    assertFalse(revoked1.path("active").asBoolean());
    assertEquals("u_teacher_a", revoked1.path("revokedBy").asText());
    assertFalse(revoked1.path("revokedAt").isNull());
    assertEquals("撤回第一条", revoked1.path("revocationReason").asText());
    assertEquals(2, revoked1.path("revision").asInt());
    assertEquals("\"2\"", revoked1.path("etag").asText());
    assertTrue(revoked1.path("classMemberActive").asBoolean(), "另一独立授予仍有效");
    assertEquals(200, getRelease("l_a_01", "u_student_out").getResponse().getStatus());

    MvcResult revoke2 = revokeGrant("u_teacher_a", grant2, "k-r2", "{}");
    assertEquals(200, revoke2.getResponse().getStatus(), revoke2.getResponse().getContentAsString());
    JsonNode revoked2 = json(revoke2);
    assertFalse(revoked2.path("active").asBoolean());
    assertFalse(revoked2.path("classMemberActive").asBoolean());
    assertTrue(revoked2.path("revokeReason").isMissingNode());
    assertTrue(revoked2.path("revocationReason").isNull());
    assertEquals(404, getRelease("l_a_01", "u_student_out").getResponse().getStatus(), "全部撤回后即时失效");

    TeachingGrant stored1 = store.grant(grant1);
    assertNotNull(stored1);
    assertFalse(stored1.active());
    assertEquals("u_teacher_a", stored1.revokedBy());
    assertTrue(store.grant(grant2).grantedAt() != null);
    assertFalse(baseline.equals(store.snapshot()));

    List<AuditEvent> audits = store.auditEvents();
    assertEquals(4, audits.size(), "两次授予两次撤回各一条审计：" + audits);
    AuditEvent grantAudit = audits.get(0);
    assertEquals("u_teacher_a", grantAudit.actor());
    assertEquals("GRANT", grantAudit.action());
    assertEquals(grant1, grantAudit.objectId());
    assertEquals("PERSONNEL_CHANGE", grantAudit.category());
    assertNull(grantAudit.before());
    assertTrue(grantAudit.after() instanceof Map<?, ?>);
    Map<?, ?> grantAfter = (Map<?, ?>) grantAudit.after();
    assertEquals(grant1, grantAfter.get("grantId"));
    assertEquals(true, grantAfter.get("classMemberActive"));

    AuditEvent revokeAudit = audits.get(2);
    assertEquals("REVOKE", revokeAudit.action());
    assertEquals("PERSONNEL_CHANGE", revokeAudit.category());
    assertEquals(grant1, revokeAudit.objectId());
    Map<?, ?> before = (Map<?, ?>) revokeAudit.before();
    Map<?, ?> after = (Map<?, ?>) revokeAudit.after();
    assertEquals(true, before.get("active"));
    assertEquals(true, before.get("classMemberActive"));
    assertEquals(false, after.get("active"));
    assertEquals(true, after.get("classMemberActive"));
    assertEquals("撤回第一条", after.get("revocationReason"));

    AuditEvent revokeAudit2 = audits.get(3);
    Map<?, ?> before2 = (Map<?, ?>) revokeAudit2.before();
    Map<?, ?> after2 = (Map<?, ?>) revokeAudit2.after();
    assertEquals(true, before2.get("classMemberActive"));
    assertEquals(false, after2.get("classMemberActive"));
  }

  @Test
  void externalBaselineMembershipIsRestoredAfterGrantRevocation() throws Exception {
    assertEquals(404, getRelease("l_a_01", "u_student_baseline_off").getResponse().getStatus());
    MvcResult created =
        createGrant("u_teacher_a", "k-base-g", createBody("CLASS_A", "u_student_baseline_off", null));
    assertEquals(200, created.getResponse().getStatus(), created.getResponse().getContentAsString());
    String grantId = json(created).path("grantId").asText();
    assertTrue(json(created).path("classMemberActive").asBoolean());
    assertFalse(store.classMember("CLASS_A", "u_student_baseline_off").active(), "外部基线不被授予改写");
    assertTrue(store.classMember("CLASS_A", "u_student_baseline_off").externallyInitialized());
    assertEquals(
        200, getRelease("l_a_01", "u_student_baseline_off").getResponse().getStatus());

    MvcResult revoked = revokeGrant("u_teacher_a", grantId, "k-base-r", "{}");
    assertEquals(200, revoked.getResponse().getStatus(), revoked.getResponse().getContentAsString());
    assertFalse(json(revoked).path("classMemberActive").asBoolean());
    assertFalse(store.classMember("CLASS_A", "u_student_baseline_off").active());
    assertTrue(
        store.classMember("CLASS_A", "u_student_baseline_off").externallyInitialized(),
        "撤回不写外部初始化基线");
    assertEquals(404, getRelease("l_a_01", "u_student_baseline_off").getResponse().getStatus());
  }

  @Test
  void grantAuthorizationAndPayloadRejectionsHaveZeroSideEffects() throws Exception {
    PlatformStore.Snapshot before = store.snapshot();

    assertEquals(401, createGrant(null, "k-1", createBody("CLASS_A", "u_student_out", null)).getResponse().getStatus());
    MvcResult noKey = createGrant("u_teacher_a", null, createBody("CLASS_A", "u_student_out", null));
    assertEquals(400, noKey.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", errorCode(noKey));

    MvcResult nonTeacher =
        createGrant("u_student_a", "k-2", createBody("CLASS_A", "u_student_out", null));
    assertEquals(403, nonTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(nonTeacher));

    MvcResult otherClassTeacher =
        createGrant("u_teacher_b", "k-3", createBody("CLASS_A", "u_student_out", null));
    assertEquals(403, otherClassTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(otherClassTeacher));

    MvcResult unknownClass =
        createGrant("u_teacher_a", "k-4", createBody("CLASS_MISSING", "u_student_out", null));
    assertEquals(403, unknownClass.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(unknownClass), "未知班级不泄露存在性");

    MvcResult unknownUser =
        createGrant("u_teacher_a", "k-5", createBody("CLASS_A", "u_unknown", null));
    assertEquals(422, unknownUser.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(unknownUser));

    MvcResult nonStudent =
        createGrant("u_teacher_a", "k-6", createBody("CLASS_A", "u_annotator_a", null));
    assertEquals(422, nonStudent.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(nonStudent));

    MvcResult mismatchClass =
        createGrant("u_teacher_a", "k-7", createBody("CLASS_A", "u_student_other", null));
    assertEquals(422, mismatchClass.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(mismatchClass));

    MvcResult unknownField =
        createGrant("u_teacher_a", "k-8", "{\"groupId\":\"CLASS_A\",\"userId\":\"u_student_out\",\"x\":1}");
    assertEquals(422, unknownField.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(unknownField));

    MvcResult badScope =
        createGrant(
            "u_teacher_a",
            "k-9",
            "{\"groupId\":\"CLASS_A\",\"userId\":\"u_student_out\",\"scope\":\"ADMIN\"}");
    assertEquals(422, badScope.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(badScope));

    MvcResult blank =
        createGrant("u_teacher_a", "k-10", "{\"groupId\":\" \",\"userId\":\"u_student_out\"}");
    assertEquals(422, blank.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(blank));

    assertEquals(before, store.snapshot(), "被拒授予请求零副作用");
    assertTrue(store.auditEvents().isEmpty(), "被拒请求不写审计");
  }

  @Test
  void grantIdempotencyReplaysAndRejectsKeyReuse() throws Exception {
    String body = createBody("CLASS_A", "u_student_out", "补录");
    MvcResult first = createGrant("u_teacher_a", "k-idem", body);
    assertEquals(200, first.getResponse().getStatus(), first.getResponse().getContentAsString());
    String grantId = json(first).path("grantId").asText();
    PlatformStore.Snapshot afterFirst = store.snapshot();

    MvcResult replay = createGrant("u_teacher_a", "k-idem", body);
    assertEquals(200, replay.getResponse().getStatus(), replay.getResponse().getContentAsString());
    assertEquals(grantId, json(replay).path("grantId").asText());
    assertEquals(afterFirst, store.snapshot(), "同键同摘要重放不重复写入");
    assertEquals(1, store.auditEvents().size());

    MvcResult reused =
        createGrant("u_teacher_a", "k-idem", createBody("CLASS_A", "u_student_out", "不同理由"));
    assertEquals(409, reused.getResponse().getStatus());
    assertEquals("KEY_REUSED", errorCode(reused));
    assertEquals(afterFirst, store.snapshot());
  }

  @Test
  void revokeRequiresOriginalGrantorAndCurrentTeacherRole() throws Exception {
    String grantId =
        json(createGrant("u_teacher_a", "k-g", createBody("CLASS_A", "u_student_out", null)))
            .path("grantId")
            .asText();
    PlatformStore.Snapshot afterGrant = store.snapshot();

    MvcResult otherTeacher = revokeGrant("u_teacher_b", grantId, "k-r-other", "{}");
    assertEquals(404, otherTeacher.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(otherTeacher));

    MvcResult missing = revokeGrant("u_teacher_a", "grant_missing", "k-r-missing", "{}");
    assertEquals(404, missing.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(missing));

    MvcResult noKey = revokeGrant("u_teacher_a", grantId, null, "{}");
    assertEquals(400, noKey.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", errorCode(noKey));

    putActor("u_teacher_a", null, "STUDENT");
    MvcResult roleRevoked = revokeGrant("u_teacher_a", grantId, "k-r-role", "{}");
    assertEquals(403, roleRevoked.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(roleRevoked));
    assertEquals(afterGrant, store.snapshot(), "被拒撤回请求零副作用");

    MvcResult badPayload =
        revokeGrant("u_teacher_a", grantId, "k-r-bad", "{\"reason\":\"r\",\"extra\":true}");
    assertEquals(403, badPayload.getResponse().getStatus(), "角色校验先于载荷");

    putActor("u_teacher_a", null, "TEACHER", "STUDENT");
    MvcResult invalid = revokeGrant("u_teacher_a", grantId, "k-r-invalid", "{\"reason\":1}");
    assertEquals(422, invalid.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(invalid));
    assertEquals(afterGrant, store.snapshot());
  }

  @Test
  void revokeIsIdempotentForSameKeyAndRejectsSecondRevokeWithNewKey() throws Exception {
    String grantId =
        json(createGrant("u_teacher_a", "k-g", createBody("CLASS_A", "u_student_out", null)))
            .path("grantId")
            .asText();
    MvcResult first = revokeGrant("u_teacher_a", grantId, "k-r", "{}");
    assertEquals(200, first.getResponse().getStatus(), first.getResponse().getContentAsString());
    PlatformStore.Snapshot afterRevoke = store.snapshot();

    MvcResult replay = revokeGrant("u_teacher_a", grantId, "k-r", "{}");
    assertEquals(200, replay.getResponse().getStatus(), replay.getResponse().getContentAsString());
    assertFalse(json(replay).path("active").asBoolean());
    assertEquals(afterRevoke, store.snapshot(), "撤回重放不重复写入");
    assertEquals(2, store.auditEvents().size());

    MvcResult again = revokeGrant("u_teacher_a", grantId, "k-r2", "{}");
    assertEquals(409, again.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", errorCode(again));
    assertEquals(afterRevoke, store.snapshot());

    MvcResult reused = revokeGrant("u_teacher_a", grantId, "k-r", "{\"reason\":\"改摘要\"}");
    assertEquals(409, reused.getResponse().getStatus());
    assertEquals("KEY_REUSED", errorCode(reused));
  }
}
