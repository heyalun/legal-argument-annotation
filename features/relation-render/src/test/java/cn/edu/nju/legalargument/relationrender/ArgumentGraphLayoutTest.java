package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.EdgeStyle;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutConfig;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutEdge;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutNode;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutResult;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.NodeShape;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.NodeStyle;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.StyleCategory;
import cn.edu.nju.legalargument.relationrender.RenderInput.NodeKind;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Element;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.RelationEntry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * F8-A 确定性分层布局与 F8-B 最小取数面（FR-F8-02～09）先红测试与接口约定。
 *
 * <p>约定入口：{@code ArgumentGraphLayout.layout(RenderInput, LayoutConfig)}，常量
 * {@code ALGORITHM_VERSION}；返回 {@link LayoutResult}，只读，不回写业务对象或 RenderInput。
 *
 * <ul>
 *   <li>输入：投影得到的 {@link RenderInput}（schema 1.0，FULL）与显式视口 {@link LayoutConfig}。
 *       布局不使用系统时钟/随机数，同一输入与视口重复生成各项相等；改变视口只可改变坐标与画布，
 *       不得改变节点集合、符号、表达式、层号、样式与回查 ID。
 *   <li>根与层号：候选结论为“被有向关系（S/A/M）指向且无外向有向出边的命题”，其中优先被 S 支持者；
 *       多个候选按原文顺序（sourceOrder，平局 displayNo、id）取最后一个为根，其余候选同置第 0 层。
 *       无有向目标时取原文顺序最后一个命题作展示锚点（其余孤立命题同置第 0 层，不伪造业务结论）；
 *       仅非命题或空图时 rootId=null；环等无候选时取原文顺序最后一个命题作展示锚点。
 *       根层号固定为 0，向下递增；“第三层”指层号 0、1、2。有向关系（S/A/M）的关系节点位于目标与来源
 *       之间：层(target) &lt; 层(relation) &lt; 层(source)；无向 J/I 成员线不提供方向，不参与选根。
 *   <li>节点与绘图边：{@link LayoutNode} 是可视节点；一般与 RenderInput 节点同 ID，仅
 *       {@code M(J(...), pg)} 的内层 J 与外层 M 合并为一个“+”圆（同一可视节点，originNodeIds 回查两条
 *       关系），视觉合并不删除 RenderInput 中的业务关系/结构边。{@link LayoutEdge} 表达绘图方向：
 *       S/A/M 的 arrow=true 且箭头在 to；S 由支持者指向被支持命题，A 指向被支持命题或被攻击的 S 关系
 *       节点，M 由个别端指向一般端；S(M(...), pj) 按指南 §6.3.4 从匹配后的一般命题引出支持边且保留内层 M，
 *       该支持边的来源按一般命题参与分层；J/I 成员线 arrow=false（I 不画有向边）。每条绘图边带
 *       originEdgeIds 与 relationIds 回查，绘图边 expression 取所属关系的已存表达式原串。
 *   <li>合并圆：M(J(...), pg) 的内层 J 与外层 M 合并为一个可视节点，样式类别取外层 M（MATCH）、形状
 *       CIRCLE、符号 ⊕；J 成员线样式类别 COMBINATION、M 箭头样式类别 MATCH。
 *   <li>折叠：节点计数口径为 {@code RenderInput.nodes().size()}（命题、非命题、关系节点均计，合并前）；
 *       超过 60 时 folded=true，层号 &gt; 2 的节点 visible=false 并保留有限坐标（完整图不丢失），
 *       fold.hiddenNodeIds 列出隐藏业务节点 ID，fold.hints 给出可见锚点、“展开”提示与隐藏映射。
 *   <li>几何：按节点实际宽度/高度排布，正常样例可见节点框互不重叠、全部位于画布内；空间不足时扩大
 *       画布（canvasWidth/Height ≥ 视口）。所有坐标/尺寸必须有限且为正；不得 NaN/无穷/丢节点。
 *       可视节点 ID、绘图边 ID 与业务结构在同一输入下稳定可复现（不依赖视口）；节点列表按层号升序，
 *       同层按原文顺序（sourceOrder、displayNo、id）稳定排序，绘图边按所属关系稳定次序与 ordinal 排序。
 *   <li>样式：只给语义类别/形状/虚线/半透明，不指定颜色；preview=true 时全部节点与绘图边
 *       translucent=true（半透明预览语义）；非命题 dashed=true；关系形状/符号见 {@link NodeShape} 与 symbol。
 *       命题/非命题可视 label 为 pN；S/A/J/M 关系可视 label 保留已存表达式原串；I 可视 label 为框内
 *       斜杠并列序号（如 p1/p2，成员按 ordinal），原表达式仍在 expression 字段保留。
 *   <li>环：layout.cycle 非空时 nodeIds 为 RenderInput.cycle 的环节点 ID，linkIds 为参与成环关系的
 *       绘图边 ID；warnings 保留输入警告（精确文案“结构存在循环，请检查关系方向”），exportReady=false；
 *       布局不得死循环。
 * </ul>
 */
class ArgumentGraphLayoutTest {

  private static int layer(LayoutResult layout, String visualId) {
    return layoutNode(layout, visualId).layer();
  }

  private static double centerY(LayoutNode node) {
    return node.y() + node.height() / 2.0;
  }

  private static double centerY(LayoutResult layout, String visualId) {
    return centerY(layoutNode(layout, visualId));
  }

