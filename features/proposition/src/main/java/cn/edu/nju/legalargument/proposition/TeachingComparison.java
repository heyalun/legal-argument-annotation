package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Compares authorized, immutable teaching snapshots on their common reasoning axis
 * (FR-F12-01–04, FR-F12-07/08).
 * The teaching application checks ownership, submission and standard publication before calling.
 */
public final class TeachingComparison {
  public record ReasoningBasis(String questionId, String docId, String dRev, String gRev,
      TextInterval reasoningRange, String reasoningText) {
    public ReasoningBasis {
      if (blank(questionId) || blank(docId) || blank(dRev) || blank(gRev)
          || reasoningRange == null || reasoningText == null || reasoningRange.length16() != reasoningText.length()) {
        throw PropositionViolation.invalidOperand("reasoningBasis", "缺少题目、文书、版本或裁判理由坐标");
      }
    }
  }

  /** Element intervals are UTF-16 offsets relative to the reasoning text. */
  public record Snapshot(ReasoningBasis basis, List<PropositionElement> elements) {
    public Snapshot {
      Objects.requireNonNull(basis);
      elements = List.copyOf(elements);
      Set<String> ids = new HashSet<>();
      for (PropositionElement e : elements) {
        if (blank(e.elementId()) || !ids.add(e.elementId()) || blank(e.typeCode())
            || e.start16() < 0 || e.end16() <= e.start16() || e.end16() > basis.reasoningText().length()
            || splitsSurrogate(basis.reasoningText(), e.start16())
            || splitsSurrogate(basis.reasoningText(), e.end16())) {
          throw PropositionViolation.invalidOperand("elements", "要素标识、类型或裁判理由区间无效");
        }
      }
    }
  }

  public enum Side { STANDARD, ANSWER }

  /** An upstream exclusion, retained separately from missing and extra comparable relations. */
  public record ExcludedRelation(Side side, String relationId, String expression, String reason,
      List<String> unmatchedElementIds, List<String> excludedChildIds) {
    public ExcludedRelation {
      Objects.requireNonNull(side);
      if (blank(relationId) || blank(reason)) {
        throw PropositionViolation.invalidOperand("notComparable", "不可比关系须含标识和原因");
      }
      unmatchedElementIds = List.copyOf(unmatchedElementIds);
      excludedChildIds = List.copyOf(excludedChildIds);
    }
  }

  /** The caller uses the existing cross-version relation normalizer with the supplied alignment. */
  public record AlignedRelations(List<RelationComparison.ParsedRelation> standard,
      List<RelationComparison.ParsedRelation> answer, List<ExcludedRelation> excluded) {
    public AlignedRelations {
      standard = List.copyOf(standard);
      answer = List.copyOf(answer);
      excluded = List.copyOf(excluded);
      Set<String> standardIds = relationIds(standard);
      Set<String> answerIds = relationIds(answer);
      for (ExcludedRelation row : excluded) {
        Set<String> ids = row.side() == Side.STANDARD ? standardIds : answerIds;
        if (!ids.add(row.relationId())) {
          throw PropositionViolation.invalidOperand("notComparable", "关系不可重复计入或同时列入排除项");
        }
      }
    }
  }

  public enum ElementDifference { TYPE_DIFF, BOUNDARY_DIFF, MISSING_ELEMENT, EXTRA_ELEMENT }

  public enum RelationDifference {
    RELATION_TYPE_WRONG, DIRECTION_REVERSED, RELATION_MISSING, RELATION_EXTRA
  }

  public record ElementValue(String elementId, int displayNo, TextInterval range, String typeCode,
      String text) {}

  /** One comparison unit, even where the same pair has both type and boundary differences. */
  public record ElementRow(ElementValue standard, ElementValue answer,
      List<ElementDifference> differences) {
    public ElementRow {
      differences = List.copyOf(differences);
    }
  }

  public record RelationRow(RelationDifference difference,
      RelationComparison.ParsedRelation standard, RelationComparison.ParsedRelation answer) {}

  public record Report(ConsistencyReportAssembler.Report overview, String questionId, String docId,
      String dRev, String gRev, TextInterval reasoningRange, List<ElementRow> elements,
      List<RelationRow> relationDifferences, List<ExcludedRelation> excludedRelations) {
    public Report {
      Objects.requireNonNull(overview);
      elements = List.copyOf(elements);
      relationDifferences = List.copyOf(relationDifferences);
      excludedRelations = List.copyOf(excludedRelations);
    }
  }

  private final PropositionComparison elementComparison = new PropositionComparison();
  private final RelationComparison relationComparison = new RelationComparison();
  private final ConsistencyReportAssembler assembler;

