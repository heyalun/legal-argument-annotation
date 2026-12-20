package cn.edu.nju.legalargument.relationrender;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.AssertionFailedError;

import static cn.edu.nju.legalargument.relationrender.RelationFixtures.OTHER_DOC_SCOPE;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.OTHER_REV_SCOPE;
import static cn.edu.nju.legalargument.relationrender.RelationFixtures.SCOPE;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * D02-C 独立回归：I 同一关系最大显示序号引用、CROSS_TYPE_ATTACK / UNUSUAL_SUPPORT 非阻断警告与
 * NC-R-11 嵌套深度边界（FR-F6-08/10、relation-grammar N-06/I、指南 §5.1.5(4)、设计 §4.4.1/§4.8.2）。
 */
class RelationGrammarD02CRegressionTest {

  private static final String M_SOURCE_MUST_BE_INDIVIDUAL = "M 的组合来源必须全为个别判断";

  // ---- 一、同一关系（I）组内最大显示序号引用 ----

  private static final Proposition PA = new Proposition("P-01", SCOPE, "SF", 1);
  private static final Proposition PB = new Proposition("P-02", SCOPE, "SF", 2);
  private static final Proposition PC = new Proposition("P-03", SCOPE, "SF", 3);
  private static final Proposition PD = new Proposition("P-04", SCOPE, "SF", 4);
  private static final Proposition PE = new Proposition("P-05", SCOPE, "SM", 5);
  private static final Proposition PG = new Proposition("P-06", SCOPE, "GM-L", 6);
  private static final List<Proposition> BASE = List.of(PA, PB, PC, PD, PE, PG);

  private static final Proposition RX10 = new Proposition("P-10", SCOPE, "SF", 5);
  private static final Proposition RX20 = new Proposition("P-20", SCOPE, "SF", 2);
  private static final Proposition RX30 = new Proposition("P-30", SCOPE, "SF", 3);
  private static final List<Proposition> REVERSED_IDS = List.of(RX10, RX20, RX30);

  // 稳定 ID 只在所属版本（pOrDraftRev）内唯一；跨文书/跨 pRev 复用相同 ID 用于探测缺失作用域过滤。
  private static final Proposition DOC_P01 = new Proposition("P-01", OTHER_DOC_SCOPE, "SF", 1);
  private static final Proposition DOC_P02 = new Proposition("P-02", OTHER_DOC_SCOPE, "SF", 5);
  private static final Proposition REV_P01 = new Proposition("P-01", OTHER_REV_SCOPE, "SF", 1);
  private static final Proposition REV_P02 = new Proposition("P-02", OTHER_REV_SCOPE, "SF", 5);
  private static final Proposition CROSS_DOC_P21 = new Proposition("P-21", OTHER_DOC_SCOPE, "SF", 1);

  private static Context baseContext(Relation... existing) {
    return new Context(SCOPE, BASE, List.of(existing));
  }

  private static Context reversedContext(Relation... existing) {
    return new Context(SCOPE, REVERSED_IDS, List.of(existing));
  }

  private static Relation identity(String id, String... memberIds) {
    Operand[] operands = new Operand[memberIds.length];
    for (int i = 0; i < memberIds.length; i++) {
      operands[i] = memberProp(memberIds[i], i + 1);
    }
    return relation(id, RelationKind.I, operands);
  }

  private static Relation scopedIdentity(String id, Scope scope, String... memberIds) {
    List<Operand> operands = new ArrayList<>();
    for (int i = 0; i < memberIds.length; i++) {
      operands.add(memberProp(memberIds[i], i + 1));
    }
    return new Relation(id, scope, RelationKind.I, operands, null);
  }