  private static List<String> visibleIdsAtLayer(LayoutResult layout, int layer) {
    return layout.nodes().stream().filter(node -> node.layer() == layer)
        .map(LayoutNode::id).toList();
  }

  private static List<Element> chainElements(int propositions) {
    var elements = new ArrayList<Element>();
    for (int i = 1; i <= propositions; i++) {
      elements.add(el(String.format("P-%02d", i), "SF", i));
    }
    return elements;
  }

  private static List<RelationEntry> chainRelations(int propositions) {
    var relations = new ArrayList<RelationEntry>();
    for (int i = 1; i < propositions; i++) {
      relations.add(ent(String.format("R-%02d", i), RelationKind.S,
          "S(p" + i + ", p" + (i + 1) + ")",
          src(String.format("P-%02d", i)), tgt(String.format("P-%02d", i + 1))));
    }
    return relations;
  }

  private static List<String> structuralNodes(LayoutResult layout) {
    return layout.nodes().stream().map(node -> String.join("|",
        node.id(),
        node.kind().name(),
        node.label(),
        String.valueOf(node.typeCode()),
        String.valueOf(node.symbol()),
        String.valueOf(node.expression()),
        String.valueOf(node.layer()),
        String.valueOf(node.visible()),
        node.style().category().name(),
        node.style().shape().name(),
        String.valueOf(node.style().dashed()),
        String.valueOf(node.style().translucent()),
        String.valueOf(node.originNodeIds()))).toList();
  }

  @Test
  void emptyGraphLayoutsWithoutNaNOrRoot() {
    var input = projectOk(snapshot(List.of(), List.of()));
    var layout = layoutOk(input, VIEWPORT);
    assertTrue(layout.nodes().isEmpty());
    assertTrue(layout.edges().isEmpty());
    assertNull(layout.rootId());
    assertNull(layout.cycle());
    assertFalse(layout.fold().folded());
    assertTrue(layout.fold().hiddenNodeIds().isEmpty());
    assertTrue(layout.fold().hints().isEmpty());
    assertFalse(layout.preview());
    assertTrue(layout.exportReady());
  }

