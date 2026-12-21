package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.prepare;
import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Positive checks for behavior not covered by the rejection-only contract cases. */
class PropositionDomainPositiveTest {

  @Test
  void validFreezeCreatesOneVersionAndReplayIsIdempotent() throws Exception {
    JsonNode cases = read("contracts/proposition/negative-cases.json").path("cases");
    ObjectNode positive = null;
    for (JsonNode testCase : cases) {
      if ("NC-P-08".equals(testCase.path("id").asText())) {
        positive = testCase.deepCopy();
        break;
      }
    }
    assertNotNull(positive);
    ((ObjectNode) positive.path("given")).put("confirmed", true);
    var scenario = prepare(positive, read("contracts/input/label-dictionary.json"));
    var session = PropositionContractDriver.application("validFreeze").prepare(scenario);
    var first = session.execute(scenario.request());
    assertEquals(200, first.httpStatus(), first.body().toString());
    String version = first.body().path("pRev").asText();
    assertFalse(version.isBlank());
    assertEquals("PENDING_RELATION_ANNOTATION", first.body().path("state").asText());
    JsonNode frozen = session.snapshot();
    assertEquals(1, frozen.path("work").path("versions").size());
    assertEquals(1, frozen.path("work").path("audits").size());
    assertEquals(1, frozen.path("work").path("transitions").size());
    assertEquals(version, frozen.path("work").path("activePRev").asText());
    assertEquals(3, frozen.path("work").path("versions").get(0).path("elements").size());
    assertEquals("ACTIVE", frozen.path("work").path("versions").get(0).path("status").asText());

    var replay = session.execute(scenario.request());
    assertEquals(first, replay);
    assertEquals(frozen, session.snapshot(), "重放实际创建的回执不得产生副作用");

    ObjectNode changed = scenario.request().body().deepCopy();
    changed.put("reason", "同一幂等键的不同载荷");
    var conflict = session.execute(new PropositionContractDriver.Request(
        scenario.request().method(), scenario.request().path(), scenario.request().headers(), changed));
    assertEquals(409, conflict.httpStatus());
    assertEquals("KEY_REUSED", conflict.body().path("error").path("code").asText());
    assertEquals(frozen, session.snapshot(), "幂等键冲突不得写入");
  }

  @Test
  void draftRenumbersAfterEditingAndPersistsOneRevision() {
    String text = "甲事实。乙事实。";
    var document = new PropositionWorkspace.Document("w_edit", "t_edit", "d1", "g1", "c1",
        text, List.of(new TextInterval(0, 4), new TextInterval(4, 8)), Set.of("SF", "SM"));
    var prerequisites = new PropositionWorkspace.Prerequisites(0, 2, 2, "rel_adj", "digest",
        List.of("annotator", "annotator2"), List.of(), Set.of(), false, true, 0, Set.of(), false);
    var workspace = new PropositionWorkspace(document, "PENDING_ELEMENT_ANNOTATION", null, 1,
        List.of(), prerequisites, null, List.of(), List.of(), Clock.systemUTC());
    var actor = new PropositionWorkspace.Actor("annotator", Set.of("PROPOSITION_ANNOTATOR"));

    var result = workspace.saveDraft(actor, 1, List.of(
        element("p2", 99, 4, 8, "SM", text),
        element("p1", 99, 0, 4, "SF", text)));
    assertEquals(List.of("p1", "p2"), result.stream().map(PropositionElement::elementId).toList());
    assertEquals(List.of(1, 2), result.stream().map(PropositionElement::displayNo).toList());
    assertEquals(1, workspace.snapshot().revision(), "个人草稿修订不改变平台工作项版本");
    assertEquals(2, workspace.personalDraft(actor).rowVersion());
    assertEquals(1, workspace.snapshot().audits().size());
    var other = new PropositionWorkspace.Actor("annotator2", Set.of("PROPOSITION_ANNOTATOR"));
    org.junit.jupiter.api.Assertions.assertNull(workspace.personalDraft(other), "同轮个人草稿不得共享");
    workspace.saveDraft(other, 1, List.of(element("other1", 1, 0, 8, "SF", text)));
    assertEquals(result, workspace.personalDraft(actor).elements(), "另一标注员编辑不得覆盖原草稿");
    assertEquals("other1", workspace.personalDraft(other).elements().get(0).elementId());
    var first = workspace.submitPersonalDraft(actor, 2);
    assertEquals(result, first.elements());
    assertTrue(workspace.personalDraft(actor).submitted());
    assertTrue(workspace.visibleSubmissions(other).isEmpty(), "同轮标注员不得看到对方的提交");
    var adjudicator = new PropositionWorkspace.Actor("adjudicator", Set.of("PROPOSITION_ADJUDICATOR"));
    assertEquals(List.of(first), workspace.visibleSubmissions(adjudicator));
    var before = workspace.snapshot();
    var failure = org.junit.jupiter.api.Assertions.assertThrows(PropositionViolation.class,
        () -> workspace.submitPersonalDraft(actor, 3));
    assertEquals("STAGE_CLOSED", failure.code());
    assertEquals(before, workspace.snapshot());
    assertEquals("PENDING_ELEMENT_ANNOTATION", workspace.snapshot().state(),
        "领域提交不能替平台提前推进状态");
    assertTrue(workspace.snapshot().draft().isEmpty(), "独立草稿不得直接覆盖裁定草稿");
  }

