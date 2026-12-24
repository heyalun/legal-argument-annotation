package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Release;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** 教学练习发布对象级授权（FR-F14-04/05、V-01/V-02/V-05、P-02）：教师仅限任课班级，学生仅限本班有效成员。 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformTeachingReleaseVisibilityTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("u_teacher_a", null, "TEACHER");
    putActor("u_teacher_b", null, "TEACHER");
    putActor("u_student_a", "CLASS_A", "STUDENT");
    putActor("u_student_inactive", "CLASS_A", "STUDENT");
    putActor("u_student_other", "CLASS_B", "STUDENT");
    putActor("u_student_mismatch", "CLASS_A", "STUDENT");
    putActor("u_annotator_a", "CLASS_A", "PROPOSITION_ANNOTATOR");

    store.putClassGroup(new ClassGroup("CLASS_A", "班级A", "u_teacher_a"));
    store.putClassGroup(new ClassGroup("CLASS_B", "班级B", "u_teacher_b"));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_a", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_student_inactive", false));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_other", true));
    store.putClassMember(new ClassMember("CLASS_B", "u_student_mismatch", true));
    store.putClassMember(new ClassMember("CLASS_A", "u_annotator_a", true));

    store.putRelease(new Release("l_a_01", "CLASS_A", "班级A练习"));
    store.putRelease(new Release("l_b_01", "CLASS_B", "班级B练习"));
    store.putRelease(new Release("l_orphan", "CLASS_MISSING", "无班级练习"));
  }

  private void putActor(String id, String classId, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), classId));
  }

  private MvcResult getRelease(String releaseId, String actorId) throws Exception {
    var request = get("/api/v1/teaching/releases/" + releaseId);
    if (actorId != null) {
      request = request.header("X-Actor-Id", actorId);
    }
    return mvc.perform(request).andReturn();
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private void assertNotVisible(String releaseId, String actorId) throws Exception {
    MvcResult result = getRelease(releaseId, actorId);
    assertEquals(404, result.getResponse().getStatus(), result.getResponse().getContentAsString());
    assertEquals(
        "NOT_VISIBLE",
        json(result).path("error").path("code").asText(),
        "异班/无权/不存在统一 404 NOT_VISIBLE，不泄露存在性");
  }

  @Test
  void teacherReadsOnlyOwnClassRelease() throws Exception {
    MvcResult ok = getRelease("l_a_01", "u_teacher_a");
    assertEquals(200, ok.getResponse().getStatus(), ok.getResponse().getContentAsString());
    JsonNode body = json(ok);
    assertEquals("l_a_01", body.path("releaseId").asText());
    assertEquals("CLASS_A", body.path("classId").asText());
    assertEquals("班级A练习", body.path("title").asText());

    assertNotVisible("l_b_01", "u_teacher_a");
    assertNotVisible("l_a_01", "u_teacher_b");
  }

  @Test
  void studentReadsOnlyOwnClassActiveMembership() throws Exception {
    MvcResult ok = getRelease("l_a_01", "u_student_a");
    assertEquals(200, ok.getResponse().getStatus(), ok.getResponse().getContentAsString());
    assertEquals("l_a_01", json(ok).path("releaseId").asText());

    assertNotVisible("l_b_01", "u_student_a");
    assertNotVisible("l_a_01", "u_student_inactive");
    assertNotVisible("l_b_01", "u_student_mismatch");

    MvcResult other = getRelease("l_b_01", "u_student_other");
    assertEquals(200, other.getResponse().getStatus(), other.getResponse().getContentAsString());
  }

  @Test
  void roleIsCapabilityCeilingAndRevocationTakesEffectImmediately() throws Exception {
    assertNotVisible("l_a_01", "u_annotator_a");

    store.putActor(new Actor("u_student_a", Set.of("TEACHER"), "CLASS_A"));
    assertNotVisible("l_a_01", "u_student_a");

    store.putActor(new Actor("u_student_other", Set.of("STUDENT"), "CLASS_B"));
    assertEquals(200, getRelease("l_b_01", "u_student_other").getResponse().getStatus());
    store.putClassMember(new ClassMember("CLASS_B", "u_student_other", false));
    assertNotVisible("l_b_01", "u_student_other");
  }

  @Test
  void unauthenticatedUnknownAndOrphanReleaseAreRejectedWithoutSideEffects() throws Exception {
    PlatformStore.Snapshot before = store.snapshot();

    MvcResult anonymous = getRelease("l_a_01", null);
    assertEquals(401, anonymous.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(anonymous).path("error").path("code").asText());

    MvcResult unknownActor = getRelease("l_a_01", "u_unknown");
    assertEquals(401, unknownActor.getResponse().getStatus());
    assertEquals("UNAUTHENTICATED", json(unknownActor).path("error").path("code").asText());

    assertNotVisible("l_missing", "u_teacher_a");
    assertNotVisible("l_orphan", "u_student_a");
    assertEquals(before, store.snapshot(), "被拒读请求零副作用");
    assertTrue(store.auditEvents().isEmpty(), "只读练习查询不写审计");
  }
}
