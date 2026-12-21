package cn.edu.nju.legalargument.relationrender;

import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Alert;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Check;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Entry;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Issue;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Numbering;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck.Result;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Accepted;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Context;
import cn.edu.nju.legalargument.relationrender.RelationValidator.ErrorCode;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Operand;
import cn.edu.nju.legalargument.relationrender.RelationValidator.OperandKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Proposition;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Relation;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Rejected;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Role;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Warning;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * 独立复现（issue #31 第 1 项 / PR #25 关联回归）：先建 S(p1,p3) 再建 I(p1,p2) 后，
 * 历史合法关系对旧成员 p1 的引用不得被定稿结构检查追溯施加 I 组最大显示号约束；
 * 新建/修订候选仍按 F6 拒绝旧成员引用，且历史结构校验不得放行缺命题、跨版、悬空、循环、
 * 损坏表达式、非法角色或错误模板。
 */
class RelationHistoricalIdentityRegressionTest {
  private static final Scope SCOPE = new Scope("d_hist_001", "P-10");
  private static final Scope OTHER_DOC_SCOPE = new Scope("d_hist_002", "P-10");
  private static final Scope OTHER_REV_SCOPE = new Scope("d_hist_001", "P-11");

  private static final Proposition P1 = new Proposition("P-01", SCOPE, "SF", 1);
  private static final Proposition P2 = new Proposition("P-02", SCOPE, "SF", 2);
  private static final Proposition P3 = new Proposition("P-03", SCOPE, "SM", 3);
  private static final Proposition P4 = new Proposition("P-04", SCOPE, "GM-L", 4);
  private static final Proposition P5 = new Proposition("P-05", SCOPE, "SM", 5);
  private static final Proposition OTHER_DOC = new Proposition("P-21", OTHER_DOC_SCOPE, "SF", 1);
  private static final Proposition OTHER_REV = new Proposition("P-31", OTHER_REV_SCOPE, "SF", 1);
  private static final Proposition NON_PROPOSITION = new Proposition("N-01", SCOPE, "JG", 6);
  private static final List<Proposition> SNAPSHOT =
      List.of(P1, P2, P3, P4, P5, OTHER_DOC, OTHER_REV, NON_PROPOSITION);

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

  private static Operand targetRel(String id) {
    return new Operand(Role.TARGET, OperandKind.RELATION, id, 2);
  }

