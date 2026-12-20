package cn.edu.nju.legalargument.relationrender;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.AssertionFailedError;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * D03-B1 独立测试：保存前的关系规范化与表达式生成（纯领域，FR-F6-02、FR-F6-07、FR-F6-08、FR-F6-11、P-03）。
 *
 * <p>预期来自指南 v1.2 §5.2 表 7、§5.3.1–5.3.6、设计 §4.3/§4.4.1/§4.7.1/§4.8.1、
 * relation-grammar.json 与已签收样例 render-input.sample.json（S(p1, p2)）。
 * 本测试类不修改既有夹具，也不引入持久化实体或 HTTP 字段；只约定纯值入口
 * {@code RelationNormalizer.normalize(Context, Relation)}。
 */
class RelationNormalizationExpressionTest {

  private static final Scope SCOPE = new Scope("d_2026_001", "P-03");
  private static final Scope OTHER_DOC = new Scope("d_2026_002", "P-03");
  private static final Scope OTHER_REV = new Scope("d_2026_001", "P-04");

  private static final Proposition P1 = new Proposition("P-01", SCOPE, "SF", 1);
  private static final Proposition P2 = new Proposition("P-02", SCOPE, "SF", 2);
  private static final Proposition P3 = new Proposition("P-03", SCOPE, "SF", 3);
  private static final Proposition P4 = new Proposition("P-04", SCOPE, "SF", 4);
  private static final Proposition P5 = new Proposition("P-05", SCOPE, "SM", 5);
  private static final Proposition P6 = new Proposition("P-06", SCOPE, "GM-L", 6);
  private static final Proposition P7 = new Proposition("P-07", SCOPE, "GM-I", 7);
  private static final Proposition NON_PROP = new Proposition("N-01", SCOPE, "JG", 8);
  private static final List<Proposition> PROPS =
      List.of(P1, P2, P3, P4, P5, P6, P7, NON_PROP);

  // 稳定 ID 字典序（P-10、P-20、P-30）与显示序号（5、2、3）相反。
  private static final Proposition INV10 = new Proposition("P-10", SCOPE, "SF", 5);
  private static final Proposition INV20 = new Proposition("P-20", SCOPE, "SF", 2);
  private static final Proposition INV30 = new Proposition("P-30", SCOPE, "SF", 3);
  private static final Proposition INV40 = new Proposition("P-40", SCOPE, "SF", 4);
  private static final List<Proposition> INV_PROPS = List.of(INV10, INV20, INV30, INV40);

  // 一般判断显示序号 1 小于个别判断显示序号 4，用于验证 M 不按显示序号重排。
  private static final Proposition M_GENERAL = new Proposition("P-08", SCOPE, "GM-U", 1);
  private static final Proposition M_INDIVIDUAL = new Proposition("P-09", SCOPE, "SM", 4);
  private static final List<Proposition> M_PROPS = List.of(M_GENERAL, M_INDIVIDUAL);

  private static Context context(Relation... existing) {
    return new Context(SCOPE, PROPS, List.of(existing));
  }

  private static Context invContext(Relation... existing) {
    return new Context(SCOPE, INV_PROPS, List.of(existing));
  }

  private static Context mContext(Relation... existing) {
    return new Context(SCOPE, M_PROPS, List.of(existing));
  }

  private static Context copy(Context context) {
    return new Context(context.scope(), context.propositions(), context.existing());
  }

  private static Relation copy(Relation relation) {
    return new Relation(
        relation.id(),
        relation.scope(),
        relation.kind(),
        relation.operands(),
        relation.exceptionReason());
  }

  private static Operand sourceProp(String id) {
    return new Operand(Role.SOURCE, OperandKind.PROPOSITION, id, 1);
  }

  private static Operand targetProp(String id) {
    return new Operand(Role.TARGET, OperandKind.PROPOSITION, id, 2);
  }

  private static Operand sourceRel(String id) {
    return new Operand(Role.SOURCE, OperandKind.RELATION, id, 1);
  }

  private static Operand targetRel(String id) {
    return new Operand(Role.TARGET, OperandKind.RELATION, id, 2);
  }

