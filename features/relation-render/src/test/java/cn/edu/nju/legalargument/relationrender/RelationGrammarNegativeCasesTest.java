package cn.edu.nju.legalargument.relationrender;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.AssertionFailedError;

import static cn.edu.nju.legalargument.relationrender.RelationFixtures.context;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.copy;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.memberProp;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.memberRel;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.relation;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.sourceProp;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.sourceRel;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.targetProp;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.targetRel;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/** F6 关系文法负向契约（NC-R-01~10、NC-R-12）与对应合法对照。 */
class RelationGrammarNegativeCasesTest {

  private static final String CONFLICT_MUST_REPORT = "要求二选一或提供面向裁定者的例外理由";
  private static final String A_ATTACK_A_MUST_REPORT =
      "A 的目标仅命题或被攻击的 S；A→A 待专业方确认（D05）";

  @TestFactory
  Stream<DynamicTest> ncR01CycleDetection() {
    return Stream.of(
        caseTest("NC-R-01 互引关系环被拒绝并定位闭合引用路径", () -> {
          List<Relation> graph = List.of(
              relation("R-01", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2)),
              relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02")));
          List<Relation> before = List.copyOf(graph);
          Rejected rejected =
              assertRejected(RelationValidator.checkCycles(graph), ErrorCode.VALIDATION_FAILED);
          assertClosedCyclePath(rejected.path(), graph, "R-01", "R-02");
          assertEquals(before, graph, "输入关系图不得被修改");
        }),
        caseTest("NC-R-01 自引用关系环被拒绝并定位闭合引用路径", () -> {
          List<Relation> graph = List.of(
              relation("R-01", RelationKind.S, sourceRel("R-01"), targetProp("P-02")));
          List<Relation> before = List.copyOf(graph);
          Rejected rejected =
              assertRejected(RelationValidator.checkCycles(graph), ErrorCode.VALIDATION_FAILED);
          assertClosedCyclePath(rejected.path(), graph, "R-01");
          assertEquals(before, graph, "输入关系图不得被修改");
        }),
        caseTest("NC-R-01 合法对照 无环嵌套关系图通过", () -> {
          List<Relation> graph = List.of(
              relation("R-01", RelationKind.J, memberProp("P-03", 1), memberProp("P-04", 2)),
              relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-02")));
          List<Relation> before = List.copyOf(graph);
          assertAccepted(RelationValidator.checkCycles(graph));
          assertEquals(before, graph, "输入关系图不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR02MissingInnerRelation() {
    return Stream.of(
        caseTest("NC-R-02 引用不存在内层关系定位 SOURCE 操作数", () -> {
          Context context = context();
          Relation candidate = relation("R-02", RelationKind.S, sourceRel("R-99"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.SOURCE, OperandKind.RELATION, "R-99", 1);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-02 引用不存在内层关系定位 MEMBER 位置", () -> {
          Context context = context();
          Relation candidate = relation(
              "R-02", RelationKind.J, memberProp("P-01", 1), memberRel("R-99", 2));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.MEMBER, OperandKind.RELATION, "R-99", 2);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-02 合法对照 引用已存在内层 J 支持命题通过", () -> {
          Relation inner = relation(
              "R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2));
          Context context = context(inner);
          Relation candidate = relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR03EndpointOwnership() {
    return Stream.of(
        caseTest("NC-R-03 跨文书端点 P-21 被拒绝并定位 SOURCE 操作数", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-21"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.SOURCE, OperandKind.PROPOSITION, "P-21", 1);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-03 跨 pRev 端点 P-31 被拒绝并定位 TARGET 操作数", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-31"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.TARGET, OperandKind.PROPOSITION, "P-31", 2);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-03 悬空端点 P-99 被拒绝并定位 SOURCE 操作数", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-99"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.SOURCE, OperandKind.PROPOSITION, "P-99", 1);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-03 非命题 N-01 不得作端点并定位 SOURCE 操作数", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("N-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.SOURCE, OperandKind.PROPOSITION, "N-01", 1);
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-03 合法对照 同文同版 S 与 M 通过", () -> {
          Context sContext = context();
          Relation sCandidate =
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context sBefore = copy(sContext);
          Relation sCandidateBefore = copy(sCandidate);
          assertAccepted(RelationValidator.validateCreate(sContext, sCandidate));
          assertEquals(sBefore, sContext, "上下文不得被修改");
          assertEquals(sCandidateBefore, sCandidate, "候选关系不得被修改");

          Context mContext = context();
          Relation mCandidate =
              relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Context mBefore = copy(mContext);
          Relation mCandidateBefore = copy(mCandidate);
          assertAccepted(RelationValidator.validateCreate(mContext, mCandidate));
          assertEquals(mBefore, mContext, "上下文不得被修改");
          assertEquals(mCandidateBefore, mCandidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR04CombinationArity() {
    return Stream.of(
        caseTest("NC-R-04 J 仅一名成员被拒绝", () -> {
          Context context = context();
          Relation candidate = relation("R-01", RelationKind.J, memberProp("P-01", 1));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertEquals("R-01", rejected.relationId(), "应定位出错的候选关系：" + rejected);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-04 J 零成员被拒绝", () -> {
          Context context = context();
          Relation candidate = relation("R-01", RelationKind.J);
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertEquals("R-01", rejected.relationId(), "应定位出错的候选关系：" + rejected);
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-04 合法对照 两名互异成员的 J 通过", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR05DuplicateMembers() {
    return Stream.of(
        caseTest("NC-R-05 J 成员重复被拒绝并定位重复成员", () -> {
          Context context = context();
          Relation candidate = relation(
              "R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-01", 2));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertDuplicateMemberOperand(rejected.operand(), "P-01", 1, 2);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-05 I 成员重复被拒绝并定位重复成员", () -> {
          Context context = context();
          Relation candidate = relation(
              "R-01", RelationKind.I, memberProp("P-01", 1), memberProp("P-01", 2));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertDuplicateMemberOperand(rejected.operand(), "P-01", 1, 2);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-05 I 第三位置成员重复被拒绝", () -> {
          Context context = context();
          Relation candidate = relation(
              "R-01", RelationKind.I,
              memberProp("P-01", 1), memberProp("P-02", 2), memberProp("P-01", 3));
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertDuplicateMemberOperand(rejected.operand(), "P-01", 1, 3);
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-05 合法对照 J 与 I 互异成员通过", () -> {
          Context jContext = context();
          Relation jCandidate =
              relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2));
          Context jBefore = copy(jContext);
          assertAccepted(RelationValidator.validateCreate(jContext, jCandidate));
          assertEquals(jBefore, jContext, "上下文不得被修改");

          Context iContext = context();
          Relation iCandidate =
              relation("R-01", RelationKind.I, memberProp("P-01", 1), memberProp("P-02", 2));
          Context iBefore = copy(iContext);
          assertAccepted(RelationValidator.validateCreate(iContext, iCandidate));
          assertEquals(iBefore, iContext, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR06MatchDirection() {
    return Stream.of(
        caseTest("NC-R-06 M 一般到个别被拒绝并定位端点操作数", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-02"), targetProp("P-01"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperandIsOneOf(rejected.operand(), sourceProp("P-02"), targetProp("P-01"));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-06 M 一般到个别被拒绝 displayNo 较小的个别命题不作重排", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-06"), targetProp("P-05"));
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperandIsOneOf(rejected.operand(), sourceProp("P-06"), targetProp("P-05"));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-06 合法对照 个别到一般保持角色通过", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");

          Context displayNoContext = context();
          Relation displayNoCandidate =
              relation("R-01", RelationKind.M, sourceProp("P-04"), targetProp("P-02"));
          Context displayNoBefore = copy(displayNoContext);
          assertAccepted(RelationValidator.validateCreate(displayNoContext, displayNoCandidate));
          assertEquals(displayNoBefore, displayNoContext, "上下文不得被修改");

          Context subtypeContext = context();
          Relation subtypeCandidate =
              relation("R-01", RelationKind.M, sourceProp("P-05"), targetProp("P-06"));
          Context subtypeBefore = copy(subtypeContext);
          assertAccepted(RelationValidator.validateCreate(subtypeContext, subtypeCandidate));
          assertEquals(subtypeBefore, subtypeContext, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR07SupportTargetRelation() {
    return Stream.of(
        caseTest("NC-R-07 S 目标为已存在合法 J 被拒绝并定位 TARGET 操作数", () -> {
          Relation inner = relation(
              "R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2));
          Context context = context(inner);
          Relation candidate =
              relation("R-02", RelationKind.S, sourceProp("P-03"), targetRel("R-01"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.TARGET, OperandKind.RELATION, "R-01", 2);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-07 合法对照 S 来源为已有合法 J 通过", () -> {
          Relation inner = relation(
              "R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2));
          Context context = context(inner);
          Relation candidate =
              relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR08DuplicateSameDirectionSupport() {
    return Stream.of(
        caseTest("NC-R-08 同向同型 S 重复被拒绝并定位已有关系", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位已有关系：" + rejected);
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-08 合法对照 不同端点的 S 通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-02"));
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR09SupportAttackConflict() {
    return Stream.of(
        caseTest("NC-R-09 同端 S/A 冲突且无例外理由被拒绝", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位已有 S 关系：" + rejected);
          assertTrue(rejected.message().contains(CONFLICT_MUST_REPORT),
              "提示须包含契约要求：" + CONFLICT_MUST_REPORT + "；实际：" + rejected.message());
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09 同端 S/A 冲突且例外理由为空白被拒绝", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.A, "   ", sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位已有 S 关系：" + rejected);
          assertTrue(rejected.message().contains(CONFLICT_MUST_REPORT),
              "提示须包含契约要求：" + CONFLICT_MUST_REPORT + "；实际：" + rejected.message());
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-09 已有 A 时新增同端 S 且无理由被拒绝", () -> {
          Relation existing = relation(
              "R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位已有 A 关系：" + rejected);
          assertTrue(rejected.message().contains(CONFLICT_MUST_REPORT),
              "提示须包含契约要求：" + CONFLICT_MUST_REPORT + "；实际：" + rejected.message());
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-09 合法对照 无冲突 A 通过", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-09 合法对照 带非空例外理由的 A 通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate = relation(
              "R-02", RelationKind.A, "裁定者已确认保留例外理由",
              sourceProp("P-01"), targetProp("P-02"));
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR10AttackAttack() {
    return Stream.of(
        caseTest("NC-R-10 A 攻击已有合法 A 被拒绝并定位 TARGET 操作数", () -> {
          Relation existing = relation(
              "R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate =
              relation("R-02", RelationKind.A, sourceProp("P-03"), targetRel("R-01"));
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertOperand(rejected.operand(), Role.TARGET, OperandKind.RELATION, "R-01", 2);
          assertTrue(rejected.message().contains(A_ATTACK_A_MUST_REPORT),
              "提示须包含契约要求：" + A_ATTACK_A_MUST_REPORT + "；实际：" + rejected.message());
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-10 合法对照 A 攻击命题通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate =
              relation("R-02", RelationKind.A, sourceProp("P-03"), targetProp("P-02"));
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }),
        caseTest("NC-R-10 合法对照 A 攻击已有 S 通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          Context context = context(existing);
          Relation candidate =
              relation("R-02", RelationKind.A, sourceProp("P-03"), targetRel("R-01"));
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR12DeleteDependencies() {
    return Stream.of(
        caseTest("NC-R-12 删除被引用 M 报告直接依赖与传递依赖", () -> {
          Relation m = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Relation s = relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Relation a = relation("R-03", RelationKind.A, sourceProp("P-04"), targetRel("R-02"));
          Context context = context(m, s, a);
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateDelete(context, "R-01"), ErrorCode.VALIDATION_FAILED);
          assertEquals(Set.of("R-02"), rejected.direct(), "直接依赖应仅为 R-02：" + rejected);
          assertEquals(Set.of("R-03"), rejected.transitive(), "传递依赖应仅为 R-03：" + rejected);
          assertEquals(contextBefore, context, "拒绝删除后上下文不得被修改");
        }),
        caseTest("NC-R-12 合法对照 删除未被引用叶子关系通过", () -> {
          Relation m = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Relation s = relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Relation a = relation("R-03", RelationKind.A, sourceProp("P-04"), targetRel("R-02"));
          Context context = context(m, s, a);
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateDelete(context, "R-03"));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  private static DynamicTest caseTest(String displayName, Executable body) {
    return dynamicTest(displayName, () -> {
      try {
        body.execute();
      } catch (AssertionError failure) {
        throw new AssertionFailedError("[" + displayName + "] " + failure.getMessage(), failure);
      }
    });
  }

  private static Rejected assertRejected(Result result, ErrorCode expected) {
    assertNotNull(result, "校验入口必须返回结果");
    if (result instanceof Pending) {
      return fail("未实现：校验入口仍返回 Pending.INSTANCE，期望 Rejected(" + expected + ")");
    }
    Rejected rejected = assertInstanceOf(Rejected.class, result,
        "期望 Rejected(" + expected + ")，实际返回 " + result);
    assertEquals(expected, rejected.errorCode(), "错误码不符：" + rejected);
    assertNotNull(rejected.message(), "拒绝结果必须包含 message：" + rejected);
    assertFalse(rejected.message().isBlank(), "拒绝结果 message 不得为空白：" + rejected);
    return rejected;
  }

  private static void assertAccepted(Result result) {
    assertNotNull(result, "校验入口必须返回结果");
    if (result instanceof Pending) {
      fail("未实现：校验入口仍返回 Pending.INSTANCE，期望 Accepted");
    }
    assertInstanceOf(Accepted.class, result, "期望 Accepted，实际返回 " + result);
  }

  private static void assertOperand(
      Operand actual, Role role, OperandKind kind, String id, int ordinal) {
    assertNotNull(actual, "拒绝结果必须定位到具体操作数");
    assertEquals(new Operand(role, kind, id, ordinal), actual, "定位操作数不符");
  }

  private static void assertOperandIsOneOf(Operand actual, Operand... allowed) {
    assertNotNull(actual, "拒绝结果必须定位到具体操作数");
    List<Operand> allowedList = List.of(allowed);
    assertTrue(allowedList.contains(actual),
        "定位操作数应为 " + allowedList + " 之一，实际为 " + actual);
  }

  private static void assertDuplicateMemberOperand(
      Operand actual, String id, int... allowedOrdinals) {
    assertNotNull(actual, "重复成员必须定位到具体操作数");
    assertEquals(Role.MEMBER, actual.role(), "重复成员角色应为 MEMBER：" + actual);
    assertEquals(OperandKind.PROPOSITION, actual.kind(), "重复成员类型应为 PROPOSITION：" + actual);
    assertEquals(id, actual.id(), "重复成员稳定 ID 不符：" + actual);
    assertTrue(Arrays.stream(allowedOrdinals).anyMatch(o -> o == actual.ordinal()),
        "重复成员位置应为 " + Arrays.toString(allowedOrdinals) + " 之一，实际为 " + actual);
  }

  private static void assertClosedCyclePath(List<String> path, String... cycleIds) {
    assertNotNull(path, "环检测必须返回引用路径");
    assertFalse(path.isEmpty(), "引用路径不能为空");
    assertTrue(path.size() >= 2, "引用路径至少包含两次节点（自环须含两次同一 ID）：" + path);
    assertEquals(path.get(0), path.get(path.size() - 1), "引用路径须首尾闭合：" + path);
    assertEquals(Set.of(cycleIds), new HashSet<>(path), "引用路径应恰由环上关系组成：" + path);
    assertEquals(cycleIds.length + 1, path.size(),
        "闭合引用路径长度应为环节点数 + 1（自环为两次同一 ID）：" + path);
    if (cycleIds.length > 1) {
      for (int i = 0; i < path.size() - 1; i++) {
        assertNotEquals(path.get(i), path.get(i + 1), "环路径相邻节点不应相同：" + path);
      }
    }
  }

  private static void assertClosedCyclePath(List<String> path, List<Relation> graph, String... cycleIds) {
    assertClosedCyclePath(path, cycleIds);
    Set<String> referenceEdges = new HashSet<>();
    for (Relation relation : graph) {
      for (Operand operand : relation.operands()) {
        if (operand.kind() == OperandKind.RELATION) {
          referenceEdges.add(relation.id() + "->" + operand.id());
        }
      }
    }
    for (int i = 0; i < path.size() - 1; i++) {
      String from = path.get(i);
      String to = path.get(i + 1);
      assertTrue(referenceEdges.contains(from + "->" + to),
          "引用路径每步须沿真实引用边：" + from + " -> " + to + " 不存在；path=" + path);
    }
  }
}
