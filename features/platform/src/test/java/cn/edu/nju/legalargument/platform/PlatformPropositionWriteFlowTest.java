package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 正式命题写入 HTTP 联调：POST /drafts 开通的命题草稿经 PUT 结构化 elements 落命题域个人草稿，
 * 提交复验区间/标签/哈希与已提交锁，裁定草稿落到统一命题集与裁定依据后由 T06 冻结消费。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformPropositionWriteFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("u_p1", "PROPOSITION_ANNOTATOR");
    putActor("u_p2", "PROPOSITION_ANNOTATOR");
    putActor("u_pa", "PROPOSITION_ADJUDICATOR");
    putActor("u_r1", "RELATION_ANNOTATOR");
    putActor("u_r2", "RELATION_ANNOTATOR");
    putActor("u_ra", "RELATION_ADJUDICATOR");

    WorkItem work = new WorkItem("w_pwrite", "PENDING_ELEMENT_ANNOTATION");
    work.taskId = "t_2026_001";
    work.docId = "doc_001";
    work.dRev = "D-01";
    work.gRev = "G-01";
    work.advanceMode = "AUTO";
    work.requiredProposition = 2;
    work.requiredRelation = 2;
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p1");
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p2");
    work.assigned("PROPOSITION_ADJUDICATOR").add("u_pa");
    work.assigned("RELATION_ANNOTATOR").add("u_r1");
    work.assigned("RELATION_ANNOTATOR").add("u_r2");
    work.assigned("RELATION_ADJUDICATOR").add("u_ra");
    store.putWork(work);
    PropositionTestSupport.attach(store, work);
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult result) throws Exception {
    return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private static String hash(int start, int end) {
    return PropositionWorkspace.hash(PropositionTestSupport.TEXT.substring(start, end));
  }

  private static String element(
      String id, int displayNo, int start, int end, String typeCode, String quoteHash) {
    return "{"
        + "\"elementId\":\""
        + id
        + "\",\"displayNo\":"
        + displayNo
        + ",\"start16\":"
        + start
        + ",\"end16\":"
        + end
        + ",\"typeCode\":\""
        + typeCode
        + "\",\"quoteHash\":\""
        + quoteHash
        + "\"}";
  }

  private MvcResult openDraft(String actor, String key) throws Exception {
    return openDraft(actor, key, null);
  }

  private MvcResult openDraft(String actor, String key, String operation) throws Exception {
    String body =
        operation == null
            ? "{\"kind\":\"PROPOSITION\"}"
            : "{\"kind\":\"PROPOSITION\",\"operation\":\"" + operation + "\"}";
    return mvc.perform(
            post("/api/v1/annotation/works/w_pwrite/drafts")
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andReturn();
  }

  private MvcResult putDraft(String actor, String draftId, String key, String content)
      throws Exception {
    Draft draft = store.draft(draftId);
    return mvc.perform(
            put("/api/v1/annotation/works/w_pwrite/drafts/" + draftId)
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .header("If-Match", draft.etag())
                .contentType(MediaType.APPLICATION_JSON)
                .content(content))
        .andReturn();
  }

  private MvcResult submit(String actor, String draftId, String key) throws Exception {
    Draft draft = store.draft(draftId);
    return mvc.perform(
            post("/api/v1/annotation/works/w_pwrite/submissions")
                .header("X-Actor-Id", actor)
                .header("Idempotency-Key", key)
                .header("If-Match", draft.etag())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"draftId\":\"" + draftId + "\"}"))
        .andReturn();
  }

  @Test
  void formalPropositionDraftsFlowThroughDomainIntoFreeze() throws Exception {
    MvcResult p1Open = openDraft("u_p1", "p1-open");
    assertEquals(200, p1Open.getResponse().getStatus(), raw(p1Open));
    String p1Draft = json(p1Open).path("draftId").asText();
    assertTrue(store.draft(p1Draft).formalContext);

    String p1Elements =
        "{\"elements\":["
            + element("p2", 1, 4, 8, "SF", hash(4, 8))
            + ","
            + element("p1", 2, 0, 4, "IS", hash(0, 4))
            + "]}";
    MvcResult p1Saved = putDraft("u_p1", p1Draft, "p1-save", p1Elements);
    assertEquals(200, p1Saved.getResponse().getStatus(), raw(p1Saved));
    PropositionBinding binding = store.propositionBinding("w_pwrite");
    PropositionWorkspace.PersonalDraft p1Personal = binding.personalDrafts.get("u_p1");
    assertNotNull(p1Personal, "保存应落命题域个人草稿");
    assertEquals(p1Draft, p1Personal.draftId(), "个人草稿 ID 应与平台草稿对齐");
    assertEquals(List.of("p1", "p2"), p1Personal.elements().stream().map(PropositionElement::elementId).toList());
    assertEquals(List.of(1, 2), p1Personal.elements().stream().map(PropositionElement::displayNo).toList(),
        "应按原文顺序重排显示序号");

    MvcResult p2Open = openDraft("u_p2", "p2-open");
    assertEquals(200, p2Open.getResponse().getStatus(), raw(p2Open));
    String p2Draft = json(p2Open).path("draftId").asText();
    assertEquals(200, putDraft("u_p2", p2Draft, "p2-save", p1Elements).getResponse().getStatus());

    MvcResult s1 = submit("u_p1", p1Draft, "p1-submit");
    assertEquals(200, s1.getResponse().getStatus(), raw(s1));
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(s1).path("state").asText());
    MvcResult s2 = submit("u_p2", p2Draft, "p2-submit");
    assertEquals(200, s2.getResponse().getStatus(), raw(s2));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", json(s2).path("state").asText());
    binding = store.propositionBinding("w_pwrite");
    assertEquals(2, binding.submissions.size(), "正式提交应写入不可变提交快照");
    assertTrue(binding.personalDrafts.get("u_p1").submitted());
    assertTrue(binding.personalDrafts.get("u_p2").submitted());

    var beforeLocked = store.snapshot();
    MvcResult locked = putDraft("u_p1", p1Draft, "p1-locked", "{\"elements\":[]}");
    assertEquals(409, locked.getResponse().getStatus(), raw(locked));
    assertEquals(beforeLocked, store.snapshot(), "已提交草稿再写须零副作用");

    MvcResult paOpen = openDraft("u_pa", "pa-open");
    assertEquals(200, paOpen.getResponse().getStatus(), raw(paOpen));
    String paDraft = json(paOpen).path("draftId").asText();
    assertEquals("ADJUDICATE_PROPOSITION", json(paOpen).path("operation").asText());
    String unified =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "SM", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "SF", hash(4, 8))
            + "],\"reason\":\"统一裁定\",\"guideClauses\":[\"指南 §4.2\"]}";
    MvcResult paSaved = putDraft("u_pa", paDraft, "pa-save", unified);
    assertEquals(200, paSaved.getResponse().getStatus(), raw(paSaved));
    binding = store.propositionBinding("w_pwrite");
    assertEquals(
        List.of("SM", "SF"),
        binding.draft.stream().map(PropositionElement::typeCode).toList(),
        "裁定者结构化草稿应落到统一命题集");
    assertEquals("统一裁定", binding.decisionDraft.reason());
    assertEquals(List.of("指南 §4.2"), binding.decisionDraft.guideClauses());

    MvcResult workView = mvc.perform(
            get("/api/v1/annotation/works/w_pwrite").header("X-Actor-Id", "u_pa"))
        .andReturn();
    assertEquals(200, workView.getResponse().getStatus(), raw(workView));
    String digest = json(workView).path("submissionDigest").asText();
    WorkItem work = store.work("w_pwrite");
    MvcResult frozen = mvc.perform(
            post("/api/v1/annotation/works/w_pwrite/freeze")
                .header("X-Actor-Id", "u_pa")
                .header("Idempotency-Key", "pa-freeze")
                .header("If-Match", work.etag())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"confirm\":true,\"submissionDigest\":\"" + digest
                    + "\",\"noIssueAcknowledged\":true}"))
        .andReturn();
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work("w_pwrite").state);
    PropositionWorkspace.FrozenVersion active =
        store.propositionBinding("w_pwrite").versions.stream()
            .filter(v -> v.pRev().equals(store.work("w_pwrite").activePRev))
            .findFirst()
            .orElseThrow();
    assertEquals(
        List.of("SM", "SF"),
        active.elements().stream().map(PropositionElement::typeCode).toList(),
        "冻结快照应消费统一命题草稿");
    assertEquals("统一裁定", active.reason());
    assertEquals(List.of("指南 §4.2"), active.guideClauses());

    var beforeFrozen = store.snapshot();
    MvcResult closed = putDraft("u_pa", paDraft, "pa-closed", "{\"elements\":[]}");
    assertEquals(409, closed.getResponse().getStatus(), raw(closed));
    assertEquals(beforeFrozen, store.snapshot(), "冻结后命题写入须零副作用");
  }

  @Test
  void formalDraftSaveAndSubmitRejectInvalidLabelRangeAndHashWithoutSideEffects() throws Exception {
    MvcResult open = openDraft("u_p1", "bad-open");
    assertEquals(200, open.getResponse().getStatus(), raw(open));
    String draftId = json(open).path("draftId").asText();

    var before = store.snapshot();
    MvcResult badLabel =
        putDraft("u_p1", draftId, "bad-label",
            "{\"elements\":[" + element("p1", 1, 0, 4, "GM-C", hash(0, 4)) + "]}");
    assertEquals(422, badLabel.getResponse().getStatus(), raw(badLabel));
    assertEquals("VALIDATION_FAILED", json(badLabel).path("error").path("code").asText());
    assertTrue(raw(badLabel).contains("typeCode"), raw(badLabel));
    assertEquals(before, store.snapshot(), "非法标签保存被拒不得产生副作用");

    MvcResult badRange =
        putDraft("u_p1", draftId, "bad-range",
            "{\"elements\":[" + element("p1", 1, 0, 10, "SF", hash(0, 4)) + "]}");
    assertEquals(422, badRange.getResponse().getStatus(), raw(badRange));
    assertEquals("VALIDATION_FAILED", json(badRange).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "非法区间保存被拒不得产生副作用");

    MvcResult saved =
        putDraft("u_p1", draftId, "bad-hash-save",
            "{\"elements\":[" + element("p1", 1, 0, 4, "SF", "bad-hash") + "]}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    var beforeSubmit = store.snapshot();
    MvcResult submitted = submit("u_p1", draftId, "bad-hash-submit");
    assertEquals(422, submitted.getResponse().getStatus(), raw(submitted));
    assertEquals("VALIDATION_FAILED", json(submitted).path("error").path("code").asText());
    assertTrue(raw(submitted).contains("quoteHash"), raw(submitted));
    assertFalse(store.draft(draftId).submitted);
    assertEquals(beforeSubmit, store.snapshot(), "哈希不符提交被拒不得产生副作用");
  }

  @Test
  void annotateDraftInAdjudicationWritesOnlyPersonalDraft() throws Exception {
    String fullElements =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "SM", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "SF", hash(4, 8))
            + "]}";
    MvcResult p1Open = openDraft("u_p1", "iso-p1-open");
    String p1Draft = json(p1Open).path("draftId").asText();
    assertEquals(
        200, putDraft("u_p1", p1Draft, "iso-p1-save", fullElements).getResponse().getStatus());
    assertEquals(200, submit("u_p1", p1Draft, "iso-p1-submit").getResponse().getStatus());
    MvcResult p2Open = openDraft("u_p2", "iso-p2-open");
    String p2Draft = json(p2Open).path("draftId").asText();
    assertEquals(
        200, putDraft("u_p2", p2Draft, "iso-p2-save", fullElements).getResponse().getStatus());
    MvcResult p2Submit = submit("u_p2", p2Draft, "iso-p2-submit");
    assertEquals(200, p2Submit.getResponse().getStatus(), raw(p2Submit));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", json(p2Submit).path("state").asText());

    MvcResult paOpen = openDraft("u_pa", "iso-pa-open", "ADJUDICATE_PROPOSITION");
    assertEquals(200, paOpen.getResponse().getStatus(), raw(paOpen));
    String paDraft = json(paOpen).path("draftId").asText();
    String unified =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "SM", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "SF", hash(4, 8))
            + "],\"reason\":\"统一裁定\",\"guideClauses\":[\"指南 §4.2\"]}";
    MvcResult paSaved = putDraft("u_pa", paDraft, "iso-pa-save", unified);
    assertEquals(200, paSaved.getResponse().getStatus(), raw(paSaved));
    List<String> unifiedTypes =
        store.propositionBinding("w_pwrite").draft.stream()
            .map(PropositionElement::typeCode)
            .toList();
    assertEquals(List.of("SM", "SF"), unifiedTypes);

    putActor("u_pa", "PROPOSITION_ADJUDICATOR", "PROPOSITION_ANNOTATOR");
    store.work("w_pwrite").assigned("PROPOSITION_ANNOTATOR").add("u_pa");
    MvcResult annOpen = openDraft("u_pa", "iso-pa-ann-open", "ANNOTATE_PROPOSITION");
    assertEquals(200, annOpen.getResponse().getStatus(), raw(annOpen));
    assertEquals("ANNOTATE_PROPOSITION", json(annOpen).path("operation").asText());
    String annDraft = json(annOpen).path("draftId").asText();
    String personalOnly =
        "{\"elements\":[" + element("p1", 1, 0, 4, "SF", hash(0, 4)) + "]}";
    MvcResult annSaved = putDraft("u_pa", annDraft, "iso-pa-ann-save", personalOnly);
    assertEquals(200, annSaved.getResponse().getStatus(), raw(annSaved));

    PropositionBinding binding = store.propositionBinding("w_pwrite");
    assertEquals(
        unifiedTypes,
        binding.draft.stream().map(PropositionElement::typeCode).toList(),
        "ANNOTATE_PROPOSITION 不得覆盖权威统一命题集");
    assertEquals("统一裁定", binding.decisionDraft.reason());
    PropositionWorkspace.PersonalDraft personal = binding.personalDrafts.get("u_pa");
    assertNotNull(personal);
    assertEquals(annDraft, personal.draftId());
    assertEquals(
        List.of("SF"),
        personal.elements().stream().map(PropositionElement::typeCode).toList());
    assertFalse(personal.submitted());
  }

  @Test
  void adjudicateElementsBeforeAdjudicationAreRejectedWithoutSideEffects() throws Exception {
    MvcResult open = openDraft("u_pa", "pre-adj-open", "ADJUDICATE_PROPOSITION");
    assertEquals(200, open.getResponse().getStatus(), raw(open));
    String draftId = json(open).path("draftId").asText();
    var before = store.snapshot();
    String elements =
        "{\"elements\":[" + element("p1", 1, 0, 4, "SF", hash(0, 4)) + "]}";
    MvcResult rejected = putDraft("u_pa", draftId, "pre-adj-save", elements);
    assertEquals(409, rejected.getResponse().getStatus(), raw(rejected));
    assertEquals("STAGE_CLOSED", json(rejected).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "未到命题裁定阶段的统一稿写入须零副作用");
  }

  @Test
  void newFormalDraftAfterSubmissionAndAdjudicationResubmissionPreserveHistory() throws Exception {
    String firstElements =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "SF", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "SF", hash(4, 8))
            + "]}";
    MvcResult p1FirstOpen = openDraft("u_p1", "resub-p1-open-1");
    String p1First = json(p1FirstOpen).path("draftId").asText();
    assertEquals(
        200,
        putDraft("u_p1", p1First, "resub-p1-save-1", firstElements).getResponse().getStatus());
    assertEquals(200, submit("u_p1", p1First, "resub-p1-submit-1").getResponse().getStatus());
    assertEquals(1, store.propositionBinding("w_pwrite").submissions.size());

    MvcResult p1SecondOpen = openDraft("u_p1", "resub-p1-open-2");
    assertEquals(200, p1SecondOpen.getResponse().getStatus(), raw(p1SecondOpen));
    assertTrue(json(p1SecondOpen).path("created").asBoolean(), "已提交草稿不复用，新开个人草稿");
    String p1Second = json(p1SecondOpen).path("draftId").asText();
    assertFalse(p1First.equals(p1Second));
    String secondElements =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "SM", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "GM-L", hash(4, 8))
            + "]}";
    MvcResult secondSaved = putDraft("u_p1", p1Second, "resub-p1-save-2", secondElements);
    assertEquals(200, secondSaved.getResponse().getStatus(), raw(secondSaved));
    PropositionBinding afterSecondSave = store.propositionBinding("w_pwrite");
    assertEquals(1, afterSecondSave.submissions.size(), "旧提交历史保留且新草稿尚未提交");
    assertEquals(p1Second, afterSecondSave.personalDrafts.get("u_p1").draftId());
    assertEquals(
        List.of("SM", "GM-L"),
        afterSecondSave.personalDrafts.get("u_p1").elements().stream()
            .map(PropositionElement::typeCode)
            .toList());
    MvcResult secondSubmit = submit("u_p1", p1Second, "resub-p1-submit-2");
    assertEquals(200, secondSubmit.getResponse().getStatus(), raw(secondSubmit));
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(secondSubmit).path("state").asText());
    assertEquals(1, json(secondSubmit).path("submitted").asInt(), "同人补交不重复计数");
    assertEquals(2, store.propositionBinding("w_pwrite").submissions.size());

    MvcResult p2Open = openDraft("u_p2", "resub-p2-open");
    String p2Draft = json(p2Open).path("draftId").asText();
    assertEquals(
        200, putDraft("u_p2", p2Draft, "resub-p2-save", firstElements).getResponse().getStatus());
    MvcResult p2Submit = submit("u_p2", p2Draft, "resub-p2-submit");
    assertEquals(200, p2Submit.getResponse().getStatus(), raw(p2Submit));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", json(p2Submit).path("state").asText());

    MvcResult p1ThirdOpen = openDraft("u_p1", "resub-p1-open-3");
    assertEquals(200, p1ThirdOpen.getResponse().getStatus(), raw(p1ThirdOpen));
    String p1Third = json(p1ThirdOpen).path("draftId").asText();
    String thirdElements =
        "{\"elements\":["
            + element("p1", 1, 0, 4, "GF", hash(0, 4))
            + ","
            + element("p2", 2, 4, 8, "SM", hash(4, 8))
            + "]}";
    MvcResult thirdSaved = putDraft("u_p1", p1Third, "resub-p1-save-3", thirdElements);
    assertEquals(200, thirdSaved.getResponse().getStatus(), raw(thirdSaved));
    MvcResult thirdSubmit = submit("u_p1", p1Third, "resub-p1-submit-3");
    assertEquals(200, thirdSubmit.getResponse().getStatus(), raw(thirdSubmit));
    JsonNode third = json(thirdSubmit);
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", third.path("state").asText());
    assertEquals(2, third.path("submitted").asInt(), "裁定阶段同人补交不重复计数");
    assertEquals(2, third.path("required").asInt());
    assertTrue(third.path("subFlags").toString().contains("PENDING_RECHECK"), raw(thirdSubmit));
    assertEquals(4, store.propositionBinding("w_pwrite").submissions.size(), "历次提交快照全部保留");
    assertEquals(p1Third, store.propositionBinding("w_pwrite").personalDrafts.get("u_p1").draftId());
  }

  @Test
  void rawLegacyDraftContentRemainsWritableWithoutTouchingBinding() throws Exception {
    MvcResult open = openDraft("u_p1", "raw-open");
    assertEquals(200, open.getResponse().getStatus(), raw(open));
    String draftId = json(open).path("draftId").asText();
    var beforeBinding = store.propositionBinding("w_pwrite").signature();
    MvcResult saved = putDraft("u_p1", draftId, "raw-save", "{\"content\":\"legacy\"}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    assertEquals("{\"content\":\"legacy\"}", store.draft(draftId).content);
    assertEquals(beforeBinding, store.propositionBinding("w_pwrite").signature());
  }
}
