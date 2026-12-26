package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService.LearningObjectGrant;
import cn.edu.nju.legalargument.relationrender.LearningService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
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

@SpringBootTest
@AutoConfigureMockMvc
class PlatformLearningControllerTest {

  private static final String G_REV = "gRev-v1.2";
  private static final String REASONING = "合同成立。合同成立。应当付款。";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private TeachingPracticeFacade practice;
  @Autowired private PlatformLearningService learning;
  @Autowired private ObjectMapper mapper;

  private LearningService.Version version;
  private LearningService.Example example;

  @BeforeEach
  void seed() throws Exception {
    store.reset();
    practice.reset();
    learning.reset();

    store.putActor(actor("u_teacher_a", null, "TEACHER"));
    store.putActor(actor("u_student_a1", "CLASS_A", "STUDENT"));
    store.putActor(actor("u_student_b1", "CLASS_B", "STUDENT"));
    store.putActor(actor("u_student_idle", null, "STUDENT"));
    store.putActor(actor("u_other", null, "TASK_CREATOR"));
    store.putClassGroup(new ClassGroup("CLASS_A", "法学一班", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_B", "法学二班", "u_teacher_b"));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", true));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_b1", true));

    version =
        new LearningService.Version(
            "demo_test_01", "std_1", "sRev_1", "doc_1", "dRev_1", G_REV, "cRev_1", "pRev_1", "rRev_1");
    example = example(version);
    learning.publishExample(example, "u_teacher_a");
    learning.grantObject("u_student_a1", "CLASS_A", version, "u_teacher_a", null, "同班学习示例");
  }

  private static Actor actor(String id, String classId, String... roles) {
    return new Actor(id, new LinkedHashSet<>(List.of(roles)), classId);
  }

  private static LearningService.Example example(LearningService.Version version) throws Exception {
    List<LearningService.Item> items =
        List.of(
            item(REASONING, "p_1", "SF", 0, 5),
            item(REASONING, "p_2", "SF", 5, 10),
            item(REASONING, "p_3", "GM-L", 10, 15));
    return new LearningService.Example(
        version,
        "劳务合同示例",
        "REASONING_LOCAL",
        new LearningService.Range(100, 100 + REASONING.length()),
        REASONING,
        items,
        "<svg data-origin=\"p_1\"></svg>");
  }

