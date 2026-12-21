package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Alert;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Check;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Entry;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Issue;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Numbering;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Result;
import cn.edu.nju.legalargument.relationrender.RelationValidator.ErrorCode;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Operand;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Proposition;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Relation;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Warning;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * F7-D 定稿前关系集结构完整性检查（FR-F7-08，FN-03～FN-08）先红测试与接口约定。
 *
 * <p>约定入口：{@code RelationFinalizeCheck.check(Scope, List<Proposition>, List<Entry>, Numbering)}。
 *
 * <ul>
 *   <li>输入：当前文书同一冻结 pRev 的权威命题快照、待定稿关系集（每个 {@link Entry} 含稳定
 *       {@link Relation} 与已存表达式原串 savedExpression；null 表示未提供外部原串、仅按结构生成范围校验）。
 *   <li>编号：{@link Numbering} 显式传入领域内关系显示编号 relationId → 编号 及起始值 start，
 *       不截取稳定 relationId 数字、不按输入位置补号；契约未明文约定起始值，列待确认。
 *   <li>输出：{@link Result} 含 passed（当且仅当 issues 为空）、阻断 {@link Issue} 列表、F6 需人工确认的
 *       {@link Alert} 警告列表、零关系时 manualConfirmationRequired=true。
 *   <li>映射：FN-03～FN-08 阻断问题 errorCode 一律 VALIDATION_FAILED（平台 422），不新增公共错误码；
 *       不签发 rRev/finalId。FN-01/02/09/10 由平台与人工负责。
 * </ul>
 */
class RelationFinalizeCheckTest {
  private static final Set<Check> FN4_5 = Set.of(Check.FN_04, Check.FN_05);
  private static final Set<Check> FN8 = Set.of(Check.FN_08);

  private static final List<Proposition> CURRENT_SNAPSHOT =
      List.of(P01, P02, P03, P04, P05, P06, N01_NON_PROPOSITION);

  private static Entry entry(Relation relation, String savedExpression) {
    return new Entry(relation, savedExpression);
  }

  private static Entry entry(Relation relation) {
    return new Entry(relation, null);
  }

  private static List<Entry> plain(Relation... relations) {
    List<Entry> entries = new ArrayList<>();
    for (Relation relation : relations) {
      entries.add(new Entry(relation, null));
    }
    return List.copyOf(entries);
  }

  private static Numbering numbering(int start, Object... idNumberPairs) {
    Map<String, Integer> numbers = new LinkedHashMap<>();
    for (int i = 0; i < idNumberPairs.length; i += 2) {
      numbers.put((String) idNumberPairs[i], (Integer) idNumberPairs[i + 1]);
    }
    return new Numbering(start, numbers);
  }

  private static Result check(List<Entry> entries, Numbering numbering) {
    return RelationFinalizeCheck.check(SCOPE, CURRENT_SNAPSHOT, entries, numbering);
  }

  private static Result check(List<Proposition> snapshot, List<Entry> entries, Numbering numbering) {
    return RelationFinalizeCheck.check(SCOPE, snapshot, entries, numbering);
  }

  private static void assertPassed(Result result) {
    assertTrue(result.passed(), "预期结构通过，实际 issues=" + result.issues());
    assertTrue(result.issues().isEmpty(), "通过时不应有阻断问题: " + result.issues());
    assertFalse(result.manualConfirmationRequired(), "非零关系无需零关系人工确认");
  }

  private static void assertBlocked(Result result) {
    assertNotNull(result);
    assertFalse(result.passed(), "存在任一阻断项时不得判结构通过");
    assertFalse(result.issues().isEmpty(), "阻断结果必须给出可定位的问题");
    for (Issue issue : result.issues()) {
      assertNotNull(issue.check());
      assertEquals(ErrorCode.VALIDATION_FAILED, issue.errorCode(),
          "FN-03～FN-08 统一映射 422 VALIDATION_FAILED，不新增错误码");
      assertNotNull(issue.message());
      assertFalse(issue.message().isBlank(), "每个问题必须带原因");
      assertNotNull(issue.path(), "path 无定位时应为空列表而非 null");
    }
  }