  @Test
  void simpleSupportChainPlacesConclusionAtRootAndRelationBetweenLayers() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "GM-L", 2), el("P-03", "SF", 3));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p2, p3)", src("P-02"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertEquals("P-03", layout.rootId());
    assertEquals(0, layer(layout, "P-03"));
    assertEquals(1, layer(layout, "R-02"));
    assertEquals(2, layer(layout, "P-02"));
    assertEquals(3, layer(layout, "R-01"));
    assertEquals(4, layer(layout, "P-01"));
    assertTrue(centerY(layout, "P-03") < centerY(layout, "R-02"));
    assertTrue(centerY(layout, "R-02") < centerY(layout, "P-02"));
    assertTrue(centerY(layout, "P-02") < centerY(layout, "R-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-01"));

    var r1 = onlyArrowOf(layout, "R-01");
    assertEquals("P-01", r1.from());
    assertEquals("P-02", r1.to());
    assertTrue(r1.arrow());
    assertEquals("R-01", r1.relationNodeId());
    assertEquals(StyleCategory.SUPPORT, r1.style().category());
    assertFalse(r1.style().dashed());
    assertEquals("●", r1.symbol());
    assertEquals("S(p1, p2)", r1.expression());
    assertTrue(r1.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-01", "P-01", Role.SOURCE).id(),
        inputEdge(input, "R-01", "P-02", Role.TARGET).id())));

    var r2 = onlyArrowOf(layout, "R-02");
    assertEquals("P-02", r2.from());
    assertEquals("P-03", r2.to());
    assertTrue(r2.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-02", "P-02", Role.SOURCE).id(),
        inputEdge(input, "R-02", "P-03", Role.TARGET).id())));
  }

  @Test
  void structuralEdgesPointToRelationNodeWhileDrawArrowPointsToSupportedProposition() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var input = projectOk(snapshot(elements, relations));
    assertTrue(input.edges().stream().allMatch(edge -> edge.to().equals("R-01")),
        "Schema 的 from 是操作数、to 是所属关系节点");
    var layout = layoutOk(input, VIEWPORT);
    assertEquals(1, edgesOfRelation(layout, "R-01").size());
    var arrow = onlyArrowOf(layout, "R-01");
    assertEquals("P-01", arrow.from());
    assertEquals("P-02", arrow.to());
    assertTrue(arrow.arrow());
    assertNotEquals("R-01", arrow.to(), "不得把结构边方向直接当作绘图箭头");
    assertEquals("R-01", arrow.relationNodeId());
    assertTrue(centerY(layout, "P-02") < centerY(layout, "R-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-01"));
  }

  @Test
  void singlePropositionAndIsolatedNonPropositionNeverChooseNonPropositionAsRoot() {
    var withProp = projectOk(snapshot(
        List.of(el("P-01", "SF", 1), el("N-01", "IS", 2), el("N-02", "JG", 3)),
        List.of()));
    var layout = layoutOk(withProp, VIEWPORT);
    assertEquals("P-01", layout.rootId(), "孤立非命题不得被选为布局根");
    assertEquals(0, layer(layout, "P-01"));
    assertEquals(0, layer(layout, "N-01"));
    assertEquals(0, layer(layout, "N-02"));
    assertTrue(layout.edges().isEmpty());

    var propVisual = visualOf(layout, "P-01");
    assertEquals(NodeShape.RECTANGLE, propVisual.style().shape());
    assertEquals(StyleCategory.PROPOSITION, propVisual.style().category());
    assertFalse(propVisual.style().dashed());
    for (String nonProp : List.of("N-01", "N-02")) {
      var node = visualOf(layout, nonProp);
      assertEquals(NodeKind.NON_PROPOSITION, node.kind());
      assertEquals(NodeShape.RECTANGLE, node.style().shape());
      assertEquals(StyleCategory.NON_PROPOSITION, node.style().category());
      assertTrue(node.style().dashed(), "非命题必须是浅灰虚线框语义");
    }

    var onlyNonProps = projectOk(snapshot(
        List.of(el("N-01", "IS", 1), el("N-02", "AS", 2)), List.of()));
    var noRoot = layoutOk(onlyNonProps, VIEWPORT);
    assertNull(noRoot.rootId(), "无命题时不得把非命题选为根");
    assertTrue(noRoot.nodes().stream().allMatch(node -> node.layer() == 0));
    assertTrue(noRoot.edges().isEmpty());
  }

  @Test
  void multipleConclusionsChooseLastBySourceOrderAndKeepOthersAtRootLayer() {
    var elements = List.of(
        el("P-01", "SF", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GM-L", 4));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p3, p4)", src("P-03"), tgt("P-04")));
    var layout = layoutOk(projectOk(snapshot(elements, relations)), VIEWPORT);

    assertEquals("P-04", layout.rootId(), "多个候选按原文顺序取最后一个为根");
    assertEquals(0, layer(layout, "P-04"));
    assertEquals(0, layer(layout, "P-02"), "其余候选结论与根同层");
    assertEquals(List.of("P-02", "P-04"), visibleIdsAtLayer(layout, 0));
    assertEquals(1, layer(layout, "R-01"));
    assertEquals(1, layer(layout, "R-02"));
    assertEquals(2, layer(layout, "P-01"));
    assertEquals(2, layer(layout, "P-03"));
    assertEquals("P-01", onlyArrowOf(layout, "R-01").from());
    assertEquals("P-02", onlyArrowOf(layout, "R-01").to());
    assertEquals("P-03", onlyArrowOf(layout, "R-02").from());
    assertEquals("P-04", onlyArrowOf(layout, "R-02").to());
  }

  @Test
  void layoutAvoidsOverlapAndExpandsCanvasForTinyViewport() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "SF", 2), el("P-03", "GM-L", 3));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var tiny = new LayoutConfig(80, 60);
    var layout = layoutOk(input, tiny);
    assertTrue(layout.canvasWidth() > tiny.viewportWidth()
            || layout.canvasHeight() > tiny.viewportHeight(),
        "空间不足时应扩大画布，实际=" + layout.canvasWidth() + "x" + layout.canvasHeight());
    assertEquals(layout, layoutOk(input, tiny), "同一视口重复布局应一致");
  }

  @Test
  void sameLayerOrderFollowsSourceOrderAndStableIdTieBreak() {
    var elements = List.of(
        el("P-A", "SF", 1, 2),
        el("P-B", "GM-L", 2, 1),
        el("P-C", "SF", 3, 1));
    var layout = layoutOk(projectOk(snapshot(elements, List.of())), VIEWPORT);
    assertEquals(List.of("P-B", "P-C", "P-A"), visibleIdsAtLayer(layout, 0),
        "同层按原文顺序，平局按 displayNo、稳定 id 定序");
    assertEquals("P-A", layout.rootId(), "多候选按原文顺序取最后一个为根");
  }

  @Test
  void stylesNodesAndEdgesForAllNodeKindsWithoutPrescribingColors() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GF", 4),
        el("N-01", "IS", 5), el("N-02", "AS", 6));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.A, "A(p3, p4)", src("P-03"), tgt("P-04")),
        ent("R-03", RelationKind.J, "J(p1, p3)", mem("P-01", 1), mem("P-03", 2)),
        ent("R-04", RelationKind.M, "M(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-05", RelationKind.I, "I(p3, p4)", mem("P-03", 1), mem("P-04", 2)));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    for (var inputNode : input.nodes()) {
      var visual = visualOf(layout, inputNode.id());
      if (inputNode.id().equals("R-05")) {
        assertEquals("p3/p4", visual.label(), "I 用框内斜杠并列序号");
      } else {
        assertEquals(inputNode.label(), visual.label());
      }
      assertEquals(inputNode.typeCode(), visual.typeCode());
      assertEquals(inputNode.symbol(), visual.symbol());
      assertEquals(inputNode.expression(), visual.expression());
    }

    var proposition = visualOf(layout, "P-01");
    assertEquals(NodeShape.RECTANGLE, proposition.style().shape());
    assertEquals(StyleCategory.PROPOSITION, proposition.style().category());
    assertFalse(proposition.style().dashed());
    assertFalse(proposition.style().translucent());

    var nonProp = visualOf(layout, "N-01");
    assertEquals(NodeShape.RECTANGLE, nonProp.style().shape());
    assertEquals(StyleCategory.NON_PROPOSITION, nonProp.style().category());
    assertTrue(nonProp.style().dashed());
    assertTrue(layout.edges().stream().noneMatch(edge ->
        edge.from().equals(nonProp.id()) || edge.to().equals(nonProp.id())),
        "非命题不得参与任何连线");

    assertEquals(NodeShape.CIRCLE, visualOf(layout, "R-01").style().shape());
    assertEquals(StyleCategory.SUPPORT, visualOf(layout, "R-01").style().category());
    assertEquals(NodeShape.CIRCLE, visualOf(layout, "R-02").style().shape());
    assertEquals(StyleCategory.OBJECTION, visualOf(layout, "R-02").style().category());
    assertEquals(NodeShape.CIRCLE, visualOf(layout, "R-03").style().shape());
    assertEquals(StyleCategory.COMBINATION, visualOf(layout, "R-03").style().category());
    assertEquals(NodeShape.CIRCLE, visualOf(layout, "R-04").style().shape());
    assertEquals(StyleCategory.MATCH, visualOf(layout, "R-04").style().category());
    assertEquals(NodeShape.IDENTITY_BOX, visualOf(layout, "R-05").style().shape());
    assertEquals(StyleCategory.IDENTITY, visualOf(layout, "R-05").style().category());

    assertEquals("P-01", onlyArrowOf(layout, "R-01").from());
    assertEquals("P-02", onlyArrowOf(layout, "R-01").to());
    assertEquals("P-03", onlyArrowOf(layout, "R-02").from());
    assertEquals("P-04", onlyArrowOf(layout, "R-02").to());
    assertEquals("P-01", onlyArrowOf(layout, "R-04").from());
    assertEquals("P-02", onlyArrowOf(layout, "R-04").to());

    var jEdges = edgesOfRelation(layout, "R-03");
    assertEquals(2, jEdges.size());
    assertTrue(jEdges.stream().allMatch(edge -> !edge.arrow()));
    assertTrue(jEdges.stream().allMatch(edge -> edge.style().category() == StyleCategory.COMBINATION));
    assertTrue(jEdges.stream().allMatch(edge -> edge.expression().equals("J(p1, p3)")));

    var iEdges = edgesOfRelation(layout, "R-05");
    assertEquals(2, iEdges.size());
    assertTrue(iEdges.stream().allMatch(edge -> !edge.arrow()), "I 不画有向边");
    assertTrue(iEdges.stream().allMatch(edge -> edge.style().category() == StyleCategory.IDENTITY));
    assertTrue(iEdges.stream().allMatch(edge -> edge.expression().equals("I(p3, p4)")));
  }

  @Test
  void oppositionEmbeddedInSupportTargetsSupportRelationNode() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2), el("P-03", "SF", 3));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.A, "A(p3, S(p1, p2))", src("P-03"), tgtRel("R-01")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertEquals("P-02", layout.rootId(), "被支持的结论为根，攻击方不是结论");
    assertEquals(0, layer(layout, "P-02"));
    assertEquals(1, layer(layout, "R-01"));
    assertEquals(2, layer(layout, "P-01"));
    assertTrue(centerY(layout, "P-02") < centerY(layout, "R-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-01"));

    assertEquals(StyleCategory.OBJECTION, visualOf(layout, "R-02").style().category());
    var objection = onlyArrowOf(layout, "R-02");
    assertEquals("P-03", objection.from());
    assertEquals("R-01", objection.to(), "A(po, S(pi, pj)) 的反对箭头必须指向 S 关系节点");
    assertTrue(objection.arrow());
    assertEquals("R-02", objection.relationNodeId());
    assertEquals("A(p3, S(p1, p2))", objection.expression());
    assertEquals("○", objection.symbol());
    assertTrue(objection.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-02", "P-03", Role.SOURCE).id(),
        inputEdge(input, "R-02", "R-01", Role.TARGET).id())));
    assertEquals(centerY(layout, "R-01"), centerY(layout, "R-02"));
    assertEquals(centerY(layout, "R-02"), centerY(layout, "P-03"));
    assertTrue(visualOf(layout, "R-01").x() < visualOf(layout, "R-02").x());
    assertTrue(visualOf(layout, "R-02").x() < visualOf(layout, "P-03").x());
  }

  @Test
  void supportEmbeddedInCombinationStartsFromCombinationNode() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "SF", 2), el("P-03", "GM-L", 3));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertEquals("P-03", layout.rootId());
    assertEquals(0, layer(layout, "P-03"));
    assertEquals(1, layer(layout, "R-02"));
    assertEquals(2, layer(layout, "R-01"));
    assertEquals(3, layer(layout, "P-01"));
    assertEquals(3, layer(layout, "P-02"));

    var support = onlyArrowOf(layout, "R-02");
    assertEquals("R-01", support.from(), "S(J(...), pj) 应从组合节点引出支持");
    assertEquals("P-03", support.to());
    assertTrue(support.arrow());
    assertEquals("R-02", support.relationNodeId());
    assertEquals(StyleCategory.SUPPORT, support.style().category());
    assertEquals("●", support.symbol());
    assertEquals("S(J(p1, p2), p3)", support.expression());
    assertTrue(support.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-02", "R-01", Role.SOURCE).id(),
        inputEdge(input, "R-02", "P-03", Role.TARGET).id())));

    for (String member : List.of("P-01", "P-02")) {
      var memberEdge = edgeBetweenUndirected(layout, visualOf(layout, member).id(),
          visualOf(layout, "R-01").id());
      assertFalse(memberEdge.arrow(), "J 成员线无箭头");
      assertEquals(StyleCategory.COMBINATION, memberEdge.style().category());
      assertTrue(memberEdge.relationIds().contains("R-01"));
      assertEquals("J(p1, p2)", memberEdge.expression());
    }
    assertTrue(centerY(layout, "P-03") < centerY(layout, "R-02"));
    assertTrue(centerY(layout, "R-02") < centerY(layout, "R-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-02"));
  }

  @Test
  void supportEmbeddedInMatchingStartsFromGeneralPropositionAndKeepsInnerMatch() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "GM-L", 2), el("P-03", "SF", 3));
    var relations = List.of(
        ent("R-01", RelationKind.M, "M(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(M(p1, p2), p3)", srcRel("R-01"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertEquals("P-03", layout.rootId());
    assertEquals(0, layer(layout, "P-03"));
    assertEquals(1, layer(layout, "R-02"));
    assertEquals(2, layer(layout, "P-02"));
    assertEquals(3, layer(layout, "R-01"));
    assertEquals(4, layer(layout, "P-01"));

    var match = onlyArrowOf(layout, "R-01");
    assertEquals("P-01", match.from());
    assertEquals("P-02", match.to(), "M 严格保留个别 → 一般方向");
    assertTrue(match.arrow());
    assertEquals("R-01", match.relationNodeId());
    assertEquals(StyleCategory.MATCH, match.style().category());
    assertEquals("⊕", match.symbol());
    assertEquals("M(p1, p2)", match.expression());
    assertTrue(match.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-01", "P-01", Role.SOURCE).id(),
        inputEdge(input, "R-01", "P-02", Role.TARGET).id())));

    var support = onlyArrowOf(layout, "R-02");
    assertEquals("P-02", support.from(), "S(M(...), pj) 可从匹配后的一般判断节点引出支持");
    assertEquals("P-03", support.to());
    assertTrue(support.arrow());
    assertEquals("R-02", support.relationNodeId());
    assertEquals(StyleCategory.SUPPORT, support.style().category());
    assertEquals("S(M(p1, p2), p3)", support.expression());
    assertTrue(support.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-02", "R-01", Role.SOURCE).id(),
        inputEdge(input, "R-02", "P-03", Role.TARGET).id())));

    assertEquals(1, edgesOfRelation(layout, "R-01").size(), "内层 M 关系保留");
    assertEquals(NodeKind.RELATION, visualOf(layout, "R-01").kind());
    assertTrue(centerY(layout, "P-03") < centerY(layout, "R-02"));
    assertTrue(centerY(layout, "R-02") < centerY(layout, "P-02"));
    assertTrue(centerY(layout, "P-02") < centerY(layout, "R-01"));
    assertTrue(centerY(layout, "R-01") < centerY(layout, "P-01"));
  }

  @Test
  void matchingEmbeddedInCombinationSharesOnePlusCircleAndRetainsBothRelations() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "SF", 2), el("P-03", "GM-L", 3));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.M, "M(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertEquals(2, input.nodes().stream().filter(node -> node.kind() == NodeKind.RELATION).count(),
        "投影必须保留两条业务关系记录");
    assertEquals(4, input.edges().size());

    var merged = visualOf(layout, "R-01");
    assertEquals(merged, visualOf(layout, "R-02"), "M(J(...), pg) 应共用一个加号圆");
    assertEquals(Set.of("R-01", "R-02"), new HashSet<>(merged.originNodeIds()),
        "同一可视节点应可回查内层 J 与外层 M 两条关系");
    assertEquals(NodeKind.RELATION, merged.kind());
    assertEquals("⊕", merged.symbol());
    assertEquals(NodeShape.CIRCLE, merged.style().shape());
    assertEquals(StyleCategory.MATCH, merged.style().category());
    assertFalse(merged.style().dashed());
    assertEquals(4, layout.nodes().size(), "3 命题 + 1 合并加号圆；视觉合并不膨胀");

    for (String member : List.of("P-01", "P-02")) {
      var memberEdge = edgeBetweenUndirected(layout, visualOf(layout, member).id(), merged.id());
      assertFalse(memberEdge.arrow());
      assertEquals(StyleCategory.COMBINATION, memberEdge.style().category());
      assertTrue(memberEdge.relationIds().contains("R-01"));
      assertEquals("J(p1, p2)", memberEdge.expression());
    }

    var arrow = onlyArrowOf(layout, "R-02");
    assertEquals(merged.id(), arrow.from());
    assertEquals(visualOf(layout, "P-03").id(), arrow.to());
    assertTrue(arrow.arrow());
    assertEquals(merged.id(), arrow.relationNodeId());
    assertEquals(StyleCategory.MATCH, arrow.style().category());
    assertEquals("M(J(p1, p2), p3)", arrow.expression());
    assertTrue(arrow.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-02", "R-01", Role.SOURCE).id(),
        inputEdge(input, "R-02", "P-03", Role.TARGET).id())));

    assertTrue(centerY(layout, "P-03") < centerY(layout, merged.id()));
    assertTrue(centerY(layout, merged.id()) < centerY(layout, "P-01"));
    assertTrue(centerY(layout, merged.id()) < centerY(layout, "P-02"));
  }

  @Test
  void matchingEmbeddedInCombinationCreatesNewOuterPlusCircle() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GF", 4));
    var relations = List.of(
        ent("R-01", RelationKind.M, "M(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.M, "M(p3, p4)", src("P-03"), tgt("P-04")),
        ent("R-03", RelationKind.J, "J(M(p1, p2), M(p3, p4))",
            memRel("R-01", 1), memRel("R-02", 2)));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    var m1 = visualOf(layout, "R-01");
    var m2 = visualOf(layout, "R-02");
    var outer = visualOf(layout, "R-03");
    assertNotEquals(m1.id(), m2.id());
    assertNotEquals(outer.id(), m1.id());
    assertNotEquals(outer.id(), m2.id());
    assertEquals(List.of("R-01"), m1.originNodeIds());
    assertEquals(List.of("R-02"), m2.originNodeIds());
    assertEquals(List.of("R-03"), outer.originNodeIds(), "J(M1, M2) 新建组合圆，不与匹配圆合并");
    assertEquals(StyleCategory.COMBINATION, outer.style().category());
    assertEquals(NodeShape.CIRCLE, outer.style().shape());
    assertEquals("⊕", outer.symbol());

    for (var child : List.of(m1, m2)) {
      var memberEdge = edgeBetweenUndirected(layout, child.id(), outer.id());
      assertFalse(memberEdge.arrow());
      assertEquals(StyleCategory.COMBINATION, memberEdge.style().category());
      assertTrue(memberEdge.relationIds().contains("R-03"));
      assertEquals("J(M(p1, p2), M(p3, p4))", memberEdge.expression());
    }
    assertEquals("P-01", onlyArrowOf(layout, "R-01").from());
    assertEquals("P-02", onlyArrowOf(layout, "R-01").to());
    assertEquals("P-03", onlyArrowOf(layout, "R-02").from());
    assertEquals("P-04", onlyArrowOf(layout, "R-02").to());
    assertEquals(7, layout.nodes().size());
  }

  @Test
  void multiLevelNestingExpandsInsideOutAndKeepsAllRelations() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "SF", 2),
        el("P-03", "GM-L", 3), el("P-04", "SF", 4));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.M, "M(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")),
        ent("R-03", RelationKind.S, "S(M(J(p1, p2), p3), p4)", srcRel("R-02"),
            tgt("P-04")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertNull(layout.cycle());
    var merged = visualOf(layout, "R-01");
    assertEquals(merged, visualOf(layout, "R-02"), "内层 J 与外层 M 共用一个加号圆");
    assertEquals(Set.of("R-01", "R-02"), new HashSet<>(merged.originNodeIds()));
    var supportNode = visualOf(layout, "R-03");
    assertNotEquals(merged.id(), supportNode.id());
    assertEquals(List.of("R-03"), supportNode.originNodeIds());
    assertEquals(StyleCategory.SUPPORT, supportNode.style().category());
    assertEquals(6, layout.nodes().size());

    var match = onlyArrowOf(layout, "R-02");
    assertEquals(merged.id(), match.from());
    assertEquals("P-03", match.to());
    assertTrue(match.arrow());
    assertEquals("M(J(p1, p2), p3)", match.expression());

    var support = onlyArrowOf(layout, "R-03");
    assertEquals("P-03", support.from());
    assertEquals("P-04", support.to());
    assertTrue(support.arrow());
    assertEquals(supportNode.id(), support.relationNodeId());
    assertEquals("S(M(J(p1, p2), p3), p4)", support.expression());
    assertTrue(support.originEdgeIds().containsAll(List.of(
        inputEdge(input, "R-03", "R-02", Role.SOURCE).id(),
        inputEdge(input, "R-03", "P-04", Role.TARGET).id())));

    for (String member : List.of("P-01", "P-02")) {
      var memberEdge = edgeBetweenUndirected(layout, visualOf(layout, member).id(), merged.id());
      assertFalse(memberEdge.arrow());
      assertTrue(memberEdge.relationIds().contains("R-01"));
      assertEquals("J(p1, p2)", memberEdge.expression());
    }
    assertEquals("P-04", layout.rootId());
    assertEquals(0, layer(layout, "P-04"));
    assertEquals(1, layer(layout, supportNode.id()));
    assertEquals(2, layer(layout, "P-03"));
    assertEquals(3, layer(layout, merged.id()));
    assertEquals(4, layer(layout, "P-01"));
    assertEquals(4, layer(layout, "P-02"));
    assertTrue(centerY(layout, "P-04") < centerY(layout, supportNode.id()));
    assertTrue(centerY(layout, supportNode.id()) < centerY(layout, "P-03"));
    assertTrue(centerY(layout, "P-03") < centerY(layout, merged.id()));
    assertTrue(centerY(layout, merged.id()) < centerY(layout, "P-01"));
  }

  @Test
  void manyDisconnectedConclusionsScaleTo75NodesWithoutOverlapOrLoss() {
    var elements = new ArrayList<Element>();
    var relations = new ArrayList<RelationEntry>();
    for (int i = 1; i <= 25; i++) {
      String left = String.format("P-%02d", i * 2 - 1);
      String right = String.format("P-%02d", i * 2);
      elements.add(el(left, "SF", i * 2 - 1));
      elements.add(el(right, "GM-L", i * 2));
      relations.add(ent(String.format("R-%02d", i), RelationKind.S,
          "S(p" + (i * 2 - 1) + ", p" + (i * 2) + ")", src(left), tgt(right)));
    }
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);
    assertEquals(75, input.nodes().size());
    assertEquals(75, layout.nodes().size());
    assertEquals(25, layout.edges().size());
    assertEquals("P-50", layout.rootId());
    assertTrue(layout.fold().folded(), "75 > 60 触发默认折叠判定");
    assertTrue(layout.fold().hiddenNodeIds().isEmpty(),
        "全部节点位于第 0～2 层时无需隐藏，完整图保留");
    assertTrue(layout.nodes().stream().allMatch(LayoutNode::visible));
    assertEquals(25, visibleIdsAtLayer(layout, 0).size());
    assertEquals(25, visibleIdsAtLayer(layout, 1).size());
    assertEquals(25, visibleIdsAtLayer(layout, 2).size());
    for (int i = 1; i <= 25; i++) {
      var relationId = String.format("R-%02d", i);
      var arrow = onlyArrowOf(layout, relationId);
      assertEquals(String.format("P-%02d", i * 2 - 1), arrow.from());
      assertEquals(String.format("P-%02d", i * 2), arrow.to());
      assertTrue(arrow.arrow());
    }
  }

  @Test
  void identityRelationUsesIdentityBoxSlashWithoutDirectedEdges() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "SF", 2));
    var relations = List.of(ent("R-01", RelationKind.I, "I(p1, p2)",
        mem("P-01", 1), mem("P-02", 2)));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    var identity = visualOf(layout, "R-01");
    assertEquals(NodeShape.IDENTITY_BOX, identity.style().shape());
    assertEquals(StyleCategory.IDENTITY, identity.style().category());
    assertEquals("/", identity.symbol());
    assertEquals("p1/p2", identity.label(), "I 用框内斜杠并列序号");
    assertEquals("I(p1, p2)", identity.expression());

    var links = edgesOfRelation(layout, "R-01");
    assertEquals(2, links.size());
    assertTrue(links.stream().allMatch(edge -> !edge.arrow()), "I 不画有向边");
    assertTrue(links.stream().allMatch(edge -> edge.style().category() == StyleCategory.IDENTITY));
    assertTrue(links.stream().allMatch(edge -> "/".equals(edge.symbol())));
    edgeBetweenUndirected(layout, visualOf(layout, "P-01").id(), identity.id());
    edgeBetweenUndirected(layout, visualOf(layout, "P-02").id(), identity.id());
  }

  @Test
  void sharedSubgraphIsNotDuplicatedOrMisreportedAsCycle() {
    var elements = List.of(
        el("P-01", "SM", 1), el("P-02", "GM-L", 2),
        el("P-03", "SF", 3), el("P-04", "GF", 4));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")),
        ent("R-03", RelationKind.S, "S(J(p1, p2), p4)", srcRel("R-01"), tgt("P-04")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertNull(layout.cycle());
    assertEquals(7, layout.nodes().size());
    assertEquals(List.of("R-01"), visualOf(layout, "R-01").originNodeIds(),
        "共享内层组合不得重复膨胀为多个可视节点");
    assertEquals("P-04", layout.rootId());
    assertEquals(0, layer(layout, "P-03"));
    assertEquals(0, layer(layout, "P-04"));
    assertEquals(1, layer(layout, "R-02"));
    assertEquals(1, layer(layout, "R-03"));
    assertEquals(2, layer(layout, "R-01"));
    assertEquals(3, layer(layout, "P-01"));
    assertEquals(3, layer(layout, "P-02"));
    var toP3 = onlyArrowOf(layout, "R-02");
    assertEquals("R-01", toP3.from());
    assertEquals("P-03", toP3.to());
    var toP4 = onlyArrowOf(layout, "R-03");
    assertEquals("R-01", toP4.from());
    assertEquals("P-04", toP4.to());
  }

  @Test
  void cycleLayoutHighlightsNodesAndRelatedLinksWithoutInfiniteLoop() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2));
    var relations = List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p2, p1)", src("P-02"), tgt("P-01")));
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);

    assertNotNull(layout.cycle());
    assertEquals(new HashSet<>(input.cycle()), new HashSet<>(layout.cycle().nodeIds()));
    assertEquals(2, layout.cycle().linkIds().size());
    var cycleRelations = new HashSet<String>();
    for (String linkId : layout.cycle().linkIds()) {
      var link = layout.edges().stream().filter(edge -> edge.id().equals(linkId)).findFirst()
          .orElseThrow(() -> new AssertionError("环相关绘图边不存在：" + linkId));
      cycleRelations.addAll(link.relationIds());
    }
    assertEquals(Set.of("R-01", "R-02"), cycleRelations);
    assertTrue(layout.warnings().stream().anyMatch(warning ->
        CYCLE_MESSAGE.equals(warning.message())));
    assertFalse(layout.exportReady());
    assertEquals("P-02", layout.rootId(), "无候选结论时按原文顺序最后一个命题作展示锚点");
    assertEquals(layout, layoutOk(input, VIEWPORT), "环图布局必须确定性且可终止");
  }

  @Test
  void previewLayoutMarksAllStylesTranslucentAndFinalLayoutOpaque() {
    var elements = List.of(el("P-01", "SF", 1), el("P-02", "GM-L", 2),
        el("N-01", "IS", 3));
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var preview = layoutOk(projectOk(snapshot(false, G_REV, D_REV, "R-99", "F-99",
        elements, relations)), VIEWPORT);
    assertTrue(preview.preview());
    assertFalse(preview.exportReady());
    assertTrue(preview.nodes().stream().allMatch(node -> node.style().translucent()),
        "预览半透明语义应覆盖所有节点");
    assertTrue(preview.edges().stream().allMatch(edge -> edge.style().translucent()),
        "预览半透明语义应覆盖所有绘图边");

    var formal = layoutOk(projectOk(snapshot(elements, relations)), VIEWPORT);
    assertFalse(formal.preview());
    assertTrue(formal.exportReady());
    assertTrue(formal.nodes().stream().allMatch(node -> !node.style().translucent()));
    assertTrue(formal.edges().stream().allMatch(edge -> !edge.style().translucent()));
  }

  @Test
  void foldBoundarySixtyFlatAndSixtyOneFoldsToThirdLayerWithHintMapping() {
    var sixtyElements = new ArrayList<>(chainElements(30));
    sixtyElements.add(el("N-01", "JG", 31));
    var sixty = snapshot(sixtyElements, chainRelations(30));
    var sixtyInput = projectOk(sixty);
    assertEquals(60, sixtyInput.nodes().size(), "计数口径：命题+非命题+关系节点，合并前");
    var flat = layoutOk(sixtyInput, VIEWPORT);
    assertFalse(flat.fold().folded(), "60 个节点不得触发折叠");
    assertTrue(flat.fold().hiddenNodeIds().isEmpty());
    assertTrue(flat.fold().hints().isEmpty());
    assertTrue(flat.nodes().stream().allMatch(LayoutNode::visible));
    assertEquals(0, layer(flat, "P-30"));
    assertEquals(0, layer(flat, "N-01"));

    var sixtyOne = snapshot(chainElements(31), chainRelations(31));
    var foldedInput = projectOk(sixtyOne);
    assertEquals(61, foldedInput.nodes().size());
    var folded = layoutOk(foldedInput, VIEWPORT);
    assertTrue(folded.fold().folded(), "61 个节点应自动折叠至第三层");
    assertEquals("P-31", folded.rootId());
    assertEquals(0, layer(folded, "P-31"));
    assertEquals(1, layer(folded, "R-30"));
    assertEquals(2, layer(folded, "P-30"));

    var visible = folded.nodes().stream().filter(LayoutNode::visible).toList();
    var hidden = folded.nodes().stream().filter(node -> !node.visible()).toList();
    assertEquals(3, visible.size(), "层号 0、1、2 三层可见：根命题、关系节点、下一命题");
    assertEquals(58, hidden.size(), "其余 58 个节点折叠隐藏但不得丢失");
    assertEquals(61, folded.nodes().size());
    assertEquals(Set.of("P-31", "R-30", "P-30"),
        visible.stream().map(LayoutNode::id).collect(java.util.stream.Collectors.toSet()));
    assertTrue(visible.stream().allMatch(node -> node.layer() <= 2));
    assertTrue(hidden.stream().allMatch(node -> node.layer() > 2));

    var hiddenIds = hidden.stream().flatMap(node -> node.originNodeIds().stream())
        .collect(java.util.stream.Collectors.toSet());
    assertEquals(hiddenIds, new HashSet<>(folded.fold().hiddenNodeIds()));
    assertFalse(folded.fold().hints().isEmpty(), "折叠后必须提供可展开提示");
    var hinted = new HashSet<String>();
    for (var hint : folded.fold().hints()) {
      assertNotNull(hint.anchorNodeId());
      assertTrue(visible.stream().anyMatch(node -> node.id().equals(hint.anchorNodeId())),
          "展开提示锚点必须是可见节点：" + hint);
      assertTrue(hint.label() != null && hint.label().contains("展开"),
          "展开提示文案应含“展开”，实际=" + hint.label());
      assertFalse(hint.hiddenNodeIds().isEmpty());
      assertTrue(hiddenIds.containsAll(hint.hiddenNodeIds()));
      hinted.addAll(hint.hiddenNodeIds());
    }
    assertEquals(hiddenIds, hinted, "展开提示应覆盖全部隐藏节点映射");
  }

  @Test
  void viewportChangesDoNotChangeBusinessStructure() {
    var elements = List.of(el("P-01", "SM", 1), el("P-02", "SF", 2), el("P-03", "GM-L", 3));
    var relations = List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.S, "S(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")));
    var input = projectOk(snapshot(elements, relations));
    var wide = layoutOk(input, new LayoutConfig(1200, 800));
    var narrow = layoutOk(input, new LayoutConfig(320, 240));

    assertEquals(wide.rootId(), narrow.rootId());
    assertEquals(wide.cycle(), narrow.cycle());
    assertEquals(wide.fold(), narrow.fold());
    assertEquals(wide.preview(), narrow.preview());
    assertEquals(wide.exportReady(), narrow.exportReady());
    assertEquals(wide.algorithmVersion(), narrow.algorithmVersion());
    assertEquals(wide.warnings(), narrow.warnings());
    assertEquals(structuralNodes(wide), structuralNodes(narrow),
        "改变视口不得改变节点集合、符号、表达式、层号、样式与回查 ID");
    assertEquals(wide.edges(), narrow.edges(), "改变视口不得改变绘图边语义");
    assertEquals(wide, layoutOk(input, new LayoutConfig(1200, 800)));
  }
}