  @Test
  void restoresPersonalDraftsAndSubmissionsAcrossPlatformRequests() {
    String text = "甲事实。";
    var document = new PropositionWorkspace.Document("w_restore", "t_restore", "d1", "g1", "c1",
        text, List.of(new TextInterval(0, 4)), Set.of("SF"));
    var annotator = new PropositionWorkspace.Actor("a", Set.of("PROPOSITION_ANNOTATOR"));
    var other = new PropositionWorkspace.Actor("b", Set.of("PROPOSITION_ANNOTATOR"));
    var adjudicator = new PropositionWorkspace.Actor("adj", Set.of("PROPOSITION_ADJUDICATOR"));
    var initial = new PropositionWorkspace.Prerequisites(0, 2, 2, "rel_adj", "before",
        List.of("a", "b"), List.of(), Set.of(), false, true, 0, Set.of(), true);
    var clock = Clock.systemUTC();
    var workspace = new PropositionWorkspace(document, "PENDING_ELEMENT_ANNOTATION", null, 1,
        List.of(), initial, null, List.of(), List.of(), clock);
    var elements = List.of(element("pa", 1, 0, 4, "SF", text));
    workspace.saveDraft(annotator, 1, elements);
    workspace.saveDraft(other, 1, List.of(element("pb", 1, 0, 4, "SF", text)));
    var saved = workspace.snapshot();
    var loaded = new PropositionWorkspace(document, saved.state(), saved.activePRev(),
        saved.revision(), saved.draft(), initial, saved.decisionDraft(), saved.versions(),
        saved.receipts(), saved.personalDrafts(), saved.submissions(), clock);
    assertEquals(saved.personalDrafts(), loaded.snapshot().personalDrafts());
    var conflict = org.junit.jupiter.api.Assertions.assertThrows(PropositionViolation.class,
        () -> loaded.submitPersonalDraft(annotator, 1));
    assertEquals("REV_CONFLICT", conflict.code());
    assertEquals(saved.personalDrafts(), loaded.snapshot().personalDrafts());
    var submission = loaded.submitPersonalDraft(annotator, 2);
    assertEquals(3, loaded.personalDraft(annotator).rowVersion());
    assertEquals(elements, submission.elements());
    assertEquals(2, loaded.personalDraft(other).rowVersion());
    assertTrue(loaded.visibleSubmissions(other).isEmpty());

    var submitted = loaded.snapshot();
    var current = new PropositionWorkspace.Prerequisites(1, 2, 2, "rel_adj", "after",
        List.of("a", "b"), List.of(submission.submissionId()), Set.of(), false, true, 0,
        Set.of(), true);
    var next = new PropositionWorkspace(document, submitted.state(), submitted.activePRev(),
        submitted.revision(), submitted.draft(), current, submitted.decisionDraft(),
        submitted.versions(), submitted.receipts(), submitted.personalDrafts(),
        submitted.submissions(), clock);
    assertEquals(submitted.personalDrafts(), next.snapshot().personalDrafts());
    assertEquals(List.of(submission), next.visibleSubmissions(annotator));
    assertTrue(next.visibleSubmissions(other).isEmpty());
    assertEquals(List.of(submission), next.visibleSubmissions(adjudicator));
    var beforeRetry = next.snapshot();
    var retry = org.junit.jupiter.api.Assertions.assertThrows(PropositionViolation.class,
        () -> next.submitPersonalDraft(annotator, 3));
    assertEquals("STAGE_CLOSED", retry.code());
    assertEquals(beforeRetry, next.snapshot());
    var decision = next.saveDecision(adjudicator, 1, "首份提交已核对", List.of("指南 §4.2"));
    next.submitPersonalDraft(other, 2);
    assertEquals(decision, next.snapshot().decisionDraft());
    assertEquals(2, next.snapshot().submissions().size());
    assertEquals(1, submitted.submissions().size(), "重建后的追加不能改写原持久化快照");
    assertTrue(next.snapshot().draft().isEmpty(), "个人草稿与裁定统一稿应独立");
  }

