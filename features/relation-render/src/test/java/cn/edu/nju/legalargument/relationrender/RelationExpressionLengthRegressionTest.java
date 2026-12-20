package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationNormalizer.Normalized;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Context;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Operand;
import cn.edu.nju.legalargument.relationrender.RelationValidator.OperandKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Proposition;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Relation;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Role;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.function.Executable;
import org.opentest4j.AssertionFailedError;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

/**
 * D03-B1.1 独立回归：F6 表达式完整展开与渲染输入 Schema 的 maxLength 兼容性。
 *
 * <p>依据与实测边界：
 * - 指南 v1.2 §5.1.2(4)、表 7 与 relation-grammar.json（J(p1, p2, ..., pn)、NT 展开、P-03）；
 * - 设计 V5.0 §4.4.1、§4.8.1（递归结构，表达式持久化前由结构生成）；
 * - contracts/relation-render/render-input.schema.json：relation 节点 expression maxLength=2000、label maxLength=200；
 * - 设计 §6.8.1 仅约束关系/操作数归属，未规定表达式长度；当前仓库无 SQL/持久化层实现；export-spec.json
 *   要求导出读取已存表达式且不重新格式化，未给独立长度上限。
 *
 * <p>本测试只用 J 关系（纯命题成员，按显示号升序展开）验证真实 normalize 结果：
 * - 显示号 1..400 连续 -> 完整展开恰为 2293 字符（> Schema 2000，但 F6 不得拒绝、截断或置空）；
 * - 显示号 1..351 连续 -> 真实 normalize 结果恰为 1999 字符（边界内）；352 连续 -> 2005 字符（跨界）；
 * - 为精确命中真实 normalize 的 2000/2001 字符边界，使用非连续显示号夹具（1..350 + 1000 / + 10000），
 *   属真实 normalize 结果而非 Schema 样例；
 * - 另由程序构造精确 1999/2000/2001 字符的 Schema 样例字符串，仅用于核对契约 maxLength 边界，不冒充
 *   F6 normalize 输出。
 *
 * <p>该长度缺口需要丁与乙确认跨域处理规则后再改契约或实现；本测试不修改 Schema，也不把渲染上限
 * 变为 F6 拒绝条件。
 */
class RelationExpressionLengthRegressionTest {

  private static final Scope SCOPE = new Scope("doc-length-regression", "P-01");

  // ---- 一、真实 normalize 的完整展开与字符边界 ----

