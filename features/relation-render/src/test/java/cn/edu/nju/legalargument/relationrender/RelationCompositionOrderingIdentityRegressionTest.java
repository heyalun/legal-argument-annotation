package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationNormalizer.Normalized;
import cn.edu.nju.legalargument.relationrender.RelationValidator.ErrorCode;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Role;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import java.util.List;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * D03-B1.1 独立回归：F6 组合成员顺序、结构判重与展示排序边界。
 *
 * <p>依据：指南 v1.2 §5.1.2(4)、§5.1.3、§5.2 表 7、§5.3.1–5.3.6；设计 V5.0 §4.4.1、§4.7.1、§4.8.1、
 * §10.2 附注；relation-grammar.json 的 normalization（J/I 按显示序号升序、S/A/M 保留角色与方向、递归
 * 结构指纹不含个人 R 编号、提交顺序与节点位置）；P-03；proposition/difference-rules.json 的 Q-02。
 *
 * <p>区分三件事：
 * 1）展示顺序：表达式由规范化结构生成；纯命题 J/I 按显示序号升序，S/A/M 保留方向。无正式排序依据的
 *    三类——J/I 混排（命题与关系成员）、J/I 纯关系组、命题显示号并列——当前沿用 ordinal 作展示回退，
 *    本测试固定该临时行为与限制，不将其固化为对外契约，也不改持久化字段。
 * 2）关系同一性：仅由关系种类与递归规范化结构决定；个人 R 编号、操作数提交顺序、列表数组顺序与展示
 *    表达式均不参与判重；重复时须定位已有关系。
 * 3）原始引用：规范化结果与拒绝结果均保留稳定 ID/角色/作用域，历史关系（含未排序内层）不得被改写。
 *
 * <p>同文同版夹具：P-01=SF 显示 1、P-02=GM-L 显示 2、P-03=SF 显示 3；R-01=M(P-01, P-02)。
 */
class RelationCompositionOrderingIdentityRegressionTest {

  private static final Scope SCOPE = RelationFixtures.SCOPE;

  // 显示号 1（一般）小于显示号 4（个别），验证 M 不按显示号重排。
  private static final Proposition M_GENERAL = new Proposition("P-08", SCOPE, "GM-U", 1);
  private static final Proposition M_INDIVIDUAL = new Proposition("P-09", SCOPE, "SM", 4);
  private static final List<Proposition> M_PROPS = List.of(M_GENERAL, M_INDIVIDUAL);

  // 显示号并列夹具（T-01 与 T-02 同为 1）。
  private static final Proposition T01 = new Proposition("T-01", SCOPE, "SF", 1);
  private static final Proposition T02 = new Proposition("T-02", SCOPE, "SF", 1);
  private static final Proposition T03 = new Proposition("T-03", SCOPE, "SF", 2);
  private static final List<Proposition> TIE_PROPS = List.of(T01, T02, T03);

  // 稳定 ID 字典序与显示序号相反。
  private static final Proposition INV10 = new Proposition("P-10", SCOPE, "SF", 5);
  private static final Proposition INV20 = new Proposition("P-20", SCOPE, "SF", 2);
  private static final Proposition INV30 = new Proposition("P-30", SCOPE, "SF", 3);
  private static final List<Proposition> INV_PROPS = List.of(INV10, INV20, INV30);

  private static Context customContext(List<Proposition> props, Relation... existing) {
    return new Context(SCOPE, props, List.of(existing));
  }

  private static Relation match(String id, String sourcePropId, String targetPropId) {
    return relation(id, RelationKind.M, sourceProp(sourcePropId), targetProp(targetPropId));
  }

  // ---- 一、混排 J：P3 与已有 R1=M(P1,P2)，交换 MEMBER ordinal ----