  @Test
  void firstSubmissionAllowsDecisionDraftButFullSubmissionIsRequiredForFreeze() {
    String text = "甲事实。";
    var document = new PropositionWorkspace.Document("w_decide", "t_decide", "d1", "g1", "c1",
        text, List.of(new TextInterval(0, 4)), Set.of("SF"));
    var prerequisites = new PropositionWorkspace.Prerequisites(1, 2, 2, "rel_adj", "digest",
        List.of("annotator1", "annotator2"), List.of("sub1"), Set.of(), false, true, 0,
        Set.of(), true);
    var workspace = new PropositionWorkspace(document, "PENDING_ELEMENT_ANNOTATION", null, 1,
        List.of(element("p1", 1, 0, 4, "SF", text)), prerequisites, null, List.of(), List.of(),
        Clock.systemUTC());
    var actor = new PropositionWorkspace.Actor("adjudicator", Set.of("PROPOSITION_ADJUDICATOR"));
    var decision = workspace.saveDecision(actor, 1, "首份提交已核对", List.of("指南 §4.2"));
    assertEquals("PENDING_ELEMENT_ANNOTATION", workspace.snapshot().state());
    assertEquals(decision, workspace.snapshot().decisionDraft());
    var before = workspace.snapshot();
    var command = new PropositionWorkspace.FreezeCommand("early-freeze", 2,
        new PropositionWorkspace.FreezePayload(true, "digest", decision.reason(), decision.guideClauses()));
    var failure = org.junit.jupiter.api.Assertions.assertThrows(PropositionViolation.class,
        () -> workspace.freeze(actor, command));
    assertEquals("STAGE_CLOSED", failure.code());
    assertEquals(before, workspace.snapshot());
  }

  @Test
  void refreezeAfterApprovedRollbackRetainsHistoricalVersionAndCreatesNewIdentity() {
    String text = "甲事实。";
    var document = new PropositionWorkspace.Document("w_reopen", "t_reopen", "d1", "g1", "c1",
        text, List.of(new TextInterval(0, 4)), Set.of("SF"));
    var prereqs = new PropositionWorkspace.Prerequisites(2, 2, 2, "rel_adj", "digest",
        List.of("a", "b"), List.of("sa", "sb"), Set.of(), false, true, 0, Set.of(), true);
    var actor = new PropositionWorkspace.Actor("adjudicator", Set.of("PROPOSITION_ADJUDICATOR"));
    var draft = List.of(element("p1", 1, 0, 4, "SF", text));
    var reason = new PropositionWorkspace.DecisionDraft("dec_1", "统一裁定", List.of("指南 §4.2"));
    var firstWorkspace = new PropositionWorkspace(document, "PENDING_PROPOSITION_ADJUDICATION",
        null, 1, draft, prereqs, reason, List.of(), List.of(), Clock.systemUTC());
    var payload = new PropositionWorkspace.FreezePayload(true, "digest", reason.reason(), reason.guideClauses());
    var first = firstWorkspace.freeze(actor, new PropositionWorkspace.FreezeCommand("first", 1, payload));
    var previous = firstWorkspace.snapshot();

    // The platform has already approved and executed T09, supplying an inactive old version.
    var reopened = new PropositionWorkspace(document, "PENDING_PROPOSITION_ADJUDICATION", null,
        previous.revision() + 1, draft, prereqs,
        new PropositionWorkspace.DecisionDraft("dec_2", reason.reason(), reason.guideClauses()),
        previous.versions(), previous.receipts(), Clock.systemUTC());
    var second = reopened.freeze(actor, new PropositionWorkspace.FreezeCommand(
        "second", previous.revision() + 1, payload));
    assertFalse(first.pRev().equals(second.pRev()), "重新冻结必须产生不同 pRev");
    var versions = reopened.snapshot().versions();
    assertEquals(List.of("SUPERSEDED", "ACTIVE"), versions.stream().map(PropositionWorkspace.FrozenVersion::status).toList());
    assertEquals(List.of(1, 2), versions.stream().map(PropositionWorkspace.FrozenVersion::sequence).toList());
    assertEquals(previous.versions().get(0).elements(), versions.get(0).elements());
    assertEquals(first.pRev(), versions.get(0).pRev());
    assertEquals(second.pRev(), reopened.snapshot().activePRev());
  }

  @Test
  void alignmentUsesMaximumWeightAssignmentAndKeepsBothPairs() {
    String text = "一二三四五六七八九十甲乙丙丁";
    var left = List.of(element("a1", 1, 0, 10, "SF", text),
        element("a2", 2, 4, 14, "SM", text));
    var right = List.of(element("b1", 1, 0, 14, "SM", text),
        element("b2", 2, 0, 6, "SF", text));
    var result = new PropositionComparison().compare(left, right,
        List.of(new TextInterval(0, 14)), PropositionComparison.Parameters.defaults());

    assertEquals(2, result.matches().size());
    assertEquals("b2", result.matches().get(0).right().elementId());
    assertEquals("b1", result.matches().get(1).right().elementId());
    assertTrue(result.unmatchedLeft().isEmpty());
    assertTrue(result.unmatchedRight().isEmpty());
    assertFalse(result.blocked());
    assertTrue(result.matches().get(0).differences().contains("BOUNDARY_MISMATCH"));
  }

