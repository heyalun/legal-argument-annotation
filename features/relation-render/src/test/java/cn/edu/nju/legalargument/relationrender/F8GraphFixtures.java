package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.*;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** F8-A 图示投影与布局测试夹具；只构造数据与断言不变量，不复制被测实现。 */
final class F8GraphFixtures {

  static final Scope SCOPE = new Scope("d_f8_001", "P-03");
  static final Scope OTHER_DOC_SCOPE = new Scope("d_f8_002", "P-03");
  static final Scope OTHER_REV_SCOPE = new Scope("d_f8_001", "P-04");

  static final String WORK_ID = "w_f8_001";
  static final String CASE_NO = "(2023)苏0106民初18909号";
  static final String G_REV = "gRev-v1.2";
  static final String D_REV = "dRev-0001";
  static final String R_REV = "R-01";
  static final String FINAL_ID = "F-0001";
  static final String GENERATED_AT = "2026-12-18T08:40:00Z";
  static final String CYCLE_MESSAGE = "结构存在循环，请检查关系方向";

  static final LayoutConfig VIEWPORT = new LayoutConfig(1200, 800);

  private F8GraphFixtures() {}

  /** 原文顺序与显示号相同。 */
  static Element el(String id, String typeCode, int displayNo) {
    return new Element(id, SCOPE, typeCode, displayNo, displayNo);
  }

  static Element el(String id, String typeCode, int displayNo, int sourceOrder) {
    return new Element(id, SCOPE, typeCode, displayNo, sourceOrder);
  }

  static Element elIn(Scope scope, String id, String typeCode, int displayNo, int sourceOrder) {
    return new Element(id, scope, typeCode, displayNo, sourceOrder);
  }

  static Operand src(String id) {
    return new Operand(Role.SOURCE, OperandKind.PROPOSITION, id, 1);
  }

  static Operand tgt(String id) {
    return new Operand(Role.TARGET, OperandKind.PROPOSITION, id, 2);
  }

  static Operand srcRel(String id) {
    return new Operand(Role.SOURCE, OperandKind.RELATION, id, 1);
  }

  static Operand tgtRel(String id) {
    return new Operand(Role.TARGET, OperandKind.RELATION, id, 2);
  }

