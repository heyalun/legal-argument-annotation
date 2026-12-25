package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Feedback evidence for FR-F13-02/03/05/08. Guide excerpts come from the archived guide text
 * and recommendations from an evaluator. The teaching application controls publication.
 */
public final class TeachingFeedback {
  public record GuideCopy(String gRev, String text) {
    public GuideCopy {
      if (blank(gRev) || blank(text)) {
        throw PropositionViolation.invalidOperand("guide", "须提供比对使用的指南版本与原文");
      }
    }
  }

  public record GuideCitation(String locator, TextInterval range) {
    public GuideCitation {
      if (blank(locator) || range == null) {
        throw PropositionViolation.invalidOperand("guideCitation", "须提供指南条款定位及原文区间");
      }
    }
  }

  /** A disputed interpretation carries no definitive guide judgment. */
  public record Annotation(TextInterval criterionRange, GuideCitation guideCitation,
      String knowledgePointId, String suggestion, boolean disputed) {
    public Annotation {
      if (criterionRange == null || (!disputed && guideCitation == null)
          || blank(knowledgePointId) || blank(suggestion)) {
        throw PropositionViolation.invalidOperand("feedback",
            "须提供原文判据、知识点和建议；无争议事项还须有指南引文");
      }
    }
  }

  public record Note(TeachingComparison.ElementRow element, TeachingComparison.RelationRow relation,
      Annotation annotation) {
    public Note {
      if ((element == null) == (relation == null) || annotation == null) {
        throw PropositionViolation.invalidOperand("feedback", "讲解须对应单个要素或关系差异");
      }
    }
  }

  public record Explanation(TeachingComparison.ElementRow element, TeachingComparison.RelationRow relation,
      TextInterval criterionRange, String criterionText, String guideLocator, String guideQuote,
      String knowledgePointId, String suggestion, boolean disputed) {}

  public List<Explanation> assemble(TeachingComparison.Report report,
      TeachingComparison.ReasoningBasis basis, GuideCopy guide, List<Note> notes) {
    if (!report.questionId().equals(basis.questionId()) || !report.docId().equals(basis.docId())
        || !report.dRev().equals(basis.dRev())
        || !report.gRev().equals(basis.gRev()) || !report.gRev().equals(guide.gRev())
        || !report.reasoningRange().equals(basis.reasoningRange())) {
      throw new PropositionViolation("BASE_CHANGED", "差异、裁判理由与指南须使用报告绑定的版本",
          List.of(new PropositionViolation.Detail("feedback", report.overview().reportId(),
              "题目、文书、指南版本或裁判理由区间已变化", "报告绑定的来源")));
    }
    Set<TeachingComparison.ElementRow> elements = new HashSet<>(report.elements());
    Set<TeachingComparison.RelationRow> relations = new HashSet<>(report.relationDifferences());
    List<Explanation> result = new ArrayList<>();
    for (Note note : notes) {
      validateTarget(note, elements, relations, basis.reasoningText());
      Annotation annotation = note.annotation();
      String criterion = excerpt(basis.reasoningText(), annotation.criterionRange(), "criterionRange");
      GuideCitation citation = annotation.guideCitation();
      String guideQuote = citation == null ? null : excerpt(guide.text(), citation.range(), "guideCitation");
      result.add(new Explanation(note.element(), note.relation(), annotation.criterionRange(), criterion,
          citation == null ? null : citation.locator(), guideQuote, annotation.knowledgePointId(),
          annotation.suggestion(), annotation.disputed()));
    }
    return List.copyOf(result);
  }

  private static void validateTarget(Note note, Set<TeachingComparison.ElementRow> elements,
      Set<TeachingComparison.RelationRow> relations, String reasoning) {
    if (note.element() != null) {
      var row = note.element();
      if (row.differences().isEmpty() || !elements.remove(row)
          || !matchesExcerpt(row.standard(), reasoning) || !matchesExcerpt(row.answer(), reasoning)) {
        throw PropositionViolation.invalidOperand("feedback", "要素讲解目标不属于本报告或重复");
      }
    } else if (!relations.remove(note.relation())) {
      throw PropositionViolation.invalidOperand("feedback", "关系讲解目标不属于本报告或重复");
    }
  }

  private static boolean matchesExcerpt(TeachingComparison.ElementValue value, String text) {
    return value == null || Objects.equals(value.text(), excerpt(text, value.range(), "element.range"));
  }

  private static String excerpt(String text, TextInterval range, String field) {
    if (range.length16() == 0 || range.end16() > text.length()
        || TeachingComparison.splitsSurrogate(text, range.start16())
        || TeachingComparison.splitsSurrogate(text, range.end16())) {
      throw PropositionViolation.invalidOperand(field, "原文定位无效或截断字符");
    }
    String value = text.substring(range.start16(), range.end16());
    if (value.isBlank()) {
      throw PropositionViolation.invalidOperand(field, "原文引文不得为空白");
    }
    return value;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