  @TestFactory
  Stream<DynamicTest> identityGroupSourceAndTargetPositions() {
    Relation existing = identity("R-01", "P-01", "P-02");
    return Stream.of(
        caseTest("D02-C I 来源位置引用旧成员 S(a,c) 不得静默放行", () -> {
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, sourceProp("P-01"),
              "I(P-01,P-02) 后新增关系应使用最大显示序号 P-02 而非 SOURCE 旧成员 P-01");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 目标位置引用旧成员 S(c,a) 不得静默放行", () -> {
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, targetProp("P-01"),
              "I(P-01,P-02) 后新增关系应使用最大显示序号 P-02 而非 TARGET 旧成员 P-01");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 合法对照 引用最大显示序号成员 S(b,c) 通过且无警告", () -> {
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-02"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertAcceptedWithWarnings(result, List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }));
  }

  @TestFactory
  Stream<DynamicTest> identityGroupMemberAndMatchSourcePositions() {
    Relation existing = identity("R-01", "P-01", "P-02");
    return Stream.of(
        caseTest("D02-C I 成员位置引用旧成员 J(a,c) 不得静默放行", () -> {
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-03", 2));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, memberProp("P-01", 1),
              "I(P-01,P-02) 后新增关系应使用最大显示序号 P-02 而非 MEMBER 旧成员 P-01");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 来源位置引用旧成员 M(a,一般) 不得静默放行", () -> {
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.M, sourceProp("P-01"), targetProp("P-06"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, sourceProp("P-01"),
              "I(P-01,P-02) 后新增关系应使用最大显示序号 P-02 而非 M 的 SOURCE 旧成员 P-01");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 合法对照 引用最大显示序号成员 J(b,c) 与 M(b,一般) 通过且无警告", () -> {
          Context jContext = baseContext(existing);
          Context jBefore = copy(jContext);
          Relation jCandidate = relation("R-02", RelationKind.J,
              memberProp("P-02", 1), memberProp("P-03", 2));
          Relation jCandidateBefore = copy(jCandidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(jContext, jCandidate), List.of());
          assertInputsUnchanged(jContext, jBefore, jCandidate, jCandidateBefore);

          Context mContext = baseContext(existing);
          Context mBefore = copy(mContext);
          Relation mCandidate = relation("R-02", RelationKind.M, sourceProp("P-02"), targetProp("P-06"));
          Relation mCandidateBefore = copy(mCandidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(mContext, mCandidate), List.of());
          assertInputsUnchanged(mContext, mBefore, mCandidate, mCandidateBefore);
        }));
  }