  static Operand mem(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.PROPOSITION, id, ordinal);
  }

  static Operand memRel(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.RELATION, id, ordinal);
  }

  static RelationEntry ent(String id, RelationKind kind, String savedExpression, Operand... operands) {
    return entIn(SCOPE, id, kind, savedExpression, operands);
  }

  static RelationEntry entIn(Scope scope, String id, RelationKind kind, String savedExpression,
                             Operand... operands) {
    return new RelationEntry(
        new Relation(id, scope, kind, List.of(operands), null), savedExpression);
  }

  static Snapshot snapshot(boolean finalized, String gRev, String dRev, String rRev, String finalId,
                           List<Element> elements, List<RelationEntry> relations) {
    return new Snapshot(WORK_ID, CASE_NO, SCOPE, gRev, dRev, rRev, finalId, finalized,
        GENERATED_AT, elements, relations);
  }

  static Snapshot snapshot(List<Element> elements, List<RelationEntry> relations) {
    return snapshot(true, G_REV, D_REV, R_REV, FINAL_ID, elements, relations);
  }

  static RenderInput projectOk(Snapshot snapshot) {
    var result = RenderInputProjection.project(snapshot);
    if (result instanceof Projected projected) {
      assertInputWellFormed(projected.input());
      return projected.input();
    }
    fail("预期投影成功，实际=" + result);
    return null;
  }

  /** 渲染输入的 ID/回查/Schema 长度不变量，所有正例投影统一校验。 */
  static void assertInputWellFormed(RenderInput input) {
    assertNotNull(input.schemaVersion());
    assertNotNull(input.meta());
    assertNotNull(input.view());
    var nodeIds = new HashSet<String>();
    for (var node : input.nodes()) {
      assertNotNull(node.id());
      assertFalse(node.id().isBlank());
      assertTrue(node.id().length() <= 80, "节点 ID 超过 Schema maxLength 80：" + node.id());
      assertTrue(nodeIds.add(node.id()), "渲染输入节点 ID 重复：" + node.id());
      assertNotNull(node.label());
      assertTrue(node.label().length() <= 200, "节点 label 超过 Schema maxLength 200");
      if (node.expression() != null) {
        assertTrue(node.expression().length() <= 2000, "expression 超过 Schema maxLength 2000");
      }
    }
    var edgeIds = new HashSet<String>();
    for (var edge : input.edges()) {
      assertNotNull(edge.id());
      assertFalse(edge.id().isBlank());
      assertTrue(edge.id().length() <= 80, "边 ID 超过 Schema maxLength 80：" + edge.id());
      assertTrue(edgeIds.add(edge.id()), "渲染输入边 ID 重复：" + edge.id());
      assertTrue(nodeIds.contains(edge.from()), "结构边 from 悬空：" + edge);
      assertTrue(nodeIds.contains(edge.to()), "结构边 to 悬空：" + edge);
      var relation = inputNode(input, edge.to());
      assertEquals(RenderInput.NodeKind.RELATION, relation.kind(), "结构边 to 应为关系节点：" + edge);
      assertTrue(edge.ordinal() >= 1, "结构边 ordinal 必须从 1 起：" + edge);
    }
    for (var warning : input.warnings()) {
      assertNotNull(warning.code());
      assertFalse(warning.code().isBlank());
      assertTrue(warning.code().length() <= 64);
      assertNotNull(warning.message());
      assertTrue(warning.message().length() <= 500);
    }
  }

  static RenderInput projectViewOk(Snapshot snapshot, RenderInput.View view) {
    var result = RenderInputProjection.project(snapshot, view);
    if (result instanceof Projected projected) return projected.input();
    fail("预期视图投影成功 view=" + view + "，实际=" + result);
    return null;
  }

  static RenderInputProjection.Rejected rejected(RenderInputProjection.Result result) {
    if (result instanceof RenderInputProjection.Rejected rejected) return rejected;
    fail("预期投影拒绝，实际=" + result);
    return null;
  }

  static boolean hasIssue(RenderInputProjection.Result result, IssueKind kind, String targetId) {
    if (!(result instanceof RenderInputProjection.Rejected rejected)) return false;
    return rejected.issues().stream().anyMatch(issue ->
        issue.kind() == kind && java.util.Objects.equals(issue.targetId(), targetId));
  }

  static LayoutResult layoutOk(Snapshot snapshot) {
    return layoutOk(projectOk(snapshot), VIEWPORT);
  }

  static LayoutResult layoutOk(RenderInput input, LayoutConfig config) {
    var layout = ArgumentGraphLayout.layout(input, config);
    assertWellFormed(layout, input, config);
    return layout;
  }

  static RenderInput.Node inputNode(RenderInput input, String id) {
    return input.nodes().stream().filter(node -> node.id().equals(id)).findFirst()
        .orElseThrow(() -> new AssertionError("RenderInput 缺少节点 " + id + "，实际=" + input.nodes()));
  }

  static LayoutNode layoutNode(LayoutResult layout, String visualId) {
    return layout.nodes().stream().filter(node -> node.id().equals(visualId)).findFirst()
        .orElseThrow(() -> new AssertionError(
            "布局缺少可视节点 " + visualId + "，实际=" + layout.nodes()));
  }

  /** 按回查 ID 找到唯一包含该 RenderInput 节点的可视节点（合并圆时多个业务 ID 指向同一可视节点）。 */
  static LayoutNode visualOf(LayoutResult layout, String originNodeId) {
    var matches = layout.nodes().stream()
        .filter(node -> node.originNodeIds().contains(originNodeId)).toList();
    assertEquals(1, matches.size(),
        "回查节点 " + originNodeId + " 应唯一映射到一个可视节点，实际=" + matches);
    return matches.getFirst();
  }

  static RenderInput.Edge inputEdge(RenderInput input, String relationId, String fromId, Role role) {
    return input.edges().stream()
        .filter(edge -> edge.to().equals(relationId) && edge.from().equals(fromId)
            && edge.role() == role)
        .findFirst()
        .orElseThrow(() -> new AssertionError(
            "缺少结构边 relation=" + relationId + " from=" + fromId + " role=" + role
                + "，实际=" + input.edges()));
  }

  static List<LayoutEdge> edgesOfRelation(LayoutResult layout, String relationId) {
    return layout.edges().stream().filter(edge -> edge.relationIds().contains(relationId)).toList();
  }

  static LayoutEdge onlyArrowOf(LayoutResult layout, String relationId) {
    var arrows = edgesOfRelation(layout, relationId).stream().filter(LayoutEdge::arrow).toList();
    assertEquals(1, arrows.size(),
        "关系 " + relationId + " 应恰有一条带箭头的绘图边，实际=" + edgesOfRelation(layout, relationId));
    return arrows.getFirst();
  }

  static LayoutEdge edgeBetween(LayoutResult layout, String fromVisualId, String toVisualId) {
    var matches = layout.edges().stream()
        .filter(edge -> edge.from().equals(fromVisualId) && edge.to().equals(toVisualId)).toList();
    assertEquals(1, matches.size(),
        "绘图边 " + fromVisualId + " -> " + toVisualId + " 应唯一，实际=" + matches);
    return matches.getFirst();
  }

  static LayoutEdge edgeBetweenUndirected(LayoutResult layout, String aVisualId, String bVisualId) {
    var matches = layout.edges().stream()
        .filter(edge -> (edge.from().equals(aVisualId) && edge.to().equals(bVisualId))
            || (edge.from().equals(bVisualId) && edge.to().equals(aVisualId)))
        .toList();
    assertEquals(1, matches.size(),
        "无向绘图边 " + aVisualId + " <-> " + bVisualId + " 应唯一，实际=" + matches);
    return matches.getFirst();
  }

  static void assertWellFormed(LayoutResult layout, RenderInput input, LayoutConfig config) {
    assertNotNull(layout, "布局结果不得为 null");
    assertNotNull(layout.algorithmVersion());
    assertFalse(layout.algorithmVersion().isBlank(), "应提供非空算法版本");
    assertEquals(ArgumentGraphLayout.ALGORITHM_VERSION, layout.algorithmVersion());
    assertTrue(Double.isFinite(layout.canvasWidth()) && layout.canvasWidth() > 0,
        "画布宽度必须有限且为正：" + layout.canvasWidth());
    assertTrue(Double.isFinite(layout.canvasHeight()) && layout.canvasHeight() > 0,
        "画布高度必须有限且为正：" + layout.canvasHeight());
    assertTrue(layout.canvasWidth() >= config.viewportWidth(),
        "画布宽度不得小于视口：" + layout.canvasWidth() + " < " + config.viewportWidth());
    assertTrue(layout.canvasHeight() >= config.viewportHeight(),
        "画布高度不得小于视口：" + layout.canvasHeight() + " < " + config.viewportHeight());
    assertEquals(input.meta().preview(), layout.preview(), "预览标记应与渲染输入 meta.preview 一致");
    assertEquals(input.meta().exportReady(), layout.exportReady(),
        "可导出标记应与渲染输入 meta.exportReady 一致");
    assertNotNull(layout.warnings());
    assertTrue(layout.warnings().containsAll(input.warnings()),
        "布局警告应保留渲染输入警告：" + input.warnings() + " / " + layout.warnings());
    assertNotNull(layout.fold());
    assertNotNull(layout.fold().hiddenNodeIds());
    assertNotNull(layout.fold().hints());
    assertNotNull(layout.nodes());
    assertNotNull(layout.edges());

    var inputIds = new HashSet<String>();
    for (var node : input.nodes()) assertTrue(inputIds.add(node.id()), "输入节点 ID 重复 " + node.id());

    var visualIds = new HashSet<String>();
    var seenOrigins = new ArrayList<String>();
    for (var node : layout.nodes()) {
      assertTrue(visualIds.add(node.id()), "可视节点 ID 重复 " + node.id());
      assertTrue(node.layer() >= 0, "层号不得为负：" + node);
      assertFinitePositive(node.x(), node.y(), node.width(), node.height(), node);
      assertTrue(node.x() >= -1e-6 && node.y() >= -1e-6
              && node.x() + node.width() <= layout.canvasWidth() + 1e-6
              && node.y() + node.height() <= layout.canvasHeight() + 1e-6,
          "节点越出画布：" + node + "，画布=" + layout.canvasWidth() + "x" + layout.canvasHeight());
      assertNotNull(node.style());
      assertNotNull(node.originNodeIds());
      assertFalse(node.originNodeIds().isEmpty(), "可视节点必须可回查至少一个业务节点：" + node);
      for (String origin : node.originNodeIds()) {
        assertTrue(inputIds.contains(origin), "可视节点回查了不存在的业务节点：" + origin);
        seenOrigins.add(origin);
      }
      assertEquals(layout.preview(), node.style().translucent(),
          "半透明语义应仅由 preview 决定：" + node);
    }
    assertEquals(inputIds.size(), seenOrigins.size(),
        "每个 RenderInput 节点必须恰好映射到一个可视节点（不丢失、不重复膨胀），回查=" + seenOrigins);
    assertEquals(inputIds, Set.copyOf(seenOrigins), "可视节点回查集合应等于输入节点集合");

    for (int i = 0; i < layout.nodes().size(); i++) {
      var a = layout.nodes().get(i);
      if (!a.visible()) continue;
      for (int j = i + 1; j < layout.nodes().size(); j++) {
        var b = layout.nodes().get(j);
        if (!b.visible()) continue;
        boolean overlap = a.x() < b.x() + b.width() - 1e-6
            && b.x() < a.x() + a.width() - 1e-6
            && a.y() < b.y() + b.height() - 1e-6
            && b.y() < a.y() + a.height() - 1e-6;
        assertFalse(overlap, "可见节点框重叠：" + a + " 与 " + b);
      }
    }

    var inputEdgeIds = new HashSet<String>();
    for (var edge : input.edges()) {
      assertTrue(inputEdgeIds.add(edge.id()), "输入边 ID 重复 " + edge.id());
    }
    var inputRelationIds = new HashSet<String>();
    for (var node : input.nodes()) {
      if (node.kind() == RenderInput.NodeKind.RELATION) inputRelationIds.add(node.id());
    }
    var layoutEdgeIds = new HashSet<String>();
    for (var edge : layout.edges()) {
      assertTrue(layoutEdgeIds.add(edge.id()), "布局边 ID 重复 " + edge.id());
      assertTrue(visualIds.contains(edge.from()), "布局边起点不存在：" + edge);
      assertTrue(visualIds.contains(edge.to()), "布局边终点不存在：" + edge);
      assertNotNull(edge.relationNodeId());
      assertTrue(visualIds.contains(edge.relationNodeId()),
          "布局边 relationNodeId 必须指向可视节点：" + edge);
      assertNotNull(edge.originEdgeIds());
      assertFalse(edge.originEdgeIds().isEmpty(), "布局边必须保留结构边回查：" + edge);
      assertTrue(inputEdgeIds.containsAll(edge.originEdgeIds()),
          "布局边回查了不存在的结构边：" + edge);
      assertNotNull(edge.relationIds());
      assertFalse(edge.relationIds().isEmpty(), "布局边必须保留关系回查：" + edge);
      assertTrue(inputRelationIds.containsAll(edge.relationIds()),
          "布局边回查了不存在的关系节点：" + edge);
      assertNotNull(edge.style());
      assertEquals(layout.preview(), edge.style().translucent(),
          "半透明语义应仅由 preview 决定：" + edge);
    }
    if (layout.cycle() != null) {
      assertNotNull(layout.cycle().nodeIds());
      assertNotNull(layout.cycle().linkIds());
      assertFalse(layout.cycle().nodeIds().isEmpty());
      for (String id : layout.cycle().nodeIds()) {
        assertTrue(inputIds.contains(id), "环节点应为 RenderInput 节点 ID：" + id);
      }
      for (String id : layout.cycle().linkIds()) {
        assertTrue(layoutEdgeIds.contains(id), "环相关边应为布局边 ID：" + id);
      }
    }
    if (layout.rootId() != null) {
      var root = layoutNode(layout, layout.rootId());
      assertEquals(0, root.layer(), "布局根应位于第 0 层：" + root);
      var origins = root.originNodeIds();
      assertTrue(origins.stream().anyMatch(id -> inputNode(input, id).kind() == RenderInput.NodeKind.PROPOSITION),
          "布局根不得选为非命题或关系节点：" + root);
    }
  }

  private static void assertFinitePositive(double x, double y, double width, double height,
                                           Object context) {
    assertTrue(Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(width)
        && Double.isFinite(height), "坐标/尺寸出现 NaN 或无穷值：" + context);
    assertTrue(width > 0 && height > 0, "节点尺寸必须为正：" + context);
  }

  static String contractText(String... parts) throws IOException {
    Path path = null;
    for (Path base : List.of(Path.of("..", "..", "contracts", "relation-render"),
        Path.of("contracts", "relation-render"))) {
      Path candidate = base;
      for (String part : parts) candidate = candidate.resolve(part);
      if (Files.isRegularFile(candidate)) {
        path = candidate;
        break;
      }
    }
    assertNotNull(path, "找不到契约文件 " + String.join("/", parts)
        + "；user.dir=" + Path.of("").toAbsolutePath());
    return Files.readString(path, StandardCharsets.UTF_8);
  }

  static String resourceText(String path) throws IOException {
    try (InputStream in = F8GraphFixtures.class.getClassLoader().getResourceAsStream(path)) {
      assertNotNull(in, "找不到测试资源 " + path);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
