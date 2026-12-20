package cn.edu.nju.legalargument.relationrender;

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

/** 独立复验补充：环路径边校验、共享无环子图、同类型/例外对照、反向端点、分叉删除与创建入口环。 */
class RelationGrammarBoundaryRegressionTest {

  private static final String CONFLICT_MUST_REPORT = "要求二选一或提供面向裁定者的例外理由";

  @TestFactory
  Stream<DynamicTest> ncR01ThreeNodeDirectedCycle() {
    return Stream.of(
        caseTest("NC-R-01 三节点有向环返回闭合路径且每步为真实引用边", () -> {
          List<Relation> graph = List.of(
              relation("R-01", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2)),
              relation("R-02", RelationKind.M, sourceRel("R-03"), targetProp("P-02")),
              relation("R-03", RelationKind.S, sourceRel("R-01"), targetProp("P-04")));
          List<Relation> before = List.copyOf(graph);
          Rejected rejected =
              assertRejected(RelationValidator.checkCycles(graph), ErrorCode.VALIDATION_FAILED);
          assertClosedCyclePath(rejected.path(), graph, "R-01", "R-02", "R-03");
          assertEquals(before, graph, "输入关系图不得被修改");
        }),
        caseTest("NC-R-01 无环共享子图不被误判为环", () -> {
          List<Relation> graph = List.of(
              relation("R-01", RelationKind.S, sourceRel("R-03"), targetProp("P-03")),
              relation("R-02", RelationKind.S, sourceRel("R-03"), targetProp("P-04")),
              relation("R-03", RelationKind.M, sourceRel("R-04"), targetProp("P-02")),
              relation("R-04", RelationKind.J,
                  memberProp("P-01", 1), memberProp("P-05", 2)));
          List<Relation> before = List.copyOf(graph);
          assertAccepted(RelationValidator.checkCycles(graph));
          assertEquals(before, graph, "输入关系图不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR10SameTypeAttackControl() {
    return Stream.of(
        caseTest("NC-R-09/10 合法对照 同类型 SF 命题间 A 通过", () -> {
          Context context = context();
          Context contextBefore = copy(context);
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09/10 合法对照 同类型 SM 命题间 A 通过", () -> {
          Context context = context();
          Context contextBefore = copy(context);
          Relation candidate =
              relation("R-01", RelationKind.A, sourceProp("P-04"), targetProp("P-05"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR09SameEndpointExceptionControl() {
    return Stream.of(
        caseTest("NC-R-09 合法对照 已有 A 时带非空例外理由的同端 S 通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.S, "裁定者已确认保留例外理由",
              sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09 合法对照 同类型命题同端带非空例外理由的 A 通过", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.A, "有面向裁定者的例外理由",
              sourceProp("P-01"), targetProp("P-03"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09 同端 S/A 冲突且例外理由仅含制表换行被拒绝", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.A, "\t\n ",
              sourceProp("P-01"), targetProp("P-03"));
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位已有 S 关系：" + rejected);
          assertTrue(rejected.message().contains(CONFLICT_MUST_REPORT),
              "提示须包含契约要求：" + CONFLICT_MUST_REPORT + "；实际：" + rejected.message());
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR08ReverseEndpointsRegression() {
    return Stream.of(
        caseTest("NC-R-08 反向端点 S 不与既有 S 判为同向重复", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09 反向端点 A 不与既有 S 判为同端冲突", () -> {
          Relation existing = relation(
              "R-01", RelationKind.S, sourceProp("P-01"), targetProp("P-03"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.A, sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-09 反向端点 S 不与既有 A 判为同端冲突", () -> {
          Relation existing = relation(
              "R-01", RelationKind.A, sourceProp("P-01"), targetProp("P-03"));
          Context context = context(existing);
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.S, sourceProp("P-03"), targetProp("P-01"));
          Relation candidateBefore = copy(candidate);
          assertAccepted(RelationValidator.validateCreate(context, candidate));
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR12BranchingDeleteDependencies() {
    return Stream.of(
        caseTest("NC-R-12 分叉删除依赖分别返回直接与传递集合并拒绝", () -> {
          Relation m = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Relation s1 = relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Relation s2 = relation("R-03", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          Relation a1 = relation("R-04", RelationKind.A, sourceProp("P-04"), targetRel("R-02"));
          Relation a2 = relation("R-05", RelationKind.A, sourceProp("P-03"), targetRel("R-03"));
          Context context = context(m, s1, s2, a1, a2);
          Context contextBefore = copy(context);
          Rejected rejected = assertRejected(
              RelationValidator.validateDelete(context, "R-01"), ErrorCode.VALIDATION_FAILED);
          assertEquals(Set.of("R-02", "R-03"), rejected.direct(),
              "直接依赖应仅为 R-02、R-03：" + rejected);
          assertEquals(Set.of("R-04", "R-05"), rejected.transitive(),
              "传递依赖应仅为 R-04、R-05：" + rejected);
          assertEquals(contextBefore, context, "拒绝删除后上下文不得被修改");
        }),
        caseTest("NC-R-12 合法对照 删除分叉图中未被引用的分支叶子通过", () -> {
          Relation m = relation("R-01", RelationKind.M, sourceProp("P-01"), targetProp("P-02"));
          Relation s1 = relation("R-02", RelationKind.S, sourceRel("R-01"), targetProp("P-03"));
          Relation s2 = relation("R-03", RelationKind.S, sourceRel("R-01"), targetProp("P-04"));
          Relation a1 = relation("R-04", RelationKind.A, sourceProp("P-04"), targetRel("R-02"));
          Relation a2 = relation("R-05", RelationKind.A, sourceProp("P-03"), targetRel("R-03"));
          Context context = context(m, s1, s2, a1, a2);
          Context contextBefore = copy(context);
          assertAccepted(RelationValidator.validateDelete(context, "R-05"));
          assertEquals(contextBefore, context, "上下文不得被修改");
        }));
  }

  @TestFactory
  Stream<DynamicTest> ncR01CreateEntryCycleRegression() {
    return Stream.of(
        caseTest("NC-R-01 创建入口自引用 S 关系被拒绝并返回闭合路径", () -> {
          Context context = context();
          Context contextBefore = copy(context);
          Relation candidate =
              relation("R-01", RelationKind.S, sourceRel("R-01"), targetProp("P-02"));
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-01", rejected.relationId(), "应定位候选关系：" + rejected);
          assertClosedCyclePath(rejected.path(), "R-01");
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
        }),
        caseTest("NC-R-01 创建入口自引用 J 成员关系被拒绝并返回闭合路径", () -> {
          Context context = context();
          Context contextBefore = copy(context);
          Relation candidate = relation(
              "R-02", RelationKind.J, memberRel("R-02", 1), memberProp("P-03", 2));
          Relation candidateBefore = copy(candidate);
          Rejected rejected = assertRejected(
              RelationValidator.validateCreate(context, candidate), ErrorCode.VALIDATION_FAILED);
          assertEquals("R-02", rejected.relationId(), "应定位候选关系：" + rejected);
          assertClosedCyclePath(rejected.path(), "R-02");
          assertEquals(contextBefore, context, "上下文不得被修改");
          assertEquals(candidateBefore, candidate, "候选关系不得被修改");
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
