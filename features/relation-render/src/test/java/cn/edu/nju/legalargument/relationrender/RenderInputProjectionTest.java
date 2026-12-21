package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutNode;
import cn.edu.nju.legalargument.relationrender.RenderInput.NodeKind;
import cn.edu.nju.legalargument.relationrender.RenderInput.View;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Element;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Issue;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.IssueKind;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Projected;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.RelationEntry;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Snapshot;
import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * F8-A 业务快照 → 渲染输入投影（FR-F8-01～04、07、09）先红测试与接口约定。
 *
 * <p>约定入口：{@code RenderInputProjection.project(Snapshot)}、{@code project(Snapshot, View)}、
 * {@code projectFormal(Snapshot)} 与 {@code diagnose(RenderInput)}。
 *
 * <ul>
 *   <li>输入 {@link Snapshot}：同工作项、同文书、同 pRev 的权威快照。要素携带稳定 {@code id}、
 *       原文顺序 {@code sourceOrder}、显示号 {@code displayNo}、类型编码；关系携带 F6 既有
 *       {@link RelationValidator.Relation} 与已存表达式原串 {@code savedExpression}（原样保留，不重算）。
 *       业务版本 {@code gRev/dRev/rRev/finalId}、定稿状态 {@code finalized} 与时间 {@code generatedAt}
 *       全部由调用方显式提供，不读取本机当前时间。
 *   <li>输出 {@code RenderInput} 记录字段名与 {@code render-input.schema.json} 一一对应，禁止扩展字段；
 *       坐标、尺寸、图层、折叠可见性只进 {@code ArgumentGraphLayout} 布局结果，不写入渲染输入。
 *   <li>投影拒绝使用内部领域诊断 {@link IssueKind}，不新增公共错误码/HTTP API；{@code Issue.targetId}
 *       为重复 ID、出错关系 ID 或诊断失败的边 ID，消息含定位信息（关系级诊断消息须包含相关操作数 ID）；
 *       视图/未定稿/缺版本/结构环等全局拒绝的 targetId 为 null。{@code diagnose(RenderInput)} 只做
 *       渲染输入自身的结构/语义诊断（重复/悬空/非命题端点/角色位次/表达式缺失），不替代投影与门禁。
 *   <li>确定性排序：不依赖输入容器顺序。要素节点按 {@code (sourceOrder, displayNo, id)} 升序，
 *       关系节点随后按稳定关系 ID 升序；结构边按所属关系节点顺序、再按 ordinal 升序（S/A/M 即
 *       SOURCE=1、TARGET=2，J/I 为 MEMBER 1..n）。同层排序使用显式 sourceOrder，displayNo 只作标签。
 *   <li>预览（{@code finalized=false}）：{@code preview=true}、{@code rRev=null}、{@code finalId=null}、
 *       {@code exportReady=false}；显式正式请求未定稿必须拒绝（{@link IssueKind#NOT_FINALIZED}）。
 *       已定稿但缺正式版本或有结构环时不得 {@code exportReady=true}，显式正式请求拒绝。
 *   <li>语义结构环（S/A/M 方向成环）：仍输出供高亮的模型，{@code cycle} 含环上业务节点 ID，
 *       {@code warnings} 含“结构存在循环，请检查关系方向”，{@code exportReady=false}；
 *       嵌套引用环（关系操作数互相引用）属无效结构，直接拒绝（{@link IssueKind#REFERENCE_CYCLE}）。
 * </ul>
 */
class RenderInputProjectionTest {

  private static List<String> components(Class<?> type) {
    return Arrays.stream(type.getRecordComponents()).map(RecordComponent::getName).toList();
  }

  private static void assertNoIssue(RenderInputProjection.Result result, IssueKind kind) {
    if (result instanceof RenderInputProjection.Rejected rejected) {
      assertTrue(rejected.issues().stream().noneMatch(issue -> issue.kind() == kind),
          "不应出现 " + kind + "，实际=" + rejected.issues());
    }
  }

  private static List<RenderInputProjection.Issue> issuesOf(RenderInputProjection.Result result) {
    return rejected(result).issues();
  }

  @Test
  void schemaRecordShapeMatchesRenderInputContract() {
    assertEquals(
        List.of("schemaVersion", "meta", "view", "nodes", "edges", "cycle", "warnings"),
        components(RenderInput.class));
    assertEquals(
        List.of("workId", "caseNo", "pRev", "rRev", "finalId", "gRev", "dRev", "exportReady",
            "preview", "generatedAt"),
        components(RenderInput.Meta.class));
    assertEquals(
        List.of("id", "kind", "label", "typeCode", "displayNo", "relationKind", "symbol",
            "expression", "collapsed"),
        components(RenderInput.Node.class));
    assertEquals(List.of("id", "from", "to", "role", "ordinal"),
        components(RenderInput.Edge.class));
    assertEquals(List.of("code", "message"), components(RenderInput.Warning.class));
    assertEquals(List.of("FULL", "COMPARISON", "PROPOSITION_ROUND"),
        Arrays.stream(View.values()).map(Enum::name).toList());
    assertEquals(List.of("PROPOSITION", "NON_PROPOSITION", "RELATION"),
        Arrays.stream(NodeKind.values()).map(Enum::name).toList());
    assertEquals(List.of("S", "A", "J", "M", "I"),
        Arrays.stream(RelationKind.values()).map(Enum::name).toList());
    assertEquals(List.of("SOURCE", "TARGET", "MEMBER"),
        Arrays.stream(Role.values()).map(Enum::name).toList());
  }

  @Test
  void projectsFinalizedSimpleSupportWithExactSchemaValues() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var input = projectOk(snapshot(elements, relations));

    assertTrue(RenderInputProjection.diagnose(input).isEmpty(),
        "合法投影结果应通过结构诊断，实际=" + RenderInputProjection.diagnose(input));
    assertEquals("1.0", input.schemaVersion());
    assertEquals(View.FULL, input.view());
    assertEquals(new RenderInput.Meta(WORK_ID, CASE_NO, "P-03", R_REV, FINAL_ID, G_REV, D_REV,
        true, false, GENERATED_AT), input.meta());
    assertNull(input.cycle());
    assertTrue(input.warnings().isEmpty());

    assertEquals(List.of("P-01", "P-02", "R-01"),
        input.nodes().stream().map(RenderInput.Node::id).toList());

    var p1 = inputNode(input, "P-01");
    assertEquals(NodeKind.PROPOSITION, p1.kind());
    assertEquals("p1", p1.label());
    assertEquals("SM", p1.typeCode());
    assertEquals(1, p1.displayNo());
    assertNull(p1.relationKind());
    assertNull(p1.symbol());
    assertNull(p1.expression());
    assertFalse(p1.collapsed());

    var p2 = inputNode(input, "P-02");
    assertEquals("p2", p2.label());
    assertEquals("GM-L", p2.typeCode());
    assertEquals(2, p2.displayNo());

    var rel = inputNode(input, "R-01");
    assertEquals(NodeKind.RELATION, rel.kind());
    assertEquals("S(p1, p2)", rel.label());
    assertNull(rel.typeCode());
    assertNull(rel.displayNo());
    assertEquals(RelationKind.S, rel.relationKind());
    assertEquals("●", rel.symbol());
    assertEquals("S(p1, p2)", rel.expression());
    assertFalse(rel.collapsed());

    assertEquals(2, input.edges().size());
    var source = inputEdge(input, "R-01", "P-01", Role.SOURCE);
    var target = inputEdge(input, "R-01", "P-02", Role.TARGET);
    assertEquals(1, source.ordinal());
    assertEquals(2, target.ordinal(), "schema 规定 S/A/M 的 SOURCE 位次 1、TARGET 位次 2");
    assertEquals(2, input.edges().stream().map(RenderInput.Edge::id).distinct().count());
    for (var edge : input.edges()) {
      assertNotNull(edge.id());
      assertFalse(edge.id().isBlank());
      assertTrue(edge.id().length() <= 80);
      assertNotNull(inputNode(input, edge.from()));
      assertNotNull(inputNode(input, edge.to()));
    }
  }

  @Test
  void normativeSampleUsesOrdinalTwoAndOriginalContractSampleIsDiagnosed() throws Exception {
    String sample = contractText("samples", "render-input.sample.json");
    String schema = contractText("render-input.schema.json");
    assertTrue(schema.contains("SOURCE=1、TARGET=2"),
        "Schema 应继续声明 SOURCE=1、TARGET=2 位次约定");

    var block = Pattern.compile("\\{[^{}]*\"role\"\\s*:\\s*\"TARGET\"[^{}]*\\}", Pattern.DOTALL)
        .matcher(sample);
    assertTrue(block.find(), "公共样例应仍含 TARGET 结构边");
    assertTrue(Pattern.compile("\"ordinal\"\\s*:\\s*1\\b").matcher(block.group()).find(),
        "记录在案：公共样例 TARGET.ordinal=1 与 Schema 描述冲突，初始测试须继续检出该差异");

    // 原样例的等价模型：TARGET.ordinal=1，应被诊断而不是静默接受或改写公共样例。
    var bad = new RenderInput("1.0",
        new RenderInput.Meta("w_2026_001", CASE_NO, "P-03", "R-01", "F-0001", "gRev-v1.2",
            "dRev-0001", true, false, GENERATED_AT),
        View.FULL,
        List.of(
            new RenderInput.Node("p_0001", NodeKind.PROPOSITION, "p1", "GM-L", 1, null, null,
                null, false),
            new RenderInput.Node("p_0002", NodeKind.PROPOSITION, "p2", "GM-L", 2, null, null,
                null, false),
            new RenderInput.Node("rel_0001", NodeKind.RELATION, "S(p1, p2)", null, null,
                RelationKind.S, "●", "S(p1, p2)", false)),
        List.of(
            new RenderInput.Edge("e_0001", "p_0001", "rel_0001", Role.SOURCE, 1),
            new RenderInput.Edge("e_0002", "p_0002", "rel_0001", Role.TARGET, 1)),
        null, List.of());
    var badIssues = RenderInputProjection.diagnose(bad);
    assertTrue(badIssues.stream().anyMatch(issue ->
            issue.kind() == IssueKind.INVALID_OPERAND && "e_0002".equals(issue.targetId())
                && issue.message() != null && !issue.message().isBlank()),
        "原样例的 TARGET.ordinal=1 应定位到 e_0002，实际=" + badIssues);

    // 独立修正夹具：不改 contracts 原文件，另存 TARGET.ordinal=2 的正例。
    String correctedText = resourceText("port17/render-input.sample.corrected.json");
    var correctedBlock = Pattern.compile("\\{[^{}]*\"role\"\\s*:\\s*\"TARGET\"[^{}]*\\}",
        Pattern.DOTALL).matcher(correctedText);
    assertTrue(correctedBlock.find(), "修正夹具应含 TARGET 结构边");
    assertTrue(Pattern.compile("\"ordinal\"\\s*:\\s*2\\b").matcher(correctedBlock.group()).find(),
        "修正夹具 TARGET.ordinal 应为 2");
    assertFalse(Pattern.compile("\"ordinal\"\\s*:\\s*1\\b").matcher(correctedBlock.group()).find(),
        "修正夹具不得保留 TARGET.ordinal=1");

    var corrected = new RenderInput("1.0", bad.meta(), View.FULL, bad.nodes(),
        List.of(
            new RenderInput.Edge("e_0001", "p_0001", "rel_0001", Role.SOURCE, 1),
            new RenderInput.Edge("e_0002", "p_0002", "rel_0001", Role.TARGET, 2)),
        null, List.of());
    assertTrue(RenderInputProjection.diagnose(corrected).isEmpty(),
        "修正夹具应通过诊断，实际=" + RenderInputProjection.diagnose(corrected));

    // 生成端正例：业务快照只给稳定 ID/角色，输出 TARGET.ordinal=2。
    var generated = projectOk(snapshot(
        List.of(
            new Element("p_0001", SCOPE, "GM-L", 1, 1),
            new Element("p_0002", SCOPE, "GM-L", 2, 2)),
        List.of(new RelationEntry(
            new Relation("rel_0001", SCOPE, RelationKind.S,
                List.of(new Operand(Role.SOURCE, OperandKind.PROPOSITION, "p_0001", 1),
                    new Operand(Role.TARGET, OperandKind.PROPOSITION, "p_0002", 2)), null),
            "S(p1, p2)"))));
    assertEquals(2, inputEdge(generated, "rel_0001", "p_0002", Role.TARGET).ordinal());
  }

  @Test
  void propagatesStoredExpressionVerbatimWithoutReformatting() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "GM-L", 2), el("P-03", "SF", 3));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S( p1 ,p2 )", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p9, p1)", src("P-02"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));

    var r1 = inputNode(input, "R-01");
    assertEquals("S( p1 ,p2 )", r1.expression());
    assertEquals("S( p1 ,p2 )", r1.label());
    var r2 = inputNode(input, "R-02");
    assertEquals("S(p9, p1)", r2.expression());
    assertEquals("S(p9, p1)", r2.label());
    assertEquals("P-01", inputEdge(input, "R-01", "P-01", Role.SOURCE).from());
    assertEquals("P-02", inputEdge(input, "R-01", "P-02", Role.TARGET).from());
    assertEquals("P-02", inputEdge(input, "R-02", "P-02", Role.SOURCE).from());
    assertEquals("P-03", inputEdge(input, "R-02", "P-03", Role.TARGET).from());
  }

  @Test
  void projectsAllSixNonPropositionTypesAsIsolatedNodes() {
    var elements = List.of(
        el("N-01", "IS", 1), el("N-02", "AS", 2), el("N-03", "SS", 3),
        el("N-04", "JG", 4), el("N-05", "JD", 5), el("N-06", "Non-O", 6));
    var input = projectOk(snapshot(elements, List.of()));
    assertEquals(6, input.nodes().size());
    assertTrue(input.edges().isEmpty());
    assertNull(input.cycle());
    var codes = List.of("IS", "AS", "SS", "JG", "JD", "Non-O");
    for (int i = 0; i < codes.size(); i++) {
      var node = inputNode(input, "N-0" + (i + 1));
      assertEquals(NodeKind.NON_PROPOSITION, node.kind());
      assertEquals(codes.get(i), node.typeCode());
      assertEquals("p" + (i + 1), node.label());
      assertEquals(i + 1, node.displayNo());
      assertNull(node.relationKind());
      assertNull(node.symbol());
      assertNull(node.expression());
      assertFalse(node.collapsed());
      assertTrue(input.edges().stream().noneMatch(edge ->
          edge.from().equals(node.id()) || edge.to().equals(node.id())),
          "非命题不得参与任何连线：" + node.id());
    }
  }

  @Test
  void projectsAllFiveRelationSymbolsAndMemberOrdinals() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GF", 4));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.A, "A(p3, p4)", src("P-03"), tgt("P-04")),
        ent("R-03", RelationKind.J, "J(p1, p2, p3)",
            mem("P-01", 1), mem("P-02", 2), mem("P-03", 3)),
        ent("R-04", RelationKind.M, "M(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-05", RelationKind.I, "I(p3, p4)", mem("P-03", 1), mem("P-04", 2)));
    var input = projectOk(snapshot(elements, relations));

    assertEquals("●", inputNode(input, "R-01").symbol());
    assertEquals("○", inputNode(input, "R-02").symbol());
    assertEquals("⊕", inputNode(input, "R-03").symbol());
    assertEquals("⊕", inputNode(input, "R-04").symbol());
    assertEquals("/", inputNode(input, "R-05").symbol());

    assertEquals(RelationKind.S, inputNode(input, "R-01").relationKind());
    assertEquals(RelationKind.A, inputNode(input, "R-02").relationKind());
    assertEquals(RelationKind.J, inputNode(input, "R-03").relationKind());
    assertEquals(RelationKind.M, inputNode(input, "R-04").relationKind());
    assertEquals(RelationKind.I, inputNode(input, "R-05").relationKind());

    for (String id : List.of("R-01", "R-02", "R-04")) {
      var sourceEdge = input.edges().stream().filter(edge ->
          edge.to().equals(id) && edge.role() == Role.SOURCE).findFirst().orElseThrow();
      var targetEdge = input.edges().stream().filter(edge ->
          edge.to().equals(id) && edge.role() == Role.TARGET).findFirst().orElseThrow();
      assertEquals(1, sourceEdge.ordinal());
      assertEquals(2, targetEdge.ordinal());
    }
    var jEdges = input.edges().stream().filter(edge -> edge.to().equals("R-03")).toList();
    assertEquals(List.of(1, 2, 3),
        jEdges.stream().map(RenderInput.Edge::ordinal).sorted().toList());
    assertTrue(jEdges.stream().allMatch(edge -> edge.role() == Role.MEMBER));
    var iEdges = input.edges().stream().filter(edge -> edge.to().equals("R-05")).toList();
    assertEquals(List.of(1, 2),
        iEdges.stream().map(RenderInput.Edge::ordinal).sorted().toList());
    assertTrue(iEdges.stream().allMatch(edge -> edge.role() == Role.MEMBER));
  }

  @Test
  void shuffledInputContainersProduceIdenticalProjectionAndLayout() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("N-01", "JG", 4));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p3)", mem("P-01", 1), mem("P-03", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p3), p2)", srcRel("R-01"), tgt("P-02")));
    var original = snapshot(elements, relations);

    var shuffledElements = new ArrayList<>(elements);
    java.util.Collections.reverse(shuffledElements);
    var shuffledRelations = new ArrayList<RelationEntry>();
    for (int i = relations.size() - 1; i >= 0; i--) {
      var entry = relations.get(i);
      var ops = new ArrayList<>(entry.relation().operands());
      java.util.Collections.reverse(ops);
      var relation = new Relation(entry.relation().id(), entry.relation().scope(),
          entry.relation().kind(), List.copyOf(ops), entry.relation().exceptionReason());
      shuffledRelations.add(new RelationEntry(relation, entry.savedExpression()));
    }
    var shuffled = snapshot(shuffledElements, shuffledRelations);

    var first = projectOk(original);
    var second = projectOk(shuffled);
    assertEquals(first, second, "打乱容器顺序但保留业务次序时投影应逐项一致");
    assertEquals(first, RenderInputProjection.project(original) instanceof Projected projected
        ? projected.input() : null);
    var firstLayout = layoutOk(first, VIEWPORT);
    var secondLayout = layoutOk(second, VIEWPORT);
    assertEquals(firstLayout, secondLayout, "打乱容器顺序时布局结果应逐项一致");
    assertEquals(firstLayout, layoutOk(first, VIEWPORT), "重复生成应稳定复现");
  }

  @Test
  void preservesStableIdentitySeparateFromDisplayNo() {
    var elements = List.of(
        el("P-9001", "SF", 7, 7), el("P-9002", "GM-L", 2, 8));
    var relations = List.of(ent("R-9001", RelationKind.S, "S(p7, p2)",
        src("P-9001"), tgt("P-9002")));
    var input = projectOk(snapshot(elements, relations));

    var p7 = inputNode(input, "P-9001");
    assertEquals("p7", p7.label());
    assertEquals(7, p7.displayNo());
    assertEquals("P-9001", p7.id());
    assertEquals("P-9001", inputEdge(input, "R-9001", "P-9001", Role.SOURCE).from());
    assertEquals("P-9002", inputEdge(input, "R-9001", "P-9002", Role.TARGET).from());
  }

  @Test
  void conflictsBetweenDisplayNoAndSourceOrderFollowExplicitSourceOrder() {
    // 待确认口径：布局与输出同层序以显式原文顺序 sourceOrder 为准，displayNo 仅作标签；
    // 契约 layout-rules 写“displayNo 升序”，schema 又写 displayNo“不作为排序键”，此处列待确认项。
    var elements = List.of(
        el("P-A", "SF", 1, 2),
        el("P-B", "GM-L", 2, 1));
    var input = projectOk(snapshot(elements, List.of()));
    assertEquals(List.of("P-B", "P-A"),
        input.nodes().stream().map(RenderInput.Node::id).toList());
    assertEquals("p2", inputNode(input, "P-B").label());
    assertEquals("p1", inputNode(input, "P-A").label());
    var layout = layoutOk(input, VIEWPORT);
    var layerZero = layout.nodes().stream().filter(node -> node.layer() == 0)
        .map(LayoutNode::id).toList();
    assertEquals(List.of("P-B", "P-A"), layerZero,
        "同层顺序按原文出现顺序 sourceOrder，而不是 displayNo 升序");
  }

  @Test
  void rejectsDuplicateElementRelationAndCrossNamespaceIds() {
    var duplicateElement = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "SF", 1), el("P-01", "GM-L", 2)), List.of()));
    assertTrue(hasIssue(duplicateElement, IssueKind.DUPLICATE_ID, "P-01"),
        "重复要素 ID 必须拒绝而不是静默覆盖，实际=" + duplicateElement);

    var duplicateRelation = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2)),
        List.of(
            ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
            ent("R-01", RelationKind.S, "S(p2, p1)", src("P-02"), tgt("P-01")))));
    assertTrue(hasIssue(duplicateRelation, IssueKind.DUPLICATE_ID, "R-01"),
        "重复关系 ID 必须拒绝，实际=" + duplicateRelation);

    var crossNamespace = RenderInputProjection.project(snapshot(
        List.of(el("X-01", "SF", 1), el("P-02", "GM-L", 2)),
        List.of(ent("X-01", RelationKind.S, "S(p1, p2)", src("X-01"), tgt("P-02")))));
    assertTrue(hasIssue(crossNamespace, IssueKind.DUPLICATE_ID, "X-01"),
        "要素与关系节点 ID 不得重名，实际=" + crossNamespace);
  }

  @Test
  void rejectsDanglingPropositionAndRelationOperands() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));

    var missingProp = RenderInputProjection.project(snapshot(elements,
        List.of(ent("R-01", RelationKind.S, "S(p1, p9)", src("P-01"), tgt("P-99")))));
    var propIssues = issuesOf(missingProp);
    assertTrue(propIssues.stream().anyMatch(issue ->
            issue.kind() == IssueKind.DANGLING_ENDPOINT && "R-01".equals(issue.targetId())
                && issue.message() != null && issue.message().contains("P-99")),
        "悬空命题端点应定位关系与缺失 ID，实际=" + propIssues);

    var missingRelation = RenderInputProjection.project(snapshot(elements,
        List.of(ent("R-01", RelationKind.S, "S(R-99, p2)", srcRel("R-99"), tgt("P-02")))));
    var relIssues = issuesOf(missingRelation);
    assertTrue(relIssues.stream().anyMatch(issue ->
            issue.kind() == IssueKind.DANGLING_ENDPOINT && "R-01".equals(issue.targetId())
                && issue.message() != null && issue.message().contains("R-99")),
        "悬空关系端点应定位关系与缺失 ID，实际=" + relIssues);
  }

  @Test
  void rejectsCrossVersionAndCrossDocumentSnapshotEntries() {
    var crossRevElement = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "SF", 1), elIn(OTHER_REV_SCOPE, "P-02", "GM-L", 2, 2)),
        List.of()));
    assertTrue(hasIssue(crossRevElement, IssueKind.CROSS_VERSION, "P-02"),
        "跨 pRev 要素必须拒绝，实际=" + crossRevElement);

    var crossDocElement = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "SF", 1), elIn(OTHER_DOC_SCOPE, "P-02", "GM-L", 2, 2)),
        List.of()));
    assertTrue(hasIssue(crossDocElement, IssueKind.CROSS_VERSION, "P-02"),
        "跨文书要素必须拒绝，实际=" + crossDocElement);

    var crossRevRelation = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2)),
        List.of(entIn(OTHER_REV_SCOPE, "R-01", RelationKind.S, "S(p1, p2)",
            src("P-01"), tgt("P-02")))));
    assertTrue(hasIssue(crossRevRelation, IssueKind.CROSS_VERSION, "R-01"),
        "跨 pRev 关系必须拒绝，实际=" + crossRevRelation);
  }

  @Test
  void rejectsEveryNonPropositionTypeAsRelationEndpoint() {
    for (String code : List.of("IS", "AS", "SS", "JG", "JD", "Non-O")) {
      var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2),
          el("N-01", code, 3));
      var asTarget = RenderInputProjection.project(snapshot(elements,
          List.of(ent("R-01", RelationKind.S, "S(p1, p3)", src("P-01"), tgt("N-01")))));
      var targetIssues = issuesOf(asTarget);
      assertTrue(targetIssues.stream().anyMatch(issue ->
              issue.kind() == IssueKind.NON_PROPOSITION_ENDPOINT && "R-01".equals(issue.targetId())
                  && issue.message() != null && issue.message().contains("N-01")),
          code + " 作 S 目标端点应拒绝，实际=" + targetIssues);

      var asMember = RenderInputProjection.project(snapshot(elements,
          List.of(ent("R-01", RelationKind.J, "J(p1, p3)", mem("P-01", 1), mem("N-01", 2)))));
      var memberIssues = issuesOf(asMember);
      assertTrue(memberIssues.stream().anyMatch(issue ->
              issue.kind() == IssueKind.NON_PROPOSITION_ENDPOINT && "R-01".equals(issue.targetId())
                  && issue.message() != null && issue.message().contains("N-01")),
          code + " 作 J 成员应拒绝，实际=" + memberIssues);
    }
  }

  @Test
  void rejectsUnknownTypeCodesInsteadOfGuessing() {
    var unknown = RenderInputProjection.project(snapshot(
        List.of(el("P-01", "GM-C", 1), el("P-02", "GM-L", 2)), List.of()));
    assertTrue(hasIssue(unknown, IssueKind.INVALID_TYPE_CODE, "P-01"),
        "不存在 GM-C 等标签编码，不得猜测为命题或非命题，实际=" + unknown);

    var blank = RenderInputProjection.project(snapshot(
        List.of(el("P-01", " ", 1)), List.of()));
    assertTrue(hasIssue(blank, IssueKind.INVALID_TYPE_CODE, "P-01"),
        "空类型编码应拒绝，实际=" + blank);
  }

  @Test
  void rejectsInvalidOperandRolesOrOrdinalsIncludingTargetOrdinalOne() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var badTargetOrdinal = new RelationEntry(
        new Relation("R-01", SCOPE, RelationKind.S, List.of(
            src("P-01"),
            new Operand(Role.TARGET, OperandKind.PROPOSITION, "P-02", 1)), null),
        "S(p1, p2)");
    var result = RenderInputProjection.project(snapshot(elements, List.of(badTargetOrdinal)));
    var issues = issuesOf(result);
    assertTrue(issues.stream().anyMatch(issue ->
            issue.kind() == IssueKind.INVALID_OPERAND && "R-01".equals(issue.targetId())
                && issue.message() != null && issue.message().contains("P-02")),
        "TARGET 位次 1 违反 Schema 约定，应定位到 R-01/P-02，实际=" + issues);

    var badMemberRole = RenderInputProjection.project(snapshot(elements,
        List.of(ent("R-01", RelationKind.J, "J(p1, p2)",
            new Operand(Role.SOURCE, OperandKind.PROPOSITION, "P-01", 1),
            mem("P-02", 2)))));
    assertTrue(hasIssue(badMemberRole, IssueKind.INVALID_OPERAND, "R-01"),
        "J/I 只允许 MEMBER 角色，实际=" + badMemberRole);

    var duplicateOrdinal = RenderInputProjection.project(snapshot(elements,
        List.of(ent("R-01", RelationKind.J, "J(p1, p2)",
            mem("P-01", 1), mem("P-02", 1)))));
    assertTrue(hasIssue(duplicateOrdinal, IssueKind.INVALID_OPERAND, "R-01"),
        "J/I 成员位次必须互异且连续，实际=" + duplicateOrdinal);
  }

  @Test
  void rejectsMissingOrBlankSavedExpression() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relation = new Relation("R-01", SCOPE, RelationKind.S,
        List.of(src("P-01"), tgt("P-02")), null);
    for (String expression : new String[] {null, "   "}) {
      var result = RenderInputProjection.project(snapshot(elements,
          List.of(new RelationEntry(relation, expression))));
      assertTrue(hasIssue(result, IssueKind.MISSING_EXPRESSION, "R-01"),
          "缺少已存表达式不得静默重算，expression=[" + expression + "]，实际=" + result);
    }
  }

  @Test
  void rejectsUnsupportedViewsInsteadOfMasqueradingAsFull() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var snapshot = snapshot(elements, relations);

    for (View view : List.of(View.COMPARISON, View.PROPOSITION_ROUND)) {
      var result = RenderInputProjection.project(snapshot, view);
      assertFalse(result instanceof Projected, view + " 未实现，不得伪装为 FULL 输出");
      var issues = issuesOf(result);
      assertTrue(issues.stream().anyMatch(issue -> issue.kind() == IssueKind.UNSUPPORTED_VIEW),
          view + " 应返回 UNSUPPORTED_VIEW 诊断，实际=" + issues);
    }
    var full = projectViewOk(snapshot, View.FULL);
    assertEquals(View.FULL, full.view());
    assertEquals(projectOk(snapshot), full);
  }

  @Test
  void unfinalizedSnapshotProducesPreviewWithoutFormalVersionsAndFormalIsRejected() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var unfinalized = snapshot(false, G_REV, D_REV, "R-99", "F-99", elements, relations);

    var input = projectOk(unfinalized);
    assertTrue(input.meta().preview(), "未定稿只能产出预览模型");
    assertFalse(input.meta().exportReady(), "预览不得标记可导出");
    assertNull(input.meta().rRev(), "预览不得携带正式 rRev");
    assertNull(input.meta().finalId(), "预览不得携带正式 finalId");
    assertEquals("P-03", input.meta().pRev());
    assertEquals(G_REV, input.meta().gRev());
    assertEquals(D_REV, input.meta().dRev());
    assertEquals(WORK_ID, input.meta().workId());
    assertEquals(CASE_NO, input.meta().caseNo());
    assertEquals(GENERATED_AT, input.meta().generatedAt());

    var formal = RenderInputProjection.projectFormal(unfinalized);
    assertFalse(formal instanceof Projected, "显式请求未定稿正式图必须拒绝");
    assertTrue(hasIssue(formal, IssueKind.NOT_FINALIZED, null),
        "应返回 NOT_FINALIZED 诊断，实际=" + formal);
  }

  @Test
  void finalizedMissingFormalVersionsNeverMarksExportReady() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));

    for (String[] versions : List.of(
        new String[] {null, FINAL_ID},
        new String[] {R_REV, null},
        new String[] {"  ", FINAL_ID})) {
      var snapshot = snapshot(true, G_REV, D_REV, versions[0], versions[1],
          elements, relations);
      var input = projectOk(snapshot);
      assertFalse(input.meta().exportReady(),
          "已定稿但缺正式版本不得标记可导出：" + java.util.Arrays.toString(versions));
      assertFalse(input.meta().preview(), "已定稿模型不是未定稿预览");
      var formal = RenderInputProjection.projectFormal(snapshot);
      assertFalse(formal instanceof Projected,
          "显式正式请求缺版本应拒绝：" + java.util.Arrays.toString(versions));
      assertTrue(hasIssue(formal, IssueKind.MISSING_VERSION, null),
          "应返回 MISSING_VERSION 诊断，实际=" + formal);
    }
  }

  @Test
  void explicitFormalRequestRetainsAllVersionAndSourceMetadata() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var snapshot = snapshot(elements, relations);

    var result = RenderInputProjection.projectFormal(snapshot);
    var formal = assertInstanceOf(Projected.class, result, "定稿且版本齐全应可生成正式图：" + result)
        .input();
    assertEquals(new RenderInput.Meta(WORK_ID, CASE_NO, "P-03", R_REV, FINAL_ID, G_REV, D_REV,
        true, false, GENERATED_AT), formal.meta());
    assertFalse(formal.meta().preview());
    assertTrue(formal.meta().exportReady());
    assertEquals(View.FULL, formal.view());
    assertEquals(projectOk(snapshot), formal);
  }

  @Test
  void oppositeSupportDirectionsAreLocatedAsHighlightableCycle() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p2, p1)", src("P-02"), tgt("P-01")));
    var snapshot = snapshot(elements, relations);

    var input = projectOk(snapshot);
    assertNotNull(input.cycle(), "方向相反的 S 必须定位为语义有向环");
    assertEquals(Set.of("P-01", "P-02", "R-01", "R-02"), new HashSet<>(input.cycle()),
        "环应包含环上命题与参与成环的关系节点");
    assertEquals(4, input.cycle().size(), "环节点列表不应重复");
    assertFalse(input.meta().exportReady(), "存在结构环不得标记可导出");
    assertFalse(input.meta().preview());
    assertTrue(input.warnings().stream().anyMatch(warning ->
            warning.code() != null && !warning.code().isBlank()
                && CYCLE_MESSAGE.equals(warning.message())),
        "应提示精确文案“结构存在循环，请检查关系方向”，实际=" + input.warnings());

    var formal = RenderInputProjection.projectFormal(snapshot);
    assertFalse(formal instanceof Projected, "有语义结构环的显式正式图请求应拒绝");
    assertTrue(hasIssue(formal, IssueKind.STRUCTURE_CYCLE, null),
        "应返回 STRUCTURE_CYCLE 诊断，实际=" + formal);

    var layout = layoutOk(input, VIEWPORT);
    assertNotNull(layout.cycle(), "布局结果应保留环高亮信息");
    assertEquals(Set.copyOf(input.cycle()), Set.copyOf(layout.cycle().nodeIds()));
    assertEquals(2, layout.cycle().linkIds().size(), "两条支持绘图边都应标记为环相关边");
    assertFalse(layout.exportReady());
  }

  @Test
  void oppositeOppositionDirectionsAlsoLocateDirectedCycle() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(
        ent("R-01", RelationKind.A, "A(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.A, "A(p2, p1)", src("P-02"), tgt("P-01")));
    var input = projectOk(snapshot(elements, relations));
    assertNotNull(input.cycle());
    assertEquals(Set.of("P-01", "P-02", "R-01", "R-02"), new HashSet<>(input.cycle()));
    assertFalse(input.meta().exportReady());
  }

  @Test
  void nestedReferenceCycleIsRejectedWithoutRecursion() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(R-02, p1)", srcRel("R-02"), tgt("P-01")),
        ent("R-02", RelationKind.S, "S(R-01, p2)", srcRel("R-01"), tgt("P-02")));
    assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
      var result = RenderInputProjection.project(snapshot(elements, relations));
      assertFalse(result instanceof Projected, "嵌套引用环属于无效快照，不能生成渲染输入");
      var issues = issuesOf(result);
      assertTrue(issues.stream().anyMatch(issue -> issue.kind() == IssueKind.REFERENCE_CYCLE),
          "应返回 REFERENCE_CYCLE 诊断，实际=" + issues);
    });
  }

  @Test
  void sharedDependenciesAndUndirectedMembersDoNotFalsePositiveCycle() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GF", 4));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")),
        ent("R-03", RelationKind.S, "S(J(p1, p2), p4)", srcRel("R-01"), tgt("P-04")),
        ent("R-04", RelationKind.I, "I(p3, p4)", mem("P-03", 1), mem("P-04", 2)));
    var input = projectOk(snapshot(elements, relations));

    assertNull(input.cycle(), "共享子图与无向成员线不得误报为环");
    assertTrue(input.warnings().isEmpty());
    assertTrue(input.meta().exportReady());
    assertEquals(8, input.nodes().size(), "共享内层关系不得重复膨胀");
    assertEquals(1, input.nodes().stream().filter(node -> node.id().equals("R-01")).count());
    assertEquals(8, input.edges().size());
    var layout = layoutOk(input, VIEWPORT);
    assertNull(layout.cycle());
    assertEquals(8, layout.nodes().size());
  }

  @Test
  void emptySnapshotProjectsEmptyGraph() {
    var input = projectOk(snapshot(List.of(), List.of()));
    assertTrue(RenderInputProjection.diagnose(input).isEmpty());
    assertTrue(input.nodes().isEmpty());
    assertTrue(input.edges().isEmpty());
    assertNull(input.cycle());
    assertTrue(input.warnings().isEmpty());
    assertEquals(View.FULL, input.view());
    assertEquals("1.0", input.schemaVersion());
    assertTrue(input.meta().exportReady());
  }
}
