package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService;
import cn.edu.nju.legalargument.proposition.TeachingComparison;
import cn.edu.nju.legalargument.proposition.TeachingFeedback;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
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
 * 教学侧 F12/F13 只读路由 HTTP 集成测试（issue #124）：
 * 比对报告历史、已发布差异讲解、班级学情，以及对象链/可见性/提交锁定/标准公开/反馈发布门禁与只读零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformTeachingComparisonControllerTest {

  private static final String REASONING =
      "本案争议焦点为被告是否应支付报酬。原告提交欠条，被告尚欠劳务报酬一万元。";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private TeachingPracticeFacade practice;
  @Autowired private PlatformTeachingComparisonService comparisons;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    practice.reset();
    if (comparisons != null) {
      comparisons.reset();
    }

    putActor("u_teacher_a", null, "TEACHER");
    putActor("u_teacher_b", null, "TEACHER");
    putActor("u_student_a1", "CLASS_A", "STUDENT");
    putActor("u_student_a2", "CLASS_A", "STUDENT");
    putActor("u_student_b1", "CLASS_B", "STUDENT");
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

  private String body(Object value) throws Exception {
    return mapper.writeValueAsString(value);
  }

  private String standardSetBody(String setId, boolean publishImmediately) throws Exception {
    return body(Map.of(
        "standardSetId", setId,
        "classId", "CLASS_A",
        "title", "劳务合同标准标注",
        "gRev", "gRev-v1.2",
        "publishImmediately", publishImmediately,
        "standards", List.of(Map.of(
            "sRev", "sRev_01",
            "questionId", "q_1",
            "reasoningText", REASONING,
            "elements", List.of(
                Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
                Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
                Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", "SM")),
            "relations", List.of(Map.of(
                "relationId", "r_1",
                "kind", "S",
                "seq", 1,
                "operands", List.of(
                    Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                    Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))))))));
  }

  private String releaseBody(String releaseId, String standardSetId, Map<String, Object> parameters)
      throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("releaseId", releaseId);
    body.put("classId", "CLASS_A");
    body.put("title", "第一周劳务合同论证练习");
    body.put("gRev", "gRev-v1.2");
    body.put("standardSetId", standardSetId);
    body.put("maxAttempts", 1);
    if (parameters != null) {
      body.put("comparisonParameters", parameters);
    }
    body.put("questions", List.of(Map.of(
        "questionId", "q_1",
        "title", "案例一：劳务报酬",
        "docId", "doc_demo_01",
        "dRev", "dRev-demo-01",
        "prompt", "请标注争议焦点、事实、规范及支持关系",
        "reasoningRange", Map.of("start16", 100, "end16", 100 + REASONING.length()),
        "reasoningText", REASONING)));
    return body(body);
  }

  private String answerBody(String thirdType) throws Exception {
    return body(Map.of(
        "elements", List.of(
            Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
            Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
            Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", thirdType)),
        "relations", List.of(Map.of(
            "relationId", "r_1",
            "kind", "S",
            "seq", 1,
            "operands", List.of(
                Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))))));
  }

  private String createStandard(String setId, boolean publishImmediately) throws Exception {
    MvcResult res = mvc.perform(post("/api/v1/teaching/standard-sets")
            .header("X-Actor-Id", "u_teacher_a")
            .header("Idempotency-Key", "k-std-" + setId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(standardSetBody(setId, publishImmediately)))
        .andReturn();
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString());
    return json(res).path("etag").asText();
  }

  private void createRelease(String releaseId, String setId, Map<String, Object> parameters)
      throws Exception {
    MvcResult res = mvc.perform(post("/api/v1/teaching/releases")
            .header("X-Actor-Id", "u_teacher_a")
            .header("Idempotency-Key", "k-rel-" + releaseId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(releaseBody(releaseId, setId, parameters)))
        .andReturn();
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString());
  }

  private String claimAndOpenDraft(String releaseId, String studentId) throws Exception {
    MvcResult claim = mvc.perform(post("/api/v1/teaching/releases/" + releaseId + "/assignments/claim")
            .header("X-Actor-Id", studentId)
            .header("Idempotency-Key", "k-claim-" + releaseId + "-" + studentId))
        .andReturn();
    assertEquals(200, claim.getResponse().getStatus(), claim.getResponse().getContentAsString());
    String assignmentId = json(claim).path("assignmentId").asText();
    MvcResult open = mvc.perform(post("/api/v1/teaching/assignments/" + assignmentId + "/attempts")
            .header("X-Actor-Id", studentId)
            .header("Idempotency-Key", "k-open-" + assignmentId))
        .andReturn();
    assertEquals(200, open.getResponse().getStatus(), open.getResponse().getContentAsString());
    return json(open).path("attemptId").asText();
  }

  private JsonNode saveAndSubmit(String attemptId, String studentId, String thirdType)
      throws Exception {
    MvcResult saved = mvc.perform(put("/api/v1/teaching/attempts/" + attemptId + "/answers/q_1")
            .header("X-Actor-Id", studentId)
            .header("If-Match", "\"1\"")
            .header("Idempotency-Key", "k-save-" + attemptId)
            .contentType(MediaType.APPLICATION_JSON)
            .content(answerBody(thirdType)))
        .andReturn();
    assertEquals(200, saved.getResponse().getStatus(), saved.getResponse().getContentAsString());
    String etag = json(saved).path("etag").asText();
    MvcResult submitted = mvc.perform(post("/api/v1/teaching/attempts/" + attemptId + "/submit")
            .header("X-Actor-Id", studentId)
            .header("If-Match", etag)
            .header("Idempotency-Key", "k-submit-" + attemptId))
        .andReturn();
    assertEquals(200, submitted.getResponse().getStatus(), submitted.getResponse().getContentAsString());
    return json(submitted);
  }

  @Test
  void servesReportsFeedbackAndSummaryWithGatesAndReadOnlyZeroSideEffects() throws Exception {
    String stdEtag = createStandard("set_c1", false);
    createRelease("rel_c1", "set_c1", null);
    String attemptId = claimAndOpenDraft("rel_c1", "u_student_a1");

    // 未提交锁定：草稿对本人也禁读 F12/F13 内容 → 403；拒绝体不含派生内容
    MvcResult draftReport = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
            .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(403, draftReport.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(draftReport).path("error").path("code").asText());
    assertNoDerivedLeak(draftReport);

    JsonNode submitted = saveAndSubmit(attemptId, "u_student_a1", "SF");
    assertTrue(submitted.path("locked").asBoolean());

    // 标准未公开：已提交作答也不可读 F12/F13 → 403 SCOPE_DENIED
    MvcResult unpublished = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
            .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(403, unpublished.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(unpublished).path("error").path("code").asText());
    assertNoDerivedLeak(unpublished);

    // 未认证 → 401
    assertEquals(401, mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports"))
        .andReturn().getResponse().getStatus());

    // 公开标准 → 平台按既有已提交作答生成现行报告（非 GET 触发）
    MvcResult published = mvc.perform(post("/api/v1/teaching/standard-sets/set_c1/publish")
            .header("X-Actor-Id", "u_teacher_a")
            .header("If-Match", stdEtag)
            .header("Idempotency-Key", "k-pub-c1"))
        .andReturn();
    assertEquals(200, published.getResponse().getStatus(), published.getResponse().getContentAsString());

    PlatformStore.Snapshot storeBefore = store.snapshot();
    AttemptRecord attemptBefore = practice.findAttempt(attemptId).orElseThrow();

    // 本人读报告：200，版本/参数/差异结构完整，并兼容前端 TeachingResults 字段
    MvcResult reportRes = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
            .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(200, reportRes.getResponse().getStatus(), reportRes.getResponse().getContentAsString());
    JsonNode reportJson = json(reportRes);
    assertEquals("SUCCEEDED", reportJson.path("status").asText());
    assertEquals(1, reportJson.path("total").asInt());
    String currentDigest = reportJson.path("currentParamsDigest").asText();
    assertTrue(currentDigest.matches("[0-9a-f]{64}"));
    JsonNode report = reportJson.path("reports").get(0);
    assertTrue(report.path("current").asBoolean());
    assertEquals(currentDigest, report.path("paramsDigest").asText());
    assertEquals(currentDigest, report.path("overview").path("paramsDigest").asText());
    assertEquals("consistency-v1.2", report.path("overview").path("algorithmVersion").asText());
    assertTrue(report.path("overview").path("reportId").asText().startsWith("trpt_"));
    assertEquals(0, report.path("overview").path("weights").path("element").decimalValue()
        .compareTo(new java.math.BigDecimal("0.60")));
    assertEquals(0, report.path("overview").path("weights").path("relation").decimalValue()
        .compareTo(new java.math.BigDecimal("0.40")));
    assertTrue(report.path("overview").path("overallRate").isNumber());
    assertEquals(2, report.path("overview").path("dimensions").size());
    assertTrue(report.path("elements").isArray());
    assertTrue(report.path("relationDifferences").isArray());
    assertTrue(report.path("excludedRelations").isArray());
    assertEquals("q_1", report.path("questionId").asText());
    assertEquals("dRev-demo-01", report.path("dRev").asText());
    assertEquals("gRev-v1.2", report.path("gRev").asText());
    String reportId = report.path("overview").path("reportId").asText();

    // 本班任课教师同样可读；同班其他学生 / 异班学生 / 异班教师 → 404
    assertEquals(200, mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
        .header("X-Actor-Id", "u_teacher_a")).andReturn().getResponse().getStatus());
    for (String actor : List.of("u_student_a2", "u_student_b1", "u_teacher_b")) {
      MvcResult denied = mvc.perform(get(
              "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
          .header("X-Actor-Id", actor)).andReturn();
      assertEquals(404, denied.getResponse().getStatus(), actor);
      assertEquals("NOT_VISIBLE", json(denied).path("error").path("code").asText());
      assertNoDerivedLeak(denied);
    }

    // 反馈尚未发布 → 403 SCOPE_DENIED 且不泄露报告 ID/差异/要素数
    MvcResult noFeedback = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/feedback")
        .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(403, noFeedback.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(noFeedback).path("error").path("code").asText());
    assertFalse(noFeedback.getResponse().getContentAsString(StandardCharsets.UTF_8).contains(reportId));
    assertNoDerivedLeak(noFeedback);

    // 发布差异讲解（平台内部服务；正式评价写 API 尚未开设）后，学生与教师可读
    PracticeReleaseRecord release = practice.findRelease("rel_c1").orElseThrow();
    StandardSetRecord set = practice.findStandardSet("set_c1").orElseThrow();
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = practice.findAttempt(attemptId).orElseThrow();
    TeachingComparison.Report storedReport = comparisons.history(attempt, release, set, entry)
        .reports().getFirst().report();
    TeachingComparison.ElementRow diffRow = storedReport.elements().stream()
        .filter(row -> !row.differences().isEmpty()).findFirst().orElseThrow();
    TeachingFeedback.Annotation annotation = new TeachingFeedback.Annotation(
        new TextInterval(0, 2),
        new TeachingFeedback.GuideCitation("§1.1", new TextInterval(0, 2)),
        "kp_1", "复习要点", false);
    comparisons.publishFeedback(attempt, release, set, entry,
        new TeachingFeedback.GuideCopy("gRev-v1.2", REASONING),
        List.of(new TeachingFeedback.Note(diffRow, null, annotation)));

    MvcResult feedbackRes = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/feedback")
        .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(200, feedbackRes.getResponse().getStatus(), feedbackRes.getResponse().getContentAsString());
    JsonNode feedbackJson = json(feedbackRes);
    assertEquals(1, feedbackJson.path("total").asInt());
    JsonNode explanation = feedbackJson.path("explanations").get(0);
    assertEquals("kp_1", explanation.path("knowledgePointId").asText());
    assertNotNull(explanation.path("criterionRange"));
    assertEquals("本案", explanation.path("criterionText").asText());
    assertEquals("§1.1", explanation.path("guideLocator").asText());
    assertFalse(explanation.path("disputed").asBoolean());

    // 班级学情：仅本班任课教师；分母固定为发布时受众 2（含未领取 u_student_a2）
    MvcResult summaryRes = mvc.perform(get(
            "/api/v1/teaching/releases/rel_c1/questions/q_1/learning-summary")
        .header("X-Actor-Id", "u_teacher_a")).andReturn();
    assertEquals(200, summaryRes.getResponse().getStatus(), summaryRes.getResponse().getContentAsString());
    JsonNode summary = json(summaryRes);
    assertEquals("q_1", summary.path("cohort").path("questionId").asText());
    assertEquals("SINGLE", summary.path("attemptPolicy").asText());
    assertEquals(2, summary.path("assigned").asInt());
    assertEquals(1, summary.path("submitted").asInt());
    assertEquals(1, summary.path("reported").asInt());
    assertEquals(1, summary.path("comparable").asInt());
    assertTrue(summary.path("smallSample").isBoolean());
    assertTrue(summary.path("averageConsistency").isNumber());
    assertTrue(summary.path("elementDifferences").isArray());
    assertTrue(summary.path("relationDifferences").isArray());
    assertEquals(1, summary.path("elementDifferences").size());
    assertEquals("TYPE_DIFF", summary.path("elementDifferences").get(0).path("difference").asText());

    // 同班学生 / 异班教师 / 未认证请求学情 → 403/404/401；同班未提交学生也不可读
    MvcResult studentSummary = mvc.perform(get(
            "/api/v1/teaching/releases/rel_c1/questions/q_1/learning-summary")
        .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(403, studentSummary.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(studentSummary).path("error").path("code").asText());
    assertNoDerivedLeak(studentSummary);
    assertEquals(404, mvc.perform(get(
            "/api/v1/teaching/releases/rel_c1/questions/q_1/learning-summary")
        .header("X-Actor-Id", "u_teacher_b")).andReturn().getResponse().getStatus());
    assertEquals(401, mvc.perform(get(
            "/api/v1/teaching/releases/rel_c1/questions/q_1/learning-summary"))
        .andReturn().getResponse().getStatus());

    // 以上全部 GET 只读零副作用：平台存储与练习作答状态未变化，报告历史未被追加
    assertEquals(storeBefore, store.snapshot(), "F12/F13 GET 不得产生平台持久化副作用");
    AttemptRecord attemptAfter = practice.findAttempt(attemptId).orElseThrow();
    assertEquals(attemptBefore, attemptAfter, "F12/F13 GET 不得修改作答状态");
    assertEquals(1, comparisons.history(attemptAfter, release, set, entry).reports().size());

    // 撤权学生（曾通过授予成为有效成员且已提交）立即 404
    MvcResult grant = mvc.perform(post("/api/v1/teaching/grants")
            .header("X-Actor-Id", "u_teacher_a")
            .header("Idempotency-Key", "k-g-rev")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("groupId", "CLASS_A", "userId", "u_student_revokable"))))
        .andReturn();
    assertEquals(200, grant.getResponse().getStatus());
    String grantId = json(grant).path("grantId").asText();
    createRelease("rel_rev", "set_c1", null);
    String revokedAttempt = claimAndOpenDraft("rel_rev", "u_student_revokable");
    saveAndSubmit(revokedAttempt, "u_student_revokable", "SF");
    MvcResult revoke = mvc.perform(post("/api/v1/teaching/grants/" + grantId + "/revoke")
            .header("X-Actor-Id", "u_teacher_a")
            .header("Idempotency-Key", "k-g-revoke")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{}")).andReturn();
    assertEquals(200, revoke.getResponse().getStatus());
    MvcResult revokedRead = mvc.perform(get(
            "/api/v1/teaching/attempts/" + revokedAttempt + "/answers/q_1/comparison-reports")
        .header("X-Actor-Id", "u_student_revokable")).andReturn();
    assertEquals(404, revokedRead.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(revokedRead).path("error").path("code").asText());
  }

  @Test
  void keepsParameterVersionsAndIgnoresLateAddedClassMembersInSummary() throws Exception {
    createStandard("set_c2", true);
    Map<String, Object> customParams = new LinkedHashMap<>();
    customParams.put("weights", Map.of("element", new java.math.BigDecimal("0.70"),
        "relation", new java.math.BigDecimal("0.30")));
    customParams.put("alignmentScoreThreshold", 0.60);
    customParams.put("boundaryToleranceChars", 3);
    customParams.put("countingGranularity", List.of("element", "relation"));
    createRelease("rel_c2", "set_c2", customParams);

    // 发布记录回显参数
    MvcResult releaseRead = mvc.perform(get("/api/v1/teaching/releases/rel_c2")
            .header("X-Actor-Id", "u_teacher_a")).andReturn();
    assertEquals(200, releaseRead.getResponse().getStatus());
    JsonNode params = json(releaseRead).path("comparisonParameters");
    assertEquals(0, params.path("weights").path("element").decimalValue()
        .compareTo(new java.math.BigDecimal("0.70")));
    assertEquals(0.60, params.path("alignmentScoreThreshold").asDouble(), 1e-9);
    assertEquals(3, params.path("boundaryToleranceChars").asInt());

    String attemptId = claimAndOpenDraft("rel_c2", "u_student_a1");
    saveAndSubmit(attemptId, "u_student_a1", "SF");

    // 按另一组参数再生成报告版本（模拟计量口径调整），旧报告保持可回读并标记非现行
    AttemptRecord attempt = practice.findAttempt(attemptId).orElseThrow();
    PracticeReleaseRecord release = practice.findRelease("rel_c2").orElseThrow();
    StandardSetRecord set = practice.findStandardSet("set_c2").orElseThrow();
    StandardEntry entry = set.standards().getFirst();
    var defaultVersion = comparisons.generateReport(attempt, release, set, entry,
        TeachingPracticeFacade.ComparisonParameters.defaults());
    var customVersion = comparisons.generateReport(attempt, release, set, entry,
        release.comparisonParameters());
    assertFalse(defaultVersion.overview().reportId().equals(customVersion.overview().reportId()));

    // 重复同参数生成幂等复用同一报告 ID
    var customAgain = comparisons.generateReport(attempt, release, set, entry,
        release.comparisonParameters());
    assertEquals(customVersion.overview().reportId(), customAgain.overview().reportId());

    MvcResult historyRes = mvc.perform(get(
            "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports")
        .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(200, historyRes.getResponse().getStatus());
    JsonNode history = json(historyRes);
    assertEquals("SUCCEEDED", history.path("status").asText());
    assertEquals(2, history.path("total").asInt());
    int currentCount = 0;
    for (JsonNode row : history.path("reports")) {
      if (row.path("current").asBoolean()) {
        currentCount++;
        assertEquals(history.path("currentParamsDigest").asText(), row.path("paramsDigest").asText());
        assertEquals(0, row.path("overview").path("weights").path("element").decimalValue()
            .compareTo(new java.math.BigDecimal("0.70")));
        assertEquals(0.60, row.path("overview").path("alignmentScoreThreshold").asDouble(), 1e-9);
        assertEquals(3, row.path("overview").path("boundaryToleranceChars").asInt());
      }
    }
    assertEquals(1, currentCount);
    assertTrue(history.path("currentParamsDigest").asText().matches("[0-9a-f]{64}"));

    // 发布后新增班级成员不进固定受众分母
    putActor("u_student_a3", "CLASS_A", "STUDENT");
    MvcResult lateGrant = mvc.perform(post("/api/v1/teaching/grants")
            .header("X-Actor-Id", "u_teacher_a")
            .header("Idempotency-Key", "k-g-a3")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body(Map.of("groupId", "CLASS_A", "userId", "u_student_a3"))))
        .andReturn();
    assertEquals(200, lateGrant.getResponse().getStatus());

    MvcResult summaryRes = mvc.perform(get(
            "/api/v1/teaching/releases/rel_c2/questions/q_1/learning-summary")
        .header("X-Actor-Id", "u_teacher_a")).andReturn();
    assertEquals(200, summaryRes.getResponse().getStatus());
    JsonNode summary = json(summaryRes);
    assertEquals(2, summary.path("assigned").asInt());
    assertEquals(1, summary.path("submitted").asInt());
    assertEquals(0, summary.path("cohort").path("weights").path("element").decimalValue()
        .compareTo(new java.math.BigDecimal("0.70")));
    assertEquals(0.60, summary.path("cohort").path("alignmentScoreThreshold").asDouble(), 1e-9);
    assertEquals(3, summary.path("cohort").path("boundaryToleranceChars").asInt());

    // 未公开标准不可读学情（403）且不泄露派生数据
    createStandard("set_c3", false);
    createRelease("rel_c3", "set_c3", null);
    String unsubmittedAttempt = claimAndOpenDraft("rel_c3", "u_student_a1");
    MvcResult hiddenFeedback = mvc.perform(get(
            "/api/v1/teaching/attempts/" + unsubmittedAttempt + "/answers/q_1/feedback")
        .header("X-Actor-Id", "u_student_a1")).andReturn();
    assertEquals(403, hiddenFeedback.getResponse().getStatus());
    assertNoDerivedLeak(hiddenFeedback);
  }

  @Test
  void rejectsInvalidComparisonParametersWith422AndZeroSideEffects() throws Exception {
    createStandard("set_inv", true);
    PlatformStore.Snapshot storeBefore = store.snapshot();
    List<Map<String, Object>> invalid = List.of(
        Map.of("weights", Map.of("element", 0.70, "relation", 0.20)),
        Map.of("weights", Map.of("element", 1.20, "relation", -0.20)),
        Map.of("alignmentScoreThreshold", 0.0),
        Map.of("alignmentScoreThreshold", 1.5),
        Map.of("boundaryToleranceChars", -1),
        Map.of("countingGranularity", List.of("element")));
    int index = 0;
    for (Map<String, Object> parameters : invalid) {
      String releaseId = "rel_inv_" + index++;
      MvcResult res = mvc.perform(post("/api/v1/teaching/releases")
              .header("X-Actor-Id", "u_teacher_a")
              .header("Idempotency-Key", "k-inv-" + releaseId)
              .contentType(MediaType.APPLICATION_JSON)
              .content(releaseBody(releaseId, "set_inv", parameters)))
          .andReturn();
      assertEquals(422, res.getResponse().getStatus(), parameters + " -> "
          + res.getResponse().getContentAsString(StandardCharsets.UTF_8));
      JsonNode error = json(res).path("error");
      assertEquals("INVALID_OPERAND", error.path("code").asText(), parameters.toString());
      assertTrue(error.path("details").get(0).path("field").asText()
          .startsWith("comparisonParameters"), parameters.toString());
      assertTrue(practice.findRelease(releaseId).isEmpty(), "被拒请求不得落库：" + releaseId);
    }
    assertTrue(practice.listReleasesByClass("CLASS_A").isEmpty());
    assertEquals(storeBefore, store.snapshot());
  }

  private static void assertNoDerivedLeak(MvcResult result) throws Exception {
    String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertFalse(raw.contains("reportId"), "拒绝体不得携带报告 ID: " + raw);
    assertFalse(raw.contains("TYPE_DIFF"), "拒绝体不得携带差异: " + raw);
    assertFalse(raw.contains("differences"), "拒绝体不得携带差异: " + raw);
    assertFalse(raw.contains("\"elements\""), "拒绝体不得携带标准要素: " + raw);
    assertFalse(raw.contains("overallRate"), "拒绝体不得携带一致率: " + raw);
  }
}