  public TeachingComparison(Clock clock) {
    assembler = new ConsistencyReportAssembler(clock);
  }

  public Report compare(ConsistencyReportAssembler.Identity identity, Snapshot standard,
      Snapshot answer, PropositionComparison.Parameters parameters,
      ConsistencyCalculator.Weights weights,
      Function<PropositionComparison.RelationAlignment, AlignedRelations> normalizeRelations) {
    if (!standard.basis().equals(answer.basis())) {
      throw new PropositionViolation("BASE_CHANGED", "标准与作答的题目、裁判理由版本或坐标范围不同",
          List.of(new PropositionViolation.Detail("reasoningBasis", identity.answerId(),
              "题目、文书、指南和理由区间须一致", "已确认的同题同版理由坐标")));
    }
    // Teaching type/boundary units do not use the formal cut ownership difference.
    PropositionComparison.Result elements =
        elementComparison.compare(standard.elements(), answer.elements(), List.of(), parameters);
    AlignedRelations relations = Objects.requireNonNull(normalizeRelations.apply(elements.relationAlignment()));
    var differences = relationComparison.compare(relations.standard(), relations.answer());
    var excluded = relations.excluded().stream().sorted(Comparator.comparing(ExcludedRelation::side)
        .thenComparing(ExcludedRelation::relationId)).toList();
    var diagnostics = excluded.stream()
        .map(row -> new ConsistencyReportAssembler.NotComparable("relation", row.reason(), 1)).toList();
    var overview = assembler.assembleFromDifferences(identity, elements, relations.standard().size(),
        differences, weights, parameters, diagnostics);
    ReasoningBasis basis = standard.basis();
    return new Report(overview, basis.questionId(), basis.docId(), basis.dRev(), basis.gRev(), basis.reasoningRange(),
        elementRows(elements, basis.reasoningText()),
        differences.stream().map(TeachingComparison::relationRow).toList(), excluded);
  }

  private static List<ElementRow> elementRows(PropositionComparison.Result comparison, String text) {
    List<ElementRow> rows = new ArrayList<>();
    for (PropositionComparison.Match match : comparison.matches()) {
      List<ElementDifference> differences = new ArrayList<>();
      if (match.differences().contains("LABEL_MISMATCH")) {
        differences.add(ElementDifference.TYPE_DIFF);
      }
      if (match.differences().contains("BOUNDARY_MISMATCH")) {
        differences.add(ElementDifference.BOUNDARY_DIFF);
      }
      rows.add(new ElementRow(value(match.left(), text), value(match.right(), text), differences));
    }
    for (PropositionElement e : comparison.unmatchedLeft()) {
      rows.add(new ElementRow(value(e, text), null, List.of(ElementDifference.MISSING_ELEMENT)));
    }
    for (PropositionElement e : comparison.unmatchedRight()) {
      rows.add(new ElementRow(null, value(e, text), List.of(ElementDifference.EXTRA_ELEMENT)));
    }
    rows.sort(Comparator.comparingInt(row -> (row.standard() == null ? row.answer() : row.standard())
        .range().start16()));
    return List.copyOf(rows);
  }

  private static ElementValue value(PropositionElement element, String text) {
    return new ElementValue(element.elementId(), element.displayNo(),
        new TextInterval(element.start16(), element.end16()), element.typeCode(),
        text.substring(element.start16(), element.end16()));
  }

  private static RelationRow relationRow(RelationComparison.Difference difference) {
    RelationDifference code = switch (difference.code()) {
      case "RELATION_TYPE_MISMATCH" -> RelationDifference.RELATION_TYPE_WRONG;
      case "DIRECTION_OR_TARGET_MISMATCH" -> RelationDifference.DIRECTION_REVERSED;
      case "RELATION_MISSING_OR_EXTRA" -> difference.left() == null
          ? RelationDifference.RELATION_EXTRA : RelationDifference.RELATION_MISSING;
      default -> throw new IllegalStateException("未识别的正式关系差异：" + difference.code());
    };
    return new RelationRow(code, difference.left(), difference.right());
  }

  private static Set<String> relationIds(List<RelationComparison.ParsedRelation> relations) {
    Set<String> ids = new HashSet<>();
    for (var relation : relations) {
      if (blank(relation.relationId()) || !ids.add(relation.relationId())) {
        throw PropositionViolation.invalidOperand("relations", "比对关系标识须非空且唯一");
      }
    }
    return ids;
  }

  static boolean splitsSurrogate(String text, int offset) {
    return offset > 0 && offset < text.length() && Character.isSurrogatePair(
        text.charAt(offset - 1), text.charAt(offset));
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
