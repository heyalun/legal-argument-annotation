package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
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

/**
 * 教学侧 F10（练习发布与标准标注）与 F11（学生领取、独立作答与提交锁定）HTTP 集成测试（issue #123）。
 *
 * <p>覆盖：教师发布与标准公开、学生领取/作答/保存/提交锁定、锁定后拒写 409、同班互不可见 404、
 * 异班/未授权/撤权即时 404、兼任不扩权、未公开标准拒读 403、幂等重放与 If-Match 412/428 零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformTeachingPracticeControllerTest {

  private static final String REASONING =
      "本案争议焦点为被告是否应支付报酬。原告提交欠条，被告尚欠劳务报酬一万元。";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private TeachingPracticeFacade practice;
  @Autowired private cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService comparisons;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    practice.reset();
    comparisons.reset();

    putActor("u_teacher_a", null, "TEACHER");
    putActor("u_teacher_b", null, "TEACHER");
    putActor("u_student_a1", "CLASS_A", "STUDENT");
    putActor("u_student_a2", "CLASS_A", "STUDENT");
    putActor("u_student_b1", "CLASS_B", "STUDENT");
    putActor("u_formal_concurrent", "CLASS_A", "TASK_CREATOR", "PROPOSITION_ADJUDICATOR");
    putActor("u_student_revokable", "CLASS_A", "STUDENT");

    store.putClassGroup(new ClassGroup("CLASS_A", "法学一班", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_B", "法学二班", "u_teacher_b"));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a2", true));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_b1", true));
  }

  private void putActor(String id, String classId, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), classId));
  }

  private JsonNode json(MvcResult res) throws Exception {
    return mapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String standardSetBody(String setId, String classId, boolean publishImmediately)
      throws Exception {
    return mapper.writeValueAsString(
        Map.of(
            "standardSetId", setId,
            "classId", classId,
            "title", "劳务合同标准标注",
            "gRev", "gRev-v1.2",
            "publishImmediately", publishImmediately,
            "standards",
                List.of(
                    Map.of(
                        "sRev", "sRev_01",
                        "questionId", "q_1",
                        "reasoningText", REASONING,
                        "elements",
                            List.of(
                                Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
                                Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
                                Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", "SM")),
                        "relations",
                            List.of(
                                Map.of(
                                    "relationId", "r_1",
                                    "kind", "S",
                                    "seq", 1,
                                    "operands",
                                        List.of(
                                            Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                                            Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))))))));
  }

  private String releaseBody(String releaseId, String classId, String standardSetId)
      throws Exception {
    return mapper.writeValueAsString(
        Map.of(
            "releaseId", releaseId,
            "classId", classId,
            "title", "第一周劳务合同论证练习",
            "gRev", "gRev-v1.2",
            "standardSetId", standardSetId,
            "maxAttempts", 1,
            "questions",
                List.of(
                    Map.of(
                        "questionId", "q_1",
                        "title", "案例一：劳务报酬",
                        "docId", "doc_demo_01",
                        "dRev", "dRev-demo-01",
                        "prompt", "请标注争议焦点、事实、规范及支持关系",
                        "reasoningRange", Map.of("start16", 100, "end16", 100 + REASONING.length()),
                        "reasoningText", REASONING))));
  }

  @Test
  void teacherPublishesStudentClaimsAnswersLocksAndViewsPublishedStandard() throws Exception {
    // 1. 教师创建未公开标准集
    MvcResult stdRes =
        mvc.perform(
                post("/api/v1/teaching/standard-sets")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-std-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(standardSetBody("set_a_1", "CLASS_A", false)))
            .andReturn();
    assertEquals(200, stdRes.getResponse().getStatus());
    JsonNode stdJson = json(stdRes);
    assertEquals("set_a_1", stdJson.path("standardSetId").asText());
    assertEquals("REASONING_LOCAL", stdJson.path("coordinateBasis").asText());
    assertFalse(stdJson.path("published").asBoolean());
    String stdEtag = stdJson.path("etag").asText();

    // 2. 教师发布练习并绑定标准集，同时验证既有 GET /releases/{releaseId} 同源可读
    MvcResult relRes =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-rel-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(releaseBody("rel_a_1", "CLASS_A", "set_a_1")))
            .andReturn();
    assertEquals(200, relRes.getResponse().getStatus());
    assertEquals("set_a_1", json(relRes).path("standardSetId").asText());
    assertFalse(json(relRes).path("standardPublic").asBoolean());

    MvcResult legacyRead =
        mvc.perform(get("/api/v1/teaching/releases/rel_a_1").header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(200, legacyRead.getResponse().getStatus());
    assertEquals("set_a_1", json(legacyRead).path("standardSetId").asText());
    assertEquals("sRev_01", json(legacyRead).path("sRevs").get(0).asText());
    assertFalse(json(legacyRead).path("standardPublic").asBoolean());
    assertEquals(2, json(legacyRead).path("assignedCount").asInt());
    assertEquals("REASONING_LOCAL", json(legacyRead).path("coordinateBasis").asText());

    // 发布后、尚无任何学生领取时，教师端受众分母即固定为 2（含未领取者）
    MvcResult initialSummary =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_a_1/assignments").header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, initialSummary.getResponse().getStatus());
    assertEquals(2, json(initialSummary).path("assignedCount").asInt());
    assertEquals(0, json(initialSummary).path("claimedCount").asInt());
    assertEquals(0, json(initialSummary).path("submittedCount").asInt());
    assertEquals(2, json(initialSummary).path("unsubmittedCount").asInt());
    assertEquals(2, json(initialSummary).path("assignments").size());

    // 3. 标准未公开时，本班学生不可读取标准（403 SCOPE_DENIED）
    MvcResult unpubRead =
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_1").header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(403, unpubRead.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(unpubRead).path("error").path("code").asText());

    // 4. 本班学生领取练习（幂等重放返回相同 assignmentId）
    MvcResult claim1 =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_a_1/assignments/claim")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("Idempotency-Key", "k-claim-1"))
            .andReturn();
    assertEquals(200, claim1.getResponse().getStatus());
    String assignmentId = json(claim1).path("assignmentId").asText();
    assertFalse(assignmentId.isBlank());

    MvcResult claimReplay =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_a_1/assignments/claim")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("Idempotency-Key", "k-claim-1"))
            .andReturn();
    assertEquals(200, claimReplay.getResponse().getStatus());
    assertEquals(assignmentId, json(claimReplay).path("assignmentId").asText());

    // 5. 开通草稿作答
    MvcResult openAtt =
        mvc.perform(
                post("/api/v1/teaching/assignments/" + assignmentId + "/attempts")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("Idempotency-Key", "k-open-1"))
            .andReturn();
    assertEquals(200, openAtt.getResponse().getStatus());
    String attemptId = json(openAtt).path("attemptId").asText();
    String attEtag = json(openAtt).path("etag").asText();
    assertTrue(json(openAtt).path("draft").asBoolean());

    // 6. 保存草稿（缺 If-Match 428、错 If-Match 412、正确 200）
    String answerBody =
        mapper.writeValueAsString(
            Map.of(
                "elements",
                    List.of(
                        Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
                        Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
                        Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", "SM")),
                "relations",
                    List.of(
                        Map.of(
                            "relationId", "r_1",
                            "kind", "S",
                            "seq", 1,
                            "operands",
                                List.of(
                                    Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                                    Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))))));

    MvcResult noEtag =
        mvc.perform(
                put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("Idempotency-Key", "k-ans-noetag")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answerBody))
            .andReturn();
    assertEquals(428, noEtag.getResponse().getStatus());

    MvcResult badEtag =
        mvc.perform(
                put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("If-Match", "\"999\"")
                    .header("Idempotency-Key", "k-ans-badetag")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answerBody))
            .andReturn();
    assertEquals(412, badEtag.getResponse().getStatus());

    MvcResult saved =
        mvc.perform(
                put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("If-Match", attEtag)
                    .header("Idempotency-Key", "k-ans-ok")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answerBody))
            .andReturn();
    assertEquals(200, saved.getResponse().getStatus());
    String nextEtag = json(saved).path("etag").asText();
    assertEquals("\"2\"", nextEtag);

    // 7. 同班另一学生访问或篡改该作答 → 404 NOT_VISIBLE；教师也不可读取未提交草稿（UC28 / BR09）
    MvcResult peerRead =
        mvc.perform(get("/api/v1/teaching/attempts/" + attemptId).header("X-Actor-Id", "u_student_a2"))
            .andReturn();
    assertEquals(404, peerRead.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(peerRead).path("error").path("code").asText());

    MvcResult teacherDraftRead =
        mvc.perform(get("/api/v1/teaching/attempts/" + attemptId).header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(404, teacherDraftRead.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(teacherDraftRead).path("error").path("code").asText());

    MvcResult teacherSummaryBeforeSubmit =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_a_1/assignments").header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, teacherSummaryBeforeSubmit.getResponse().getStatus());
    JsonNode preSum = json(teacherSummaryBeforeSubmit);
    // 固定受众分母为 A 班 2 位有效学生（u_student_a1、u_student_a2），未领取者也在分母内；未提交草稿不暴露
    assertEquals(2, preSum.path("assignedCount").asInt());
    assertEquals(1, preSum.path("claimedCount").asInt());
    assertEquals(0, preSum.path("submittedCount").asInt());
    assertEquals(2, preSum.path("unsubmittedCount").asInt());
    assertEquals(2, preSum.path("assignments").size());
    for (JsonNode row : preSum.path("assignments")) {
      assertEquals(0, row.path("attempts").size(), "教师汇总不得暴露未提交草稿");
    }

    MvcResult peerWrite =
        mvc.perform(
                put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
                    .header("X-Actor-Id", "u_student_a2")
                    .header("If-Match", nextEtag)
                    .header("Idempotency-Key", "k-peer-w")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answerBody))
            .andReturn();
    assertEquals(404, peerWrite.getResponse().getStatus());

    // 8. 提交并锁定
    MvcResult submitted =
        mvc.perform(
                post("/api/v1/teaching/attempts/" + attemptId + "/submit")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("If-Match", nextEtag)
                    .header("Idempotency-Key", "k-sub-1"))
            .andReturn();
    assertEquals(200, submitted.getResponse().getStatus());
    assertTrue(json(submitted).path("locked").asBoolean());
    assertFalse(json(submitted).path("draft").asBoolean());
    assertNotNull(json(submitted).path("submittedAt").asText());

    // 9. 锁定后再修改 → 409 STAGE_CLOSED，零副作用
    MvcResult lockedWrite =
        mvc.perform(
                put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("If-Match", json(submitted).path("etag").asText())
                    .header("Idempotency-Key", "k-after-lock")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(answerBody))
            .andReturn();
    assertEquals(409, lockedWrite.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(lockedWrite).path("error").path("code").asText());

    // 10. 提交锁定后，本班教师可读取已提交快照与全班汇总（分母仍为 2，已提交 1、未提交 1）
    MvcResult teacherLockedRead =
        mvc.perform(get("/api/v1/teaching/attempts/" + attemptId).header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, teacherLockedRead.getResponse().getStatus());
    assertTrue(json(teacherLockedRead).path("locked").asBoolean());

    MvcResult teacherSummary =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_a_1/assignments").header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, teacherSummary.getResponse().getStatus());
    assertEquals(2, json(teacherSummary).path("assignedCount").asInt());
    assertEquals(1, json(teacherSummary).path("submittedCount").asInt());
    assertEquals(1, json(teacherSummary).path("unsubmittedCount").asInt());
    assertEquals(2, json(teacherSummary).path("assignments").size());

    // 11. 教师公开标准后：已提交的 u_student_a1 可只读查看标准，未提交的 u_student_a2 仍被 403 拒绝（BR09 / UC16）
    MvcResult pubRes =
        mvc.perform(
                post("/api/v1/teaching/standard-sets/set_a_1/publish")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("If-Match", stdEtag)
                    .header("Idempotency-Key", "k-pub-1"))
            .andReturn();
    assertEquals(200, pubRes.getResponse().getStatus());
    assertTrue(json(pubRes).path("published").asBoolean());

    // 未提交学生 u_student_a2：详情 403、列表为空、release.standardReadable=false
    MvcResult unsubmittedStdRead =
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_1").header("X-Actor-Id", "u_student_a2"))
            .andReturn();
    assertEquals(403, unsubmittedStdRead.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(unsubmittedStdRead).path("error").path("code").asText());

    MvcResult unsubmittedStdList =
        mvc.perform(get("/api/v1/teaching/standard-sets").header("X-Actor-Id", "u_student_a2"))
            .andReturn();
    assertEquals(200, unsubmittedStdList.getResponse().getStatus());
    assertEquals(0, json(unsubmittedStdList).path("standardSets").size());

    MvcResult unsubmittedRelDetail =
        mvc.perform(get("/api/v1/teaching/releases/rel_a_1/detail").header("X-Actor-Id", "u_student_a2"))
            .andReturn();
    assertEquals(200, unsubmittedRelDetail.getResponse().getStatus());
    assertFalse(json(unsubmittedRelDetail).path("standardReadable").asBoolean());
    assertFalse(json(unsubmittedRelDetail).path("studentSubmitted").asBoolean());

    // 已提交学生 u_student_a1：详情 200、列表含该标准集、release.standardReadable=true
    MvcResult studentStdRead =
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_1").header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(200, studentStdRead.getResponse().getStatus());
    assertEquals("sRev_01", json(studentStdRead).path("standards").get(0).path("sRev").asText());

    MvcResult studentStdList =
        mvc.perform(get("/api/v1/teaching/standard-sets").header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(200, studentStdList.getResponse().getStatus());
    assertEquals(1, json(studentStdList).path("standardSets").size());

    MvcResult submittedRelDetail =
        mvc.perform(get("/api/v1/teaching/releases/rel_a_1/detail").header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(200, submittedRelDetail.getResponse().getStatus());
    assertTrue(json(submittedRelDetail).path("standardReadable").asBoolean());
    assertTrue(json(submittedRelDetail).path("studentSubmitted").asBoolean());
  }

  @Test
  void enforcesClassScopeRevocationAndConcurrentRoleNonEscalation() throws Exception {
    // 教师 A 在 A 班创建并公开标准与练习
    MvcResult stdRes =
        mvc.perform(
                post("/api/v1/teaching/standard-sets")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-s2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(standardSetBody("set_a_2", "CLASS_A", true)))
            .andReturn();
    assertEquals(200, stdRes.getResponse().getStatus());

    MvcResult relRes =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-r2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(releaseBody("rel_a_2", "CLASS_A", "set_a_2")))
            .andReturn();
    assertEquals(200, relRes.getResponse().getStatus());

    // 未认证 → 401
    assertEquals(401, mvc.perform(get("/api/v1/teaching/releases")).andReturn().getResponse().getStatus());

    // 异班教师 B 试图在 A 班发布 → 403 SCOPE_DENIED；读 A 班标准/练习 → 404 NOT_VISIBLE
    MvcResult crossTeacherPub =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_b")
                    .header("Idempotency-Key", "k-cross-t")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(releaseBody("rel_bad", "CLASS_A", "set_a_2")))
            .andReturn();
    assertEquals(403, crossTeacherPub.getResponse().getStatus());
    assertTrue(practice.findRelease("rel_bad").isEmpty());

    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_2").header("X-Actor-Id", "u_teacher_b"))
            .andReturn()
            .getResponse()
            .getStatus());

    // 异班学生 B1 访问 A 班练习与已公开标准 → 404 NOT_VISIBLE
    assertEquals(
        404,
        mvc.perform(
                post("/api/v1/teaching/releases/rel_a_2/assignments/claim")
                    .header("X-Actor-Id", "u_student_b1")
                    .header("Idempotency-Key", "k-cross-s"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_2").header("X-Actor-Id", "u_student_b1"))
            .andReturn()
            .getResponse()
            .getStatus());

    // 仅持正式侧兼任角色（无 TEACHER/STUDENT）不扩权
    assertEquals(
        404,
        mvc.perform(
                get("/api/v1/teaching/releases/rel_a_2/detail")
                    .header("X-Actor-Id", "u_formal_concurrent"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        403,
        mvc.perform(
                post("/api/v1/teaching/standard-sets")
                    .header("X-Actor-Id", "u_formal_concurrent")
                    .header("Idempotency-Key", "k-formal-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(standardSetBody("set_bad_formal", "CLASS_A", false)))
            .andReturn()
            .getResponse()
            .getStatus());

    // 授予后可见练习，未提交时标准 403（非 404）；撤权后立即 404（V-05）
    MvcResult grantRes =
        mvc.perform(
                post("/api/v1/teaching/grants")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-g-rev")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of("groupId", "CLASS_A", "userId", "u_student_revokable"))))
            .andReturn();
    assertEquals(200, grantRes.getResponse().getStatus());
    String grantId = json(grantRes).path("grantId").asText();

    assertEquals(
        200,
        mvc.perform(get("/api/v1/teaching/releases/rel_a_2/detail").header("X-Actor-Id", "u_student_revokable"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        403,
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_2").header("X-Actor-Id", "u_student_revokable"))
            .andReturn()
            .getResponse()
            .getStatus());

    MvcResult revokeRes =
        mvc.perform(
                post("/api/v1/teaching/grants/" + grantId + "/revoke")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-g-rev-off")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, revokeRes.getResponse().getStatus());

    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/releases/rel_a_2/detail").header("X-Actor-Id", "u_student_revokable"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/standard-sets/set_a_2").header("X-Actor-Id", "u_student_revokable"))
            .andReturn()
            .getResponse()
            .getStatus());
  }

  @Test
  void crossClassTeacherStudentConcurrentActorDoesNotEscalateAndRejectedWritesHaveZeroSideEffects()
      throws Exception {
    // 兼任主体：是 B 班任课教师，同时是 A 班有效学生（不能借 TEACHER 角色在 A 班发布练习或公开标准）
    putActor("u_dual_tb_sa", "CLASS_A", "TEACHER", "STUDENT");
    store.putClassGroup(new ClassGroup("CLASS_C", "法学三班", "u_dual_tb_sa"));
    store.putClassMember(new ClassMember("CLASS_A", "u_dual_tb_sa", true));

    // A 班教师先创建未公开标准与练习
    assertEquals(
        200,
        mvc.perform(
                post("/api/v1/teaching/standard-sets")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-dual-std")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(standardSetBody("set_dual_a", "CLASS_A", false)))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-dual-rel")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(releaseBody("rel_dual_a", "CLASS_A", "set_dual_a")))
            .andReturn()
            .getResponse()
            .getStatus());

    PlatformStore.Snapshot beforeRejects = store.snapshot();

    // 兼任主体试图以 TEACHER 身份在 A 班发布练习、公开 A 班标准、查看 A 班全班汇总 → 全部 403 SCOPE_DENIED 且零副作用
    MvcResult escRelease =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_dual_tb_sa")
                    .header("Idempotency-Key", "k-esc-1")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(releaseBody("rel_esc_a", "CLASS_A", "set_dual_a")))
            .andReturn();
    assertEquals(403, escRelease.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(escRelease).path("error").path("code").asText());
    assertTrue(practice.findRelease("rel_esc_a").isEmpty());

    MvcResult escPublish =
        mvc.perform(
                post("/api/v1/teaching/standard-sets/set_dual_a/publish")
                    .header("X-Actor-Id", "u_dual_tb_sa")
                    .header("If-Match", "\"1\"")
                    .header("Idempotency-Key", "k-esc-2")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(403, escPublish.getResponse().getStatus());
    assertFalse(practice.findStandardSet("set_dual_a").orElseThrow().published());

    MvcResult escClassList =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_dual_a/assignments")
                    .header("X-Actor-Id", "u_dual_tb_sa"))
            .andReturn();
    assertEquals(403, escClassList.getResponse().getStatus());

    // 未公开标准仍不可由该兼任主体在 A 班查看
    MvcResult escStdRead =
        mvc.perform(
                get("/api/v1/teaching/standard-sets/set_dual_a")
                    .header("X-Actor-Id", "u_dual_tb_sa"))
            .andReturn();
    assertEquals(403, escStdRead.getResponse().getStatus());

    // 验证所有被拒请求零副作用
    assertEquals(beforeRejects, store.snapshot(), "所有被拒教学越权请求须零持久化副作用");

    // 但该兼任主体仍可正常以 A 班学生身份领取 A 班练习
    MvcResult legitimateClaim =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_dual_a/assignments/claim")
                    .header("X-Actor-Id", "u_dual_tb_sa")
                    .header("Idempotency-Key", "k-dual-claim"))
            .andReturn();
    assertEquals(200, legitimateClaim.getResponse().getStatus());
  }

  @Test
  void enforcesFixedAudienceSnapshotForSubsetAndLateAddedClassMembers() throws Exception {
    // 1. 显式子集发布：仅指定 audienceStudentIds=["u_student_a1"]
    String subsetReleaseBody =
        mapper.writeValueAsString(
            Map.of(
                "releaseId", "rel_subset",
                "classId", "CLASS_A",
                "title", "子集受众定向练习",
                "gRev", "gRev-v1.2",
                "maxAttempts", 1,
                "audienceStudentIds", List.of("u_student_a1"),
                "questions",
                    List.of(
                        Map.of(
                            "questionId", "q_1",
                            "title", "定向案例",
                            "docId", "doc_sub_1",
                            "dRev", "dRev-1",
                            "prompt", "仅子集受众作答",
                            "reasoningRange", Map.of("start16", 0, "end16", REASONING.length()),
                            "reasoningText", REASONING))));

    MvcResult subsetCreate =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-rel-subset")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(subsetReleaseBody))
            .andReturn();
    assertEquals(200, subsetCreate.getResponse().getStatus());
    assertEquals(1, json(subsetCreate).path("assignedCount").asInt());
    assertEquals(1, json(subsetCreate).path("audienceStudentIds").size());
    assertEquals("u_student_a1", json(subsetCreate).path("audienceStudentIds").get(0).asText());

    // 同班有效学生 u_student_a2 不在本次受众内 → claim 与 me 均 403 SCOPE_DENIED，零副作用
    MvcResult deniedClaim =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_subset/assignments/claim")
                    .header("X-Actor-Id", "u_student_a2")
                    .header("Idempotency-Key", "k-claim-sub-denied"))
            .andReturn();
    assertEquals(403, deniedClaim.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(deniedClaim).path("error").path("code").asText());
    assertEquals(
        "audienceStudentIds",
        json(deniedClaim).path("error").path("details").get(0).path("field").asText());
    assertTrue(practice.listAssignmentsByRelease("rel_subset").isEmpty());

    MvcResult deniedMe =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_subset/assignments/me")
                    .header("X-Actor-Id", "u_student_a2"))
            .andReturn();
    assertEquals(403, deniedMe.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(deniedMe).path("error").path("code").asText());

    // 教师汇总分母保持 1（绝不并入未入选成员），未领取者在固定分母内
    MvcResult subsetSummaryBefore =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_subset/assignments")
                    .header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, subsetSummaryBefore.getResponse().getStatus());
    assertEquals(1, json(subsetSummaryBefore).path("assignedCount").asInt());
    assertEquals(0, json(subsetSummaryBefore).path("claimedCount").asInt());
    assertEquals(1, json(subsetSummaryBefore).path("unsubmittedCount").asInt());
    assertEquals(1, json(subsetSummaryBefore).path("assignments").size());
    assertEquals(
        "u_student_a1", json(subsetSummaryBefore).path("assignments").get(0).path("studentId").asText());

    // 受众内成员 u_student_a1 可正常查询本人布置并领取
    MvcResult allowedMe =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_subset/assignments/me")
                    .header("X-Actor-Id", "u_student_a1"))
            .andReturn();
    assertEquals(200, allowedMe.getResponse().getStatus());
    assertFalse(json(allowedMe).path("claimed").asBoolean());

    MvcResult allowedClaim =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_subset/assignments/claim")
                    .header("X-Actor-Id", "u_student_a1")
                    .header("Idempotency-Key", "k-claim-sub-ok"))
            .andReturn();
    assertEquals(200, allowedClaim.getResponse().getStatus());

    MvcResult subsetSummaryAfter =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_subset/assignments")
                    .header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, subsetSummaryAfter.getResponse().getStatus());
    assertEquals(1, json(subsetSummaryAfter).path("assignedCount").asInt());
    assertEquals(1, json(subsetSummaryAfter).path("claimedCount").asInt());
    assertEquals(0, json(subsetSummaryAfter).path("submittedCount").asInt());
    assertEquals(1, json(subsetSummaryAfter).path("unsubmittedCount").asInt());

    // 2. 全班发布后新增班级成员：初始分母含未领取者(2)；发布后新增学生 u_student_a3 不可领取/查 me，且分母保持 2
    String fullReleaseBody =
        mapper.writeValueAsString(
            Map.of(
                "releaseId", "rel_full_snapshot",
                "classId", "CLASS_A",
                "title", "全班快照练习",
                "gRev", "gRev-v1.2",
                "maxAttempts", 1,
                "questions",
                    List.of(
                        Map.of(
                            "questionId", "q_1",
                            "title", "全班案例",
                            "docId", "doc_full_1",
                            "dRev", "dRev-1",
                            "prompt", "全班受众作答",
                            "reasoningRange", Map.of("start16", 0, "end16", REASONING.length()),
                            "reasoningText", REASONING))));

    MvcResult fullCreate =
        mvc.perform(
                post("/api/v1/teaching/releases")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-rel-full")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(fullReleaseBody))
            .andReturn();
    assertEquals(200, fullCreate.getResponse().getStatus());
    assertEquals(2, json(fullCreate).path("assignedCount").asInt());

    // 发布后新增班级成员 u_student_a3（通过正式授予接口入班）
    putActor("u_student_a3", "CLASS_A", "STUDENT");
    MvcResult grantLateStudent =
        mvc.perform(
                post("/api/v1/teaching/grants")
                    .header("X-Actor-Id", "u_teacher_a")
                    .header("Idempotency-Key", "k-grant-a3")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of("groupId", "CLASS_A", "userId", "u_student_a3"))))
            .andReturn();
    assertEquals(200, grantLateStudent.getResponse().getStatus());

    // 发布后新增成员不属于该次固定受众 → claim 与 me 均 403 SCOPE_DENIED，不写布置
    MvcResult lateMemberClaim =
        mvc.perform(
                post("/api/v1/teaching/releases/rel_full_snapshot/assignments/claim")
                    .header("X-Actor-Id", "u_student_a3")
                    .header("Idempotency-Key", "k-claim-a3-denied"))
            .andReturn();
    assertEquals(403, lateMemberClaim.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(lateMemberClaim).path("error").path("code").asText());
    assertTrue(practice.findAssignmentByReleaseAndStudent("rel_full_snapshot", "u_student_a3").isEmpty());

    MvcResult lateMemberMe =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_full_snapshot/assignments/me")
                    .header("X-Actor-Id", "u_student_a3"))
            .andReturn();
    assertEquals(403, lateMemberMe.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(lateMemberMe).path("error").path("code").asText());

    // 教师汇总与 GET /releases/{id} 的分母仍严格为发布当时固定快照 2（不含 u_student_a3）
    MvcResult fullSummary =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_full_snapshot/assignments")
                    .header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, fullSummary.getResponse().getStatus());
    assertEquals(2, json(fullSummary).path("assignedCount").asInt());
    assertEquals(0, json(fullSummary).path("claimedCount").asInt());
    assertEquals(2, json(fullSummary).path("unsubmittedCount").asInt());
    assertEquals(2, json(fullSummary).path("assignments").size());
    for (JsonNode row : json(fullSummary).path("assignments")) {
      assertFalse("u_student_a3".equals(row.path("studentId").asText()));
    }

    MvcResult legacyFullRead =
        mvc.perform(
                get("/api/v1/teaching/releases/rel_full_snapshot").header("X-Actor-Id", "u_teacher_a"))
            .andReturn();
    assertEquals(200, legacyFullRead.getResponse().getStatus());
    assertEquals(2, json(legacyFullRead).path("assignedCount").asInt());
  }
}