  private static Issue issueWithNumber(Result result, Check check, String relationId, Integer relationNo) {
    return result.issues().stream()
        .filter(issue -> issue.check() == check)
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .filter(issue -> Objects.equals(issue.relationNo(), relationNo))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少预期问题 check=" + check + " relationId=" + relationId + " relationNo=" + relationNo
                + "，实际=" + result.issues()));
  }

  private static Issue issueFor(Result result, Set<Check> checks, String relationId) {
    return result.issues().stream()
        .filter(issue -> checks.contains(issue.check()))
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少预期问题 checks=" + checks + " relationId=" + relationId + "，实际=" + result.issues()));
  }

  private static Issue issueForOperand(Result result, Set<Check> checks, String relationId,
                                       Operand expectedOperand) {
    return result.issues().stream()
        .filter(issue -> checks.contains(issue.check()))
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .filter(issue -> expectedOperand.equals(issue.operand()))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少预期成员定位 checks=" + checks + " relationId=" + relationId + " operand="
                + expectedOperand + "，实际=" + result.issues()));
  }

  private static Issue issueForExpression(Result result, String relationId, String savedExpression) {
    return result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_06)
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .filter(issue -> savedExpression.equals(issue.savedExpression()))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少 FN-06 外部原串定位 relationId=" + relationId + " savedExpression=["
                + savedExpression + "]，实际=" + result.issues()));
  }

  private static void assertWarning(Result result, Warning warning, String relationId) {
    assertTrue(result.warnings().contains(new Alert(warning, relationId)),
        "应单独保留 F6 警告 " + warning + "（" + relationId + "），实际=" + result.warnings());
  }

  private static void assertClosedPath(List<String> path, Set<String> allowed, String... required) {
    assertNotNull(path);
    assertTrue(path.size() >= 2, "环引用路径至少应含起止节点: " + path);
    assertEquals(path.getFirst(), path.getLast(), "引用路径应按引用方向首尾闭合: " + path);
    assertTrue(allowed.containsAll(path), "引用路径不应包含其他分量: " + path);
    assertTrue(path.containsAll(List.of(required)), "引用路径应覆盖环上关系: " + path);
  }

  private static List<Entry> fiveLevelRelations(boolean withExpressions) {
    Relation r1 = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation r2 = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.J, memberProp("P-04", 1), memberRel("R-02", 2));
    Relation r4 = relation("R-04", RelationKind.S, sourceRel("R-03"), targetProp("P-05"));
    Relation r5 = relation("R-05", RelationKind.A, sourceProp("P-06"), targetRel("R-04"));
    return List.of(
        new Entry(r1, withExpressions ? "J(p1, p3)" : null),
        new Entry(r2, withExpressions ? "M(J(p1, p3), p2)" : null),
        new Entry(r3, withExpressions ? "J(p4, M(J(p1, p3), p2))" : null),
        new Entry(r4, withExpressions ? "S(J(p4, M(J(p1, p3), p2)), p5)" : null),
        new Entry(r5, withExpressions ? "A(p6, S(J(p4, M(J(p1, p3), p2)), p5))" : null));
  }

  private static Numbering fiveLevelNumbering() {
    return numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4, "R-05", 5);
  }

  // ---------- FN-03 关系编号连续、无重复 ----------

  @Test
  void fn03ShuffledInputWithContinuousNumbersPasses() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Result result = check(
        List.of(entry(r3), entry(r1), entry(r2)),
        numbering(1, "R-03", 3, "R-01", 1, "R-02", 2));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn03MissingNumberBlocksAndLocatesGap() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Result result = check(
        plain(r1, r2, r3),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 4));
    assertBlocked(result);
    issueWithNumber(result, Check.FN_03, null, 3);
    issueWithNumber(result, Check.FN_03, "R-03", 4);
  }

  @Test
  void fn03DuplicateNumberBlocksAndLocatesBothRelations() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Result result = check(
        plain(r1, r2, r3),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 2));
    assertBlocked(result);
    issueWithNumber(result, Check.FN_03, "R-02", 2);
    issueWithNumber(result, Check.FN_03, "R-03", 2);
    issueWithNumber(result, Check.FN_03, null, 3);
  }

  @Test
  void fn03MissingMappingDoesNotInferNumberFromStableIdOrInputPosition() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    // 稳定 ID 中的 5 不得被截取为显示编号，输入位次也不得用于补号。
    Relation r5 = relation("R-05", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Result result = check(
        List.of(entry(r5), entry(r1)),
        numbering(1, "R-01", 1));
    assertBlocked(result);
    issueWithNumber(result, Check.FN_03, "R-05", null);
    issueWithNumber(result, Check.FN_03, null, 2);
  }

  @Test
  void fn03DuplicateStableRelationIdBlocksAndLocatesIt() {
    Relation a = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation b = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Result result = check(List.of(entry(a), entry(b)), numbering(1, "R-02", 2));
    assertBlocked(result);
    assertTrue(result.issues().stream().anyMatch(issue ->
            issue.check() == Check.FN_03 && "R-02".equals(issue.relationId())),
        "稳定 ID 重复须阻断并定位 R-02，实际=" + result.issues());
  }

  @Test
  void fn03StartValueIsTakenFromExplicitNumbering() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    assertPassed(check(plain(r1, r2), numbering(2, "R-01", 2, "R-02", 3)));

    Result shifted = check(plain(r1, r2), numbering(2, "R-01", 1, "R-02", 2));
    assertBlocked(shifted);
    issueWithNumber(shifted, Check.FN_03, null, 3);
    issueWithNumber(shifted, Check.FN_03, "R-01", 1);
  }

  // ---------- FN-04 / FN-05 成员存在、类型合法与冻结归属 ----------

  @Test
  void fn04MissingPropositionBlocksAndLocatesOperand() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-99"));
    Result result = check(plain(r1), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", targetProp("P-99"));
  }

  @Test
  void fn04MissingChildRelationBlocksAndLocatesOperand() {
    Relation r1 = relation("R-01", RelationKind.S, sourceRel("R-99"), targetProp("P-02"));
    Result result = check(plain(r1), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", sourceRel("R-99"));
  }

  @Test
  void fn05CrossDocumentAndCrossRevisionEndpointsBlock() {
    List<Proposition> snapshot = new ArrayList<>(CURRENT_SNAPSHOT);
    snapshot.add(P21_CROSS_DOC);
    snapshot.add(P31_CROSS_REV);
    Relation crossDoc = relation("R-01", RelationKind.S, sourceProp("P-21"), targetProp("P-02"));
    Relation crossRev = relation("R-02", RelationKind.S, sourceProp("P-31"), targetProp("P-02"));
    Result result = check(List.copyOf(snapshot), plain(crossDoc, crossRev),
        numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", sourceProp("P-21"));
    issueForOperand(result, FN4_5, "R-02", sourceProp("P-31"));
  }

  @Test
  void fn05RelationOwnedByAnotherScopeBlocks() {
    Relation foreign = new Relation("R-01", OTHER_REV_SCOPE, RelationKind.S,
        List.of(sourceProp("P-01"), targetProp("P-02")), null);
    Result result = check(plain(foreign), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueFor(result, FN4_5, "R-01");
  }

  @Test
  void fn05SameIdInOtherScopeDoesNotSatisfyFrozenReference() {
    Proposition foreignDoc = new Proposition("P-07", OTHER_DOC_SCOPE, "SF", 1);
    Proposition foreignRev = new Proposition("P-08", OTHER_REV_SCOPE, "SF", 1);
    List<Proposition> snapshot =
        List.of(P01, P02, P03, P04, P05, P06, foreignDoc, foreignRev);
    Relation toDoc = relation("R-01", RelationKind.S, sourceProp("P-07"), targetProp("P-02"));
    Relation toRev = relation("R-02", RelationKind.S, sourceProp("P-08"), targetProp("P-02"));
    Result result = check(snapshot, plain(toDoc, toRev), numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", sourceProp("P-07"));
    issueForOperand(result, FN4_5, "R-02", sourceProp("P-08"));
  }

  @Test
  void fn05SameIdInCurrentScopeWinsOverOtherOwnership() {
    Proposition otherScopeSameId = new Proposition("P-05", OTHER_DOC_SCOPE, "SM", 9);
    List<Proposition> snapshot = new ArrayList<>();
    snapshot.add(otherScopeSameId);
    snapshot.addAll(CURRENT_SNAPSHOT);
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-05"));
    // 表达式 p5 证明按当前冻结快照解析显示序号 5，而非其他归属同名 P-05 的 9。
    Result result = check(List.copyOf(snapshot), List.of(entry(r1, "S(p1, p5)")),
        numbering(1, "R-01", 1));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn04NonPropositionEndpointBlocks() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("N-01"), targetProp("P-02"));
    Result result = check(plain(r1), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", sourceProp("N-01"));
  }

  @Test
  void fn04DuplicateGroupMembersBlockAndLocateMember() {
    Relation j = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-01", 2));
    Relation i = relation("R-02", RelationKind.I, memberProp("P-04", 1), memberProp("P-04", 2));
    Result result = check(plain(j, i), numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    Issue jIssue = issueFor(result, FN4_5, "R-01");
    assertNotNull(jIssue.operand());
    assertEquals("P-01", jIssue.operand().id());
    Issue iIssue = issueFor(result, FN4_5, "R-02");
    assertNotNull(iIssue.operand());
    assertEquals("P-04", iIssue.operand().id());
  }

  @Test
  void fn04TemplateViolationsReuseF6Checks() {
    Relation innerJ = relation("R-02", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation sTargetRelation =
        relation("R-01", RelationKind.S, sourceProp("P-02"), targetRel("R-02"));
    Relation jTooSmall = relation("R-03", RelationKind.J, memberProp("P-03", 1));
    Result result = check(plain(sTargetRelation, innerJ, jTooSmall),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 3));
    assertBlocked(result);
    issueForOperand(result, FN4_5, "R-01", targetRel("R-02"));
    issueFor(result, FN4_5, "R-03");
  }

  @Test
  void fn04ValidSharedSubgraphPasses() {
    Relation r1 = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation r2 = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
    Relation r4 = relation("R-04", RelationKind.S, sourceRel("R-02"), targetProp("P-06"));
    Result result = check(plain(r1, r2, r3, r4),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  // ---------- FN-06 嵌套表达式逐层匹配（外部原串 vs 结构生成） ----------

  @Test
  void fn06LegalFiveLevelExpressionsPass() {
    Result result = check(fiveLevelRelations(true), fiveLevelNumbering());
    assertPassed(result);
    assertTrue(result.warnings().isEmpty(), "合法五层不触发 NESTING_TOO_DEEP: " + result.warnings());
  }

  @Test
  void fn06StructureGenerationScopeAcceptsMissingSavedExpressions() {
    Result result = check(fiveLevelRelations(false), fiveLevelNumbering());
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn06MissingClosingParenthesisPreservesOriginalAndBlocks() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    String damaged = "S(p1, p2";
    Result result = check(List.of(entry(r1, damaged)), numbering(1, "R-01", 1));
    assertBlocked(result);
    Issue issue = issueForExpression(result, "R-01", damaged);
    assertEquals(Check.FN_06, issue.check());
    assertFalse(issue.message().isBlank());
    // 同一结构未提供外部原串时属于结构生成范围，可通过；不得用重生成串掩盖已存原串损坏。
    assertPassed(check(List.of(entry(r1)), numbering(1, "R-01", 1)));
  }

  @Test
  void fn06ExtraClosingParenthesisPreservesOriginalAndBlocks() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    String damaged = "S(p1, p2))";
    Result result = check(List.of(entry(r1, damaged)), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForExpression(result, "R-01", damaged);
  }

  @Test
  void fn06OperandOrderMismatchInSupportExpressionBlocks() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-02"), targetProp("P-01"));
    String wrongOrder = "S(p1, p2)";
    Result result = check(List.of(entry(r1, wrongOrder)), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForExpression(result, "R-01", wrongOrder);
    // 保留 SOURCE/TARGET 角色的 S(p2, p1) 与结构一致。
    assertPassed(check(List.of(entry(r1, "S(p2, p1)")), numbering(1, "R-01", 1)));
  }

  @Test
  void fn06NestedOrderMismatchInAttackExpressionBlocks() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.A, sourceProp("P-06"), targetRel("R-01"));
    Result result = check(
        List.of(entry(r1, "S(p1, p2)"), entry(r2, "A(S(p1, p2), p6)")),
        numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    issueForExpression(result, "R-02", "A(S(p1, p2), p6)");
    assertPassed(check(
        List.of(entry(r1, "S(p1, p2)"), entry(r2, "A(p6, S(p1, p2))")),
        numbering(1, "R-01", 1, "R-02", 2)));
  }

  @Test
  void fn06EqualLeafCountWithIllegalStructureBlocks() {
    Relation leaf = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Result typeSwap = check(List.of(entry(leaf, "J(p1, p2)")), numbering(1, "R-01", 1));
    assertBlocked(typeSwap);
    issueForExpression(typeSwap, "R-01", "J(p1, p2)");

    Relation inner = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation attack = relation("R-03", RelationKind.A, sourceProp("P-06"), targetRel("R-02"));
    String rearranged = "S(p1, A(p6, p2))";
    Result shapeSwap = check(
        List.of(entry(inner, "S(p1, p2)"), entry(attack, rearranged)),
        numbering(1, "R-02", 1, "R-03", 2));
    assertBlocked(shapeSwap);
    issueForExpression(shapeSwap, "R-03", rearranged);
  }

  @Test
  void fn06UnparseableOrNonCanonicalSavedExpressionsArePreservedAndBlocked() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    for (String raw : List.of("", "   ", "S(P-01, P-02)", "S(p1, p2) trailing", "S(p1, p99)")) {
      Result result = check(List.of(entry(r1, raw)), numbering(1, "R-01", 1));
      assertBlocked(result);
      issueForExpression(result, "R-01", raw);
    }
  }

  @Test
  void fn06ExpressionMemberMustMatchFrozenDisplayNo() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    String wrongMember = "S(p1, p3)";
    Result result = check(List.of(entry(r1, wrongMember)), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueForExpression(result, "R-01", wrongMember);
  }

  @Test
  void fn06SharedSubgraphExpressionsPass() {
    Relation r1 = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation r2 = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
    Relation r4 = relation("R-04", RelationKind.S, sourceRel("R-02"), targetProp("P-06"));
    List<Entry> entries = List.of(
        entry(r1, "J(p1, p3)"),
        entry(r2, "M(J(p1, p3), p2)"),
        entry(r3, "S(M(J(p1, p3), p2), p4)"),
        entry(r4, "S(M(J(p1, p3), p2), p6)"));
    Result result = check(entries, numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  // ---------- FN-07 循环引用与自引用 ----------

  @Test
  void fn07SelfReferenceBlocksWithClosedPath() {
    Relation r1 = relation("R-01", RelationKind.J, memberRel("R-01", 1), memberProp("P-03", 2));
    Result result = check(plain(r1), numbering(1, "R-01", 1));
    assertBlocked(result);
    Issue cycle = issueFor(result, Set.of(Check.FN_07), "R-01");
    assertClosedPath(cycle.path(), Set.of("R-01"), "R-01");
    assertThrows(UnsupportedOperationException.class, () -> cycle.path().clear(),
        "结果路径列表应为不可变");
  }

  @Test
  void fn07IndirectCycleBlocksWithClosedPath() {
    Relation r1 = relation("R-01", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2));
    Relation r2 = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Result result = check(plain(r1, r2), numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    Issue cycle = result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_07)
        .filter(issue -> "R-01".equals(issue.relationId()) || "R-02".equals(issue.relationId()))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少间接环定位，实际=" + result.issues()));
    assertClosedPath(cycle.path(), Set.of("R-01", "R-02"), "R-01", "R-02");
  }

  @Test
  void fn07IndependentComponentCycleDoesNotHideOrPolluteLegalComponent() {
    Relation legal = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation ca = relation("R-02", RelationKind.J, memberRel("R-03", 1), memberProp("P-03", 2));
    Relation cb = relation("R-03", RelationKind.M, sourceRel("R-02"), targetProp("P-02"));
    Result result = check(plain(legal, ca, cb), numbering(1, "R-01", 1, "R-02", 2, "R-03", 3));
    assertBlocked(result);
    Issue cycle = result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_07)
        .filter(issue -> issue.path().containsAll(List.of("R-02", "R-03")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少独立分量环定位，实际=" + result.issues()));
    assertClosedPath(cycle.path(), Set.of("R-02", "R-03"), "R-02", "R-03");
  }

  @Test
  void fn07TwoIndependentCyclesAreReportedInOneCall() {
    Relation ca = relation("R-01", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2));
    Relation cb = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation self = relation("R-03", RelationKind.J, memberRel("R-03", 1), memberProp("P-04", 2));
    Relation legal = relation("R-04", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Result result = check(plain(ca, cb, self, legal),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4));
    assertBlocked(result);
    List<Issue> cycles = result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_07)
        .toList();
    assertTrue(cycles.size() >= 2, "两个独立环须一次返回独立问题，实际=" + cycles);
    Issue twoNode = cycles.stream()
        .filter(issue -> issue.path().containsAll(List.of("R-01", "R-02")))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少 R-01/R-02 环，实际=" + result.issues()));
    assertClosedPath(twoNode.path(), Set.of("R-01", "R-02"), "R-01", "R-02");
    Issue selfLoop = cycles.stream()
        .filter(issue -> issue.path().contains("R-03"))
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少 R-03 自环，实际=" + result.issues()));
    assertClosedPath(selfLoop.path(), Set.of("R-03"), "R-03");
  }

  @Test
  void fn07SharedSubgraphWithoutCyclePasses() {
    Relation r1 = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation r2 = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation r3 = relation("R-03", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
    Relation r4 = relation("R-04", RelationKind.S, sourceRel("R-02"), targetProp("P-06"));
    Result result = check(plain(r1, r2, r3, r4),
        numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4));
    assertPassed(result);
    assertTrue(result.issues().stream().noneMatch(issue -> issue.check() == Check.FN_07));
  }

  // ---------- FN-08 J/I 规范化、M 方向与 F6 警告 ----------

  @Test
  void fn08ReversedJAndIMembersBlock() {
    Relation j = relation("R-01", RelationKind.J, memberProp("P-03", 1), memberProp("P-01", 2));
    Relation i = relation("R-02", RelationKind.I, memberProp("P-05", 1), memberProp("P-04", 2));
    Result result = check(plain(j, i), numbering(1, "R-01", 1, "R-02", 2));
    assertBlocked(result);
    issueFor(result, FN8, "R-01");
    issueFor(result, FN8, "R-02");
  }

  @Test
  void fn08AscendingJAndIPass() {
    Relation j = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation i = relation("R-02", RelationKind.I, memberProp("P-04", 1), memberProp("P-05", 2));
    Result result = check(plain(j, i), numbering(1, "R-01", 1, "R-02", 2));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn08ReversedMatchDirectionBlocks() {
    Relation m = relation("R-01", RelationKind.M, sourceProp("P-02"), targetProp("P-04"));
    Result result = check(plain(m), numbering(1, "R-01", 1));
    assertBlocked(result);
    issueFor(result, FN8, "R-01");
  }

  @Test
  void fn08LegalMatchNestingPasses() {
    Relation j = relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation m = relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02"));
    Relation s = relation("R-03", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
    Result result = check(plain(j, m, s), numbering(1, "R-01", 1, "R-02", 2, "R-03", 3));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn08SupportAndAttackKeepRoleOrder() {
    Relation s = relation("R-01", RelationKind.S, sourceProp("P-02"), targetProp("P-01"));
    Relation a = relation("R-02", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
    Result result = check(
        List.of(entry(s, "S(p2, p1)"), entry(a, "A(p3, p1)")),
        numbering(1, "R-01", 1, "R-02", 2));
    assertPassed(result);
    assertTrue(result.warnings().isEmpty());
  }

  @Test
  void fn08F6ConfirmationWarningsArePreservedSeparately() {
    Relation crossType = relation("R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
    Result cross = check(plain(crossType), numbering(1, "R-01", 1));
    assertPassed(cross);
    assertTrue(cross.issues().isEmpty());
    assertWarning(cross, Warning.CROSS_TYPE_ATTACK, "R-01");

    Relation unusual = relation("R-01", RelationKind.S, sourceProp("P-04"), targetProp("P-02"));
    Result unusualResult = check(plain(unusual), numbering(1, "R-01", 1));
    assertPassed(unusualResult);
    assertTrue(unusualResult.issues().isEmpty());
    assertWarning(unusualResult, Warning.UNUSUAL_SUPPORT, "R-01");
  }

  // ---------- 零关系、多错修正重试、重复检查与输入不变 ----------

  @Test
  void zeroRelationsPassStructureButRequireManualConfirmation() {
    Result result = RelationFinalizeCheck.check(
        SCOPE, CURRENT_SNAPSHOT, List.of(), new Numbering(1, Map.of()));
    assertTrue(result.passed());
    assertTrue(result.issues().isEmpty());
    assertTrue(result.warnings().isEmpty());
    assertTrue(result.manualConfirmationRequired(), "零关系仍须人工确认");
    Result single = check(
        plain(relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"))),
        numbering(1, "R-01", 1));
    assertPassed(single);
  }

  @Test
  void multipleIndependentProblemsAreReportedTogetherAndCorrectedRetryPasses() {
    Relation r1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation r2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-99"));
    Relation r3 = relation("R-03", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation r4 = relation("R-04", RelationKind.M, sourceProp("P-02"), targetProp("P-04"));
    String damaged = "J(p1, p3";
    List<Entry> wrongEntries = List.of(
        entry(r1, "S(p1, p2)"), entry(r2), entry(r3, damaged), entry(r4));
    Numbering wrongNumbering = numbering(1, "R-01", 1, "R-02", 2, "R-03", 4, "R-04", 4);
    List<Entry> entriesSnapshot = List.copyOf(wrongEntries);
    List<Proposition> propositionsSnapshot = List.copyOf(CURRENT_SNAPSHOT);
    Map<String, Integer> numbersSnapshot = new LinkedHashMap<>(wrongNumbering.byRelationId());

    Result first = check(wrongEntries, wrongNumbering);
    Result repeated = check(wrongEntries, wrongNumbering);
    assertEquals(first, repeated, "相同输入重复检查结果必须一致");
    assertBlocked(first);
    issueWithNumber(first, Check.FN_03, null, 3);
    issueWithNumber(first, Check.FN_03, "R-03", 4);
    issueWithNumber(first, Check.FN_03, "R-04", 4);
    issueForOperand(first, FN4_5, "R-02", targetProp("P-99"));
    Issue expressionIssue = issueForExpression(first, "R-03", damaged);
    assertEquals(Check.FN_06, expressionIssue.check());
    issueFor(first, FN8, "R-04");
    assertTrue(first.issues().stream().allMatch(issue ->
        issue.errorCode() == ErrorCode.VALIDATION_FAILED));

    assertEquals(entriesSnapshot, wrongEntries, "输入关系集不得被修改");
    assertEquals(propositionsSnapshot, CURRENT_SNAPSHOT, "输入命题快照不得被修改");
    assertEquals(numbersSnapshot, wrongNumbering.byRelationId(), "输入编号映射不得被修改");
    assertThrows(UnsupportedOperationException.class, () -> first.issues().clear());
    assertThrows(UnsupportedOperationException.class, () -> first.warnings().clear());

    Relation f1 = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation f2 = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
    Relation f3 = relation("R-03", RelationKind.J, memberProp("P-01", 1), memberProp("P-03", 2));
    Relation f4 = relation("R-04", RelationKind.M, sourceProp("P-04"), targetProp("P-02"));
    List<Entry> fixedEntries = List.of(
        entry(f1, "S(p1, p2)"),
        entry(f2, "S(p3, p2)"),
        entry(f3, "J(p1, p3)"),
        entry(f4, "M(p4, p2)"));
    Numbering fixedNumbering = numbering(1, "R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4);
    Result fixed = check(fixedEntries, fixedNumbering);
    assertPassed(fixed);
    assertTrue(fixed.warnings().isEmpty());
    assertEquals(fixed, check(fixedEntries, fixedNumbering), "修正后重复检查应一致");
  }

  @Test
  void duplicateFrozenIdCannotBeResolvedByListOrder() {
    Relation r = relation("S", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    for (Proposition duplicate : List.of(P01, new Proposition("P-01", SCOPE, "GF", 9))) {
      Result bad = check(List.of(P01, P02, duplicate), plain(r), numbering(1, "S", 1));
      assertBlocked(bad);
      issueForOperand(bad, FN4_5, "S", sourceProp("P-01"));
    }
  }

  @Test
  void mixedGroupChecksStoredOrderEvenWhenExpressionAgreesWithWrongOrder() {
    Relation a = relation("a", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
    Relation b = relation("b", RelationKind.M, sourceProp("P-03"), targetProp("P-06"));
    Numbering numbers = numbering(1, "b", 1, "a", 2, "j", 3);
    Relation good = relation("j", RelationKind.J,
        memberProp("P-04", 1), memberRel("a", 2), memberRel("b", 3));
    assertPassed(check(List.of(entry(b), entry(a),
        entry(good, "J(p4, M(p1, p2), M(p3, p6))")), numbers));
    Relation mixed = relation("j", RelationKind.J,
        memberRel("a", 1), memberProp("P-04", 2), memberRel("b", 3));
    issueFor(check(List.of(entry(b), entry(a),
        entry(mixed, "J(M(p1, p2), p4, M(p3, p6))")), numbers), FN8, "j");
    Relation reversed = relation("j", RelationKind.J,
        memberProp("P-04", 1), memberRel("b", 2), memberRel("a", 3));
    issueFor(check(plain(a, b, reversed), numbers), FN8, "j");
  }

  @Test
  void storedRolesAndOrdinalsWinOverContainerOrder() {
    Relation r = relation("s", RelationKind.S, targetProp("P-02"), sourceProp("P-01"));
    assertPassed(check(List.of(entry(r, "S(p1, p2)")), numbering(1, "s", 1)));
    for (String raw : List.of("S(p1, p2", "S(p1, p2))", "S(p1, p2) ", "S(p01, p2)")) {
      issueForExpression(check(List.of(entry(r, raw)), numbering(1, "s", 1)), "s", raw);
    }
  }

  @Test
  void independentDanglingOperandsAreBothLocated() {
    Relation r = relation("s", RelationKind.S, sourceRel("missing"), targetProp("absent"));
    Result result = check(plain(r), numbering(1, "s", 1));
    issueForOperand(result, Set.of(Check.FN_04), "s", sourceRel("missing"));
    issueForOperand(result, Set.of(Check.FN_05), "s", targetProp("absent"));
  }

  @Test
  void duplicateStructureWithDistinctStableIdsIsBlocked() {
    Relation a = relation("a", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    Relation b = relation("b", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
    issueFor(check(plain(a, b), numbering(1, "a", 1, "b", 2)), FN4_5, "b");
  }
}