  @TestFactory
  Stream<DynamicTest> identityGroupThreeMembersAndDisjointGroups() {
    Relation threeMembers = identity("R-01", "P-01", "P-02", "P-03");
    Relation groupOne = identity("R-01", "P-01", "P-02");
    Relation groupTwo = identity("R-02", "P-03", "P-04");
    return Stream.of(
        caseTest("D02-C I 三成员组 引用非最大成员 S(b,d) 不得静默放行", () -> {
          Context context = baseContext(threeMembers);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-02"), targetProp("P-04"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, sourceProp("P-02"),
              "I(P-01,P-02,P-03) 组内最大显示序号为 P-03，P-01、P-02 均为旧成员");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 三成员组 合法对照 S(最大成员,无组命题) 通过且无警告", () -> {
          Context context = baseContext(threeMembers);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-04"));
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 两个互不相交组 各自只允许本组最大显示序号", () -> {
          Context context = baseContext(groupOne, groupTwo);
          Context contextBefore = copy(context);
          Relation invalid = relation("R-03", RelationKind.S, sourceProp("P-02"), targetProp("P-03"));
          Relation invalidBefore = copy(invalid);
          Result result = RelationValidator.validateCreate(context, invalid);
          assertIdentityOldMemberRejected(result, targetProp("P-03"),
              "I(P-03,P-04) 组内最大显示序号为 P-04，TARGET P-03 为旧成员");
          assertInputsUnchanged(context, contextBefore, invalid, invalidBefore);

          Context maxContext = baseContext(groupOne, groupTwo);
          Context maxBefore = copy(maxContext);
          Relation valid = relation("R-03", RelationKind.S, sourceProp("P-02"), targetProp("P-04"));
          Relation validBefore = copy(valid);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(maxContext, valid), List.of());
          assertInputsUnchanged(maxContext, maxBefore, valid, validBefore);
        }));
  }

  @TestFactory
  Stream<DynamicTest> identityGroupDisplayNoOppositeToIdAndContextOrder() {
    // 成员按 MEMBER 位次逆序输入；最大显示序号 P-10(5) 的 ID 字典序小于 P-20(2)。
    Relation reverseIdGroup = relation("R-01", RelationKind.I,
        memberProp("P-20", 1), memberProp("P-10", 2));
    return Stream.of(
        caseTest("D02-C I 显示序号与 ID 顺序相反 按显示序号最大者判定旧成员", () -> {
          Context context = reversedContext(reverseIdGroup);
          Context contextBefore = copy(context);
          Relation invalid = relation("R-02", RelationKind.S, sourceProp("P-20"), targetProp("P-30"));
          Relation invalidBefore = copy(invalid);
          Result result = RelationValidator.validateCreate(context, invalid);
          assertIdentityOldMemberRejected(result, sourceProp("P-20"),
              "I(P-10,P-20) 中显示序号最大者为 P-10(5)；P-20 显示序号为 2，是旧成员；不得按 ID 字典序取最大");
          assertInputsUnchanged(context, contextBefore, invalid, invalidBefore);

          Context maxContext = reversedContext(reverseIdGroup);
          Context maxBefore = copy(maxContext);
          Relation valid = relation("R-02", RelationKind.S, sourceProp("P-10"), targetProp("P-30"));
          Relation validBefore = copy(valid);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(maxContext, valid), List.of());
          assertInputsUnchanged(maxContext, maxBefore, valid, validBefore);
        }),
        caseTest("D02-C I 上下文命题排列变化不改变旧成员判定与定位", () -> {
          List<Proposition> shuffledProps = List.of(RX30, RX20, RX10);
          Context context = new Context(SCOPE, shuffledProps, List.of(reverseIdGroup));
          Context contextBefore = copy(context);
          Relation invalid = relation("R-02", RelationKind.S, sourceProp("P-20"), targetProp("P-30"));
          Relation invalidBefore = copy(invalid);
          Result result = RelationValidator.validateCreate(context, invalid);
          assertIdentityOldMemberRejected(result, sourceProp("P-20"),
              "上下文排列变化后仍按显示序号最大者 P-10 判定 P-20 为旧成员");
          assertInputsUnchanged(context, contextBefore, invalid, invalidBefore);

          Context maxContext = new Context(SCOPE, shuffledProps, List.of(reverseIdGroup));
          Context maxBefore = copy(maxContext);
          Relation valid = relation("R-02", RelationKind.S, sourceProp("P-10"), targetProp("P-30"));
          Relation validBefore = copy(valid);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(maxContext, valid), List.of());
          assertInputsUnchanged(maxContext, maxBefore, valid, validBefore);
        }));
  }

  @TestFactory
  Stream<DynamicTest> identityCreationAndGrandfatheredHistoricalReferences() {
    Relation historicalSupport = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    Relation identityGroup = identity("R-02", "P-01", "P-02");
    Relation historicalJoint = relation("R-01", RelationKind.J,
        memberProp("P-01", 1), memberProp("P-03", 2));
    return Stream.of(
        caseTest("D02-C 创建 I 自身 两名与三名成员均通过且无警告", () -> {
          Context twoContext = baseContext();
          Context twoBefore = copy(twoContext);
          Relation two = identity("R-01", "P-01", "P-02");
          Relation twoBeforeRel = copy(two);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(twoContext, two), List.of());
          assertInputsUnchanged(twoContext, twoBefore, two, twoBeforeRel);

          Context threeContext = baseContext();
          Context threeBefore = copy(threeContext);
          Relation three = identity("R-01", "P-01", "P-02", "P-03");
          Relation threeBeforeRel = copy(three);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(threeContext, three), List.of());
          assertInputsUnchanged(threeContext, threeBefore, three, threeBeforeRel);
        }),
        caseTest("D02-C 创建不含既有组旧成员的新 I 组通过且无警告", () -> {
          Relation existing = identity("R-01", "P-01", "P-02");
          Context context = baseContext(existing);
          Context contextBefore = copy(context);
          Relation candidate = identity("R-02", "P-03", "P-04");
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C 历史关系对旧成员的合法引用在新增外层 A 时不被误伤", () -> {
          for (List<Relation> existing : List.of(
              List.of(historicalSupport, identityGroup),
              List.of(identityGroup, historicalSupport))) {
            Context context = new Context(SCOPE, BASE, existing);
            Context contextBefore = copy(context);
            Relation candidate = relation("R-03", RelationKind.A,
                sourceProp("P-04"), targetRel("R-01"));
            Relation candidateBefore = copy(candidate);
            assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
            assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
          }
        }),
        caseTest("D02-C 递归检查历史内层关系时不误伤旧成员引用", () -> {
          Context context = baseContext(historicalJoint, identityGroup);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-03", RelationKind.S,
              sourceRel("R-01"), targetProp("P-04"));
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }));
  }

  @TestFactory
  Stream<DynamicTest> identityGroupScopeIsolation() {
    Relation otherDocIdentity = scopedIdentity("R-21", OTHER_DOC_SCOPE, "P-01", "P-02");
    Relation otherRevIdentity = scopedIdentity("R-31", OTHER_REV_SCOPE, "P-01", "P-02");
    Relation currentIdentity = identity("R-01", "P-01", "P-02");
    List<Proposition> crossDocProps = List.of(PA, PB, PC, DOC_P01, DOC_P02, CROSS_DOC_P21);
    List<Proposition> crossRevProps = List.of(PA, PB, PC, REV_P01, REV_P02);
    return Stream.of(
        caseTest("D02-C I 跨文书隔离 另一文书的 I 组不影响当前文书引用", () -> {
          Context context = new Context(SCOPE, crossDocProps, List.of(otherDocIdentity));
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 跨 pRev 隔离 旧版本的 I 组不影响当前 pRev 引用", () -> {
          Context context = new Context(SCOPE, crossRevProps, List.of(otherRevIdentity));
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 跨作用域隔离不削弱当前文书的 I 组约束", () -> {
          Context context = new Context(SCOPE, crossDocProps, List.of(otherDocIdentity, currentIdentity));
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          assertIdentityOldMemberRejected(result, sourceProp("P-01"),
              "当前 scope 的 I(P-01,P-02) 仍须生效，P-01 为旧成员");
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C I 跨作用域隔离不削弱跨文书端点拒绝", () -> {
          Context context = new Context(SCOPE, crossDocProps, List.of(otherDocIdentity));
          Context contextBefore = copy(context);
          Relation candidate = relation("R-02", RelationKind.S, sourceProp("P-21"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertEquals(sourceProp("P-21"), rejected.operand(), "应定位跨文书 SOURCE 操作数：" + rejected);
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }));
  }

  // ---- 二、CROSS_TYPE_ATTACK / UNUSUAL_SUPPORT 非阻断警告 ----

  private static final Proposition W_SF1 = new Proposition("P-01", SCOPE, "SF", 1);
  private static final Proposition W_GML2 = new Proposition("P-02", SCOPE, "GM-L", 2);
  private static final Proposition W_SF3 = new Proposition("P-03", SCOPE, "SF", 3);
  private static final Proposition W_SM4 = new Proposition("P-04", SCOPE, "SM", 4);
  private static final Proposition W_SM5 = new Proposition("P-05", SCOPE, "SM", 5);
  private static final Proposition W_GMI6 = new Proposition("P-06", SCOPE, "GM-I", 6);
  private static final Proposition W_GF7 = new Proposition("P-07", SCOPE, "GF", 7);
  private static final Proposition W_SMC8 = new Proposition("P-08", SCOPE, "SM-C", 8);
  private static final Proposition W_GMO9 = new Proposition("P-09", SCOPE, "GM-O", 9);
  private static final List<Proposition> WARN_PROPS = List.of(
      W_SF1, W_GML2, W_SF3, W_SM4, W_SM5, W_GMI6, W_GF7, W_SMC8, W_GMO9);

  private static Context warnContext(Relation... existing) {
    return new Context(SCOPE, WARN_PROPS, List.of(existing));
  }

  @TestFactory
  Stream<DynamicTest> crossTypeAttackWarnings() {
    Relation existingSupport = relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
    return Stream.of(
        caseTest("D02-C CROSS_TYPE_ATTACK A(SF,GM) 返回准确警告且非阻断结构通过", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-02")),
              List.of(Warning.CROSS_TYPE_ATTACK));
        }),
        caseTest("D02-C CROSS_TYPE_ATTACK A(SM,SF) 返回准确警告", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.A, sourceProp("P-04"), targetProp("P-01")),
              List.of(Warning.CROSS_TYPE_ATTACK));
        }),
        caseTest("D02-C CROSS_TYPE_ATTACK A(GM,GF) 返回准确警告", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.A, sourceProp("P-02"), targetProp("P-07")),
              List.of(Warning.CROSS_TYPE_ATTACK));
        }),
        caseTest("D02-C CROSS_TYPE_ATTACK 合法无警告对照 同类别 A 返回空警告", () -> {
          List<Relation> controls = List.of(
              relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-01")),
              relation("R-01", RelationKind.A, sourceProp("P-04"), targetProp("P-05")),
              relation("R-01", RelationKind.A, sourceProp("P-02"), targetProp("P-06")),
              relation("R-01", RelationKind.A, sourceProp("P-02"), targetProp("P-09")),
              relation("R-01", RelationKind.A, sourceProp("P-04"), targetProp("P-08")));
          for (Relation candidate : controls) {
            Context context = warnContext();
            Context contextBefore = copy(context);
            Relation candidateBefore = copy(candidate);
            assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
            assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
          }
        }),
        caseTest("D02-C CROSS_TYPE_ATTACK 合法无警告对照 A 攻击 S 不产生跨类警告", () -> {
          assertWarningResult(warnContext(existingSupport),
              relation("R-02", RelationKind.A, sourceProp("P-04"), targetRel("R-01")),
              List.of());
        }));
  }

  @TestFactory
  Stream<DynamicTest> unusualSupportWarnings() {
    Relation existingMatch = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
    return Stream.of(
        caseTest("D02-C UNUSUAL_SUPPORT S(SM,GM-L) 返回准确警告且非阻断结构通过", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.S, sourceProp("P-04"), targetProp("P-02")),
              List.of(Warning.UNUSUAL_SUPPORT));
        }),
        caseTest("D02-C UNUSUAL_SUPPORT S(SM,GM-I) 返回准确警告", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.S, sourceProp("P-05"), targetProp("P-06")),
              List.of(Warning.UNUSUAL_SUPPORT));
        }),
        caseTest("D02-C UNUSUAL_SUPPORT S(SM,GF) 返回准确警告", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.S, sourceProp("P-04"), targetProp("P-07")),
              List.of(Warning.UNUSUAL_SUPPORT));
        }),
        caseTest("D02-C UNUSUAL_SUPPORT S(SM-C,GF) 与 S(SM-C,GM-L) 按个别规范识别并警告", () -> {
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.S, sourceProp("P-08"), targetProp("P-07")),
              List.of(Warning.UNUSUAL_SUPPORT));
          assertWarningResult(warnContext(),
              relation("R-01", RelationKind.S, sourceProp("P-08"), targetProp("P-02")),
              List.of(Warning.UNUSUAL_SUPPORT));
        }),
        caseTest("D02-C UNUSUAL_SUPPORT 合法无警告对照 非「个别规范→一般」返回空警告", () -> {
          List<Relation> controls = List.of(
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02")),
              relation("R-01", RelationKind.S, sourceProp("P-04"), targetProp("P-03")),
              relation("R-01", RelationKind.S, sourceProp("P-04"), targetProp("P-05")),
              relation("R-01", RelationKind.S, sourceProp("P-02"), targetProp("P-06")),
              relation("R-01", RelationKind.S, sourceProp("P-07"), targetProp("P-02")));
          for (Relation candidate : controls) {
            Context context = warnContext();
            Context contextBefore = copy(context);
            Relation candidateBefore = copy(candidate);
            assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
            assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
          }
        }),
        caseTest("D02-C UNUSUAL_SUPPORT 合法无警告对照 S 来源为匹配关系 M 不产生该警告", () -> {
          assertWarningResult(warnContext(existingMatch),
              relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03")),
              List.of());
        }));
  }

  @TestFactory
  Stream<DynamicTest> warningCollectionsImmutabilityAndConfirmationBoundary() {
    Relation candidate = relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-02"));
    return Stream.of(
        caseTest("D02-C 警告结果防御性复制且返回集合不可变", () -> {
          Context context = warnContext();
          Context contextBefore = copy(context);
          Relation candidateBefore = copy(candidate);
          Result result = RelationValidator.validateCreate(context, candidate);
          Accepted accepted = assertAcceptedWithWarnings(result, List.of(Warning.CROSS_TYPE_ATTACK));
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
          assertThrows(UnsupportedOperationException.class, () -> accepted.warnings().clear(),
              "Accepted.warnings() 必须不可修改");
          assertThrows(UnsupportedOperationException.class,
              () -> accepted.warnings().add(Warning.UNUSUAL_SUPPORT),
              "Accepted.warnings() 必须不可追加");

          List<Warning> mutable = new ArrayList<>();
          mutable.add(Warning.CROSS_TYPE_ATTACK);
          Accepted fromMutable = new Accepted(mutable);
          mutable.clear();
          assertEquals(List.of(Warning.CROSS_TYPE_ATTACK), fromMutable.warnings(),
              "Accepted 必须复制传入的警告集合，避免外部修改影响结果");
          assertThrows(UnsupportedOperationException.class, () -> fromMutable.warnings().clear());
          assertThrows(UnsupportedOperationException.class, () -> new Accepted().warnings().add(Warning.CROSS_TYPE_ATTACK));
        }),
        caseTest("D02-C 警告仅表示结构通过与待人工确认 不等于用户已确认", () -> {
          // 领域校验只返回非阻断 warnings（契约 requiresConfirm=true）；确认理由与草稿落库不在领域层。
          Context context = warnContext();
          Result result = RelationValidator.validateCreate(context, candidate);
          assertNotNull(result, "校验入口必须返回结果");
          if (result instanceof Pending) {
            fail("未实现：校验入口仍返回 Pending.INSTANCE");
          }
          Accepted accepted = assertInstanceOf(Accepted.class, result,
              "跨类反对结构合法应返回 Accepted（附警告），而非拒绝：" + result);
          assertFalse(accepted.warnings().isEmpty(), "需人工确认的警告不得被静默清空：" + accepted);
          assertEquals(List.of(Warning.CROSS_TYPE_ATTACK), accepted.warnings(),
              "警告内容须准确，不得因结构通过而省略：" + accepted);
        }));
  }

  // ---- 三、NC-R-11 嵌套深度边界（N-06 / FR-F6-10） ----

  /**
   * 五层合法链（自内向外）：
   * R-01 J(P-01,P-02) 个别命题组合（第 1 层）；
   * R-02 M(R-01,P-06) 组合内嵌于匹配（第 2 层）；
   * R-03 J(R-02,P-03) 匹配内嵌于组合（第 3 层）；
   * R-04 S(R-03,P-04) 组合内嵌于支持（第 4 层）；
   * R-05 A(P-05,R-04) 支持内嵌于反对（第 5 层）。
   */
  private static Relation[] depthFiveChain() {
    return new Relation[] {
        relation("R-01", RelationKind.J, memberProp("P-01", 1), memberProp("P-02", 2)),
        relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-06")),
        relation("R-03", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2)),
        relation("R-04", RelationKind.S, sourceRel("R-03"), targetProp("P-04")),
        relation("R-05", RelationKind.A, sourceProp("P-05"), targetRel("R-04"))
    };
  }

  @TestFactory
  Stream<DynamicTest> nestingDepthBoundary() {
    return Stream.of(
        caseTest("D02-C NC-R-11 最长合法 5 层链逐层创建均通过且不产生 NESTING_TOO_DEEP", () -> {
          List<Relation> existing = new ArrayList<>();
          for (Relation step : depthFiveChain()) {
            Context context = new Context(SCOPE, BASE, List.copyOf(existing));
            Context contextBefore = copy(context);
            Relation candidateBefore = copy(step);
            assertAcceptedWithWarnings(RelationValidator.validateCreate(context, step), List.of());
            assertInputsUnchanged(context, contextBefore, step, candidateBefore);
            existing.add(step);
          }
          assertEquals(5, existing.size(), "五层链应恰有 5 条关系");
          assertEquals(RelationKind.A, existing.get(4).kind(), "最外层应为 A（第 5 层）");
        }),
        caseTest("D02-C NC-R-11 五层链上下文既有关系逆序排列仍通过且无警告", () -> {
          Relation[] chain = depthFiveChain();
          List<Relation> reversed = List.of(chain[3], chain[2], chain[1], chain[0]);
          Context context = new Context(SCOPE, BASE, reversed);
          Context contextBefore = copy(context);
          Relation candidate = chain[4];
          Relation candidateBefore = copy(candidate);
          assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), List.of());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C NC-R-11 M 的 J 来源含关系成员时拒绝 不得放宽模板凑 6 层", () -> {
          // 0 层试探：R-01=M(J(P-01,P-02),P-06) 合法；R-02=J(R-01,P-03) 合法；
          // 若再 M(R-02,P-06) 即形成 J 来源含关系 M 的非法扩展，必须 422 INVALID_OPERAND 拒绝，不得警告放行。
          Relation match = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-06"));
          Relation jointOverMatch = relation("R-02", RelationKind.J,
              memberRel("R-01", 1), memberProp("P-03", 2));
          Context context = baseContext(match, jointOverMatch);
          Context contextBefore = copy(context);
          Relation candidate = relation("R-03", RelationKind.M,
              sourceRel("R-02"), targetProp("P-06"));
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.INVALID_OPERAND);
          assertEquals(sourceRel("R-02"), rejected.operand(),
              "应定位非法 SOURCE 操作数 R-02：" + rejected);
          assertNotNull(rejected.message(), "拒绝结果必须包含 message：" + rejected);
          assertTrue(rejected.message().contains(M_SOURCE_MUST_BE_INDIVIDUAL),
              "提示须说明 " + M_SOURCE_MUST_BE_INDIVIDUAL + "；实际：" + rejected.message());
          assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
        }),
        caseTest("D02-C NC-R-11 契约告警码 NESTING_TOO_DEEP 存在且可承载于非阻断 Accepted", () -> {
          // 合法图最长 5 层（A→S→J→M→J），6 层合法嵌套在 v1 模板下不可达；
          // 本用例只做告警码与承载集合的算法/契约层验证，不伪造合法 6 层图。
          Set<String> names = Arrays.stream(Warning.class.getEnumConstants())
              .map(Enum::name).collect(Collectors.toSet());
          assertTrue(names.containsAll(Set.of("CROSS_TYPE_ATTACK", "UNUSUAL_SUPPORT", "NESTING_TOO_DEEP")),
              "relation-grammar warnings 三条警告码须全部映射到 Warning 枚举；实际：" + names);
          Warning tooDeep;
          try {
            tooDeep = Enum.valueOf(Warning.class, "NESTING_TOO_DEEP");
          } catch (IllegalArgumentException missing) {
            fail("Warning 枚举缺少契约告警码 NESTING_TOO_DEEP（N-06/FR-F6-10，非阻断，提示「层级过深，建议拆分」）");
            return;
          }
          Accepted accepted = new Accepted(List.of(tooDeep));
          assertEquals(List.of(tooDeep), accepted.warnings(), "NESTING_TOO_DEEP 应可作为非阻断警告随 Accepted 返回");
          assertThrows(UnsupportedOperationException.class, () -> accepted.warnings().clear(),
              "Accepted.warnings() 必须不可修改");
        }));
  }

  // ---- 公共断言与夹具 ----

  private static DynamicTest caseTest(String displayName, Executable body) {
    return dynamicTest(displayName, () -> {
      try {
        body.execute();
      } catch (AssertionError failure) {
        throw new AssertionFailedError("[" + displayName + "] " + failure.getMessage(), failure);
      }
    });
  }

  private static Accepted assertAcceptedWithWarnings(Result result, List<Warning> expected) {
    assertNotNull(result, "校验入口必须返回结果");
    if (result instanceof Pending) {
      fail("未实现：校验入口仍返回 Pending.INSTANCE，期望 Accepted");
    }
    Accepted accepted = assertInstanceOf(Accepted.class, result,
        "期望 Accepted(warnings=" + expected + ")，实际返回 " + result);
    assertEquals(expected, accepted.warnings(), "警告内容须与契约准确一致：" + accepted);
    return accepted;
  }

  private static Rejected assertRejected(Result result, ErrorCode expected) {
    assertNotNull(result, "校验入口必须返回结果");
    if (result instanceof Pending) {
      fail("未实现：校验入口仍返回 Pending.INSTANCE，期望 Rejected(" + expected + ")");
    }
    Rejected rejected = assertInstanceOf(Rejected.class, result,
        "期望 Rejected(" + expected + ")，实际返回 " + result);
    assertEquals(expected, rejected.errorCode(), "错误码不符：" + rejected);
    assertNotNull(rejected.message(), "拒绝结果必须包含 message：" + rejected);
    assertFalse(rejected.message().isBlank(), "拒绝结果 message 不得为空白：" + rejected);
    assertThrows(UnsupportedOperationException.class, () -> rejected.path().clear(),
        "Rejected.path() 必须不可修改");
    assertThrows(UnsupportedOperationException.class, () -> rejected.direct().clear(),
        "Rejected.direct() 必须不可修改");
    assertThrows(UnsupportedOperationException.class, () -> rejected.transitive().clear(),
        "Rejected.transitive() 必须不可修改");
    return rejected;
  }

  private static void assertWarningResult(Context context, Relation candidate, List<Warning> expected) {
    Context contextBefore = copy(context);
    Relation candidateBefore = copy(candidate);
    Accepted accepted = assertAcceptedWithWarnings(RelationValidator.validateCreate(context, candidate), expected);
    assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
    assertThrows(UnsupportedOperationException.class, () -> accepted.warnings().clear(),
        "Accepted.warnings() 必须不可修改");
  }

  /** 本批采用 INVALID_OPERAND 拒绝新增关系直接引用旧成员，其他警告不能替代拒绝。 */
  private static void assertIdentityOldMemberRejected(
      Result result, Operand offending, String ruleHint) {
    Rejected rejected = assertInstanceOf(Rejected.class, result, ruleHint);
    assertEquals(ErrorCode.INVALID_OPERAND, rejected.errorCode(), ruleHint);
    assertNotNull(rejected.message(), "拒绝结果必须包含 message：" + rejected);
    assertFalse(rejected.message().isBlank(), "拒绝结果 message 不得为空白：" + rejected);
    assertEquals(offending, rejected.operand(),
        "拒绝须定位到引用 I 组旧成员的操作数：" + offending + "；实际：" + rejected);
    assertThrows(UnsupportedOperationException.class, () -> rejected.path().clear());
    assertThrows(UnsupportedOperationException.class, () -> rejected.direct().clear());
    assertThrows(UnsupportedOperationException.class, () -> rejected.transitive().clear());
  }

  private static void assertInputsUnchanged(
      Context context, Context contextBefore, Relation candidate, Relation candidateBefore) {
    assertEquals(contextBefore, context, "上下文不得被修改");
    assertEquals(candidateBefore, candidate, "候选关系不得被修改");
    assertThrows(UnsupportedOperationException.class, () -> context.propositions().clear(),
        "Context.propositions() 必须不可修改");
    assertThrows(UnsupportedOperationException.class, () -> context.existing().clear(),
        "Context.existing() 必须不可修改");
    assertThrows(UnsupportedOperationException.class, () -> candidate.operands().clear(),
        "Relation.operands() 必须不可修改");
  }
}