  private static Operand memberRel(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.RELATION, id, ordinal);
  }

  private static Relation relation(String id, RelationKind kind, Operand... operands) {
    return new Relation(id, SCOPE, kind, List.of(operands), null);
  }

  private static Entry entry(Relation relation, String savedExpression) {
    return new Entry(relation, savedExpression);
  }

  private static Numbering numbering(Object... idNumberPairs) {
    Map<String, Integer> numbers = new LinkedHashMap<>();
    for (int i = 0; i < idNumberPairs.length; i += 2) {
      numbers.put((String) idNumberPairs[i], (Integer) idNumberPairs[i + 1]);
    }
    return new Numbering(1, numbers);
  }

  private static Result check(List<Entry> entries, Numbering numbering) {
    return RelationFinalizeCheck.check(SCOPE, SNAPSHOT, entries, numbering);
  }

  private static void assertBlocked(Result result) {
    assertFalse(result.passed(), "存在结构阻断项时不得判通过：issues=" + result.issues());
    assertFalse(result.issues().isEmpty(), "阻断结果必须给出可定位的问题");
    for (Issue issue : result.issues()) {
      assertEquals(ErrorCode.VALIDATION_FAILED, issue.errorCode(),
          "FN-03~08 统一映射 422 VALIDATION_FAILED：" + issue);
    }
  }

  private static Issue issueFor(Result result, Check check, String relationId) {
    return result.issues().stream()
        .filter(issue -> issue.check() == check)
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少预期问题 check=" + check + " relationId=" + relationId + "，实际=" + result.issues()));
  }

  private static Issue issueForExpression(Result result, String relationId, String savedExpression) {
    return result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_06)
        .filter(issue -> Objects.equals(issue.relationId(), relationId))
        .filter(issue -> savedExpression.equals(issue.savedExpression()))
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少 FN-06 原串定位 relationId=" + relationId + " savedExpression=["
                + savedExpression + "]，实际=" + result.issues()));
  }

  private static Context contextWithIdentity(Relation... extra) {
    Relation identity = relation("R-01", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    List<Relation> existing = new java.util.ArrayList<>();
    existing.add(identity);
    existing.addAll(List.of(extra));
    return new Context(SCOPE, SNAPSHOT, existing);
  }

  // ---------- 正向：先建 S(p1,p3) 再建 I(p1,p2)，定稿结构检查不得误拒旧成员 p1 ----------

  @Test
  void historicalSupportBeforeIdentityPassesInBothPersistedOrders() {
    Relation support = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation identity = relation(
        "R-02", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    Numbering numbers = numbering("R-01", 1, "R-02", 2);
    List<Entry> createdOrder = List.of(
        entry(support, "S(p1, p3)"), entry(identity, "I(p1, p2)"));
    Result created = check(createdOrder, numbers);
    assertTrue(created.passed(),
        "先建 S(p1,p3) 后建 I(p1,p2) 的合法历史关系不得因旧成员 p1 被定稿结构检查误拒："
            + created.issues());
    assertTrue(created.issues().isEmpty());
    assertTrue(created.warnings().isEmpty());
    assertFalse(created.manualConfirmationRequired());

    List<Entry> reversed = List.of(
        entry(identity, "I(p1, p2)"), entry(support, "S(p1, p3)"));
    Result reversedResult = check(reversed, numbers);
    assertEquals(created, reversedResult, "反序载入持久化列表结果应一致");
  }

  @Test
  void historicalTargetGroupMemberAndMatchReferencesAreTraceable() {
    Relation targetOld = relation("R-01", RelationKind.S, sourceProp("P-03"), targetProp("P-01"));
    Relation support = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation joint = relation("R-03", RelationKind.J, memberProp("P-01", 1), memberProp("P-04", 2));
    Relation match = relation("R-04", RelationKind.M, sourceProp("P-01"), targetProp("P-04"));
    Relation identity = relation(
        "R-05", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    Numbering numbers = numbering("R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4, "R-05", 5);
    List<Entry> entries = List.of(
        entry(targetOld, "S(p3, p1)"),
        entry(support, "S(p1, p3)"),
        entry(joint, "J(p1, p4)"),
        entry(match, "M(p1, p4)"),
        entry(identity, "I(p1, p2)"));
    Result result = check(entries, numbers);
    assertTrue(result.passed(),
        "I(p1,p2) 建立前对旧成员 p1 的 TARGET/MEMBER/SOURCE 历史引用均应可回溯："
            + result.issues());
    assertTrue(result.issues().isEmpty());
    assertTrue(result.warnings().isEmpty());

    List<Entry> reversed = List.of(
        entry(identity, "I(p1, p2)"),
        entry(match, "M(p1, p4)"),
        entry(joint, "J(p1, p4)"),
        entry(support, "S(p1, p3)"),
        entry(targetOld, "S(p3, p1)"));
    assertEquals(result, check(reversed, numbers), "反序载入持久化列表结果应一致");
  }

  @Test
  void historicalWarningsArePreservedWithoutBlocking() {
    Relation crossType = relation("R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-04"));
    Relation firstIdentity = relation(
        "R-02", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    Relation unusual = relation("R-03", RelationKind.S, sourceProp("P-03"), targetProp("P-04"));
    Relation secondIdentity = relation(
        "R-04", RelationKind.I, memberProp("P-03", 1), memberProp("P-05", 2));
    Numbering numbers = numbering("R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4);
    List<Entry> entries = List.of(
        entry(crossType, "A(p1, p4)"),
        entry(firstIdentity, "I(p1, p2)"),
        entry(unusual, "S(p3, p4)"),
        entry(secondIdentity, "I(p3, p5)"));
    Result result = check(entries, numbers);
    assertTrue(result.passed(), "历史旧成员引用不得阻断，既有告警仍应回显：" + result.issues());
    assertTrue(result.warnings().contains(new Alert(Warning.CROSS_TYPE_ATTACK, "R-01")),
        "应保留 CROSS_TYPE_ATTACK(R-01)，实际=" + result.warnings());
    assertTrue(result.warnings().contains(new Alert(Warning.UNUSUAL_SUPPORT, "R-03")),
        "应保留 UNUSUAL_SUPPORT(R-03)，实际=" + result.warnings());
    assertEquals(2, result.warnings().size());

    List<Entry> reversed = List.of(
        entry(secondIdentity, "I(p3, p5)"),
        entry(unusual, "S(p3, p4)"),
        entry(firstIdentity, "I(p1, p2)"),
        entry(crossType, "A(p1, p4)"));
    Result reversedResult = check(reversed, numbers);
    assertTrue(reversedResult.passed(), "反序载入时不得阻断：" + reversedResult.issues());
    assertTrue(reversedResult.issues().isEmpty());
    assertEquals(new java.util.HashSet<>(result.warnings()),
        new java.util.HashSet<>(reversedResult.warnings()),
        "反序载入时告警集合应一致");
  }

  // ---------- 反向：先有 I 后新建/修订候选引用旧成员仍按 F6 拒绝 ----------

  @Test
  void newCandidateAfterIdentityGroupStillRejectedByF6() {
    Context context = contextWithIdentity();
    List<Relation> rejectedCandidates = List.of(
        relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03")),
        relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-01")),
        relation("R-02", RelationKind.J, memberProp("P-01", 1), memberProp("P-04", 2)),
        relation("R-02", RelationKind.M, sourceProp("P-01"), targetProp("P-04")));
    for (Relation candidate : rejectedCandidates) {
      RelationValidator.Result verdict = RelationValidator.validateCreate(context, candidate);
      Rejected rejected = assertInstanceOf(Rejected.class, verdict,
          "I(p1,p2) 之后新建候选不得引用旧成员 p1：" + candidate);
      assertEquals(ErrorCode.INVALID_OPERAND, rejected.errorCode());
      assertTrue(rejected.message().contains("显示序号最大"),
          "应明确要求引用组内最大显示序号：" + rejected.message());
    }
    Rejected sourceReject = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context, rejectedCandidates.get(0)));
    assertEquals(sourceProp("P-01"), sourceReject.operand());
    Rejected targetReject = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context, rejectedCandidates.get(1)));
    assertEquals(targetProp("P-01"), targetReject.operand());
    Rejected memberReject = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context, rejectedCandidates.get(2)));
    assertEquals(memberProp("P-01", 1), memberReject.operand());
    Rejected matchReject = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context, rejectedCandidates.get(3)));
    assertEquals(sourceProp("P-01"), matchReject.operand());

    List<Relation> acceptedCandidates = List.of(
        relation("R-02", RelationKind.S, sourceProp("P-02"), targetProp("P-03")),
        relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02")),
        relation("R-02", RelationKind.J, memberProp("P-02", 1), memberProp("P-04", 2)),
        relation("R-02", RelationKind.M, sourceProp("P-02"), targetProp("P-04")));
    for (Relation candidate : acceptedCandidates) {
      assertInstanceOf(Accepted.class, RelationValidator.validateCreate(context, candidate),
          "改用组内最大显示序号 p2 应通过 F6：" + candidate);
    }
  }

  @Test
  void changingTargetUnderSameIdRechecksSourceAgainstCurrentIdentity() {
    Relation original = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    assertInstanceOf(Accepted.class,
        RelationValidator.validateCreate(new Context(SCOPE, SNAPSHOT, List.of()), original));

    // 模拟替换：从校验上下文移除原记录，保留后来新增的 I 组。
    Context remaining = contextWithIdentity();
    Relation edited = relation(original.id(), RelationKind.S, sourceProp("P-01"), targetProp("P-05"));
    Relation corrected = relation(original.id(), RelationKind.S, sourceProp("P-02"), targetProp("P-05"));
    Rejected error = assertInstanceOf(Rejected.class, RelationValidator.validateCreate(remaining, edited));
    assertEquals(sourceProp("P-01"), error.operand());
    assertInstanceOf(Accepted.class, RelationValidator.validateCreate(remaining, corrected));
  }

  @Test
  void normalizerUsesSameNewCandidateIdentityGate() {
    Context context = contextWithIdentity();
    Relation oldMember = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation maxMember = relation("R-02", RelationKind.S, sourceProp("P-02"), targetProp("P-03"));
    assertInstanceOf(RelationNormalizer.Rejected.class,
        RelationNormalizer.normalize(context, oldMember),
        "RelationNormalizer 复用的新增校验仍须拒绝旧成员");
    assertInstanceOf(RelationNormalizer.Normalized.class,
        RelationNormalizer.normalize(context, maxMember));
  }

  @Test
  void newCandidateF6KeepsOtherStructuralGuards() {
    Context context = contextWithIdentity();
    Rejected missing = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context,
            relation("R-02", RelationKind.S, sourceProp("P-02"), targetProp("P-99"))));
    assertEquals(ErrorCode.INVALID_OPERAND, missing.errorCode());

    Relation wrongRole = new Relation(
        "R-02", SCOPE, RelationKind.S,
        List.of(
            new Operand(Role.MEMBER, OperandKind.PROPOSITION, "P-02", 1),
            new Operand(Role.MEMBER, OperandKind.PROPOSITION, "P-03", 2)),
        null);
    Rejected roleReject = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(context, wrongRole));
    assertEquals(ErrorCode.INVALID_OPERAND, roleReject.errorCode());

    Relation attack = relation("R-00", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
    Context nestedContext = new Context(SCOPE, SNAPSHOT, List.of(attack));
    Rejected wrongTemplate = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(nestedContext,
            relation("R-02", RelationKind.S, sourceRel("R-00"), targetProp("P-03"))));
    assertEquals(ErrorCode.INVALID_OPERAND, wrongTemplate.errorCode());
    assertTrue(wrongTemplate.message().contains("嵌套模板"), wrongTemplate.message());

    Relation cyclicJoint = relation(
        "R-01", RelationKind.J, memberProp("P-01", 1), memberRel("R-02", 2));
    Relation cyclicMatch = relation(
        "R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-04"));
    Context cyclicContext = new Context(SCOPE, SNAPSHOT, List.of(cyclicJoint, cyclicMatch));
    Rejected cycle = assertInstanceOf(Rejected.class,
        RelationValidator.validateCreate(cyclicContext,
            relation("R-03", RelationKind.S, sourceProp("P-02"), targetProp("P-03"))));
    assertEquals(ErrorCode.VALIDATION_FAILED, cycle.errorCode());
    assertTrue(cycle.message().contains("循环"), cycle.message());
  }

  // ---------- 历史结构负向：不得误放行 ----------

  @Test
  void missingPropositionStillBlockedInHistoricalStructure() {
    Relation support = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation identity = relation(
        "R-02", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    Relation missing = relation("R-03", RelationKind.S, sourceProp("P-01"), targetProp("P-99"));
    Result result = check(
        List.of(entry(support, "S(p1, p3)"), entry(identity, "I(p1, p2)"), entry(missing, null)),
        numbering("R-01", 1, "R-02", 2, "R-03", 3));
    assertBlocked(result);
    assertEquals(targetProp("P-99"), issueFor(result, Check.FN_05, "R-03").operand());
    assertTrue(result.issues().stream().noneMatch(issue ->
        "R-01".equals(issue.relationId()) && issue.check() == Check.FN_04),
        "合法历史 S(p1,p3) 不应被报旧成员阻断：" + result.issues());
  }

  @Test
  void crossScopeAndNonPropositionEndpointsStillBlocked() {
    Relation crossRev = relation("R-01", RelationKind.S, sourceProp("P-31"), targetProp("P-03"));
    Relation crossDoc = relation("R-02", RelationKind.S, sourceProp("P-21"), targetProp("P-03"));
    Relation nonProposition = relation(
        "R-03", RelationKind.S, sourceProp("N-01"), targetProp("P-03"));
    Relation foreignOwned = new Relation(
        "R-04", OTHER_REV_SCOPE, RelationKind.S,
        List.of(sourceProp("P-01"), targetProp("P-03")), null);
    Result result = check(
        List.of(
            entry(crossRev, null), entry(crossDoc, null),
            entry(nonProposition, null), entry(foreignOwned, null)),
        numbering("R-01", 1, "R-02", 2, "R-03", 3, "R-04", 4));
    assertBlocked(result);
    assertEquals(sourceProp("P-31"), issueFor(result, Check.FN_05, "R-01").operand());
    assertEquals(sourceProp("P-21"), issueFor(result, Check.FN_05, "R-02").operand());
    assertEquals(sourceProp("N-01"), issueFor(result, Check.FN_05, "R-03").operand());
    issueFor(result, Check.FN_05, "R-04");
  }

  @Test
  void danglingChildRelationStillBlocked() {
    Relation dangling = relation(
        "R-01", RelationKind.S, sourceRel("R-99"), targetProp("P-03"));
    Result result = check(List.of(entry(dangling, null)), numbering("R-01", 1));
    assertBlocked(result);
    Issue issue = issueFor(result, Check.FN_04, "R-01");
    assertEquals(sourceRel("R-99"), issue.operand());
  }

  @Test
  void cycleStillBlockedWithClosedPath() {
    Relation cyclicJoint = relation(
        "R-01", RelationKind.J, memberProp("P-01", 1), memberRel("R-02", 2));
    Relation cyclicMatch = relation(
        "R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-04"));
    Result result = check(
        List.of(entry(cyclicJoint, null), entry(cyclicMatch, null)),
        numbering("R-01", 1, "R-02", 2));
    assertBlocked(result);
    Issue cycle = result.issues().stream()
        .filter(issue -> issue.check() == Check.FN_07)
        .findFirst()
        .orElseThrow(() -> new AssertionError("缺少 FN-07 环问题：" + result.issues()));
    assertTrue(cycle.path().size() >= 2, "环路径应闭合：" + cycle.path());
    assertEquals(cycle.path().getFirst(), cycle.path().getLast(), "环路径应首尾闭合：" + cycle.path());
    assertTrue(cycle.path().containsAll(List.of("R-01", "R-02")), "环路径应覆盖环上关系：" + cycle.path());
  }

  @Test
  void illegalRoleAndReversedMatchStillBlocked() {
    Operand wrongSourceOrdinal =
        new Operand(Role.TARGET, OperandKind.PROPOSITION, "P-01", 1);
    Operand wrongTargetOrdinal =
        new Operand(Role.SOURCE, OperandKind.PROPOSITION, "P-03", 2);
    Relation swappedRoles = new Relation(
        "R-01", SCOPE, RelationKind.S, List.of(wrongSourceOrdinal, wrongTargetOrdinal), null);
    Relation reversedMatch = relation(
        "R-02", RelationKind.M, sourceProp("P-04"), targetProp("P-01"));
    Result result = check(
        List.of(entry(swappedRoles, null), entry(reversedMatch, null)),
        numbering("R-01", 1, "R-02", 2));
    assertBlocked(result);
    assertEquals(wrongSourceOrdinal, issueFor(result, Check.FN_04, "R-01").operand());
    Issue matchIssue = issueFor(result, Check.FN_08, "R-02");
    assertEquals(sourceProp("P-04"), matchIssue.operand());
    assertTrue(matchIssue.message().contains("个别判断指向一般判断"), matchIssue.message());
  }

  @Test
  void wrongNestingTemplatesStillBlocked() {
    Relation attack = relation("R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
    Relation supportOverAttack = relation(
        "R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
    Relation attackOverAttack = relation(
        "R-03", RelationKind.A, sourceProp("P-03"), targetRel("R-01"));
    Result result = check(
        List.of(
            entry(attack, "A(p1, p2)"),
            entry(supportOverAttack, null),
            entry(attackOverAttack, null)),
        numbering("R-01", 1, "R-02", 2, "R-03", 3));
    assertBlocked(result);
    Issue supportIssue = issueFor(result, Check.FN_04, "R-02");
    assertEquals(sourceRel("R-01"), supportIssue.operand());
    assertTrue(supportIssue.message().contains("嵌套模板"), supportIssue.message());
    Issue attackIssue = issueFor(result, Check.FN_04, "R-03");
    assertEquals(targetRel("R-01"), attackIssue.operand());
    assertTrue(attackIssue.message().contains("A 的目标仅命题或被攻击的 S"),
        attackIssue.message());
  }

  @Test
  void corruptSavedExpressionsStillBlockedAndPreserved() {
    Relation support = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation identity = relation(
        "R-02", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
    String damagedSupport = "S(p1, p3";
    String reversedIdentity = "I(p2, p1)";
    Result result = check(
        List.of(entry(support, damagedSupport), entry(identity, reversedIdentity)),
        numbering("R-01", 1, "R-02", 2));
    assertBlocked(result);
    assertEquals(damagedSupport,
        issueForExpression(result, "R-01", damagedSupport).savedExpression());
    assertEquals(reversedIdentity,
        issueForExpression(result, "R-02", reversedIdentity).savedExpression());
  }
}
