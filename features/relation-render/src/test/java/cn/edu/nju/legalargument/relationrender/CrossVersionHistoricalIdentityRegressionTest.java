package cn.edu.nju.legalargument.relationrender;

import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.CrossVersionRelations.Data;
import cn.edu.nju.legalargument.relationrender.CrossVersionRelations.Exclusion;
import cn.edu.nju.legalargument.relationrender.CrossVersionRelations.Inspection;
import cn.edu.nju.legalargument.relationrender.RelationBatch.Failure;
import cn.edu.nju.legalargument.relationrender.RelationBatch.Located;
import cn.edu.nju.legalargument.relationrender.RelationBatch.Source;
import cn.edu.nju.legalargument.relationrender.RelationBatch.Version;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Operand;
import cn.edu.nju.legalargument.relationrender.RelationValidator.OperandKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Proposition;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Relation;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Role;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * 独立复现（PR #25 评审回归 / issue #31 第 1 项关联）：先建 S(a1,a3) 再建 I(a1,a2) 后，
 * 跨版分析 CrossVersionRelations 不得对已存关系重跑新建候选校验而把 I 组最大显示号约束
 * 追溯施加给早先合法 S；反序载入持久化列表应一致；非法结构仍须整批拒绝。
 */
class CrossVersionHistoricalIdentityRegressionTest {
  private static final Scope LEFT = new Scope("doc_hist", "pa");
  private static final Scope RIGHT = new Scope("doc_hist", "pb");
  private static final Scope OTHER_REV = new Scope("doc_hist", "pc");
  private static final Scope OTHER_DOC = new Scope("other_doc", "pa");

  private static List<Proposition> leftProps() {
    return List.of(
        new Proposition("a1", LEFT, "SF", 1),
        new Proposition("a2", LEFT, "SF", 2),
        new Proposition("a3", LEFT, "SF", 3),
        new Proposition("a4", LEFT, "SF", 4),
        new Proposition("a5", LEFT, "GF", 5));
  }

  private static List<Proposition> rightProps() {
    return List.of(
        new Proposition("b1", RIGHT, "SF", 1),
        new Proposition("b2", RIGHT, "SF", 2),
        new Proposition("b3", RIGHT, "SF", 3),
        new Proposition("b4", RIGHT, "SF", 4),
        new Proposition("b5", RIGHT, "GF", 5));
  }

  private static Map<String, String> leftKeys() {
    return Map.of("a1", "k1", "a2", "k2", "a3", "k3", "a4", "k4", "a5", "k5");
  }

  private static Map<String, String> rightKeys() {
    return Map.of("b1", "k1", "b2", "k2", "b3", "k3", "b4", "k4", "b5", "k5");
  }

  private static Map<String, Integer> commonNos() {
    return Map.of("k1", 1, "k2", 2, "k3", 3, "k4", 4, "k5", 5);
  }

  private static Operand sourceProp(String id) {
    return new Operand(Role.SOURCE, OperandKind.PROPOSITION, id, 1);
  }

  private static Operand targetProp(String id) {
    return new Operand(Role.TARGET, OperandKind.PROPOSITION, id, 2);
  }

