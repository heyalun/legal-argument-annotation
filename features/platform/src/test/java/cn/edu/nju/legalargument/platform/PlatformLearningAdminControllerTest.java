package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateStandardSetRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ElementInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.RelationInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntryInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService.LearningObjectGrant;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 教学 F9 受控管理入口（FR-F9-05，issue #122）：正式学习示例发布、对象级授予与撤权。
 *
 * <p>覆盖：标准集快照生成正式 rRev/关系 ID 与 SVG、幂等、权限与班级边界、校验零副作用、对象级独立授予、
 * 撤权即时清除与回执重放，以及既有学习读链路不可见边界。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformLearningAdminControllerTest {

  private static final String G_REV = "gRev-v1.2";
  private static final String REASONING = "合同成立。合同成立。应当付款。应当付款。";
  private static final String SET_A = "set_f9_demo_01";
  private static final String S_REV_A = "sRev_f9_demo_01";
  private static final String SET_B = "set_f9_demo_02";
  private static final String S_REV_B = "sRev_f9_demo_02";
  private static final String PUBLISH = "/api/v1/teaching/learning-admin/examples";
  private static final String GRANTS = "/api/v1/teaching/learning-admin/grants";

  @Autowired private MockMvc mvc;
  @Autowired private ObjectMapper mapper;
  @Autowired private PlatformStore store;
  @Autowired private TeachingPracticeFacade practice;
  @Autowired private PlatformLearningService learning;

  @BeforeEach
  void seed() {
    store.reset();
    practice.reset();
    learning.reset();

    store.putActor(actor("u_teacher_a", null, "TEACHER"));
    store.putActor(actor("u_teacher_b", null, "TEACHER"));
    store.putActor(actor("u_teacher_dual", "CLASS_A", "TEACHER", "STUDENT"));
    store.putActor(actor("u_student_a1", "CLASS_A", "STUDENT"));
    store.putActor(actor("u_student_a2", "CLASS_A", "STUDENT"));
    store.putActor(actor("u_student_b1", "CLASS_B", "STUDENT"));
    store.putActor(actor("u_student_a_no_member", "CLASS_A", "STUDENT"));
    store.putActor(actor("u_student_a_off_class", "CLASS_B", "STUDENT"));
    store.putActor(actor("u_student_a_not_student", "CLASS_A", "PROPOSITION_ANNOTATOR"));
    store.putActor(
        new Actor(
            "u_student_a_disabled",
            new LinkedHashSet<>(List.of("STUDENT")),
            "CLASS_A",
            Set.of(),
            false,
            null,
            null,
            null,
            null,
            null,
            null,
            1));

    store.putClassGroup(new ClassGroup("CLASS_A", "法学一班", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_A2", "法学一班习题组", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_B", "法学二班", "u_teacher_b"));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a2", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_teacher_dual", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a_not_student", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a_disabled", true));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_b1", true));

    createStandardSet(SET_A, "CLASS_A", S_REV_A, standardRelations(), false);
    createStandardSet(SET_B, "CLASS_B", S_REV_B, standardRelations(), false);
  }

  private static Actor actor(String id, String classId, String... roles) {
    return new Actor(id, new LinkedHashSet<>(List.of(roles)), classId);
  }

  private static List<ElementInput> standardElements() {
    return List.of(
        new ElementInput("p_1", 1, 0, 5, "SF", null, null),
        new ElementInput("p_2", 2, 5, 10, "SF", null, null),
        new ElementInput("p_3", 3, 10, 15, "GM-L", null, null),
        new ElementInput("p_4", 4, 15, 20, "SM", null, null));
  }

  private static List<RelationInput> standardRelations() {
    return List.of(
        // 故意颠倒 J 的成员顺序，验证平台按 displayNo 归一化并绝不沿用候选表达式。
        new RelationInput(
            "rc_test_01",
            "J",
            1,
            null,
            List.of(
                new PracticeOperand("MEMBER", "PROPOSITION", "p_2", 1),
                new PracticeOperand("MEMBER", "PROPOSITION", "p_1", 2))),
        new RelationInput(
            "rc_test_02",
            "M",
            2,
            null,
            List.of(
                new PracticeOperand("SOURCE", "RELATION", "rc_test_01", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))),
        new RelationInput(
            "rc_test_03",
            "S",
            3,
            null,
            List.of(
                new PracticeOperand("SOURCE", "RELATION", "rc_test_02", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_4", 2))));
  }

  private StandardSetRecord createStandardSet(
      String setId,
      String classId,
      String sRev,
      List<RelationInput> relations,
      boolean publishImmediately) {
    InputPlatformFacade.FacadeResult<StandardSetRecord> result =
        practice.createStandardSet(
            new CreateStandardSetRequest(
                setId,
                classId,
                "劳务合同学习示例标准",
                G_REV,
                publishImmediately,
                classId.equals("CLASS_B") ? "u_teacher_b" : "u_teacher_a",
                Instant.parse("2026-12-26T00:00:00Z"),
                List.of(
                    new StandardEntryInput(
                        sRev, "q_f9_01", REASONING, standardElements(), relations))));
    assertTrue(result.ok(), () -> "标准集夹具创建失败：" + result.message());
    return result.data();
  }

  private JsonNode json(MvcResult res) throws Exception {
    return mapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private static String errorCode(MvcResult res) throws Exception {
    return new ObjectMapper()
        .readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8))
        .path("error")
        .path("code")
        .asText();
  }

  private Map<String, Object> versionMap(
      String exampleId, String standardSetId, String sRev) {
    Map<String, Object> version = new LinkedHashMap<>();
    version.put("exampleId", exampleId);
    version.put("standardSetId", standardSetId);
    version.put("sRev", sRev);
    version.put("docId", "doc_demo_01");
    version.put("dRev", "dRev-demo-01");
    version.put("gRev", G_REV);
    version.put("cRev", "cRev-demo01-unified");
    version.put("pRev", "P-01");
    version.put("rRev", "R-01");
    return version;
  }

  private Map<String, Object> publishMap(
      String exampleId,
      String standardSetId,
      String sRev,
      String title,
      String caseNo,
      String reasoningText,
      int start16,
      int end16) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("exampleId", exampleId);
    body.put("standardSetId", standardSetId);
    body.put("sRev", sRev);
    body.put("docId", "doc_demo_01");
    body.put("dRev", "dRev-demo-01");
    body.put("gRev", G_REV);
    body.put("cRev", "cRev-demo01-unified");
    body.put("pRev", "P-01");
    body.put("reasoningText", reasoningText);
    Map<String, Object> range = new LinkedHashMap<>();
    range.put("start16", start16);
    range.put("end16", end16);
    body.put("reasoningRange", range);
    if (title != null) {
      body.put("title", title);
    }
    if (caseNo != null) {
      body.put("caseNo", caseNo);
    }
    return body;
  }

  private Map<String, Object> publishBody(String exampleId) {
    return publishMap(
        exampleId,
        SET_A,
        S_REV_A,
        "劳务合同学习示例",
        "（2026）苏0106民初9001号",
        REASONING,
        100,
        100 + REASONING.length());
  }

  private String body(Object value) throws Exception {
    return mapper.writeValueAsString(value);
  }

  private MvcResult publish(String actor, String key, Object payload) throws Exception {
    MockHttpServletRequestBuilder req =
        post(PUBLISH)
            .contentType(MediaType.APPLICATION_JSON)
            .content(payload instanceof String s ? s : body(payload));
    if (actor != null) {
      req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req.header("Idempotency-Key", key);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult grant(String actor, String key, Object payload) throws Exception {
    MockHttpServletRequestBuilder req =
        post(GRANTS)
            .contentType(MediaType.APPLICATION_JSON)
            .content(payload instanceof String s ? s : body(payload));
    if (actor != null) {
      req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req.header("Idempotency-Key", key);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult revoke(String actor, String key, String grantId, Object payload)
      throws Exception {
    MockHttpServletRequestBuilder req =
        post(GRANTS + "/" + grantId + "/revoke").contentType(MediaType.APPLICATION_JSON);
    if (payload != null) {
      req.content(payload instanceof String s ? s : body(payload));
    }
    if (actor != null) {
      req.header("X-Actor-Id", actor);
    }
    if (key != null) {
      req.header("Idempotency-Key", key);
    }
    return mvc.perform(req).andReturn();
  }

  private Map<String, Object> grantMap(
      String subject, Map<String, Object> version, String classId) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("subject", subject);
    body.put("version", version);
    if (classId != null) {
      body.put("classId", classId);
    }
    body.put("reason", "课堂学习示例");
    return body;
  }

  private List<AuditEvent> audits(String action) {
    return store.auditEvents().stream().filter(e -> action.equals(e.action())).toList();
  }

  @Test
  void publishGeneratesFormalVersionRelationsSvgAndAudit() throws Exception {
    Map<String, Object> payload = publishBody("ex_f9_demo_01");
    payload.put("title", "劳务合同学习示例（正式）");
    payload.put("caseNo", "（2026）苏0106民初9001号");

    MvcResult res = publish("u_teacher_a", "k-pub-1", payload);
    assertEquals(200, res.getResponse().getStatus());
    assertEquals("no-store", res.getResponse().getHeader("Cache-Control"));

    JsonNode view = json(res);
    assertEquals("ex_f9_demo_01", view.path("exampleId").asText());
    assertEquals("劳务合同学习示例（正式）", view.path("title").asText());
    assertEquals("REASONING_LOCAL", view.path("coordinateBasis").asText());
    assertEquals(100, view.path("reasoningRange").path("start16").asInt());
    assertEquals(120, view.path("reasoningRange").path("end16").asInt());
    assertEquals(REASONING, view.path("reasoningText").asText());
    assertEquals("R-01", view.path("rRev").asText());
    assertEquals("R-01", view.path("version").path("rRev").asText());
    assertEquals("set_f9_demo_01", view.path("version").path("standardSetId").asText());
    assertEquals(S_REV_A, view.path("version").path("sRev").asText());
    assertEquals(4, view.path("itemCount").asInt());
    assertEquals("u_teacher_a", view.path("publishedBy").asText());
    assertFalse(view.path("publishedAt").asText().isBlank());

    String svg = view.path("svg").asText();
    assertTrue(svg.contains("J(p1, p2)"), svg);
    assertTrue(svg.contains("M(J(p1, p2), p3)"), svg);
    assertTrue(svg.contains("S(M(J(p1, p2), p3), p4)"), svg);
    assertTrue(svg.contains("&quot;rRev&quot;:&quot;R-01&quot;"), svg);
    assertTrue(svg.contains("&quot;standardSetId&quot;:&quot;set_f9_demo_01&quot;"), svg);
    assertTrue(svg.contains("&quot;sRev&quot;:&quot;sRev_f9_demo_01&quot;"), svg);
    assertTrue(svg.contains("（2026）苏0106民初9001号"), svg);
    assertFalse(svg.contains("rc_test"), svg);
    assertFalse(svg.contains("J(p2, p1)"), svg);

    assertEquals(1, learning.publishedExamples().size());
    LearningServicePublished published = LearningServicePublished.current(learning);
    assertEquals("R-01", published.rRev());
    assertEquals(4, published.itemCount());
    for (int i = 0; i < 4; i++) {
      assertTrue(published.itemIds().contains("p_" + (i + 1)));
    }
    List<String> codes = published.typeCodes();
    assertEquals(List.of("SF", "SF", "GM-L", "SM"), codes);

    List<AuditEvent> publishAudits = audits("PUBLISH_LEARNING_EXAMPLE");
    assertEquals(1, publishAudits.size());
    AuditEvent audit = publishAudits.getFirst();
    assertEquals("u_teacher_a", audit.actor());
    assertEquals("ex_f9_demo_01", audit.objectId());
    assertEquals("OTHER", audit.category());
    assertNull(audit.before());
    assertNotNull(audit.after());

    // 既有学习只读控制器仍然拒绝写方法，管理入口与其互不冲突。
    MvcResult oldPost =
        mvc.perform(
                post("/api/v1/teaching/learning/examples")
                    .header("X-Actor-Id", "u_teacher_a")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(405, oldPost.getResponse().getStatus());
  }

  @Test
  void publishIdempotencyOrderingAndRejectionsAreSideEffectFree() throws Exception {
    assertEquals(401, publish(null, "k", publishBody("ex_auth")).getResponse().getStatus());

    assertEquals(400, publish("u_teacher_a", null, publishBody("ex_missing_key")).getResponse().getStatus());
    MvcResult missingKeyBadBody = publish("u_teacher_a", null, "{not-json");
    assertEquals(400, missingKeyBadBody.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", errorCode(missingKeyBadBody));

    MvcResult nonTeacher = publish("u_student_a1", "k-non-teacher", publishBody("ex_non_teacher"));
    assertEquals(403, nonTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(nonTeacher));

    MvcResult otherClassTeacher = publish("u_teacher_b", "k-other-class", publishBody("ex_other_class"));
    assertEquals(403, otherClassTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(otherClassTeacher));

    MvcResult dualRole = publish("u_teacher_dual", "k-dual", publishBody("ex_dual"));
    assertEquals(403, dualRole.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(dualRole));

    Map<String, Object> unknownRRev = publishBody("ex_unknown_rrev");
    unknownRRev.put("rRev", "R-99");
    MvcResult unknownField = publish("u_teacher_a", "k-unknown", unknownRRev);
    assertEquals(422, unknownField.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(unknownField));

    Map<String, Object> withElements = publishBody("ex_elements");
    withElements.put("elements", List.of());
    MvcResult clientElements = publish("u_teacher_a", "k-elements", withElements);
    assertEquals(422, clientElements.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(clientElements));

    assertEquals(422, publish("u_teacher_a", "k-bad-json", "{not-json").getResponse().getStatus());

    Map<String, Object> missingRequired = publishBody("ex_missing");
    missingRequired.remove("cRev");
    assertEquals(
        422, publish("u_teacher_a", "k-missing", missingRequired).getResponse().getStatus());

    Map<String, Object> badRange = publishBody("ex_bad_range");
    Map<String, Object> range = new LinkedHashMap<>();
    range.put("start16", 100);
    range.put("end16", 100);
    badRange.put("reasoningRange", range);
    MvcResult badRangeRes = publish("u_teacher_a", "k-bad-range", badRange);
    assertEquals(422, badRangeRes.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(badRangeRes));

    Map<String, Object> wrongSRev = publishBody("ex_wrong_srev");
    wrongSRev.put("sRev", "sRev_not_exist");
    MvcResult wrongSRevRes = publish("u_teacher_a", "k-wrong-srev", wrongSRev);
    assertEquals(422, wrongSRevRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(wrongSRevRes));

    Map<String, Object> wrongGRev = publishBody("ex_wrong_grev");
    wrongGRev.put("gRev", "gRev-v9.9");
    MvcResult wrongGRevRes = publish("u_teacher_a", "k-wrong-grev", wrongGRev);
    assertEquals(422, wrongGRevRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(wrongGRevRes));

    String tamperedText = "合同成立。合同成立。应当付款。应当付X。";
    Map<String, Object> tampered = publishMap(
        "ex_tampered",
        SET_A,
        S_REV_A,
        "劳务合同学习示例",
        null,
        tamperedText,
        100,
        120);
    MvcResult tamperedRes = publish("u_teacher_a", "k-tampered", tampered);
    assertEquals(422, tamperedRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(tamperedRes));

    Map<String, Object> badLength = publishBody("ex_bad_length");
    Map<String, Object> badLengthRange = new LinkedHashMap<>();
    badLengthRange.put("start16", 100);
    badLengthRange.put("end16", 119);
    badLength.put("reasoningRange", badLengthRange);
    MvcResult badLengthRes = publish("u_teacher_a", "k-bad-length", badLength);
    assertEquals(422, badLengthRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(badLengthRes));

    assertTrue(learning.publishedExamples().isEmpty());
    assertTrue(store.auditEvents().isEmpty(), "被拒发布请求必须零副作用");

    Map<String, Object> firstBody = publishBody("ex_f9_idem");
    firstBody.put("title", "幂等示例");
    MvcResult first = publish("u_teacher_a", "k-idem", firstBody);
    assertEquals(200, first.getResponse().getStatus());
    JsonNode firstView = json(first);

    MvcResult replay = publish("u_teacher_a", "k-idem", firstBody);
    assertEquals(200, replay.getResponse().getStatus());
    assertEquals(firstView, json(replay));
    assertEquals(1, learning.publishedExamples().size());
    assertEquals(1, audits("PUBLISH_LEARNING_EXAMPLE").size());

    Map<String, Object> changedBody = new LinkedHashMap<>(firstBody);
    changedBody.put("title", "异摘要示例");
    MvcResult reused = publish("u_teacher_a", "k-idem", changedBody);
    assertEquals(409, reused.getResponse().getStatus());
    assertEquals("KEY_REUSED", errorCode(reused));
    assertEquals(1, learning.publishedExamples().size());
    assertEquals(1, audits("PUBLISH_LEARNING_EXAMPLE").size());
  }

  @Test
  void publishRejectsInvalidRelationStructureAndCrossStandardConflict() throws Exception {
    List<RelationInput> invalidRelations =
        List.of(
            new RelationInput(
                "rc_bad_01",
                "M",
                1,
                null,
                List.of(
                    new PracticeOperand("SOURCE", "PROPOSITION", "p_3", 1),
                    new PracticeOperand("TARGET", "PROPOSITION", "p_4", 2))));
    createStandardSet("set_a_bad", "CLASS_A", "sRev_bad", invalidRelations, false);
    Map<String, Object> badBody = publishMap(
        "ex_bad_relation",
        "set_a_bad",
        "sRev_bad",
        "非法关系示例",
        null,
        REASONING,
        10,
        30);
    MvcResult badRelationRes = publish("u_teacher_a", "k-bad-rel", badBody);
    assertEquals(422, badRelationRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(badRelationRes));
    assertTrue(learning.publishedExamples().isEmpty());
    assertTrue(store.auditEvents().isEmpty());

    MvcResult first = publish("u_teacher_a", "k-conflict-a", publishBody("ex_f9_conflict"));
    assertEquals(200, first.getResponse().getStatus());

    Map<String, Object> crossBody = publishMap(
        "ex_f9_conflict",
        SET_B,
        S_REV_B,
        "二班示例",
        null,
        REASONING,
        20,
        40);
    MvcResult conflict = publish("u_teacher_b", "k-conflict-b", crossBody);
    assertEquals(412, conflict.getResponse().getStatus());
    assertEquals("REV_CONFLICT", errorCode(conflict));
    assertEquals(1, learning.publishedExamples().size());
    assertEquals(
        SET_A,
        learning.publishedExamples().getFirst().example().version().standardSetId());
    assertEquals(1, audits("PUBLISH_LEARNING_EXAMPLE").size());

    Map<String, Object> republishBody = publishBody("ex_f9_conflict");
    republishBody.put("title", "替换后的示例标题");
    MvcResult republish = publish("u_teacher_a", "k-conflict-republish", republishBody);
    assertEquals(200, republish.getResponse().getStatus());
    assertEquals("替换后的示例标题", json(republish).path("title").asText());
    assertEquals(1, learning.publishedExamples().size());
    assertEquals(
        "替换后的示例标题",
        learning.publishedExamples().getFirst().example().title());
    List<AuditEvent> publishAudits = audits("PUBLISH_LEARNING_EXAMPLE");
    assertEquals(2, publishAudits.size());
    AuditEvent replaceAudit = publishAudits.get(1);
    assertNotNull(replaceAudit.before());
    assertNotNull(replaceAudit.after());
    assertTrue(replaceAudit.before().toString().contains("劳务合同学习示例"));
    assertTrue(replaceAudit.after().toString().contains("替换后的示例标题"));
  }

  @Test
  void standardPublishedFlagDoesNotAuthorizeLearningExampleReads() throws Exception {
    publish("u_teacher_a", "k-pub", publishBody("ex_f9_published_flag"));
    InputPlatformFacade.FacadeResult<StandardSetRecord> publishedSet =
        practice.publishStandardSet(
            SET_A, "u_teacher_a", "\"1\"", Instant.parse("2026-12-26T01:00:00Z"));
    assertTrue(publishedSet.ok(), publishedSet.message());
    assertTrue(publishedSet.data().published());

    MvcResult list =
        mvc.perform(
                get("/api/v1/teaching/learning/examples")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, list.getResponse().getStatus());
    assertEquals("no-store", list.getResponse().getHeader("Cache-Control"));
    assertEquals(0, json(list).size());

    MvcResult detail =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_published_flag")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, detail.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(detail));
    assertEquals("no-store", detail.getResponse().getHeader("Cache-Control"));
  }

  @Test
  void classGrantMakesExampleVisibleAndIndependentGrantsSurviveRevocation() throws Exception {
    MvcResult published = publish("u_teacher_a", "k-pub", publishBody("ex_f9_grant"));
    assertEquals(200, published.getResponse().getStatus());
    Map<String, Object> version = versionMap("ex_f9_grant", SET_A, S_REV_A);

    MvcResult beforeGrant =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, beforeGrant.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(beforeGrant));

    Map<String, Object> grantBody = grantMap("u_student_a1", version, "CLASS_A");
    MvcResult granted = grant("u_teacher_a", "k-grant-1", grantBody);
    assertEquals(200, granted.getResponse().getStatus());
    assertEquals("no-store", granted.getResponse().getHeader("Cache-Control"));
    JsonNode grant1 = json(granted);
    String grantId1 = grant1.path("grantId").asText();
    assertTrue(grantId1.startsWith("lgr_"));
    assertEquals("u_student_a1", grant1.path("subject").asText());
    assertEquals("CLASS_A", grant1.path("classId").asText());
    assertEquals("u_teacher_a", grant1.path("grantedBy").asText());
    assertTrue(grant1.path("active").asBoolean());
    assertTrue(grant1.path("revokedBy").isNull());
    assertTrue(grant1.path("revokedAt").isNull());
    assertTrue(grant1.path("expiresAt").isNull());
    assertTrue(grant1.path("revocationReason").isNull());
    assertEquals(1, grant1.path("revision").asInt());
    assertEquals("\"1\"", grant1.path("etag").asText());
    assertEquals("R-01", grant1.path("version").path("rRev").asText());
    assertEquals(SET_A, grant1.path("version").path("standardSetId").asText());

    List<AuditEvent> grantAudits = audits("GRANT_LEARNING_OBJECT");
    assertEquals(1, grantAudits.size());
    assertEquals("PERSONNEL_CHANGE", grantAudits.getFirst().category());
    assertEquals(grantId1, grantAudits.getFirst().objectId());
    assertNull(grantAudits.getFirst().before());
    assertNotNull(grantAudits.getFirst().after());

    MvcResult list =
        mvc.perform(
                get("/api/v1/teaching/learning/examples")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, list.getResponse().getStatus());
    assertEquals("no-store", list.getResponse().getHeader("Cache-Control"));
    assertEquals(1, json(list).size());
    assertEquals("ex_f9_grant", json(list).get(0).path("version").path("exampleId").asText());
    assertEquals(4, json(list).get(0).path("count").asInt());

    MvcResult detail =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, detail.getResponse().getStatus());
    JsonNode detailView = json(detail);
    assertEquals(REASONING, detailView.path("reasoningText").asText());
    assertEquals(4, detailView.path("items").size());
    assertTrue(detailView.path("svg").asText().contains("S(M(J(p1, p2), p3), p4)"));

    // 同一主体同一版本的独立第二条授予。
    MvcResult secondGranted = grant("u_teacher_a", "k-grant-2", grantBody);
    assertEquals(200, secondGranted.getResponse().getStatus());
    String grantId2 = json(secondGranted).path("grantId").asText();
    assertFalse(grantId1.equals(grantId2));
    assertEquals(2, learning.objectGrants().size());

    Map<String, Object> revokeBody = Map.of("reason", "临时学习结束");
    MvcResult revoked1 =
        revoke("u_teacher_a", "k-revoke-1", grantId1, revokeBody);
    assertEquals(200, revoked1.getResponse().getStatus());
    assertEquals("no-store", revoked1.getResponse().getHeader("Cache-Control"));
    JsonNode revokedView1 = json(revoked1);
    assertEquals(grantId1, revokedView1.path("grantId").asText());
    assertFalse(revokedView1.path("active").asBoolean());
    assertEquals("u_teacher_a", revokedView1.path("revokedBy").asText());
    assertFalse(revokedView1.path("revokedAt").asText().isBlank());
    assertEquals("临时学习结束", revokedView1.path("revocationReason").asText());
    assertEquals(2, revokedView1.path("revision").asInt());
    assertEquals("\"2\"", revokedView1.path("etag").asText());

    List<AuditEvent> revokeAudits = audits("REVOKE_LEARNING_OBJECT");
    assertEquals(1, revokeAudits.size());
    assertEquals("PERSONNEL_CHANGE", revokeAudits.getFirst().category());
    assertEquals(grantId1, revokeAudits.getFirst().objectId());
    assertNotNull(revokeAudits.getFirst().before());
    assertNotNull(revokeAudits.getFirst().after());
    assertTrue(revokeAudits.getFirst().before().toString().contains("active=true"));
    assertTrue(revokeAudits.getFirst().after().toString().contains("active=false"));

    // 另一条独立授予仍生效，学习者仍可见。
    MvcResult stillVisible =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, stillVisible.getResponse().getStatus());

    MvcResult revoked2 = revoke("u_teacher_a", "k-revoke-2", grantId2, Map.of());
    assertEquals(200, revoked2.getResponse().getStatus());
    assertFalse(json(revoked2).path("active").asBoolean());
    assertEquals(2, learning.objectGrants().size());

    // 撤权下一次请求即时不可见。
    MvcResult hiddenDetail =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, hiddenDetail.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(hiddenDetail));

    MvcResult hiddenList =
        mvc.perform(
                get("/api/v1/teaching/learning/examples")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, hiddenList.getResponse().getStatus());
    assertEquals(0, json(hiddenList).size());
  }

  @Test
  void grantRejectionsAndIndependentPersonalGrant() throws Exception {
    publish("u_teacher_a", "k-pub", publishBody("ex_f9_grant_checks"));
    Map<String, Object> version = versionMap("ex_f9_grant_checks", SET_A, S_REV_A);
    long auditBefore = store.auditEvents().size();

    assertEquals(
        401,
        grant(null, "k", grantMap("u_student_a1", version, "CLASS_A")).getResponse().getStatus());
    MvcResult missingKey =
        grant("u_teacher_a", null, grantMap("u_student_a1", version, "CLASS_A"));
    assertEquals(400, missingKey.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", errorCode(missingKey));

    MvcResult nonTeacher =
        grant("u_student_a1", "k-non-teacher", grantMap("u_student_a1", version, "CLASS_A"));
    assertEquals(403, nonTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(nonTeacher));

    MvcResult otherClassTeacher =
        grant("u_teacher_b", "k-other-class", grantMap("u_student_a1", version, "CLASS_B"));
    assertEquals(403, otherClassTeacher.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(otherClassTeacher));

    MvcResult unknownClass =
        grant("u_teacher_a", "k-unknown-class", grantMap("u_student_a1", version, "CLASS_NOPE"));
    assertEquals(403, unknownClass.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(unknownClass));

    MvcResult mismatchedClass =
        grant("u_teacher_a", "k-mismatch-class", grantMap("u_student_a1", version, "CLASS_A2"));
    assertEquals(422, mismatchedClass.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(mismatchedClass));

    MvcResult wrongClassStudent =
        grant("u_teacher_a", "k-wrong-class-student", grantMap("u_student_b1", version, "CLASS_A"));
    assertEquals(422, wrongClassStudent.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(wrongClassStudent));

    MvcResult offClass =
        grant("u_teacher_a", "k-off-class", grantMap("u_student_a_off_class", version, "CLASS_A"));
    assertEquals(422, offClass.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(offClass));

    MvcResult notMember =
        grant(
            "u_teacher_a",
            "k-not-member",
            grantMap("u_student_a_no_member", version, "CLASS_A"));
    assertEquals(422, notMember.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(notMember));

    MvcResult notStudent =
        grant(
            "u_teacher_a",
            "k-not-student",
            grantMap("u_student_a_not_student", version, "CLASS_A"));
    assertEquals(422, notStudent.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(notStudent));

    MvcResult disabled =
        grant(
            "u_teacher_a",
            "k-disabled",
            grantMap("u_student_a_disabled", version, "CLASS_A"));
    assertEquals(422, disabled.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(disabled));

    MvcResult undeployed =
        grant(
            "u_teacher_a",
            "k-undeployed",
            grantMap(
                "u_student_a1",
                versionMap("ex_f9_not_published", SET_A, S_REV_A),
                "CLASS_A"));
    assertEquals(422, undeployed.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(undeployed));

    Map<String, Object> wrongRRevVersion = versionMap("ex_f9_grant_checks", SET_A, S_REV_A);
    wrongRRevVersion.put("rRev", "R-99");
    MvcResult wrongRRev =
        grant(
            "u_teacher_a",
            "k-wrong-rrev",
            grantMap("u_student_a1", wrongRRevVersion, "CLASS_A"));
    assertEquals(422, wrongRRev.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(wrongRRev));

    Map<String, Object> unknownStandardSet = versionMap("ex_f9_grant_checks", "set_nope", S_REV_A);
    MvcResult unknownSet =
        grant(
            "u_teacher_a",
            "k-unknown-set",
            grantMap("u_student_a1", unknownStandardSet, "CLASS_A"));
    assertEquals(403, unknownSet.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(unknownSet));

    Map<String, Object> shortVersion = new LinkedHashMap<>(version);
    shortVersion.remove("rRev");
    MvcResult badVersion =
        grant("u_teacher_a", "k-bad-version", grantMap("u_student_a1", shortVersion, "CLASS_A"));
    assertEquals(422, badVersion.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(badVersion));

    Map<String, Object> extraVersion = new LinkedHashMap<>(version);
    extraVersion.put("extra", "x");
    MvcResult extraVersionRes =
        grant(
            "u_teacher_a",
            "k-extra-version",
            grantMap("u_student_a1", extraVersion, "CLASS_A"));
    assertEquals(422, extraVersionRes.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(extraVersionRes));

    Map<String, Object> personalOther = grantMap("u_student_a1", version, null);
    MvcResult personalOtherRes = grant("u_teacher_a", "k-personal-other", personalOther);
    assertEquals(422, personalOtherRes.getResponse().getStatus());
    assertEquals("VALIDATION_FAILED", errorCode(personalOtherRes));

    Map<String, Object> badExpires = grantMap("u_student_a1", version, "CLASS_A");
    badExpires.put("expiresAt", "not-a-timestamp");
    MvcResult badExpiresRes = grant("u_teacher_a", "k-bad-expires", badExpires);
    assertEquals(422, badExpiresRes.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(badExpiresRes));

    Map<String, Object> unknownField = grantMap("u_student_a1", version, "CLASS_A");
    unknownField.put("role", "TEACHER");
    MvcResult unknownFieldRes = grant("u_teacher_a", "k-unknown-field", unknownField);
    assertEquals(422, unknownFieldRes.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(unknownFieldRes));

    assertEquals(0, learning.objectGrants().size());
    assertEquals(auditBefore, store.auditEvents().size());

    MvcResult personal =
        grant("u_teacher_a", "k-personal-self", grantMap("u_teacher_a", version, null));
    assertEquals(200, personal.getResponse().getStatus());
    JsonNode personalView = json(personal);
    assertEquals("u_teacher_a", personalView.path("subject").asText());
    assertTrue(personalView.path("classId").isNull());
    assertTrue(personalView.path("active").asBoolean());

    MvcResult teacherDetail =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant_checks")
                    .header("X-Actor-Id", "u_teacher_a")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, teacherDetail.getResponse().getStatus());

    MvcResult studentStillHidden =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_grant_checks")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, studentStillHidden.getResponse().getStatus());
  }

  @Test
  void revokeEnforcesOwnershipIdempotencyRoleAndStateOrdering() throws Exception {
    publish("u_teacher_a", "k-pub", publishBody("ex_f9_revoke"));
    Map<String, Object> version = versionMap("ex_f9_revoke", SET_A, S_REV_A);
    Map<String, Object> grantBody = grantMap("u_student_a1", version, "CLASS_A");
    MvcResult granted = grant("u_teacher_a", "k-grant", grantBody);
    assertEquals(200, granted.getResponse().getStatus());
    String grantId = json(granted).path("grantId").asText();

    // 不存在或非原授予人统一 404，且先于幂等键检查。
    MvcResult unknownGrant = revoke("u_teacher_a", null, "lgr_unknown", Map.of());
    assertEquals(404, unknownGrant.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(unknownGrant));

    MvcResult otherTeacher = revoke("u_teacher_b", null, grantId, Map.of());
    assertEquals(404, otherTeacher.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", errorCode(otherTeacher));

    MvcResult missingKey = revoke("u_teacher_a", null, grantId, Map.of());
    assertEquals(400, missingKey.getResponse().getStatus());
    assertEquals("IDEMPOTENCY_KEY_REQUIRED", errorCode(missingKey));

    Map<String, Object> unknownField = new LinkedHashMap<>();
    unknownField.put("reason", "撤回");
    unknownField.put("revokedBy", "u_teacher_b");
    MvcResult badPayload = revoke("u_teacher_a", "k-bad-payload", grantId, unknownField);
    assertEquals(422, badPayload.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", errorCode(badPayload));
    assertTrue(learning.objectGrant(grantId).orElseThrow().active());

    MvcResult revoked = revoke("u_teacher_a", "k-revoke", grantId, Map.of("reason", "完成学习"));
    assertEquals(200, revoked.getResponse().getStatus());
    JsonNode revokedView = json(revoked);
    assertFalse(revokedView.path("active").asBoolean());
    assertEquals(2, revokedView.path("revision").asInt());

    // 同键同摘要重放返回原回执，不因已撤权改报 409。
    MvcResult replay = revoke("u_teacher_a", "k-revoke", grantId, Map.of("reason", "完成学习"));
    assertEquals(200, replay.getResponse().getStatus());
    assertEquals(revokedView, json(replay));
    assertEquals(1, audits("REVOKE_LEARNING_OBJECT").size());

    // 新幂等键再次撤回已撤授予 → 409 STAGE_CLOSED。
    MvcResult again = revoke("u_teacher_a", "k-revoke-again", grantId, Map.of());
    assertEquals(409, again.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", errorCode(again));
    LearningObjectGrant latest = learning.objectGrant(grantId).orElseThrow();
    assertFalse(latest.active());
    assertEquals(2, latest.revision());
    assertEquals(1, audits("REVOKE_LEARNING_OBJECT").size());

    MvcResult hidden =
        mvc.perform(
                get("/api/v1/teaching/learning/examples/ex_f9_revoke")
                    .header("X-Actor-Id", "u_student_a1")
                    .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, hidden.getResponse().getStatus());

    // 原授予人失去 TEACHER 角色后不可再发起撤权。
    MvcResult granted2 = grant("u_teacher_a", "k-grant-2", grantBody);
    assertEquals(200, granted2.getResponse().getStatus());
    String grantId2 = json(granted2).path("grantId").asText();
    store.putActor(actor("u_teacher_a", null, "STUDENT"));
    MvcResult roleLost = revoke("u_teacher_a", "k-revoke-role", grantId2, Map.of());
    assertEquals(403, roleLost.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", errorCode(roleLost));
    assertTrue(learning.objectGrant(grantId2).orElseThrow().active());
  }

  /** 从平台学习服务读取已发布示例关键快照，供首个发布测试断言。 */
  private record LearningServicePublished(
      String rRev, int itemCount, Set<String> itemIds, List<String> typeCodes) {
    static LearningServicePublished current(PlatformLearningService learning) {
      var example = learning.publishedExamples().getFirst().example();
      Set<String> ids = new LinkedHashSet<>();
      List<String> types = new java.util.ArrayList<>();
      for (var item : example.items()) {
        ids.add(item.id());
        types.add(item.typeCode());
      }
      return new LearningServicePublished(
          example.version().rRev(), example.items().size(), ids, types);
    }
  }
}