  @TestFactory
  Stream<DynamicTest> realNormalizeLengthBoundaries() {
    return Stream.of(
        caseTest("D03-B1.1-L01 J(p1..p400) 真实normalize完整展开2293字符且不拒绝不截断不置空", () -> {
          List<Proposition> props = sequential(400, "P");
          Context context = new Context(SCOPE, props, List.of());
          Relation candidate = jointOfAll("R-400", props);
          Normalized normalized = normalizeOk(context, candidate);

          String expected = jExpression(range(1, 400));
          assertEquals(2293, expected.length(), "J(p1, ..., p400) 预期长度须为 2293");
          assertEquals(expected, normalized.expression(),
              "400 成员表达式必须完整展开，不得静默截断、省略号或置 null");
          assertEquals(2293, normalized.expression().length());
          assertFalse(normalized.expression().contains("…"));
          assertFalse(normalized.expression().contains("..."));
          assertTrue(normalized.expression().startsWith("J(p1, p2, "));
          assertTrue(normalized.expression().endsWith("p399, p400)"));

          assertEquals(400, normalized.relation().operands().size(),
              "规范化关系须保留全部 400 个稳定引用");
          assertEquals(new Operand(Role.MEMBER, OperandKind.PROPOSITION, "P-1", 1),
              normalized.relation().operands().getFirst());
          assertEquals(new Operand(Role.MEMBER, OperandKind.PROPOSITION, "P-400", 400),
              normalized.relation().operands().getLast());
          assertEquals(List.of(), normalized.warnings(),
              "长度不得产生渲染域以外的新警告或拒绝");
          assertEquals(1, normalized.depth());
        }),
        caseTest("D03-B1.1-L02 连续显示号1..351 真实normalize恰为1999字符边界内", () -> {
          List<Proposition> props = sequential(351, "A");
          Normalized normalized = normalizeOk(
              new Context(SCOPE, props, List.of()), jointOfAll("R-351", props));
          String expected = jExpression(range(1, 351));
          assertEquals(1999, expected.length());
          assertEquals(expected, normalized.expression(),
              "J(p1..p351) 是自然连续显示号的真实 normalize 结果");
          assertEquals(1999, normalized.expression().length());
          assertTrue(normalized.expression().endsWith("p350, p351)"));
        }),
        caseTest("D03-B1.1-L03 连续显示号1..352 真实normalize为2005字符越过2000边界", () -> {
          List<Proposition> props = sequential(352, "B");
          Normalized normalized = normalizeOk(
              new Context(SCOPE, props, List.of()), jointOfAll("R-352", props));
          String expected = jExpression(range(1, 352));
          assertEquals(2005, expected.length(),
              "连续显示号从 351 增至 352 长度由 1999 跳到 2005，无法恰好命中 2000/2001");
          assertEquals(expected, normalized.expression());
          assertEquals(2005, normalized.expression().length());
          assertTrue(normalized.expression().endsWith("p351, p352)"));
          assertInstanceOf(Normalized.class, normalized,
              "超过渲染 Schema 上限仍应是成功的 Normalized 领域结果");
        }),
        caseTest("D03-B1.1-L04 非连续显示号夹具 真实normalize精确得到2000字符", () -> {
          List<Proposition> props = sequential(350, "C");
          props.add(new Proposition("C-1000", SCOPE, "SF", 1000));
          Normalized normalized = normalizeOk(
              new Context(SCOPE, props, List.of()), jointOfAll("R-2000", props));
          String expected = jExpression(withTail(350, 1000));
          assertEquals(2000, expected.length(), "真实 normalize 结果须精确为 2000 字符");
          assertEquals(expected, normalized.expression());
          assertEquals(2000, normalized.expression().length());
          assertTrue(normalized.expression().endsWith("p350, p1000)"));
        }),
        caseTest("D03-B1.1-L05 非连续显示号夹具 真实normalize精确得到2001字符", () -> {
          List<Proposition> props = sequential(350, "D");
          props.add(new Proposition("D-10000", SCOPE, "SF", 10000));
          Normalized normalized = normalizeOk(
              new Context(SCOPE, props, List.of()), jointOfAll("R-2001", props));
          String expected = jExpression(withTail(350, 10000));
          assertEquals(2001, expected.length(), "真实 normalize 结果须精确为 2001 字符");
          assertEquals(expected, normalized.expression());
          assertEquals(2001, normalized.expression().length());
          assertTrue(normalized.expression().endsWith("p350, p10000)"));
        }));
  }

  // ---- 二、Schema 样例边界与契约 maxLength ----

