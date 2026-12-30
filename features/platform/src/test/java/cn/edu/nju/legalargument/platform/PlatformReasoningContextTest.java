package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * v1.23（issue #75）：同版理由绑定上下文只读端点 GET /works/{w}/reasoning-context——授权后的同版理由原文、
 * cRev、统一切割单元、启用标签码、当前主体操作权限标记与归档状态；401/404/403/409 判定顺序与零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformReasoningContextTest {

  private static final String BASE = "/api/v1/annotation/works/";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    putActor("pa1", "PROPOSITION_ANNOTATOR");
    putActor("pa2", "PROPOSITION_ANNOTATOR");
    putActor("paa", "PROPOSITION_ADJUDICATOR");
    putActor("ra", "RELATION_ANNOTATOR");
    putActor("outsider", "PROPOSITION_ADJUDICATOR");
  }

  @Test
  void assignmentCandidatesRequireAssignmentControlAndMatchRoundRoles() throws Exception {
    WorkItem item = work("w_staff", "PENDING_ELEMENT_ANNOTATION");
    putActor("owner", "TASK_CREATOR");
    item.assigned("TASK_CREATOR").add("owner");
    store.task("t_ctx").createdBy = "owner";
    String url = BASE + "w_staff/assignment-candidates";
    assertEquals(404, getReq(url, "outsider").getResponse().getStatus());
    assertEquals(403, getReq(url, "pa1").getResponse().getStatus());
    var result = getReq(url, "owner");
    assertEquals(200, result.getResponse().getStatus(), raw(result));
    assertEquals("no-store", result.getResponse().getHeader("Cache-Control"));
    assertEquals(mapper.valueToTree(List.of("pa1", "pa2")), json(result).at("/PROPOSITION/annotators"));
    assertEquals(mapper.valueToTree(List.of("ra")), json(result).at("/RELATION/annotators"));
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private WorkItem work(String id, String state) {
    WorkItem work = new WorkItem(id, state);
    work.taskId = "t_ctx";
    work.docId = "doc_001";
    work.dRev = "D-01";
    work.gRev = "G-01";
    work.assigned("PROPOSITION_ANNOTATOR").add("pa1");
    work.assigned("PROPOSITION_ANNOTATOR").add("pa2");
    work.assigned("PROPOSITION_ADJUDICATOR").add("paa");
    work.assigned("RELATION_ANNOTATOR").add("ra");
    Task task = store.task("t_ctx");
    if (task == null) {
      task = new Task("t_ctx");
      store.putTask(task);
    }
    store.putWork(work);
    return work;
  }

  private void bind(
      String workId,
      String cRev,
      String dRev,
      String text,
      List<TextInterval> cutUnits,
      Set<String> enabledLabelCodes) {
    store.putPropositionBinding(
        new PropositionBinding(
            workId, "t_ctx", "doc_001", dRev, "G-01", cRev, text, cutUnits, enabledLabelCodes));
  }

  private MvcResult getReq(String url, String actor) throws Exception {
    return mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
  }

  private String raw(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(raw(r));
  }

  private String errorCode(MvcResult r) throws Exception {
    return json(r).path("error").path("code").asText();
  }

  private List<String> texts(JsonNode array) {
    List<String> out = new ArrayList<>();
    for (JsonNode n : array) {
      out.add(n.asText());
    }
    return out;
  }

  @Test
  void returnsAuthorizedReasoningContextForEffectiveActorsWithoutSideEffects() throws Exception {
    work("w_ctx", "PENDING_ELEMENT_ANNOTATION");
    bind(
        "w_ctx",
        "C-07",
        "D-01",
        "甲事实。乙事实。",
        List.of(new TextInterval(0, 4), new TextInterval(4, 8)),
        new LinkedHashSet<>(List.of("SF", "SM", "IS", "GM-I", "SM-C")));
    var before = store.snapshot();

    MvcResult annotator = getReq(BASE + "w_ctx/reasoning-context", "pa1");
    assertEquals(200, annotator.getResponse().getStatus(), raw(annotator));
    JsonNode a = json(annotator);
    assertEquals("w_ctx", a.path("workId").asText());
    assertEquals("t_ctx", a.path("taskId").asText());
    assertEquals("doc_001", a.path("docId").asText());
    assertEquals("D-01", a.path("dRev").asText());
    assertEquals("G-01", a.path("gRev").asText());
    assertEquals("C-07", a.path("cRev").asText());
    assertEquals("PENDING_ELEMENT_ANNOTATION", a.path("state").asText());
    assertFalse(a.path("archived").asBoolean());
    assertEquals("REASONING_LOCAL", a.path("coordinateBasis").asText());
    assertEquals("甲事实。乙事实。", a.path("reasoningText").asText());
    assertEquals(2, a.path("cutUnits").size());
    assertEquals("cu_1", a.path("cutUnits").get(0).path("unitId").asText());
    assertEquals(0, a.path("cutUnits").get(0).path("start16").asInt());
    assertEquals(4, a.path("cutUnits").get(0).path("end16").asInt());
    assertEquals("cu_2", a.path("cutUnits").get(1).path("unitId").asText());
    assertEquals(4, a.path("cutUnits").get(1).path("start16").asInt());
    assertEquals(8, a.path("cutUnits").get(1).path("end16").asInt());
    assertEquals(
        List.of("GM-I", "IS", "SF", "SM", "SM-C"), texts(a.path("enabledLabelCodes")));
    assertTrue(a.path("permissions").path("annotateProposition").asBoolean());
    assertFalse(a.path("permissions").path("adjudicateProposition").asBoolean());
    assertFalse(a.path("permissions").path("annotateRelation").asBoolean());
    assertFalse(a.path("permissions").path("adjudicateRelation").asBoolean());

    MvcResult adjudicator = getReq(BASE + "w_ctx/reasoning-context", "paa");
    assertEquals(200, adjudicator.getResponse().getStatus(), raw(adjudicator));
    JsonNode ap = json(adjudicator).path("permissions");
    assertFalse(ap.path("annotateProposition").asBoolean());
    assertTrue(ap.path("adjudicateProposition").asBoolean());
    assertFalse(ap.path("annotateRelation").asBoolean());
    assertFalse(ap.path("adjudicateRelation").asBoolean());

    MvcResult relation = getReq(BASE + "w_ctx/reasoning-context", "ra");
    assertEquals(200, relation.getResponse().getStatus(), raw(relation));
    JsonNode rp = json(relation).path("permissions");
    assertFalse(rp.path("annotateProposition").asBoolean());
    assertFalse(rp.path("adjudicateProposition").asBoolean());
    assertTrue(rp.path("annotateRelation").asBoolean());
    assertFalse(rp.path("adjudicateRelation").asBoolean());

    assertEquals(before, store.snapshot(), "只读理由上下文不得产生任何副作用");
  }

  @Test
  void rejectsUnauthenticatedInvisibleUnboundAndMismatchedContext() throws Exception {
    work("w_err", "CUT_ALIGNING");
    var before = store.snapshot();

    MvcResult noActor = mvc.perform(get(BASE + "w_err/reasoning-context")).andReturn();
    assertEquals(401, noActor.getResponse().getStatus(), raw(noActor));
    assertEquals("UNAUTHENTICATED", errorCode(noActor));

    MvcResult unknownActor = getReq(BASE + "w_err/reasoning-context", "ghost");
    assertEquals(401, unknownActor.getResponse().getStatus(), raw(unknownActor));
    assertEquals("UNAUTHENTICATED", errorCode(unknownActor));

    MvcResult invisible = getReq(BASE + "w_err/reasoning-context", "outsider");
    assertEquals(404, invisible.getResponse().getStatus(), raw(invisible));
    assertEquals("NOT_VISIBLE", errorCode(invisible));

    MvcResult unbound = getReq(BASE + "w_err/reasoning-context", "pa1");
    assertEquals(409, unbound.getResponse().getStatus(), raw(unbound));
    assertEquals("STAGE_CLOSED", errorCode(unbound));
    assertEquals(before, store.snapshot(), "认证/可见性/未绑定拒绝须零副作用");

    bind("w_err", "C-08", "D-99", "原文", List.of(new TextInterval(0, 2)), Set.of("SF"));
    var afterBind = store.snapshot();
    MvcResult mismatch = getReq(BASE + "w_err/reasoning-context", "pa1");
    assertEquals(409, mismatch.getResponse().getStatus(), raw(mismatch));
    assertEquals("BASE_CHANGED", errorCode(mismatch));
    assertEquals(afterBind, store.snapshot(), "绑定与工作项失配拒绝须零副作用");
  }

  @Test
  void sortsReversedCutUnitsAndKeepsFrozenConsistencyGuard() throws Exception {
    work("w_order", "PENDING_ELEMENT_ANNOTATION");
    bind(
        "w_order",
        "C-10",
        "D-01",
        "甲乙。丙丁。",
        List.of(new TextInterval(4, 6), new TextInterval(0, 4)),
        Set.of("SF"));
    var before = store.snapshot();

    MvcResult ordered = getReq(BASE + "w_order/reasoning-context", "pa1");
    assertEquals(200, ordered.getResponse().getStatus(), raw(ordered));
    JsonNode b = json(ordered);
    assertEquals("cu_1", b.path("cutUnits").get(0).path("unitId").asText());
    assertEquals(0, b.path("cutUnits").get(0).path("start16").asInt());
    assertEquals(4, b.path("cutUnits").get(0).path("end16").asInt());
    assertEquals("cu_2", b.path("cutUnits").get(1).path("unitId").asText());
    assertEquals(4, b.path("cutUnits").get(1).path("start16").asInt());
    assertEquals(6, b.path("cutUnits").get(1).path("end16").asInt());
    assertEquals(before, store.snapshot(), "排序投影不得改写绑定且零副作用");

    WorkItem frozenWork = work("w_frozen", "PENDING_RELATION_ANNOTATION");
    frozenWork.activePRev = "P-03";
    PropositionTestSupport.attach(store, frozenWork);
    var beforeFrozen = store.snapshot();

    MvcResult frozenOk = getReq(BASE + "w_frozen/reasoning-context", "ra");
    assertEquals(200, frozenOk.getResponse().getStatus(), raw(frozenOk));
    assertEquals("cRev_unified_auto", json(frozenOk).path("cRev").asText());
    assertEquals(beforeFrozen, store.snapshot(), "冻结后读取理由上下文须零副作用");

    PropositionBinding seeded = store.propositionBinding("w_frozen");
    store.putPropositionBinding(
        new PropositionBinding(
            "w_frozen",
            seeded.taskId,
            seeded.docId,
            seeded.dRev,
            seeded.gRev,
            "C-WRONG",
            seeded.text,
            seeded.cutUnits,
            seeded.enabledLabelCodes));
    var beforeWrong = store.snapshot();
    MvcResult wrong = getReq(BASE + "w_frozen/reasoning-context", "ra");
    assertEquals(409, wrong.getResponse().getStatus(), raw(wrong));
    assertEquals("BASE_CHANGED", errorCode(wrong));
    assertEquals(beforeWrong, store.snapshot(), "绑定 cRev 与 ACTIVE 冻结快照不一致被拒零副作用");

    WorkItem missingWork = work("w_missing_frozen", "PENDING_RELATION_ANNOTATION");
    missingWork.activePRev = "P-03";
    bind(
        "w_missing_frozen",
        "C-11",
        "D-01",
        "原文",
        List.of(new TextInterval(0, 2)),
        Set.of("SF"));
    var beforeMissing = store.snapshot();
    MvcResult missing = getReq(BASE + "w_missing_frozen/reasoning-context", "ra");
    assertEquals(409, missing.getResponse().getStatus(), raw(missing));
    assertEquals("BASE_CHANGED", errorCode(missing));
    assertEquals(beforeMissing, store.snapshot(), "缺 ACTIVE 冻结快照被拒零副作用");
  }

  @Test
  void reportsArchivedTaskAndRevokedRoleLosesReadAccess() throws Exception {
    work("w_arch", "PENDING_PROPOSITION_ADJUDICATION");
    store.task("t_ctx").archived = true;
    bind(
        "w_arch",
        "C-09",
        "D-01",
        "归档原文",
        List.of(new TextInterval(0, 4)),
        Set.of("SF"));
    var before = store.snapshot();

    MvcResult archived = getReq(BASE + "w_arch/reasoning-context", "paa");
    assertEquals(200, archived.getResponse().getStatus(), raw(archived));
    assertTrue(json(archived).path("archived").asBoolean());
    assertEquals(before, store.snapshot(), "归档任务读取理由上下文须零副作用");

    store.putActor(new Actor("pa1", new LinkedHashSet<>(List.of("TEACHER")), null));
    MvcResult revoked = getReq(BASE + "w_arch/reasoning-context", "pa1");
    assertEquals(404, revoked.getResponse().getStatus(), raw(revoked));
    assertEquals("NOT_VISIBLE", errorCode(revoked));
  }
}