  @Test
  void relationAlignmentUsesOnlyPairedPropositionsAndReferenceIds() {
    String text = "甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥一二";
    var left = List.of(element("ref-a", 1, 0, 4, "SF", text),
        element("ref-b", 2, 4, 8, "SF", text),
        element("ref-c", 3, 8, 12, "IS", text),
        element("ref-d", 4, 12, 16, "SF", text),
        element("ref-e", 5, 16, 20, "SF", text));
    var right = List.of(element("answer-a", 3, 0, 4, "GM-L", text),
        element("ref-a", 1, 4, 8, "SF", text),
        element("answer-c", 2, 8, 12, "SF", text),
        element("answer-e", 5, 16, 20, "SF", text),
        element("answer-extra", 6, 20, 24, "SF", text));
    var comparison = new PropositionComparison();
    var parameters = PropositionComparison.Parameters.defaults();
    var cuts = List.of(new TextInterval(0, text.length()));
    var result = comparison.compare(left, right, cuts, parameters);
    var alignment = result.relationAlignment();

    assertEquals(Map.of("ref-a", "ref-a", "ref-b", "ref-b", "ref-e", "ref-e"),
        alignment.leftKeys());
    assertEquals(Map.of("answer-a", "ref-a", "ref-a", "ref-b", "answer-e", "ref-e"),
        alignment.rightKeys());
    assertEquals(Map.of("ref-a", 1, "ref-b", 2, "ref-e", 5), alignment.commonDisplayNos());
    assertFalse(alignment.leftKeys().containsKey("ref-d"));
    assertFalse(alignment.rightKeys().containsKey("answer-extra"));
    assertFalse(alignment.rightKeys().containsKey("answer-c"), "非命题对应项不得作为关系键");
    var reversedLeft = new java.util.ArrayList<>(left);
    var reversedRight = new java.util.ArrayList<>(right);
    java.util.Collections.reverse(reversedLeft);
    java.util.Collections.reverse(reversedRight);
    assertEquals(alignment,
        comparison.compare(reversedLeft, reversedRight, cuts, parameters).relationAlignment());
    org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
        () -> alignment.rightKeys().put("answer-extra", "ref-d"));
  }

  @Test
  void relationAlignmentRejectsAmbiguousIdsWithinEitherVersion() {
    String text = "甲乙丙丁";
    var first = element("duplicate", 1, 0, 2, "SF", text);
    var second = element("duplicate", 2, 2, 4, "SF", text);
    var answer = element("answer", 1, 0, 2, "SF", text);
    var comparison = new PropositionComparison();
    var parameters = PropositionComparison.Parameters.defaults();
    var result = comparison.compare(List.of(first, second), List.of(answer), List.of(), parameters);
    assertEquals("INVALID_OPERAND", org.junit.jupiter.api.Assertions.assertThrows(
        PropositionViolation.class, result::relationAlignment).code());
    var otherSide = comparison.compare(List.of(answer), List.of(first, second), List.of(), parameters);
    assertEquals("INVALID_OPERAND", org.junit.jupiter.api.Assertions.assertThrows(
        PropositionViolation.class, otherSide::relationAlignment).code());
  }

  @Test
  void normalizedRelationsAreComparedByTypeDirectionAndPresence() {
    var compare = new RelationComparison();
    var left = List.of(
        parsed("r1", "S", "p1", "p2"),
        parsed("r2", "S", "p3", "p4"),
        parsed("r3", "S", "p5", "p6"));
    var right = List.of(
        parsed("r1b", "A", "p1", "p2"),
        parsed("r2b", "S", "p4", "p3"));
    var differences = compare.compare(left, right);
    assertEquals(List.of("RELATION_TYPE_MISMATCH", "DIRECTION_OR_TARGET_MISMATCH",
            "RELATION_MISSING_OR_EXTRA"),
        differences.stream().map(RelationComparison.Difference::code).toList());
  }

  private static PropositionElement element(String id, int no, int start, int end,
      String label, String text) {
    return new PropositionElement(id, no, start, end, label,
        PropositionWorkspace.hash(text.substring(start, end)), Set.of(), List.of());
  }

  private static RelationComparison.ParsedRelation parsed(String id, String type, String one, String two) {
    return new RelationComparison.ParsedRelation(id, type + "(" + one + "," + two + ")",
        new RelationComparison.Signature(type, List.of(one, two)), null);
  }
}
