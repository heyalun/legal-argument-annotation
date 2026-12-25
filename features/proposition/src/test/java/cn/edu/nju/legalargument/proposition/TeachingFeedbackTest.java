package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TeachingFeedbackTest {
  private static final TeachingComparison.ReasoningBasis BASIS = new TeachingComparison.ReasoningBasis(
      "q1", "doc", "d1", "g1", new TextInterval(30, 39), "𠮷成立。违反约定");
  private static final TeachingFeedback.GuideCopy GUIDE =
      new TeachingFeedback.GuideCopy("g1", "第一节。𠮷应当核对。");
  private final TeachingFeedback feedback = new TeachingFeedback();
  private final TeachingComparison.Report report = compare("SM");

  @Test
  void copiesUnmodifiedGuideAndJudgmentTextWithAnExplicitKnowledgePoint() {
    var note = new TeachingFeedback.Note(report.elements().getFirst(), null,
        annotation(new TeachingFeedback.GuideCitation("第一节", new TextInterval(4, 11)), false));
    var result = feedback.assemble(report, BASIS, GUIDE, List.of(note)).getFirst();

    assertEquals("𠮷成立", result.criterionText());
    assertEquals("𠮷应当核对。", result.guideQuote());
    assertEquals("第一节", result.guideLocator());
    assertEquals("knowledge-1", result.knowledgePointId());
    assertFalse(result.disputed());
  }

  @Test
  void keepsDisputesWithoutInventingAuthorityOrChangingF12() {
    var note = new TeachingFeedback.Note(report.elements().getFirst(), null, annotation(null, true));
    var result = feedback.assemble(report, BASIS, GUIDE, List.of(note)).getFirst();
    assertNull(result.guideQuote());
    assertTrue(result.disputed());
    assertEquals("TYPE_DIFF", report.elements().getFirst().differences().getFirst().name());
    assertThrows(PropositionViolation.class, () -> annotation(null, false));
  }

  @Test
  void rejectsWrongGuideVersionInvalidUtf16AndNonDifferenceTargets() {
    var valid = new TeachingFeedback.Note(report.elements().getFirst(), null, annotation(null, true));
    var wrong = assertThrows(PropositionViolation.class, () ->
        feedback.assemble(report, BASIS, new TeachingFeedback.GuideCopy("g2", GUIDE.text()), List.of(valid)));
    assertEquals("BASE_CHANGED", wrong.code());
    var split = new TeachingFeedback.Note(report.elements().getFirst(), null,
        annotation(new TeachingFeedback.GuideCitation("第一节", new TextInterval(5, 8)), false));
    assertThrows(PropositionViolation.class, () -> feedback.assemble(report, BASIS, GUIDE, List.of(split)));
    var consistent = compare("SF");
    var note = new TeachingFeedback.Note(consistent.elements().getFirst(), null, annotation(null, true));
    assertThrows(PropositionViolation.class, () -> feedback.assemble(consistent, BASIS, GUIDE, List.of(note)));
    assertThrows(PropositionViolation.class, () -> feedback.assemble(report, BASIS, GUIDE, List.of(valid, valid)));
  }

  private static TeachingFeedback.Annotation annotation(TeachingFeedback.GuideCitation citation, boolean disputed) {
    return new TeachingFeedback.Annotation(new TextInterval(0, 4), citation, "knowledge-1",
        "先核对裁判理由中陈述的是个案事实还是裁判判断。", disputed);
  }

  private static TeachingComparison.Report compare(String answerType) {
    return new TeachingComparison(Clock.systemUTC()).compare(
        new ConsistencyReportAssembler.Identity("report", "set", "s1", "answer", "attempt"),
        new TeachingComparison.Snapshot(BASIS, List.of(element("standard", "SF"))),
        new TeachingComparison.Snapshot(BASIS, List.of(element("answer", answerType))),
        PropositionComparison.Parameters.defaults(), ConsistencyCalculator.Weights.defaults(),
        ignored -> new TeachingComparison.AlignedRelations(List.of(), List.of(), List.of()));
  }

  private static PropositionElement element(String id, String type) {
    return new PropositionElement(id, 1, 0, 4, type, null, Set.of(), List.of());
  }
}