  @TestFactory
  Stream<DynamicTest> mixedJointMemberOrder() {
    return Stream.of(
        caseTest("D03-B1.1-01 混排J 位次P3@1+R1@2 当前展示 J(p3, M(p1, p2)) 且保留稳定引用", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Context context = context(r1);
          Relation candidate =
              relation("R-02", RelationKind.J, memberProp("P-03", 1), memberRel("R-01", 2));
          Normalized normalized = normalizeOk(context, candidate);
          assertEquals("J(p3, M(p1, p2))", normalized.expression(),
              "混排无正式排序依据，当前按 ordinal 回退展示");
          assertOperands(normalized.relation(),
              memberProp("P-03", 1), memberRel("R-01", 2));
          assertEquals(2, normalized.depth());
          assertEquals(List.of(), normalized.warnings());
          assertEquals(List.of(sourceProp("P-01"), targetProp("P-02")), r1.operands(),
              "历史内层 M 引用不得改写");
        }),
        caseTest("D03-B1.1-02 混排J 位次R1@1+P3@2 当前展示 J(M(p1, p2), p3) 且保留稳定引用", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation candidate =
              relation("R-03", RelationKind.J, memberRel("R-01", 1), memberProp("P-03", 2));
          Normalized normalized = normalizeOk(context(r1), candidate);
          assertEquals("J(M(p1, p2), p3)", normalized.expression(),
              "交换 ordinal 后当前展示随 ordinal 变化，属于临时展示回退");
          assertOperands(normalized.relation(),
              memberRel("R-01", 1), memberProp("P-03", 2));
          assertEquals(2, normalized.depth());
        }),
        caseTest("D03-B1.1-03 混排J 先存P3@1+R1@2 再新增R1@1+P3@2 按结构拒绝重复并定位已有J", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation existing = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberProp("P-03", 2));
          assertDuplicate(context(r1, existing), candidate, "R-02");
        }),
        caseTest("D03-B1.1-04 混排J 反向先存R1@1+P3@2 再新增P3@1+R1@2 同样按结构定位已有J", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation existing = relation("R-02", RelationKind.J,
              memberRel("R-01", 1), memberProp("P-03", 2));
          Relation candidate = relation("R-03", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          assertDuplicate(context(r1, existing), candidate, "R-02");
        }),
        caseTest("D03-B1.1-05 混排J 只打乱输入数组而保留ordinal 规范化结构与表达式一致", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation first = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation shuffled = relation("R-02", RelationKind.J,
              memberRel("R-01", 2), memberProp("P-03", 1));
          Normalized a = normalizeOk(context(r1), first);
          Normalized b = normalizeOk(context(r1), shuffled);
          assertEquals(a, b, "输入数组顺序不得影响规范化结果");
          assertEquals("J(p3, M(p1, p2))", a.expression());
          assertOperands(a.relation(), memberProp("P-03", 1), memberRel("R-01", 2));
        }),
        caseTest("D03-B1.1-06 混排J 嵌套与共享子图 内层J按显示号展开但历史引用不改写", () -> {
          Relation innerJ = relation("R-00", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation innerM = relation("R-01", RelationKind.M,
              sourceRel("R-00"), targetProp("P-02"));
          Relation innerS = relation("R-02", RelationKind.S,
              sourceRel("R-00"), targetProp("P-04"));
          Context context = context(innerJ, innerM, innerS);

          Normalized mixed = normalizeOk(context, relation("R-03", RelationKind.J,
              memberProp("P-05", 1), memberRel("R-01", 2)));
          assertEquals("J(p5, M(J(p1, p3), p2))", mixed.expression());
          assertEquals(3, mixed.depth());
          assertOperands(mixed.relation(), memberProp("P-05", 1), memberRel("R-01", 2));

          Normalized shared = normalizeOk(context, relation("R-04", RelationKind.A,
              sourceProp("P-05"), targetRel("R-02")));
          assertEquals("A(p5, S(J(p1, p3), p4))", shared.expression(),
              "共享同一内层 J 的两条外层均须递归展开显示号排序");
          assertEquals(3, shared.depth());
          assertOperands(shared.relation(), sourceProp("P-05"), targetRel("R-02"));

          assertEquals(List.of(memberProp("P-03", 1), memberProp("P-01", 2)),
              innerJ.operands(), "历史未排序内层 J 的原始引用不得改写");
        }));
  }

  // ---- 二、J(M1,M2) 纯关系组 ----

  @TestFactory
  Stream<DynamicTest> pureRelationJointMembers() {
    return Stream.of(
        caseTest("D03-B1.1-07 J(M1,M2) 位次M1@1+M2@2 当前展示 J(M(p1, p2), M(p3, p2))", () -> {
          Relation m1 = match("R-01", "P-01", "P-02");
          Relation m2 = match("R-02", "P-03", "P-02");
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Normalized normalized = normalizeOk(context(m1, m2), candidate);
          assertEquals("J(M(p1, p2), M(p3, p2))", normalized.expression());
          assertEquals(2, normalized.depth());
          assertOperands(normalized.relation(),
              memberRel("R-01", 1), memberRel("R-02", 2));
        }),
        caseTest("D03-B1.1-08 J(M1,M2) 交换ordinal后展示随ordinal变化 但同结构被拒绝并定位已有J", () -> {
          Relation m1 = match("R-01", "P-01", "P-02");
          Relation m2 = match("R-02", "P-03", "P-02");
          Relation existing = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Relation swapped = relation("R-04", RelationKind.J,
              memberRel("R-02", 1), memberRel("R-01", 2));
          Normalized display = normalizeOk(context(m1, m2), swapped);
          assertEquals("J(M(p3, p2), M(p1, p2))", display.expression(),
              "纯关系组无显示号依据，当前按 ordinal 回退展示");
          assertDuplicate(context(m1, m2, existing), swapped, "R-03");
        }),
        caseTest("D03-B1.1-09 J(M1,M2) 反向先存交换顺序 再新增原顺序同样定位已有J", () -> {
          Relation m1 = match("R-01", "P-01", "P-02");
          Relation m2 = match("R-02", "P-03", "P-02");
          Relation existing = relation("R-03", RelationKind.J,
              memberRel("R-02", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-04", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          assertDuplicate(context(m1, m2, existing), candidate, "R-03");
        }),
        caseTest("D03-B1.1-10 J(M1,M2) 只打乱输入数组而保留ordinal 规范化结果一致", () -> {
          Relation m1 = match("R-01", "P-01", "P-02");
          Relation m2 = match("R-02", "P-03", "P-02");
          Relation first = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Relation shuffled = relation("R-03", RelationKind.J,
              memberRel("R-02", 2), memberRel("R-01", 1));
          Normalized a = normalizeOk(context(m1, m2), first);
          Normalized b = normalizeOk(context(m1, m2), shuffled);
          assertEquals(a, b);
          assertEquals("J(M(p1, p2), M(p3, p2))", a.expression());
          assertOperands(a.relation(), memberRel("R-01", 1), memberRel("R-02", 2));
        }),
        caseTest("D03-B1.1-11 J(M1,M2) 嵌套未排序内层 表达式递归规范化且不拒绝", () -> {
          Relation innerJ = relation("R-00", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation m1 = relation("R-01", RelationKind.M,
              sourceRel("R-00"), targetProp("P-02"));
          Relation m2 = match("R-02", "P-05", "P-02");
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Normalized normalized = normalizeOk(context(innerJ, m1, m2), candidate);
          assertEquals("J(M(J(p1, p3), p2), M(p5, p2))", normalized.expression());
          assertEquals(3, normalized.depth(), "内层 J 1 层、M 2 层、外层 J 3 层");
          assertEquals(List.of(memberProp("P-03", 1), memberProp("P-01", 2)),
              innerJ.operands(), "历史内层 J 不得改写");
        }));
  }

  // ---- 三、不同个人关系 ID 与合法对照 ----

  @TestFactory
  Stream<DynamicTest> identityIndependentOfPersonalRelationIds() {
    return Stream.of(
        caseTest("同一上下文中 J 引用异 ID 等价 M 时定位已有 J", () -> {
          Relation first = match("R-01", "P-01", "P-02");
          Relation alias = match("R-91", "P-01", "P-02");
          // 正常新增会拦截第二条 M。直接构造已有数据，单独验证外层结构判重。
          assertDuplicate(context(first), alias, "R-01");
          Relation existing = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-91", 1), memberProp("P-03", 2));
          normalizeOk(context(first, alias), candidate);
          assertDuplicate(context(first, alias, existing), candidate, "R-02");

          Relation different = match("R-91", "P-05", "P-02");
          normalizeOk(context(first, different, existing), candidate);
        }),
        caseTest("D03-B1.1-12 不同个人R编号的等价混排子结构 表达式一致且判重定位各自已有关系", () -> {
          Relation a1 = match("R-01", "P-01", "P-02");
          Relation aExisting = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation aCandidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberProp("P-03", 2));
          Normalized aAlone = normalizeOk(context(a1), aCandidate);
          RelationValidator.Rejected aRejected =
              assertDuplicate(context(a1, aExisting), aCandidate, "R-02");

          Relation b1 = match("R-91", "P-01", "P-02");
          Relation bExisting = relation("R-92", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-91", 2));
          Relation bCandidate = relation("R-93", RelationKind.J,
              memberRel("R-91", 1), memberProp("P-03", 2));
          Normalized bAlone = normalizeOk(context(b1), bCandidate);
          RelationValidator.Rejected bRejected =
              assertDuplicate(context(b1, bExisting), bCandidate, "R-92");

          assertEquals("J(M(p1, p2), p3)", aAlone.expression());
          assertEquals(aAlone.expression(), bAlone.expression(),
              "表达式不得包含个人 R 编号，等价结构展示一致");
          assertOperands(aAlone.relation(), memberRel("R-01", 1), memberProp("P-03", 2));
          assertOperands(bAlone.relation(), memberRel("R-91", 1), memberProp("P-03", 2));
          assertEquals(aRejected.errorCode(), bRejected.errorCode());
          assertEquals(aRejected.message(), bRejected.message());
        }),
        caseTest("D03-B1.1-13 不同个人R编号的等价J(M1,M2) 判重定位各自已有关系", () -> {
          Relation a1 = match("R-01", "P-01", "P-02");
          Relation a2 = match("R-02", "P-03", "P-02");
          Relation aExisting = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Relation aCandidate = relation("R-04", RelationKind.J,
              memberRel("R-02", 1), memberRel("R-01", 2));
          assertDuplicate(context(a1, a2, aExisting), aCandidate, "R-03");

          Relation b1 = match("R-81", "P-01", "P-02");
          Relation b2 = match("R-82", "P-03", "P-02");
          Relation bExisting = relation("R-83", RelationKind.J,
              memberRel("R-82", 2), memberRel("R-81", 1));
          Relation bCandidate = relation("R-84", RelationKind.J,
              memberRel("R-81", 1), memberRel("R-82", 2));
          assertDuplicate(context(b1, b2, bExisting), bCandidate, "R-83");
        }),
        caseTest("D03-B1.1-14 合法对照 不同命题成员的混排J 不判重复", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation existing = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-03", RelationKind.J,
              memberProp("P-05", 1), memberRel("R-01", 2));
          Normalized normalized = normalizeOk(context(r1, existing), candidate);
          assertEquals("J(p5, M(p1, p2))", normalized.expression());
          assertOperands(normalized.relation(),
              memberProp("P-05", 1), memberRel("R-01", 2));
        }),
        caseTest("D03-B1.1-15 合法对照 不同内层M结构的J 不判重复", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation r2 = match("R-02", "P-05", "P-02");
          Relation existing = relation("R-03", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-04", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-02", 2));
          Normalized normalized = normalizeOk(context(r1, r2, existing), candidate);
          assertEquals("J(p3, M(p5, p2))", normalized.expression());
          assertEquals(2, normalized.depth());
        }),
        caseTest("D03-B1.1-16 合法对照 纯命题J成员集不同 不判重复", () -> {
          Relation existing = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate = relation("R-02", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-03", 2));
          Normalized normalized = normalizeOk(context(existing), candidate);
          assertEquals("J(p1, p3)", normalized.expression());
        }),
        caseTest("D03-B1.1-17 合法对照 J(M1,M2)与J(M1,M3) 不判重复", () -> {
          Relation m1 = match("R-01", "P-01", "P-02");
          Relation m2 = match("R-02", "P-03", "P-02");
          Relation m3 = match("R-03", "P-05", "P-02");
          Relation existing = relation("R-04", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          Relation candidate = relation("R-05", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-03", 2));
          Normalized normalized = normalizeOk(context(m1, m2, m3, existing), candidate);
          assertEquals("J(M(p1, p2), M(p5, p2))", normalized.expression());
        }),
        caseTest("D03-B1.1-18 合法对照 S方向相反 结构不同均通过且表达式保留方向", () -> {
          Relation existing = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          Relation reversed = relation("R-02", RelationKind.S,
              sourceProp("P-02"), targetProp("P-01"));
          Normalized normalized = normalizeOk(context(existing), reversed);
          assertEquals("S(p2, p1)", normalized.expression());
          assertOperands(normalized.relation(), sourceProp("P-02"), targetProp("P-01"));
        }),
        caseTest("D03-B1.1-19 合法对照 J与I同成员 关系类型不同均通过", () -> {
          Relation existing = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate = relation("R-02", RelationKind.I,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Normalized normalized = normalizeOk(context(existing), candidate);
          assertEquals("I(p1, p2)", normalized.expression());
          assertOperands(normalized.relation(),
              memberProp("P-01", 1), memberProp("P-02", 2));
        }));
  }

  // ---- 四、纯命题排序、方向保持、表达式格式与显示号并列 ----

  @TestFactory
  Stream<DynamicTest> purePropositionOrderingAndFormat() {
    return Stream.of(
        caseTest("D03-B1.1-20 纯命题J 按显示序号升序并重排ordinal 输入数组打乱一致", () -> {
          Relation first = relation("R-01", RelationKind.J,
              memberProp("P-05", 1), memberProp("P-03", 2), memberProp("P-01", 3));
          Relation shuffled = relation("R-01", RelationKind.J,
              memberProp("P-01", 3), memberProp("P-05", 1), memberProp("P-03", 2));
          Normalized a = normalizeOk(context(), first);
          Normalized b = normalizeOk(context(), shuffled);
          assertEquals("J(p1, p3, p5)", a.expression());
          assertEquals(a, b);
          assertOperands(a.relation(),
              memberProp("P-01", 1), memberProp("P-03", 2), memberProp("P-05", 3));
        }),
        caseTest("D03-B1.1-21 纯命题J 显示序号与稳定ID逆序时按显示序号排序而非ID", () -> {
          Relation candidate = relation("R-01", RelationKind.J,
              memberProp("P-10", 1), memberProp("P-20", 2), memberProp("P-30", 3));
          Normalized normalized = normalizeOk(customContext(INV_PROPS), candidate);
          assertEquals("J(p2, p3, p5)", normalized.expression());
          assertOperands(normalized.relation(),
              memberProp("P-20", 1), memberProp("P-30", 2), memberProp("P-10", 3));
        }),
        caseTest("D03-B1.1-22 纯命题I 按显示序号升序并重排ordinal", () -> {
          Relation candidate = relation("R-01", RelationKind.I,
              memberProp("P-30", 1), memberProp("P-10", 2), memberProp("P-20", 3));
          Normalized normalized = normalizeOk(customContext(INV_PROPS), candidate);
          assertEquals("I(p2, p3, p5)", normalized.expression());
          assertOperands(normalized.relation(),
              memberProp("P-20", 1), memberProp("P-30", 2), memberProp("P-10", 3));
        }),
        caseTest("D03-B1.1-23 S/A保留来源与目标方向", () -> {
          Normalized s = normalizeOk(context(), relation("R-01", RelationKind.S,
              sourceProp("P-03"), targetProp("P-01")));
          assertEquals("S(p3, p1)", s.expression());
          assertOperands(s.relation(), sourceProp("P-03"), targetProp("P-01"));

          Normalized a = normalizeOk(context(), relation("R-02", RelationKind.A,
              sourceProp("P-03"), targetProp("P-01")));
          assertEquals("A(p3, p1)", a.expression());
          assertOperands(a.relation(), sourceProp("P-03"), targetProp("P-01"));
        }),
        caseTest("D03-B1.1-24 M(p4, p1)保留个别→一般不反转 且数组逆序仍按ordinal", () -> {
          Relation candidate = new Relation("R-01", SCOPE, RelationKind.M,
              List.of(targetProp("P-08"), sourceProp("P-09")), null);
          Normalized normalized = normalizeOk(customContext(M_PROPS), candidate);
          assertEquals("M(p4, p1)", normalized.expression(),
              "M 保留个别→一般角色，不得按显示号升序反转为 M(p1, p4)");
          assertOperands(normalized.relation(), sourceProp("P-09"), targetProp("P-08"));
          assertEquals(1, normalized.depth());
        }),
        caseTest("D03-B1.1-25 表达式格式 小写p 嵌套内联 半角逗号加一个空格 无换行", () -> {
          Relation r00 = relation("R-00", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation r01 = relation("R-01", RelationKind.M,
              sourceRel("R-00"), targetProp("P-02"));
          Relation r02 = relation("R-02", RelationKind.S,
              sourceRel("R-01"), targetProp("P-04"));
          Relation candidate = relation("R-03", RelationKind.A,
              sourceProp("P-05"), targetRel("R-02"));
          Normalized normalized = normalizeOk(context(r00, r01, r02), candidate);
          String expression = normalized.expression();
          assertEquals("A(p5, S(M(J(p1, p3), p2), p4))", expression);
          assertEquals(4, normalized.depth());
          assertFalse(expression.contains("P"), "命题引用须为小写 p，不得含稳定 ID");
          assertTrue(expression.contains(", "), "成员间须半角逗号加一个空格");
          assertFalse(expression.contains(",  "), "不得出现双空格");
          assertFalse(expression.contains(",\t"));
          assertFalse(expression.contains(",") && expression.replace(", ", "").contains(","),
              "所有逗号后必须恰有一个空格");
          assertFalse(expression.contains("\n") || expression.contains("\r"));
          assertEquals(countChar(expression, '('), countChar(expression, ')'),
              "括号须逐层匹配");
        }),
        caseTest("D03-B1.1-26 显示号并列 纯命题J沿用ordinal作展示回退并保持稳定", () -> {
          Context tie = customContext(TIE_PROPS);
          Relation first = relation("R-01", RelationKind.J,
              memberProp("T-02", 1), memberProp("T-01", 2), memberProp("T-03", 3));
          Normalized a = normalizeOk(tie, first);
          assertEquals("J(p1, p1, p2)", a.expression(),
              "显示号并列无正式排序依据，按 ordinal 稳定保序");
          assertOperands(a.relation(),
              memberProp("T-02", 1), memberProp("T-01", 2), memberProp("T-03", 3));

          Relation swapped = relation("R-02", RelationKind.J,
              memberProp("T-01", 1), memberProp("T-02", 2), memberProp("T-03", 3));
          Normalized b = normalizeOk(tie, swapped);
          assertEquals("J(p1, p1, p2)", b.expression());
          assertOperands(b.relation(),
              memberProp("T-01", 1), memberProp("T-02", 2), memberProp("T-03", 3));
          // 限制：并列时展示顺序依赖 ordinal/输入位次；结构同一性仍由下方判重保证。
        }),
        caseTest("D03-B1.1-27 显示号并列 纯命题I沿用ordinal作展示回退并保持稳定", () -> {
          Relation candidate = relation("R-01", RelationKind.I,
              memberProp("T-03", 1), memberProp("T-02", 2), memberProp("T-01", 3));
          Normalized normalized = normalizeOk(customContext(TIE_PROPS), candidate);
          assertEquals("I(p1, p1, p2)", normalized.expression());
          assertOperands(normalized.relation(),
              memberProp("T-02", 1), memberProp("T-01", 2), memberProp("T-03", 3));
        }),
        caseTest("D03-B1.1-28 显示号并列 交换输入次序后仍按结构判重并定位已有J", () -> {
          Relation existing = relation("R-01", RelationKind.J,
              memberProp("T-02", 1), memberProp("T-01", 2), memberProp("T-03", 3));
          Relation candidate = relation("R-02", RelationKind.J,
              memberProp("T-01", 1), memberProp("T-02", 2), memberProp("T-03", 3));
          assertDuplicate(customContext(TIE_PROPS, existing), candidate, "R-01");
        }));
  }

  // ---- 五、结构判重核心补充：定位已有关系而非仅错误码 ----

  @TestFactory
  Stream<DynamicTest> structuralDuplicateLocatesExistingRelation() {
    return Stream.of(
        caseTest("D03-B1.1-29 纯命题J成员换序 拒绝重复并定位已有J", () -> {
          Relation existing = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation candidate = relation("R-02", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-03", 2));
          assertDuplicate(context(existing), candidate, "R-01");
        }),
        caseTest("D03-B1.1-30 纯命题I成员换序 拒绝重复并定位已有I", () -> {
          Relation existing = relation("R-01", RelationKind.I,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate = relation("R-02", RelationKind.I,
              memberProp("P-02", 1), memberProp("P-01", 2));
          assertDuplicate(context(existing), candidate, "R-01");
        }),
        caseTest("D03-B1.1-31 嵌套共享子图外层J成员换序 拒绝重复并定位已有J", () -> {
          Relation innerJ = relation("R-00", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation innerM = relation("R-01", RelationKind.M,
              sourceRel("R-00"), targetProp("P-02"));
          Relation existing = relation("R-02", RelationKind.J,
              memberProp("P-05", 1), memberRel("R-01", 2));
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberProp("P-05", 2));
          assertDuplicate(context(innerJ, innerM, existing), candidate, "R-02");
        }),
        caseTest("D03-B1.1-32 候选关系ID不同不影响判重结果与定位", () -> {
          Relation r1 = match("R-01", "P-01", "P-02");
          Relation existing = relation("R-02", RelationKind.J,
              memberProp("P-03", 1), memberRel("R-01", 2));
          Context context = context(r1, existing);
          RelationValidator.Rejected a = assertDuplicate(context,
              relation("R-03", RelationKind.J,
                  memberRel("R-01", 1), memberProp("P-03", 2)), "R-02");
          RelationValidator.Rejected b = assertDuplicate(context,
              relation("R-99", RelationKind.J,
                  memberRel("R-01", 1), memberProp("P-03", 2)), "R-02");
          assertEquals(a, b, "判重结果不得依赖候选个人 R 编号");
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

  private static Normalized normalizeOk(Context context, Relation candidate) {
    Context contextBefore = copy(context);
    Relation candidateBefore = copy(candidate);

    Result direct = RelationValidator.validateCreate(copy(context), copy(candidate));
    Accepted accepted = assertInstanceOf(Accepted.class, direct,
        "夹具须先通过 RelationValidator.validateCreate：" + direct);

    RelationNormalizer.Result result = RelationNormalizer.normalize(context, candidate);
    Normalized normalized = assertInstanceOf(Normalized.class, result,
        "合法候选应返回 Normalized，拒绝不得视为成功：" + result);
    assertEquals(accepted.warnings(), normalized.warnings(), "警告须与 validateCreate 一致");
    assertEquals(accepted.depth(), normalized.depth(), "深度须与 validateCreate 一致");
    assertEquals(candidate.id(), normalized.relation().id(), "稳定关系 ID 不得改写");
    assertEquals(candidate.scope(), normalized.relation().scope(), "作用域不得改写");
    assertEquals(candidate.kind(), normalized.relation().kind(), "关系类型不得改写");
    assertEquals(candidate.exceptionReason(), normalized.relation().exceptionReason());
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.relation().operands().clear(), "规范化操作数列表必须不可修改");
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.warnings().clear(), "警告列表必须不可修改");
    assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
    return normalized;
  }

  private static RelationValidator.Rejected assertDuplicate(
      Context context, Relation candidate, String existingRelationId) {
    Context contextBefore = copy(context);
    Relation candidateBefore = copy(candidate);

    Result direct = RelationValidator.validateCreate(copy(context), copy(candidate));
    RelationValidator.Rejected expected = assertInstanceOf(
        RelationValidator.Rejected.class, direct, "候选须被 validateCreate 判为重复：" + direct);
    assertEquals(ErrorCode.VALIDATION_FAILED, expected.errorCode(),
        "同类型重复关系按结构一致性拒绝");
    assertEquals(existingRelationId, expected.relationId(),
        "拒绝须定位已有关系稳定 ID");
    assertNull(expected.operand(), "同类型关系重复不定位到单个操作数");
    assertNotNull(expected.message());
    assertTrue(expected.message().contains("同类型关系重复"),
        "拒绝提示须说明同类型关系重复：" + expected.message());
    assertTrue(expected.path().isEmpty());
    assertTrue(expected.direct().isEmpty());
    assertTrue(expected.transitive().isEmpty());

    RelationNormalizer.Result result = RelationNormalizer.normalize(context, candidate);
    RelationNormalizer.Rejected rejected = assertInstanceOf(
        RelationNormalizer.Rejected.class, result, "拒绝不得产出成功结果：" + result);
    assertEquals(expected, rejected.rejection(),
        "规范化拒绝须原样保留错误码、消息与已有关系定位");
    assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
    return expected;
  }

  private static void assertOperands(Relation relation, Operand... expected) {
    assertEquals(List.of(expected), relation.operands(),
        "规范化操作数须保留稳定 ID/角色/类型并按预期位次排列");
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
        "候选操作数列表必须不可修改");
  }

  private static int countChar(String value, char target) {
    int count = 0;
    for (int i = 0; i < value.length(); i++) {
      if (value.charAt(i) == target) count++;
    }
    return count;
  }
}