  private static LearningService.Item item(
      String text, String id, String typeCode, int start, int end) throws Exception {
    String quote = text.substring(start, end);
    String hash =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(quote.getBytes(StandardCharsets.UTF_8)));
    return new LearningService.Item(id, typeCode, start, end, hash);
  }

  private JsonNode json(MvcResult res) throws Exception {
    return mapper.readTree(res.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String versionJson() throws Exception {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("exampleId", version.exampleId());
    map.put("standardSetId", version.standardSetId());
    map.put("sRev", version.sRev());
    map.put("docId", version.docId());
    map.put("dRev", version.dRev());
    map.put("gRev", version.gRev());
    map.put("cRev", version.cRev());
    map.put("pRev", version.pRev());
    map.put("rRev", version.rRev());
    return mapper.writeValueAsString(map);
  }

  private String progressBody(String entryKey, boolean includeVersion, String itemId) throws Exception {
    Map<String, Object> map = new LinkedHashMap<>();
    map.put("gRev", G_REV);
    map.put("entryKey", entryKey);
    map.put("version", includeVersion ? mapper.readTree(versionJson()) : null);
    map.put("itemId", itemId);
    return mapper.writeValueAsString(map);
  }

  @Test
  void entriesRequiresAuthAndBindingAndRejectsExtraSubjectParams() throws Exception {
    assertEquals(401, mvc.perform(get("/api/v1/teaching/learning/entries").param("gRev", G_REV))
        .andReturn().getResponse().getStatus());

    MvcResult other =
        mvc.perform(get("/api/v1/teaching/learning/entries")
                .header("X-Actor-Id", "u_other")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(404, other.getResponse().getStatus());
    assertEquals("NOT_VISIBLE", json(other).path("error").path("code").asText());
    assertEquals("no-store", other.getResponse().getHeader("Cache-Control"));

    MvcResult ok =
        mvc.perform(get("/api/v1/teaching/learning/entries")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, ok.getResponse().getStatus());
    assertEquals("no-store", ok.getResponse().getHeader("Cache-Control"));
    JsonNode body = json(ok);
    assertEquals(G_REV, body.path("gRev").asText());
    assertEquals("v1.2", body.path("guideVersion").asText());
    assertEquals("v1.4", body.path("dictionaryVersion").asText());
    assertTrue(body.path("entries").toString().contains("示例文书"));
    assertTrue(body.path("availableActions").toString().contains("GET"));
    assertTrue(body.path("availableActions").toString().contains("PUT"));

    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/learning/entries")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", "gRev-other"))
            .andReturn()
            .getResponse()
            .getStatus());
    MvcResult extra =
        mvc.perform(get("/api/v1/teaching/learning/entries")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV)
                .param("userId", "u_student_b1"))
            .andReturn();
    assertEquals(422, extra.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(extra).path("error").path("code").asText());
  }

  @Test
  void visibilityFollowsObjectGrantClassMembershipAndRevocation() throws Exception {
    MvcResult a1 =
        mvc.perform(get("/api/v1/teaching/learning/examples")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, a1.getResponse().getStatus());
    assertEquals(1, json(a1).size());
    assertEquals(3, json(a1).get(0).path("count").asInt());

    MvcResult detail =
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, detail.getResponse().getStatus());
    JsonNode d = json(detail);
    assertEquals(REASONING, d.path("reasoningText").asText());
    assertEquals("REASONING_LOCAL", d.path("coordinateBasis").asText());
    assertEquals(3, d.path("items").size());
    assertTrue(d.path("svg").asText().contains("data-origin"));

    MvcResult b1 =
        mvc.perform(get("/api/v1/teaching/learning/examples")
                .header("X-Actor-Id", "u_student_b1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, b1.getResponse().getStatus());
    assertEquals(0, json(b1).size());
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_b1")
                .param("gRev", G_REV))
            .andReturn()
            .getResponse()
            .getStatus());

    // 教师角色不自动扩权；显式个人授予（classId 为空）才可见。
    MvcResult teacherBefore =
        mvc.perform(get("/api/v1/teaching/learning/examples")
                .header("X-Actor-Id", "u_teacher_a")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(0, json(teacherBefore).size());
    LearningObjectGrant personal =
        learning.grantObject("u_teacher_a", null, version, "u_admin", null, "个人示例");
    MvcResult teacherAfter =
        mvc.perform(get("/api/v1/teaching/learning/examples")
                .header("X-Actor-Id", "u_teacher_a")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(1, json(teacherAfter).size());
    learning.revokeObject(personal.grantId(), "u_admin", "收回");
    assertEquals(
        0,
        json(
                mvc.perform(get("/api/v1/teaching/learning/examples")
                        .header("X-Actor-Id", "u_teacher_a")
                        .param("gRev", G_REV))
                    .andReturn())
            .size());

    // 撤权即时失效。
    LearningObjectGrant classGrant = learning.objectGrants().get(0);
    learning.revokeObject(classGrant.grantId(), "u_teacher_a", "撤权");
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn()
            .getResponse()
            .getStatus());

    // 重新授予但成员资格停用：仍不可见。
    learning.grantObject("u_student_a1", "CLASS_A", version, "u_teacher_a", null, "再授予");
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", false, false));
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn()
            .getResponse()
            .getStatus());

    // 过期授予不可见。
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", true, false));
    learning.grantObject(
        "u_student_b1", "CLASS_B", version, "u_teacher_b", "2000-01-01T00:00:00Z", "过期");
    assertEquals(
        404,
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_b1")
                .param("gRev", G_REV))
            .andReturn()
            .getResponse()
            .getStatus());
    // 未过期的班级授予仍可见。
    assertEquals(
        200,
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn()
            .getResponse()
            .getStatus());
  }

  @Test
  void searchAndOccurrencesReturnAuthorizedSortedSubset() throws Exception {
    MvcResult search =
        mvc.perform(get("/api/v1/teaching/learning/search")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV)
                .param("q", "合同"))
            .andReturn();
    assertEquals(200, search.getResponse().getStatus());
    assertEquals(1, json(search).size());
    assertEquals(3, json(search).get(0).path("count").asInt());

    MvcResult noMatch =
        mvc.perform(get("/api/v1/teaching/learning/search")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV)
                .param("q", "不存在"))
            .andReturn();
    assertEquals(0, json(noMatch).size());

    MvcResult occ =
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01/occurrences")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV)
                .param("typeCode", "SF"))
            .andReturn();
    assertEquals(200, occ.getResponse().getStatus());
    JsonNode items = json(occ).path("items");
    assertEquals(2, items.size());
    assertEquals("p_1", items.get(0).path("id").asText());
    assertEquals("p_2", items.get(1).path("id").asText());

    MvcResult missingType =
        mvc.perform(get("/api/v1/teaching/learning/examples/demo_test_01/occurrences")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(422, missingType.getResponse().getStatus());
  }

  @Test
  void progressIsOwnScopedIdempotentAndReadDoesNotWrite() throws Exception {
    MvcResult initial =
        mvc.perform(get("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(200, initial.getResponse().getStatus());
    assertEquals(0, json(initial).size());
    // 首次读取不写进度。
    assertEquals(0, learning.progress(store.findActor("u_student_a1").orElseThrow(), G_REV).size());

    String body = progressBody("示例文书", true, "p_1");
    assertEquals(
        204,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        204,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andReturn()
            .getResponse()
            .getStatus());
    MvcResult after =
        mvc.perform(get("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(1, json(after).size());
    assertEquals("p_1", json(after).get(0).path("itemId").asText());
    assertFalse(json(after).get(0).has("savedAt"));

    // 同键异载荷仍按幂等去重，不覆盖首个结果。
    assertEquals(
        204,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("关系类型", false, null)))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        1,
        json(
                mvc.perform(get("/api/v1/teaching/learning/progress")
                        .header("X-Actor-Id", "u_student_a1")
                        .param("gRev", G_REV))
                    .andReturn())
            .size());

    // 同主体不同入口更新，保留两条并按更新时间升序。
    assertEquals(
        204,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-2")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("关系类型", false, null)))
            .andReturn()
            .getResponse()
            .getStatus());
    MvcResult two =
        mvc.perform(get("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .param("gRev", G_REV))
            .andReturn();
    assertEquals(2, json(two).size());
    assertEquals("示例文书", json(two).get(0).path("entryKey").asText());
    assertEquals("关系类型", json(two).get(1).path("entryKey").asText());

    // 异班学生：不可见该版本 -> 404（其所在班可写，但目标版本未授予）。
    assertEquals(
        404,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_b1")
                .header("Idempotency-Key", "key-b1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
            .andReturn()
            .getResponse()
            .getStatus());

    // 无有效班级/授予的任课学生：写权限不足 403。
    MvcResult denied =
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_idle")
                .header("Idempotency-Key", "key-idle")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("关系类型", false, null)))
            .andReturn();
    assertEquals(403, denied.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());

    // 缺幂等键 422；额外主体字段 422；itemId 无版本 422。
    assertEquals(
        422,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("关系类型", false, null)))
            .andReturn()
            .getResponse()
            .getStatus());
    Map<String, Object> extra = new LinkedHashMap<>();
    extra.put("gRev", G_REV);
    extra.put("entryKey", "关系类型");
    extra.put("version", null);
    extra.put("itemId", null);
    extra.put("subject", "u_student_b1");
    assertEquals(
        422,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-extra")
                .contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(extra)))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        422,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-item")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("示例文书", false, "p_1")))
            .andReturn()
            .getResponse()
            .getStatus());

    // 撤权后以新键写入版本进度，提交前复核失败 404。
    LearningObjectGrant classGrant = learning.objectGrants().get(0);
    learning.revokeObject(classGrant.grantId(), "u_teacher_a", "撤权");
    assertEquals(
        404,
        mvc.perform(put("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .header("Idempotency-Key", "key-after-revoke")
                .contentType(MediaType.APPLICATION_JSON)
                .content(progressBody("示例文书", true, "p_2")))
            .andReturn()
            .getResponse()
            .getStatus());
  }

  @Test
  void contentWritesAndDeletesAreRejectedWith405() throws Exception {
    for (var request :
        List.of(
            post("/api/v1/teaching/learning/entries")
                .header("X-Actor-Id", "u_student_a1"),
            put("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"),
            delete("/api/v1/teaching/learning/examples/demo_test_01")
                .header("X-Actor-Id", "u_student_a1"),
            post("/api/v1/teaching/learning/progress")
                .header("X-Actor-Id", "u_student_a1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))) {
      MvcResult res = mvc.perform(request).andReturn();
      assertEquals(405, res.getResponse().getStatus());
      assertEquals("METHOD_NOT_ALLOWED", json(res).path("error").path("code").asText());
      assertEquals("no-store", res.getResponse().getHeader("Cache-Control"));
    }
  }
}