  @TestFactory
  Stream<DynamicTest> renderInputSchemaCompatibilityEvidence() {
    return Stream.of(
        caseTest("D03-B1.1-L06 Schema样例精确1999/2000/2001 对照expression maxLength=2000", () -> {
          String schema = readContract("render-input.schema.json");
          int maxLength = schemaMaxLength(schema, "expression");
          assertEquals(2000, maxLength, "render-input.schema.json 的 expression maxLength 须为 2000");

          String sample1999 = schemaExpressionSample(1999);
          String sample2000 = schemaExpressionSample(2000);
          String sample2001 = schemaExpressionSample(2001);
          assertEquals(1999, sample1999.length(), "Schema 样例须精确为 1999 字符");
          assertEquals(2000, sample2000.length(), "Schema 样例须精确为 2000 字符");
          assertEquals(2001, sample2001.length(), "Schema 样例须精确为 2001 字符");
          assertTrue(sample1999.startsWith("J(p"));
          assertTrue(sample1999.endsWith(", p2)"));
          assertTrue(sample1999.length() <= maxLength, "1999 在 Schema 边界内");
          assertTrue(sample2000.length() <= maxLength, "2000 恰在 Schema 边界上");
          assertFalse(sample2001.length() <= maxLength, "2001 超出 Schema 边界");

          // 明确区分：以上三段是程序构造的 Schema 样例（仅验长度边界），以下为真实 normalize 结果。
          List<Proposition> props1999 = sequential(351, "E");
          Normalized real1999 = normalizeOk(
              new Context(SCOPE, props1999, List.of()), jointOfAll("R-E351", props1999));
          List<Proposition> props2000 = sequential(350, "F");
          props2000.add(new Proposition("F-1000", SCOPE, "SF", 1000));
          Normalized real2000 = normalizeOk(
              new Context(SCOPE, props2000, List.of()), jointOfAll("R-F2000", props2000));
          List<Proposition> props2001 = sequential(350, "G");
          props2001.add(new Proposition("G-10000", SCOPE, "SF", 10000));
          Normalized real2001 = normalizeOk(
              new Context(SCOPE, props2001, List.of()), jointOfAll("R-G2001", props2001));
          List<Proposition> props400 = sequential(400, "H");
          Normalized real2293 = normalizeOk(
              new Context(SCOPE, props400, List.of()), jointOfAll("R-H400", props400));

          assertEquals(1999, real1999.expression().length());
          assertEquals(2000, real2000.expression().length());
          assertEquals(2001, real2001.expression().length());
          assertEquals(2293, real2293.expression().length());

          assertTrue(real1999.expression().length() <= maxLength,
              "真实 normalize 1999 字符在 Schema 边界内");
          assertTrue(real2000.expression().length() <= maxLength,
              "真实 normalize 2000 字符恰在 Schema 边界上");
          assertFalse(real2001.expression().length() <= maxLength,
              "真实 normalize 2001 字符超出 Schema 边界（需丁/乙确认处理规则）");
          assertFalse(real2293.expression().length() <= maxLength,
              "真实 normalize J(p1..p400) 2293 字符超出 Schema 2000 上限 293 字符");
        }),
        caseTest("D03-B1.1-L07 渲染Schema expression上限2000 label上限200 样例label等于expression", () -> {
          String schema = readContract("render-input.schema.json");
          assertEquals(2000, schemaMaxLength(schema, "expression"));
          assertEquals(200, schemaMaxLength(schema, "label"),
              "relation 节点 label 的 Schema 上限为 200；若渲染器以 label 承载完整表达式更易超限");
          String sample = readContract("samples", "render-input.sample.json");
          Matcher matcher = Pattern.compile(
              "\"kind\"\\s*:\\s*\"RELATION\"[^}]*\"label\"\\s*:\\s*\"([^\"]*)\""
                  + "[^}]*\"expression\"\\s*:\\s*\"([^\"]*)\"")
              .matcher(sample);
          assertTrue(matcher.find(), "已签收样例应包含 RELATION 节点的 label 与 expression");
          assertEquals("S(p1, p2)", matcher.group(1));
          assertEquals(matcher.group(1), matcher.group(2),
              "已签收样例中关系节点 label 与 expression 相同");
        }));
  }

  // ---- 三、历史引用与完整展开边界 ----