  private static Operand memberProp(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.PROPOSITION, id, ordinal);
  }

  private static Operand memberRel(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.RELATION, id, ordinal);
  }

  private static Relation relation(String id, RelationKind kind, Operand... operands) {
    return new Relation(id, SCOPE, kind, List.of(operands), null);
  }

  // ---- 一、五类关系基础表达式与规范化 ----

  @TestFactory
  Stream<DynamicTest> basicFiveRelationKinds() {
    return Stream.of(
        caseTest("D03-B1 S 基础：S(p1, p2) 与已签收样例逐字一致", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-02"));
          var normalized = assertNormalized(context, candidate, "S(p1, p2)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-01"), targetProp("P-02"));
          assertEquals(candidate, normalized.relation(), "已规范化的 S 结构不应改变");
        }),
        caseTest("D03-B1 A 基础：A(p3, p1) 保留来源与目标", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
          var normalized = assertNormalized(context, candidate, "A(p3, p1)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-03"), targetProp("P-01"));
          assertEquals(candidate, normalized.relation());
        }),
        caseTest("D03-B1 J 基础：成员按显示序号升序并重排位次", () -> {
          Context context = context();
          Relation candidate = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          var normalized = assertNormalized(context, candidate, "J(p1, p3)", 1, List.of());
          assertOperands(normalized.relation(),
              memberProp("P-01", 1), memberProp("P-03", 2));
          assertNotEquals(candidate, normalized.relation(), "未排序候选须被规范化，且原候选保持不变");
        }),
        caseTest("D03-B1 M 基础：保留个别→一般角色与方向", () -> {
          Context context = context();
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-05"), targetProp("P-06"));
          var normalized = assertNormalized(context, candidate, "M(p5, p6)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-05"), targetProp("P-06"));
          assertEquals(candidate, normalized.relation());
        }),
        caseTest("D03-B1 I 基础：多成员按显示序号升序并重排位次", () -> {
          Context context = context();
          Relation candidate = relation("R-01", RelationKind.I,
              memberProp("P-02", 1), memberProp("P-01", 2), memberProp("P-03", 3));
          var normalized = assertNormalized(context, candidate, "I(p1, p2, p3)", 1, List.of());
          assertOperands(normalized.relation(),
              memberProp("P-01", 1), memberProp("P-02", 2), memberProp("P-03", 3));
          assertNotEquals(candidate, normalized.relation());
        }));
  }

  // ---- 二、输入排列变化与操作数位次 ----

  @TestFactory
  Stream<DynamicTest> inputPermutationInvariance() {
    return Stream.of(
        caseTest("D03-B1 J 输入排列变化得到同一规范化关系与表达式", () -> {
          Relation first = relation("R-01", RelationKind.J,
              memberProp("P-05", 1), memberProp("P-01", 2), memberProp("P-03", 3));
          Relation second = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-05", 2), memberProp("P-01", 3));
          var a = assertNormalized(context(), first, "J(p1, p3, p5)", 1, List.of());
          var b = assertNormalized(context(), second, "J(p1, p3, p5)", 1, List.of());
          assertEquals(a.relation(), b.relation(), "J 成员输入排列不同但规范化结果必须相同");
          assertOperands(a.relation(),
              memberProp("P-01", 1), memberProp("P-03", 2), memberProp("P-05", 3));
        }),
        caseTest("D03-B1 I 输入排列变化得到同一规范化关系与表达式", () -> {
          Relation first = relation("R-01", RelationKind.I,
              memberProp("P-02", 1), memberProp("P-03", 2), memberProp("P-01", 3));
          Relation second = relation("R-01", RelationKind.I,
              memberProp("P-03", 1), memberProp("P-01", 2), memberProp("P-02", 3));
          var a = assertNormalized(context(), first, "I(p1, p2, p3)", 1, List.of());
          var b = assertNormalized(context(), second, "I(p1, p2, p3)", 1, List.of());
          assertEquals(a.relation(), b.relation(), "I 成员输入排列不同但规范化结果必须相同");
          assertOperands(a.relation(),
              memberProp("P-01", 1), memberProp("P-02", 2), memberProp("P-03", 3));
        }),
        caseTest("D03-B1 S/A 操作数列表逆序输入仍按位次规范化且方向不变", () -> {
          Relation support = new Relation("R-01", SCOPE, RelationKind.S,
              List.of(targetProp("P-02"), sourceProp("P-01")), null);
          var s = assertNormalized(context(), support, "S(p1, p2)", 1, List.of());
          assertOperands(s.relation(), sourceProp("P-01"), targetProp("P-02"));

          Relation attack = new Relation("R-01", SCOPE, RelationKind.A,
              List.of(targetProp("P-01"), sourceProp("P-03")), null);
          var a = assertNormalized(context(), attack, "A(p3, p1)", 1, List.of());
          assertOperands(a.relation(), sourceProp("P-03"), targetProp("P-01"));
        }),
        caseTest("D03-B1 M 操作数列表逆序输入仍保持 SOURCE=个别/TARGET=一般", () -> {
          Context context = mContext();
          Relation candidate = new Relation("R-01", SCOPE, RelationKind.M,
              List.of(targetProp("P-08"), sourceProp("P-09")), null);
          var normalized = assertNormalized(context, candidate, "M(p4, p1)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-09"), targetProp("P-08"));
        }));
  }

  // ---- 三、显示序号与稳定 ID 逆序、上下文排列 ----

  @TestFactory
  Stream<DynamicTest> displayNumberNotStableIdDrivesOrder() {
    return Stream.of(
        caseTest("D03-B1 J 显示序号与稳定 ID 逆序：按显示序号排序而非 ID", () -> {
          Relation candidate = relation("R-01", RelationKind.J,
              memberProp("P-10", 1), memberProp("P-20", 2), memberProp("P-30", 3));
          var normalized = assertNormalized(invContext(), candidate, "J(p2, p3, p5)", 1, List.of());
          assertOperands(normalized.relation(),
              memberProp("P-20", 1), memberProp("P-30", 2), memberProp("P-10", 3));
        }),
        caseTest("D03-B1 I 显示序号与稳定 ID 逆序：按显示序号排序而非 ID", () -> {
          Relation candidate = relation("R-01", RelationKind.I,
              memberProp("P-10", 1), memberProp("P-20", 2), memberProp("P-30", 3));
          var normalized = assertNormalized(invContext(), candidate, "I(p2, p3, p5)", 1, List.of());
          assertOperands(normalized.relation(),
              memberProp("P-20", 1), memberProp("P-30", 2), memberProp("P-10", 3));
        }),
        caseTest("D03-B1 上下文命题排列不影响显示序号排序与表达式", () -> {
          Context shuffled = new Context(SCOPE, List.of(INV30, INV10, INV40, INV20), List.of());
          Relation candidate = relation("R-01", RelationKind.J,
              memberProp("P-10", 1), memberProp("P-30", 2));
          var normalized = assertNormalized(shuffled, candidate, "J(p3, p5)", 1, List.of());
          assertOperands(normalized.relation(),
              memberProp("P-30", 1), memberProp("P-10", 2));
        }),
        caseTest("D03-B1 I 组最大显示序号代表：引用 P-10 通过并生成 S(p5, p3)", () -> {
          Relation group = relation("R-01", RelationKind.I,
              memberProp("P-20", 1), memberProp("P-10", 2));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceProp("P-10"), targetProp("P-30"));
          var normalized = assertNormalized(invContext(group), candidate, "S(p5, p3)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-10"), targetProp("P-30"));
        }),
        caseTest("D03-B1 I 旧成员引用在 SOURCE 位置被拒绝并保留定位", () -> {
          Relation group = relation("R-01", RelationKind.I,
              memberProp("P-20", 1), memberProp("P-10", 2));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceProp("P-20"), targetProp("P-30"));
          assertRejectedLikeValidator(invContext(group), candidate,
              ErrorCode.INVALID_OPERAND, sourceProp("P-20"));
        }),
        caseTest("D03-B1 I 旧成员引用在 TARGET 位置被拒绝并保留定位", () -> {
          Relation group = relation("R-01", RelationKind.I,
              memberProp("P-20", 1), memberProp("P-10", 2));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceProp("P-30"), targetProp("P-20"));
          assertRejectedLikeValidator(invContext(group), candidate,
              ErrorCode.INVALID_OPERAND, targetProp("P-20"));
        }));
  }

  // ---- 四、方向与角色保持 ----

  @TestFactory
  Stream<DynamicTest> directionAndRolesPreserved() {
    return Stream.of(
        caseTest("D03-B1 S 来源显示序号大于目标时仍为 S(p5, p1)", () -> {
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-05"), targetProp("P-01"));
          var normalized = assertNormalized(context(), candidate, "S(p5, p1)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-05"), targetProp("P-01"));
        }),
        caseTest("D03-B1 A 来源显示序号大于目标时仍为 A(p4, p1)", () -> {
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-04"), targetProp("P-01"));
          var normalized = assertNormalized(context(), candidate, "A(p4, p1)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-04"), targetProp("P-01"));
        }),
        caseTest("D03-B1 M 个别端显示序号大于一般端时仍保留 SOURCE/TARGET 角色", () -> {
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-09"), targetProp("P-08"));
          var normalized = assertNormalized(mContext(), candidate, "M(p4, p1)", 1, List.of());
          assertOperands(normalized.relation(), sourceProp("P-09"), targetProp("P-08"));
        }),
        caseTest("D03-B1 M 一般→个别角色颠倒被拒绝且定位 SOURCE", () -> {
          Relation candidate =
              relation("R-01", RelationKind.M, sourceProp("P-08"), targetProp("P-09"));
          assertRejectedLikeValidator(mContext(), candidate,
              ErrorCode.INVALID_OPERAND, sourceProp("P-08"));
        }));
  }

  // ---- 五、合法嵌套、共享子图与作用域 ----

  @TestFactory
  Stream<DynamicTest> legalNestingAndSharedSubgraph() {
    return Stream.of(
        caseTest("D03-B1 NT-01 M(J(ps...), pg)：内层 J 递归按显示序号规范化", () -> {
          Relation innerUnsorted = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation candidate =
              relation("R-02", RelationKind.M, sourceRel("R-01"), targetProp("P-06"));
          var normalized = assertNormalized(context(innerUnsorted), candidate,
              "M(J(p1, p3), p6)", 2, List.of());
          assertOperands(normalized.relation(), sourceRel("R-01"), targetProp("P-06"));
        }),
        caseTest("D03-B1 NT-02 J(M1, M2)：匹配分别内联展开为组合成员", () -> {
          Relation m1 = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-06"));
          Relation m2 = relation("R-02", RelationKind.M, sourceProp("P-02"), targetProp("P-07"));
          Relation candidate = relation("R-03", RelationKind.J,
              memberRel("R-01", 1), memberRel("R-02", 2));
          var normalized = assertNormalized(context(m1, m2), candidate,
              "J(M(p1, p6), M(p2, p7))", 2, List.of());
          assertOperands(normalized.relation(), memberRel("R-01", 1), memberRel("R-02", 2));
        }),
        caseTest("D03-B1 NT-03 S(J(...), pj)：以规范化后的内层 J 展开", () -> {
          Relation innerUnsorted = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          var normalized = assertNormalized(context(innerUnsorted), candidate,
              "S(J(p1, p3), p4)", 2, List.of());
          assertOperands(normalized.relation(), sourceRel("R-01"), targetProp("P-04"));
        }),
        caseTest("D03-B1 NT-04 S(M(ps, pg), pj)：匹配内嵌于支持", () -> {
          Relation match = relation("R-01", RelationKind.M, sourceProp("P-05"), targetProp("P-06"));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          var normalized = assertNormalized(context(match), candidate,
              "S(M(p5, p6), p4)", 2, List.of());
          assertOperands(normalized.relation(), sourceRel("R-01"), targetProp("P-04"));
        }),
        caseTest("D03-B1 NT-04/NT-06 S(M(J(...), pg), pj)：三层逐层展开", () -> {
          Relation joint = relation("R-01", RelationKind.J,
              memberProp("P-02", 1), memberProp("P-01", 2));
          Relation match = relation("R-02", RelationKind.M,
              sourceRel("R-01"), targetProp("P-06"));
          Relation candidate =
              relation("R-03", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
          var normalized = assertNormalized(context(joint, match), candidate,
              "S(M(J(p1, p2), p6), p4)", 3, List.of());
          assertOperands(normalized.relation(), sourceRel("R-02"), targetProp("P-04"));
        }),
        caseTest("D03-B1 NT-05 A(po, S(pi, pj))：反对指向支持关系节点", () -> {
          Relation support = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-04"));
          Relation candidate =
              relation("R-02", RelationKind.A, sourceProp("P-05"), targetRel("R-01"));
          var normalized = assertNormalized(context(support), candidate,
              "A(p5, S(p1, p4))", 2, List.of());
          assertOperands(normalized.relation(), sourceProp("P-05"), targetRel("R-01"));
        }),
        caseTest("D03-B1 NT-06 四层链与既有关系逆序上下文：逐层展开保持括号层级", () -> {
          Relation joint = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation match = relation("R-02", RelationKind.M,
              sourceRel("R-01"), targetProp("P-06"));
          Relation support = relation("R-03", RelationKind.S,
              sourceRel("R-02"), targetProp("P-04"));
          Relation candidate =
              relation("R-04", RelationKind.A, sourceProp("P-05"), targetRel("R-03"));
          Context context = context(support, match, joint);
          var normalized = assertNormalized(context, candidate,
              "A(p5, S(M(J(p1, p3), p6), p4))", 4, List.of());
          assertOperands(normalized.relation(), sourceProp("P-05"), targetRel("R-03"));
          assertEquals(List.of(memberProp("P-03", 1), memberProp("P-01", 2)),
              context.existing().getLast().operands(), "历史未排序内层关系不得被改写");
        }),
        caseTest("D03-B1 共享子图：同一内层 J 被两条既有外层引用，新外层递归与深度正确", () -> {
          Relation joint = relation("R-01", RelationKind.J,
              memberProp("P-03", 1), memberProp("P-01", 2));
          Relation match = relation("R-02", RelationKind.M,
              sourceRel("R-01"), targetProp("P-06"));
          Relation support = relation("R-03", RelationKind.S,
              sourceRel("R-01"), targetProp("P-04"));
          Context context = context(joint, match, support);

          Relation outerAttack =
              relation("R-04", RelationKind.A, sourceProp("P-05"), targetRel("R-03"));
          var attack = assertNormalized(context, outerAttack,
              "A(p5, S(J(p1, p3), p4))", 3, List.of());
          assertOperands(attack.relation(), sourceProp("P-05"), targetRel("R-03"));

          Relation outerSupport =
              relation("R-05", RelationKind.S, sourceRel("R-02"), targetProp("P-04"));
          var supported = assertNormalized(context, outerSupport,
              "S(M(J(p1, p3), p6), p4)", 3, List.of());
          assertOperands(supported.relation(), sourceRel("R-02"), targetProp("P-04"));
          assertEquals(List.of(memberProp("P-03", 1), memberProp("P-01", 2)),
              context.existing().getFirst().operands(), "共享内层不得被改写");
        }),
        caseTest("D03-B1 内层关系按作用域解析：不串用另一文书的同名 R-01", () -> {
          Proposition od1 = new Proposition("P-21", OTHER_DOC, "SF", 4);
          Proposition od2 = new Proposition("P-22", OTHER_DOC, "SF", 6);
          Relation mainJoint = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation otherJoint = new Relation("R-01", OTHER_DOC, RelationKind.J,
              List.of(memberProp("P-21", 2), memberProp("P-22", 1)), null);
          List<Proposition> props = new ArrayList<>(PROPS);
          props.add(od1);
          props.add(od2);
          Context context = new Context(SCOPE, props, List.of(mainJoint, otherJoint));
          Relation candidate =
              relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          var normalized = assertNormalized(context, candidate,
              "S(J(p1, p2), p4)", 2, List.of());
          assertOperands(normalized.relation(), sourceRel("R-01"), targetProp("P-04"));
        }));
  }

  // ---- 六、I 代表与历史合法内层引用 ----

  @TestFactory
  Stream<DynamicTest> historicalLegalReferencesPreserved() {
    return Stream.of(
        caseTest("D03-B1 历史 S 引用 I 旧成员：新增外层 A 保留历史内层引用与表达式", () -> {
          Relation historicalSupport = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-03"));
          Relation identity = relation("R-02", RelationKind.I,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate =
              relation("R-03", RelationKind.A, sourceProp("P-04"), targetRel("R-01"));
          var normalized = assertNormalized(context(historicalSupport, identity), candidate,
              "A(p4, S(p1, p3))", 2, List.of());
          assertOperands(normalized.relation(), sourceProp("P-04"), targetRel("R-01"));
        }),
        caseTest("D03-B1 历史 J 引用 I 旧成员：新增外层 S 保留历史内层引用与表达式", () -> {
          Relation historicalJoint = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-03", 2));
          Relation identity = relation("R-02", RelationKind.I,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate =
              relation("R-03", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          var normalized = assertNormalized(context(historicalJoint, identity), candidate,
              "S(J(p1, p3), p4)", 2, List.of());
          assertOperands(normalized.relation(), sourceRel("R-01"), targetProp("P-04"));
        }),
        caseTest("D03-B1 同端 S/A 显式例外理由可规范化且保留理由", () -> {
          Relation existingSupport = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          String reason = "向裁定者说明：两命题存在正反两种评价，保留例外";
          Relation candidate = new Relation("R-02", SCOPE, RelationKind.A,
              List.of(sourceProp("P-01"), targetProp("P-02")), reason);
          var normalized = assertNormalized(context(existingSupport), candidate,
              "A(p1, p2)", 1, List.of());
          assertEquals(reason, normalized.relation().exceptionReason(), "显式例外理由不得丢失");
          assertOperands(normalized.relation(), sourceProp("P-01"), targetProp("P-02"));
        }));
  }

  // ---- 七、拒绝必须复用 validateCreate 并原样保留错误与定位 ----

  @TestFactory
  Stream<DynamicTest> rejectionsPropagateValidatorExactly() {
    return Stream.of(
        caseTest("D03-B1 拒绝：非命题端点不能作为关系目标", () -> {
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("N-01"));
          assertRejectedLikeValidator(context(), candidate,
              ErrorCode.INVALID_OPERAND, targetProp("N-01"));
        }),
        caseTest("D03-B1 拒绝：引用不存在的内层关系", () -> {
          Relation candidate =
              relation("R-01", RelationKind.S, sourceRel("R-99"), targetProp("P-04"));
          assertRejectedLikeValidator(context(), candidate,
              ErrorCode.INVALID_OPERAND, sourceRel("R-99"));
        }),
        caseTest("D03-B1 拒绝：跨文书端点定位具体操作数", () -> {
          Proposition other = new Proposition("P-21", OTHER_DOC, "SF", 1);
          List<Proposition> props = new ArrayList<>(PROPS);
          props.add(other);
          Context context = new Context(SCOPE, props, List.of());
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-21"), targetProp("P-04"));
          assertRejectedLikeValidator(context, candidate,
              ErrorCode.INVALID_OPERAND, sourceProp("P-21"));
        }),
        caseTest("D03-B1 拒绝：跨 pRev 端点定位具体操作数", () -> {
          Proposition otherRev = new Proposition("P-31", OTHER_REV, "SF", 1);
          List<Proposition> props = new ArrayList<>(PROPS);
          props.add(otherRev);
          Context context = new Context(SCOPE, props, List.of());
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-31"));
          assertRejectedLikeValidator(context, candidate,
              ErrorCode.INVALID_OPERAND, targetProp("P-31"));
        }),
        caseTest("D03-B1 拒绝：J 成员少于两个", () -> {
          Relation candidate = relation("R-01", RelationKind.J, memberProp("P-01", 1));
          assertRejectedLikeValidator(context(), candidate, ErrorCode.INVALID_OPERAND, null);
        }),
        caseTest("D03-B1 拒绝：J 成员重复定位后续操作数", () -> {
          Relation candidate = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-01", 2));
          assertRejectedLikeValidator(context(), candidate,
              ErrorCode.INVALID_OPERAND, memberProp("P-01", 2));
        }),
        caseTest("D03-B1 拒绝：A→A 按模板拒绝并保留 D05 提示", () -> {
          Relation existingAttack = relation("R-01", RelationKind.A,
              sourceProp("P-01"), targetProp("P-02"));
          Relation candidate = relation("R-02", RelationKind.A,
              sourceProp("P-03"), targetRel("R-01"));
          var rejected = assertRejectedLikeValidator(context(existingAttack), candidate,
              ErrorCode.INVALID_OPERAND, targetRel("R-01"));
          assertTrue(rejected.message().contains("A→A 待专业方确认（D05）"));
        }),
        caseTest("D03-B1 拒绝：自引用形成环", () -> {
          Relation candidate =
              relation("R-10", RelationKind.S, sourceRel("R-10"), targetProp("P-04"));
          var rejected = assertRejectedLikeValidator(context(), candidate,
              ErrorCode.VALIDATION_FAILED, sourceRel("R-10"));
          assertFalse(rejected.path().isEmpty(), "环拒绝须保留引用路径");
          assertEquals(rejected.path().getFirst(), rejected.path().getLast(),
              "引用路径须首尾闭合");
        }),
        caseTest("D03-B1 拒绝：与既有关系互引形成环", () -> {
          Relation existing = relation("R-01", RelationKind.S,
              sourceRel("R-02"), targetProp("P-04"));
          Relation candidate = relation("R-02", RelationKind.S,
              sourceRel("R-01"), targetProp("P-03"));
          var rejected = assertRejectedLikeValidator(context(existing), candidate,
              ErrorCode.VALIDATION_FAILED, sourceRel("R-01"));
          assertFalse(rejected.path().isEmpty(), "环拒绝须保留引用路径");
          assertEquals(rejected.path().getFirst(), rejected.path().getLast(),
              "引用路径须首尾闭合");
        }),
        caseTest("D03-B1 拒绝：同一对端点重复建立同类型 S", () -> {
          Relation existing = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          Relation candidate = relation("R-02", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          assertRejectedLikeValidator(context(existing), candidate,
              ErrorCode.VALIDATION_FAILED, null);
        }),
        caseTest("D03-B1 拒绝：J 成员换序仍识别为重复关系", () -> {
          Relation existing = relation("R-01", RelationKind.J,
              memberProp("P-01", 1), memberProp("P-02", 2));
          Relation candidate = relation("R-02", RelationKind.J,
              memberProp("P-02", 1), memberProp("P-01", 2));
          assertRejectedLikeValidator(context(existing), candidate,
              ErrorCode.VALIDATION_FAILED, null);
        }),
        caseTest("D03-B1 拒绝：同端 S/A 未给例外理由", () -> {
          Relation existing = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          Relation candidate = relation("R-02", RelationKind.A,
              sourceProp("P-01"), targetProp("P-02"));
          var rejected = assertRejectedLikeValidator(context(existing), candidate,
              ErrorCode.VALIDATION_FAILED, null);
          assertTrue(rejected.message().contains("例外理由"));
        }),
        caseTest("D03-B1 拒绝：候选与上下文文书或 pRev 不一致", () -> {
          Relation candidate = new Relation("R-01", OTHER_DOC, RelationKind.S,
              List.of(sourceProp("P-01"), targetProp("P-02")), null);
          assertRejectedLikeValidator(context(), candidate, ErrorCode.INVALID_OPERAND, null);
        }),
        caseTest("D03-B1 拒绝：关系标识已存在", () -> {
          Relation existing = relation("R-01", RelationKind.S,
              sourceProp("P-01"), targetProp("P-02"));
          Relation candidate = relation("R-01", RelationKind.S,
              sourceProp("P-03"), targetProp("P-04"));
          assertRejectedLikeValidator(context(existing), candidate,
              ErrorCode.VALIDATION_FAILED, null);
        }));
  }

  // ---- 八、需确认警告保留且不得自动确认 ----

  @TestFactory
  Stream<DynamicTest> confirmationWarningsRetained() {
    return Stream.of(
        caseTest("D03-B1 警告 CROSS_TYPE_ATTACK 保留且不自动视作确认", () -> {
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-06"), targetProp("P-01"));
          var normalized = assertNormalized(context(), candidate,
              "A(p6, p1)", 1, List.of(Warning.CROSS_TYPE_ATTACK));
          assertNull(normalized.relation().exceptionReason(), "警告不得被自动写成人工确认");
          assertOperands(normalized.relation(), sourceProp("P-06"), targetProp("P-01"));
        }),
        caseTest("D03-B1 警告 UNUSUAL_SUPPORT 保留且不自动视作确认", () -> {
          Relation candidate =
              relation("R-01", RelationKind.S, sourceProp("P-05"), targetProp("P-06"));
          var normalized = assertNormalized(context(), candidate,
              "S(p5, p6)", 1, List.of(Warning.UNUSUAL_SUPPORT));
          assertNull(normalized.relation().exceptionReason(), "警告不得被自动写成人工确认");
          assertOperands(normalized.relation(), sourceProp("P-05"), targetProp("P-06"));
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

  private static RelationNormalizer.Normalized assertNormalized(
      Context context, Relation candidate, String expectedExpression,
      int expectedDepth, List<Warning> expectedWarnings) {
    Context contextBefore = copy(context);
    Relation candidateBefore = copy(candidate);

    Result direct = RelationValidator.validateCreate(copy(context), copy(candidate));
    Accepted accepted = assertInstanceOf(Accepted.class, direct,
        "合法夹具须先通过 RelationValidator.validateCreate：" + direct);

    RelationNormalizer.Result result = RelationNormalizer.normalize(context, candidate);
    RelationNormalizer.Normalized normalized = assertInstanceOf(
        RelationNormalizer.Normalized.class, result,
        "合法候选应返回 Normalized，拒绝或缺失不得视为成功：" + result);

    assertEquals(expectedExpression, normalized.expression(), "表达式须按结构逐字生成");
    assertEquals(expectedWarnings, normalized.warnings(), "警告须原样保留，不得自动确认或丢弃");
    assertEquals(expectedDepth, normalized.depth(), "深度须原样保留");
    assertEquals(accepted.warnings(), normalized.warnings(),
        "规范化结果的警告须与 validateCreate 一致");
    assertEquals(accepted.depth(), normalized.depth(),
        "规范化结果的深度须与 validateCreate 一致");

    assertNotNull(normalized.relation(), "Normalized 必须提供可保存的规范化关系纯值");
    assertEquals(candidate.id(), normalized.relation().id(), "稳定关系 ID 不得改写");
    assertEquals(candidate.scope(), normalized.relation().scope(), "归属文书与 pRev 不得改写");
    assertEquals(candidate.kind(), normalized.relation().kind(), "关系类型不得改写");
    assertEquals(candidate.exceptionReason(), normalized.relation().exceptionReason(),
        "例外理由不得改写或自动补写");
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.relation().operands().clear(), "规范化操作数列表必须不可修改");
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.warnings().clear(), "规范化警告列表必须不可修改");
    assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
    return normalized;
  }

  private static RelationValidator.Rejected assertRejectedLikeValidator(
      Context context, Relation candidate, ErrorCode expectedCode, Operand expectedOperand) {
    Context contextBefore = copy(context);
    Relation candidateBefore = copy(candidate);

    Result direct = RelationValidator.validateCreate(copy(context), copy(candidate));
    RelationValidator.Rejected expected = assertInstanceOf(RelationValidator.Rejected.class, direct,
        "拒绝夹具须由 RelationValidator.validateCreate 拒绝：" + direct);

    RelationNormalizer.Result result = RelationNormalizer.normalize(context, candidate);
    RelationNormalizer.Rejected rejected = assertInstanceOf(
        RelationNormalizer.Rejected.class, result,
        "拒绝不得产出可保存的成功结果：" + result);
    assertNotNull(rejected.rejection(), "Rejected 必须保留 validateCreate 的拒绝结果");
    assertEquals(expected, rejected.rejection(),
        "拒绝须原样保留错误码、消息、定位、引用路径与依赖集合");
    assertEquals(expectedCode, rejected.rejection().errorCode(), "错误码不符");
    assertEquals(expectedOperand, rejected.rejection().operand(), "定位操作数不符");
    assertNotNull(rejected.rejection().message(), "拒绝结果必须包含消息");
    assertFalse(rejected.rejection().message().isBlank(), "拒绝消息不得为空白");
    assertInputsUnchanged(context, contextBefore, candidate, candidateBefore);
    return rejected.rejection();
  }

  private static void assertOperands(Relation relation, Operand... expected) {
    assertEquals(List.of(expected), relation.operands(),
        "规范化操作数须保留稳定 ID/角色/类型并按位次排列");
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
        "候选关系操作数列表必须不可修改");
  }
}