  private static Operand memberProp(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.PROPOSITION, id, ordinal);
  }

  private static Operand sourceRel(String id) {
    return new Operand(Role.SOURCE, OperandKind.RELATION, id, 1);
  }

  private static Operand memberRel(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.RELATION, id, ordinal);
  }

  private static Source row(
      String id, Scope scope, RelationKind kind, Operand... operands) {
    return new Source(
        id, kind.name(), new Relation(id, scope, kind, List.of(operands), null), null);
  }

  private static Version version(String id, Scope scope, List<Proposition> props, Source... rows) {
    return new Version(id, scope, props, List.of(rows));
  }

  private static Inspection inspect(Version left, Version right) {
    return CrossVersionRelations.inspect(left, right, leftKeys(), rightKeys(), commonNos());
  }

  private static Version minimalLeft(Source... rows) {
    return version("a", LEFT, leftProps(), rows);
  }

  private static Version minimalRight(Source... rows) {
    return version("b", RIGHT, rightProps(), rows);
  }

  private static Source leftSupport() {
    return row("RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a3"));
  }

  private static Source leftIdentity() {
    return row("RB", LEFT, RelationKind.I, memberProp("a1", 1), memberProp("a2", 2));
  }

  private static Source rightSupport() {
    return row("RA", RIGHT, RelationKind.S, sourceProp("b1"), targetProp("b3"));
  }

  private static Source rightIdentity() {
    return row("RB", RIGHT, RelationKind.I, memberProp("b1", 1), memberProp("b2", 2));
  }

  private static Map<String, RelationSignatures.Signature> signatures(List<Located> rows) {
    Map<String, RelationSignatures.Signature> map = new HashMap<>();
    for (Located row : rows) {
      map.put(row.source().relationId(), row.signature());
    }
    return map;
  }

  private static List<Failure> rejected(Version left, Version right) {
    Inspection inspection = inspect(left, right);
    assertThrows(IllegalStateException.class, inspection::ready, "非法结构不得取出可比结果");
    assertFalse(inspection.failures().isEmpty(), "非法结构必须返回失败项");
    return inspection.failures();
  }

  private static Failure failureFor(
      List<Failure> failures, String versionId, String relationId, String reasonFragment) {
    return failures.stream()
        .filter(failure -> versionId.equals(failure.versionId()))
        .filter(failure -> failure.source() != null
            && Objects.equals(relationId, failure.source().relationId()))
        .filter(failure -> failure.reason() != null
            && failure.reason().contains(reasonFragment))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少预期失败项 versionId=" + versionId + " relationId=" + relationId
                + " reason含[" + reasonFragment + "]，实际=" + failures));
  }

  // ---------- 正向：先建 S 再建 I 的合法历史关系应可比 ----------

  @Test
  void historicalSupportBeforeIdentityIsComparableInBothPersistedOrders() {
    Version left = minimalLeft(leftSupport(), leftIdentity());
    Version right = minimalRight(rightSupport(), rightIdentity());
    Inspection inspection = inspect(left, right);
    assertTrue(inspection.failures().isEmpty(),
        "先建 S(a1,a3) 后建 I(a1,a2) 的合法历史关系不得被跨版分析误拒：" + inspection.failures());
    Data data = inspection.ready();
    assertEquals(2, data.left().size(), "左侧两条合法历史关系均应保留：" + data.left());
    assertEquals(2, data.right().size(), "右侧两条合法历史关系均应保留：" + data.right());
    assertTrue(data.excluded().isEmpty(), "均有公共键时不应排除：" + data.excluded());
    assertEquals(signatures(data.left()), signatures(data.right()), "两侧关系签名应可对应");
    assertEquals(List.of("Pk1", "Pk3"), signatures(data.left()).get("RA").operands());
    assertEquals(List.of("Pk1", "Pk2"), signatures(data.left()).get("RB").operands());

    Version leftReversed = minimalLeft(leftIdentity(), leftSupport());
    Version rightReversed = minimalRight(rightIdentity(), rightSupport());
    Inspection reversedInspection = inspect(leftReversed, rightReversed);
    assertTrue(reversedInspection.failures().isEmpty(),
        "反序载入持久化列表结果应一致：" + reversedInspection.failures());
    Data reversed = reversedInspection.ready();
    assertEquals(signatures(data.left()), signatures(reversed.left()));
    assertEquals(signatures(data.right()), signatures(reversed.right()));
    assertEquals(data.excluded(), reversed.excluded());

    Inspection mixedOrder = inspect(leftReversed, right);
    assertTrue(mixedOrder.failures().isEmpty(),
        "单侧反序载入也不得触发历史误拒：" + mixedOrder.failures());
    assertEquals(signatures(data.left()), signatures(mixedOrder.ready().left()));
    assertEquals(signatures(data.right()), signatures(mixedOrder.ready().right()));
  }

  @Test
  void historicalReferencesAcrossSourceTargetMemberAndMatchAreComparable() {
    List<Source> leftRows = List.of(
        row("RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a3")),
        row("RB", LEFT, RelationKind.S, sourceProp("a3"), targetProp("a1")),
        row("RC", LEFT, RelationKind.J, memberProp("a1", 1), memberProp("a4", 2)),
        row("RD", LEFT, RelationKind.M, sourceProp("a1"), targetProp("a5")),
        row("RE", LEFT, RelationKind.I, memberProp("a1", 1), memberProp("a2", 2)));
    List<Source> rightRows = List.of(
        row("RA", RIGHT, RelationKind.S, sourceProp("b1"), targetProp("b3")),
        row("RB", RIGHT, RelationKind.S, sourceProp("b3"), targetProp("b1")),
        row("RC", RIGHT, RelationKind.J, memberProp("b1", 1), memberProp("b4", 2)),
        row("RD", RIGHT, RelationKind.M, sourceProp("b1"), targetProp("b5")),
        row("RE", RIGHT, RelationKind.I, memberProp("b1", 1), memberProp("b2", 2)));
    Inspection inspection = inspect(minimalLeft(leftRows.toArray(Source[]::new)),
        minimalRight(rightRows.toArray(Source[]::new)));
    assertTrue(inspection.failures().isEmpty(),
        "I(a1,a2) 建立前对旧成员 a1 的 SOURCE/TARGET/MEMBER 历史引用均应可比："
            + inspection.failures());
    Data data = inspection.ready();
    assertEquals(5, data.left().size());
    assertEquals(5, data.right().size());
    assertTrue(data.excluded().isEmpty());
    assertEquals(signatures(data.left()), signatures(data.right()));

    List<Source> leftReversed = new ArrayList<>(leftRows);
    java.util.Collections.reverse(leftReversed);
    List<Source> rightReversed = new ArrayList<>(rightRows);
    java.util.Collections.reverse(rightReversed);
    Inspection reversed = inspect(
        minimalLeft(leftReversed.toArray(Source[]::new)),
        minimalRight(rightReversed.toArray(Source[]::new)));
    assertTrue(reversed.failures().isEmpty(), "反序载入应一致：" + reversed.failures());
    assertEquals(signatures(data.left()), signatures(reversed.ready().left()));
    assertEquals(signatures(data.right()), signatures(reversed.ready().right()));
  }

  @Test
  void unalignedCommonKeyExclusionStillWorksAfterHistoricalValidation() {
    Map<String, String> leftKeys = Map.of("a1", "k1", "a2", "k2");
    Map<String, String> rightKeys = Map.of("b1", "k1", "b2", "k2");
    Map<String, Integer> nos = Map.of("k1", 1, "k2", 2);
    Inspection inspection = CrossVersionRelations.inspect(
        minimalLeft(leftSupport(), leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()),
        leftKeys, rightKeys, nos);
    assertTrue(inspection.failures().isEmpty(),
        "历史校验通过后应按公共键排除未对齐关系而非整批阻断：" + inspection.failures());
    Data data = inspection.ready();
    assertEquals(1, data.left().size(), "左侧仅保留可比的 I：" + data.left());
    assertEquals("RB", data.left().getFirst().source().relationId());
    assertEquals(1, data.right().size(), "右侧仅保留可比的 I：" + data.right());
    assertEquals("RB", data.right().getFirst().source().relationId());
    assertEquals(2, data.excluded().size(), "两侧 S 各排除一次：" + data.excluded());
    Exclusion leftExcluded = data.excluded().stream()
        .filter(exclusion -> "a".equals(exclusion.versionId()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少左侧排除项：" + data.excluded()));
    assertEquals("RA", leftExcluded.source().relationId());
    assertEquals(List.of("a3"), leftExcluded.unmatchedIds());
    assertTrue(leftExcluded.childIds().isEmpty());
    assertEquals("上游未对齐", leftExcluded.reason());
    Exclusion rightExcluded = data.excluded().stream()
        .filter(exclusion -> "b".equals(exclusion.versionId()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少右侧排除项：" + data.excluded()));
    assertEquals("RA", rightExcluded.source().relationId());
    assertEquals(List.of("b3"), rightExcluded.unmatchedIds());
    assertEquals("上游未对齐", rightExcluded.reason());
  }

  // ---------- 负向：历史结构校验不得放行非法结构 ----------

  @Test
  void missingPropositionIsStillRejected() {
    Source missing = row(
        "RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a_missing"));
    List<Failure> failures = rejected(
        minimalLeft(missing, leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()));
    Failure failure = failureFor(failures, "a", "RA", "悬空命题");
    assertEquals(targetProp("a_missing"), failure.operand());
  }

  @Test
  void crossRevisionAndCrossDocumentEndpointsAreStillRejected() {
    for (Scope foreignScope : List.of(OTHER_REV, OTHER_DOC)) {
      List<Proposition> props = new ArrayList<>(leftProps());
      props.add(new Proposition("x1", foreignScope, "SF", 1));
      Source crossScoped = row(
          "RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("x1"));
      Version left = version("a", LEFT, props, crossScoped, leftIdentity());
      List<Failure> failures = rejected(left, minimalRight(rightSupport(), rightIdentity()));
      assertTrue(failures.stream().anyMatch(failure ->
          "a".equals(failure.versionId()) && failure.reason() != null
              && failure.reason().contains("归属")),
          "跨版/跨文书命题仍应被拒绝：" + failures);
    }
  }

  @Test
  void danglingChildRelationIsStillRejected() {
    Source dangling = row(
        "RA", LEFT, RelationKind.S, sourceRel("a_rel_missing"), targetProp("a3"));
    List<Failure> failures = rejected(
        minimalLeft(dangling, leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()));
    Failure failure = failureFor(failures, "a", "RA", "悬空子关系");
    assertEquals(sourceRel("a_rel_missing"), failure.operand());
  }

  @Test
  void cycleIsStillRejected() {
    Source cyclicJoint = row(
        "R1", LEFT, RelationKind.J, memberProp("a1", 1), memberRel("R2", 2));
    Source cyclicMatch = row(
        "R2", LEFT, RelationKind.M, sourceRel("R1"), targetProp("a5"));
    List<Failure> failures = rejected(
        minimalLeft(cyclicJoint, cyclicMatch),
        minimalRight(rightSupport(), rightIdentity()));
    assertTrue(failures.stream().anyMatch(failure ->
        "a".equals(failure.versionId()) && failure.reason() != null
            && failure.reason().contains("循环")),
        "循环引用仍应整批拒绝：" + failures);
  }

  @Test
  void corruptExpressionParseFailureIsStillRejected() {
    Source corrupt = new Source(
        "R-BAD", "S(p1, p3", null, "表达式解析失败：缺少右括号");
    List<Failure> failures = rejected(
        minimalLeft(corrupt, leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()));
    Failure failure = failureFor(failures, "a", "R-BAD", "表达式解析失败");
    assertNull(failure.operand());
  }

  @Test
  void illegalRoleIsStillRejectedEvenWhenOperandsAreUnmatchedByCommonKeys() {
    Relation badRole = new Relation(
        "RA", LEFT, RelationKind.S,
        List.of(
            new Operand(Role.MEMBER, OperandKind.PROPOSITION, "a1", 1),
            new Operand(Role.MEMBER, OperandKind.PROPOSITION, "a3", 2)),
        null);
    Source badRow = new Source("RA", "S", badRole, null);
    Inspection inspection = CrossVersionRelations.inspect(
        minimalLeft(badRow, leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()),
        Map.of("a1", "k1", "a2", "k2"),
        Map.of("b1", "k1", "b2", "k2"),
        Map.of("k1", 1, "k2", 2));
    assertThrows(IllegalStateException.class, inspection::ready);
    assertFalse(inspection.failures().isEmpty(), "非法角色即使在未匹配端点也不得放行");
    Failure failure = failureFor(inspection.failures(), "a", "RA", "操作数角色");
    assertEquals(new Operand(Role.MEMBER, OperandKind.PROPOSITION, "a1", 1), failure.operand());
  }

  @Test
  void wrongNestingTemplateAndReversedMatchAreStillRejected() {
    Source reversedMatch = row(
        "RA", LEFT, RelationKind.M, sourceProp("a5"), targetProp("a1"));
    List<Failure> matchFailures = rejected(
        minimalLeft(reversedMatch, leftIdentity()),
        minimalRight(rightSupport(), rightIdentity()));
    failureFor(matchFailures, "a", "RA", "M 必须由个别判断指向一般判断");

    Source attack = row(
        "R1", LEFT, RelationKind.A, sourceProp("a1"), targetProp("a3"));
    Source supportOverAttack = row(
        "R2", LEFT, RelationKind.S, sourceRel("R1"), targetProp("a2"));
    List<Failure> nestingFailures = rejected(
        minimalLeft(attack, supportOverAttack),
        minimalRight(rightSupport(), rightIdentity()));
    failureFor(nestingFailures, "a", "R2", "嵌套模板");
  }

  @Test
  void duplicateStructureAndUnsolvedSAConflictAreStillRejected() {
    Source duplicateOne = row(
        "RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a3"));
    Source duplicateTwo = row(
        "RB", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a3"));
    List<Failure> duplicateFailures = rejected(
        minimalLeft(duplicateOne, duplicateTwo),
        minimalRight(rightSupport(), rightIdentity()));
    assertTrue(duplicateFailures.stream().anyMatch(failure ->
        "a".equals(failure.versionId()) && failure.reason() != null
            && failure.reason().contains("重复")),
        "同型重复结构仍应拒绝：" + duplicateFailures);

    Source support = row(
        "RA", LEFT, RelationKind.S, sourceProp("a1"), targetProp("a3"));
    Source attack = row(
        "RB", LEFT, RelationKind.A, sourceProp("a1"), targetProp("a3"));
    List<Failure> conflictFailures = rejected(
        minimalLeft(support, attack),
        minimalRight(rightSupport(), rightIdentity()));
    assertTrue(conflictFailures.stream().anyMatch(failure ->
        "a".equals(failure.versionId()) && failure.reason() != null
            && failure.reason().contains("冲突")),
        "无例外理由的 S/A 冲突仍应拒绝：" + conflictFailures);
  }
}