  @TestFactory
  Stream<DynamicTest> historicalLongExpressionBoundary() {
    return Stream.of(
        caseTest("D03-B1.1-L08 历史400成员内层关系完整展开不截断且历史操作数不改写", () -> {
          List<Proposition> props = new ArrayList<>(sequential(400, "K"));
          props.add(new Proposition("K-401", SCOPE, "GM-L", 401));
          List<Operand> historicalOperands = new ArrayList<>();
          for (int i = 400; i >= 1; i--) {
            historicalOperands.add(new Operand(
                Role.MEMBER, OperandKind.PROPOSITION, "K-" + i, 401 - i));
          }
          Relation history = new Relation(
              "R-HIST", SCOPE, RelationKind.J, historicalOperands, null);
          Context context = new Context(SCOPE, props, List.of(history));
          Relation candidate = new Relation("R-OUT", SCOPE, RelationKind.M, List.of(
              new Operand(Role.SOURCE, OperandKind.RELATION, "R-HIST", 1),
              new Operand(Role.TARGET, OperandKind.PROPOSITION, "K-401", 2)), null);

          Normalized normalized = normalizeOk(context, candidate);
          String expected = "M(" + jExpression(range(1, 400)) + ", p401)";
          assertEquals(2302, expected.length());
          assertEquals(expected, normalized.expression(),
              "外层 M 须递归完整展开历史 J，不截断、不重排历史持久化操作数");
          assertEquals(2302, normalized.expression().length());
          assertEquals(2, normalized.depth());
          assertEquals(List.of(), normalized.warnings());
          assertEquals(historicalOperands, history.operands(),
              "历史未排序 400 成员内层关系的原始操作数与位次不得被改写");
          assertTrue(normalized.expression().contains("p1, p2, ")
                  && normalized.expression().contains("p399, p400), p401)"));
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

  private static Proposition proposition(String id, String typeCode, int displayNo) {
    return new Proposition(id, SCOPE, typeCode, displayNo);
  }

  private static List<Proposition> sequential(int count, String prefix) {
    List<Proposition> props = new ArrayList<>(count);
    for (int i = 1; i <= count; i++) {
      props.add(proposition(prefix + "-" + i, "SF", i));
    }
    return props;
  }

  /** 逆序输入并保留 ordinal 1..n，确保 normalize 需按显示号排序后再展开。 */
  private static Relation jointOfAll(String relationId, List<Proposition> props) {
    List<Operand> operands = new ArrayList<>(props.size());
    for (int i = 0; i < props.size(); i++) {
      Proposition p = props.get(props.size() - 1 - i);
      operands.add(new Operand(Role.MEMBER, OperandKind.PROPOSITION, p.id(), i + 1));
    }
    return new Relation(relationId, SCOPE, RelationKind.J, operands, null);
  }

  private static List<Integer> range(int fromInclusive, int toInclusive) {
    List<Integer> values = new ArrayList<>();
    for (int i = fromInclusive; i <= toInclusive; i++) values.add(i);
    return values;
  }

  private static List<Integer> withTail(int baseCount, int tailDisplayNo) {
    List<Integer> values = new ArrayList<>(range(1, baseCount));
    values.add(tailDisplayNo);
    return values;
  }

  private static String jExpression(List<Integer> displayNos) {
    StringBuilder text = new StringBuilder("J(");
    for (int i = 0; i < displayNos.size(); i++) {
      if (i > 0) text.append(", ");
      text.append('p').append(displayNos.get(i));
    }
    return text.append(')').toString();
  }

  /** 仅用于 Schema maxLength 边界的合成样例，不宣称是 F6 normalize 输出。 */
  private static String schemaExpressionSample(int length) {
    String prefix = "J(p";
    String suffix = ", p2)";
    int digits = length - prefix.length() - suffix.length();
    assertTrue(digits >= 1, "长度不足以构造 Schema 样例：" + length);
    return prefix + "1".repeat(digits) + suffix;
  }

  private static Path contractPath(String... parts) {
    for (Path base : List.of(Path.of("..", "..", "contracts", "relation-render"),
        Path.of("contracts", "relation-render"))) {
      Path path = base;
      for (String part : parts) path = path.resolve(part);
      if (Files.isRegularFile(path)) return path;
    }
    throw new AssertionError("找不到契约文件 " + String.join("/", parts)
        + "；user.dir=" + Path.of("").toAbsolutePath());
  }

  private static String readContract(String... parts) throws Exception {
    return Files.readString(contractPath(parts), StandardCharsets.UTF_8);
  }

  private static int schemaMaxLength(String schema, String property) {
    Pattern pattern = Pattern.compile(
        "\"" + Pattern.quote(property) + "\"\\s*:\\s*\\{[^}]*?\"maxLength\"\\s*:\\s*(\\d+)",
        Pattern.DOTALL);
    Matcher matcher = pattern.matcher(schema);
    assertTrue(matcher.find(), "Schema 未找到属性 " + property + " 的 maxLength");
    return Integer.parseInt(matcher.group(1));
  }

  private static Normalized normalizeOk(Context context, Relation candidate) {
    Context contextBefore = new Context(
        context.scope(), List.copyOf(context.propositions()), List.copyOf(context.existing()));
    Relation candidateBefore = new Relation(candidate.id(), candidate.scope(), candidate.kind(),
        List.copyOf(candidate.operands()), candidate.exceptionReason());

    Result direct = RelationValidator.validateCreate(
        new Context(context.scope(), context.propositions(), context.existing()),
        new Relation(candidate.id(), candidate.scope(), candidate.kind(),
            candidate.operands(), candidate.exceptionReason()));
    Accepted accepted = assertInstanceOf(Accepted.class, direct,
        "长度夹具须先通过 RelationValidator.validateCreate：" + direct);

    RelationNormalizer.Result result = RelationNormalizer.normalize(context, candidate);
    Normalized normalized = assertInstanceOf(Normalized.class, result,
        "F6 长度处理不得因渲染上限拒绝合法候选：" + result);
    assertEquals(accepted.warnings(), normalized.warnings());
    assertEquals(accepted.depth(), normalized.depth());
    assertEquals(candidateBefore, candidate, "候选关系不得被修改");
    assertEquals(contextBefore, context, "上下文不得被修改");
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.relation().operands().clear(), "规范化操作数列表必须不可修改");
    assertThrows(UnsupportedOperationException.class,
        () -> normalized.warnings().clear(), "警告列表必须不可修改");
    return normalized;
  }
}
