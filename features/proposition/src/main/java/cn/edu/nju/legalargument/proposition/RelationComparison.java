package cn.edu.nju.legalargument.proposition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Compares normalized signatures from the relation-render parser. Parsing and professional
 * relation grammar validation remain the responsibility of the relation-render domain.
 */
public final class RelationComparison {
  public record Signature(String type, List<String> operands) {
    public Signature {
      operands = List.copyOf(operands);
    }
  }

  /** A parser result is either a normalized signature or an error with original expression. */
  public record ParsedRelation(String relationId, String expression, Signature signature,
      String parseError) {}

  public record Difference(String code, ParsedRelation left, ParsedRelation right) {}

  public List<Difference> compare(List<ParsedRelation> left, List<ParsedRelation> right) {
    validateParsed(left);
    validateParsed(right);
    List<ParsedRelation> a = new ArrayList<>(left);
    List<ParsedRelation> b = new ArrayList<>(right);
    // Exact matches take precedence over less specific differences.
    for (int i = a.size() - 1; i >= 0; i--) {
      int match = findExact(a.get(i), b);
      if (match >= 0) {
        a.remove(i);
        b.remove(match);
      }
    }

    List<Difference> result = new ArrayList<>();
    // Match identical operand sets before partial intersections.
    for (int i = 0; i < a.size();) {
      ParsedRelation relation = a.get(i);
      int match = -1;
      for (int j = 0; j < b.size(); j++) {
        if (sameOperands(relation.signature(), b.get(j).signature())) {
          match = j;
          break;
        }
      }
      if (match >= 0) {
        ParsedRelation other = b.remove(match);
        result.add(new Difference(Objects.equals(relation.signature().type(), other.signature().type())
            ? "DIRECTION_OR_TARGET_MISMATCH" : "RELATION_TYPE_MISMATCH", relation, other));
        a.remove(i);
      } else {
        i++;
      }
    }
    for (ParsedRelation relation : a) {
      int match = -1;
      for (int j = 0; j < b.size(); j++) {
        Signature then = b.get(j).signature();
        if (Objects.equals(relation.signature().type(), then.type())
            && !Collections.disjoint(relation.signature().operands(), then.operands())) {
          match = j;
          break;
        }
      }
      if (match >= 0) {
        result.add(new Difference("DIRECTION_OR_TARGET_MISMATCH", relation, b.remove(match)));
      } else {
        result.add(new Difference("RELATION_MISSING_OR_EXTRA", relation, null));
      }
    }
    for (ParsedRelation relation : b) {
      result.add(new Difference("RELATION_MISSING_OR_EXTRA", null, relation));
    }
    return List.copyOf(result);
  }

  private static int findExact(ParsedRelation relation, List<ParsedRelation> others) {
    for (int i = 0; i < others.size(); i++) {
      if (relation.signature().equals(others.get(i).signature())) {
        return i;
      }
    }
    return -1;
  }

  private static boolean sameOperands(Signature a, Signature b) {
    List<String> first = new ArrayList<>(a.operands());
    List<String> second = new ArrayList<>(b.operands());
    Collections.sort(first);
    Collections.sort(second);
    return first.equals(second);
  }

  private static void validateParsed(List<ParsedRelation> relations) {
    List<PropositionViolation.Detail> failures = new ArrayList<>();
    for (ParsedRelation relation : relations) {
      if (relation.signature() == null || relation.parseError() != null) {
        failures.add(new PropositionViolation.Detail("expression", relation.relationId(),
            relation.expression() + "：" + relation.parseError(), "修正后重新提交"));
      }
    }
    if (!failures.isEmpty()) {
      throw new PropositionViolation("VALIDATION_FAILED",
          "解析失败项定位，要求标注员修正后重新提交", failures);
    }
  }
}
