package cn.edu.nju.legalargument.proposition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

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

  public record VersionRelations(String versionId, List<ParsedRelation> relations) {
    public VersionRelations {
      relations = List.copyOf(relations);
    }
  }

  public record Presence(Signature signature, List<String> presentVersionIds,
      List<String> absentVersionIds, Boolean majorityPresent) {
    public Presence {
      presentVersionIds = List.copyOf(presentVersionIds);
      absentVersionIds = List.copyOf(absentVersionIds);
    }
  }

  private static final Comparator<Signature> SIGNATURE_ORDER =
      Comparator.comparing(Signature::type).thenComparing(Signature::operands,
          RelationComparison::compareOperands);
  private static final Comparator<ParsedRelation> ORDER =
      Comparator.comparing(ParsedRelation::signature, SIGNATURE_ORDER)
          .thenComparing(ParsedRelation::relationId);

  public List<Difference> compare(List<ParsedRelation> left, List<ParsedRelation> right) {
    validateParsed(left);
    validateParsed(right);
    List<ParsedRelation> a = new ArrayList<>(left.stream().sorted(ORDER).toList());
    List<ParsedRelation> b = new ArrayList<>(right.stream().sorted(ORDER).toList());
    // Exact matches take precedence over less specific differences.
    for (int i = 0; i < a.size();) {
      int match = findExact(a.get(i), b);
      if (match >= 0) {
        a.remove(i);
        b.remove(match);
      } else {
        i++;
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

    // The count bonus dominates every possible total overlap, so extra pairs are always preferred.
    int n = Math.max(a.size(), b.size());
    double[][] weights = new double[n][n];
    for (int i = 0; i < a.size(); i++) {
      for (int j = 0; j < b.size(); j++) {
        double overlap = partialOverlap(a.get(i).signature(), b.get(j).signature());
        if (overlap > 0) {
          weights[i][j] = n + 1.0 + overlap;
        }
      }
    }
    int[] assignment = PropositionComparison.maximumAssignment(weights);
    Set<Integer> matchedRight = new HashSet<>();
    List<ParsedRelation> unmatchedLeft = new ArrayList<>();
    for (int i = 0; i < a.size(); i++) {
      int j = assignment[i];
      if (j < b.size() && weights[i][j] > 0) {
        result.add(new Difference("DIRECTION_OR_TARGET_MISMATCH", a.get(i), b.get(j)));
        matchedRight.add(j);
      } else {
        unmatchedLeft.add(a.get(i));
      }
    }
    for (ParsedRelation relation : unmatchedLeft) {
      result.add(new Difference("RELATION_MISSING_OR_EXTRA", relation, null));
    }
    for (int j = 0; j < b.size(); j++) {
      if (!matchedRight.contains(j)) {
        result.add(new Difference("RELATION_MISSING_OR_EXTRA", null, b.get(j)));
      }
    }
    return List.copyOf(result);
  }

  /** Presence by exact signature is supplemental evidence for formal multi-party adjudication. */
  public List<Presence> summarizePresence(List<VersionRelations> versions) {
    if (versions.size() < 2 || versions.size() > 5) {
      throw PropositionViolation.invalidOperand("versions", "关系多方比对需要 2 至 5 份有效提交");
    }
    Set<String> versionIds = new LinkedHashSet<>();
    Map<Signature, Set<String>> present = new TreeMap<>(SIGNATURE_ORDER);
    for (VersionRelations version : versions) {
      if (version.versionId() == null || version.versionId().isBlank()
          || !versionIds.add(version.versionId())) {
        throw PropositionViolation.invalidOperand("versionId", "提交版本标识须非空且唯一");
      }
      validateParsed(version.relations());
      for (ParsedRelation relation : version.relations()) {
        present.computeIfAbsent(relation.signature(), ignored -> new LinkedHashSet<>())
            .add(version.versionId());
      }
    }
    List<String> orderedVersions = versionIds.stream().sorted().toList();
    List<Presence> result = new ArrayList<>();
    for (var entry : present.entrySet()) {
      Set<String> voters = entry.getValue();
      if (voters.size() == versions.size()) {
        continue;
      }
      List<String> presentIds = orderedVersions.stream().filter(voters::contains).toList();
      List<String> absentIds = orderedVersions.stream().filter(id -> !voters.contains(id)).toList();
      Boolean majority = presentIds.size() == absentIds.size() ? null
          : Boolean.valueOf(presentIds.size() > absentIds.size());
      result.add(new Presence(entry.getKey(), presentIds, absentIds, majority));
    }
    return List.copyOf(result);
  }

  private static int compareOperands(List<String> first, List<String> second) {
    int count = Math.min(first.size(), second.size());
    for (int i = 0; i < count; i++) {
      int order = first.get(i).compareTo(second.get(i));
      if (order != 0) {
        return order;
      }
    }
    return Integer.compare(first.size(), second.size());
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

  private static double partialOverlap(Signature a, Signature b) {
    if (!Objects.equals(a.type(), b.type())) {
      return 0;
    }
    Set<String> left = new HashSet<>(a.operands());
    Set<String> right = new HashSet<>(b.operands());
    Set<String> common = new HashSet<>(left);
    common.retainAll(right);
    if (common.isEmpty()) {
      return 0;
    }
    left.addAll(right);
    return (double) common.size() / left.size();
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
