package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.*;
import cn.edu.nju.legalargument.relationrender.RenderInput.*;
import java.util.stream.Collectors;

/** Coordinates are top-left pixels. Inputs come from RenderInputProjection. */
public final class ArgumentGraphLayout {
  public static final String ALGORITHM_VERSION = "2.0";
  public record LayoutConfig(double viewportWidth, double viewportHeight) {
    public LayoutConfig {
      if (!Double.isFinite(viewportWidth) || !Double.isFinite(viewportHeight)
          || viewportWidth <= 0 || viewportHeight <= 0) throw new IllegalArgumentException("视口无效");
    }
  }
  public enum StyleCategory { PROPOSITION, NON_PROPOSITION, SUPPORT, OBJECTION, COMBINATION, MATCH, IDENTITY }
  public enum NodeShape { RECTANGLE, CIRCLE, IDENTITY_BOX }
  public record NodeStyle(StyleCategory category, NodeShape shape, boolean dashed, boolean translucent) {}
  public record EdgeStyle(StyleCategory category, boolean dashed, boolean translucent) {}
  public record LayoutNode(String id, NodeKind kind, String label, String typeCode, String symbol,
      String expression, int layer, double x, double y, double width, double height,
      boolean visible, NodeStyle style, List<String> originNodeIds) {}
  public record LayoutEdge(String id, String from, String to, String relationNodeId,
      List<String> originEdgeIds, List<String> relationIds, boolean arrow, EdgeStyle style,
      String expression, String symbol) {}
  public record Fold(boolean folded, List<String> hiddenNodeIds, List<FoldHint> hints) {}
  public record FoldHint(String anchorNodeId, List<String> hiddenNodeIds, String label) {}
  public record Cycle(List<String> nodeIds, List<String> linkIds) {}
  public record LayoutResult(String algorithmVersion, double canvasWidth, double canvasHeight,
      String rootId, List<LayoutNode> nodes, List<LayoutEdge> edges, Cycle cycle, Fold fold,
      List<RenderInput.Warning> warnings, boolean preview, boolean exportReady) {}
  public record DiffOverlay(String relationId, List<String> codes) {
    public DiffOverlay { codes = List.copyOf(codes); }
  }
  public record ComparisonLane(String versionId, RenderInput renderInput, LayoutResult layout,
      List<DiffOverlay> differences, List<String> diffRelationIds, List<String> diffEdgeIds) {
    public ComparisonLane {
      differences = List.copyOf(differences);
      diffRelationIds = List.copyOf(diffRelationIds);
      diffEdgeIds = List.copyOf(diffEdgeIds);
    }
  }
  public record ComparisonLayout(String algorithmVersion, List<ComparisonLane> lanes,
      boolean preview, boolean exportReady) {
    public ComparisonLayout { lanes = List.copyOf(lanes); }
  }

  private final RenderInput input;
  private final RenderTopology g;
  private final Map<String, String> visual = new HashMap<>();
  private final Map<String, List<String>> origins = new LinkedHashMap<>();

  private ArgumentGraphLayout(RenderInput input) {
    this.input = input;
    g = new RenderTopology(input);
    // Alias every M sharing a particular J to that J, regardless of relation ID order.
    for (var n : input.nodes()) {
      String id = n.id();
      if (n.relationKind() == RelationKind.M && g.nodes.get(g.source(id)).relationKind() == RelationKind.J)
        id = g.source(id);
      visual.put(n.id(), id);
      origins.computeIfAbsent(id, k -> new ArrayList<>()).add(n.id());
    }
  }

  public static LayoutResult layout(RenderInput input, LayoutConfig config) {
    if (input == null || !"1.0".equals(input.schemaVersion()) || input.view() == null)
      throw new IllegalArgumentException("仅支持 schemaVersion 1.0 的渲染输入");
    if (input.view() == View.PROPOSITION_ROUND) return propositionRoundLayout(input, config);
    if (input.view() != View.FULL && input.view() != View.COMPARISON)
      throw new IllegalArgumentException("不支持的图示视图");
    return new ArgumentGraphLayout(input).place(config);
  }

  /** 命题轮视图：仅命题节点、无关系连线，按原文顺序确定性网格排列（非正式、不可导出）。 */
  private static LayoutResult propositionRoundLayout(RenderInput input, LayoutConfig config) {
    if (!input.edges().isEmpty()
        || input.nodes().stream().anyMatch(n -> n.kind() != NodeKind.PROPOSITION))
      throw new IllegalArgumentException("命题轮视图仅包含命题节点且无关系连线");
    int columns = Math.max(1, Math.min(8, input.nodes().size()));
    double cellWidth = 0;
    for (var n : input.nodes())
      cellWidth = Math.max(cellWidth, Math.max(72, 28 + GraphDrawing.measure(n.label())));
    boolean preview = input.meta().preview();
    var placed = new ArrayList<LayoutNode>();
    double right = 24;
    double bottom = 24;
    int index = 0;
    for (var n : input.nodes()) {
      int row = index / columns;
      int col = index % columns;
      double x = 24 + col * (cellWidth + 24);
      double y = 24 + row * 64;
      var style = new NodeStyle(StyleCategory.PROPOSITION, NodeShape.RECTANGLE, false, preview);
      placed.add(new LayoutNode(n.id(), n.kind(), n.label(), n.typeCode(), null, null, row, x, y,
          cellWidth, 40, true, style, List.of(n.id())));
      right = Math.max(right, x + cellWidth);
      bottom = Math.max(bottom, y + 40);
      index++;
    }
    double width = Math.max(config.viewportWidth(), right + 24);
    double height = Math.max(config.viewportHeight(), bottom + 24);
    return new LayoutResult(ALGORITHM_VERSION, width, height, null, List.copyOf(placed), List.of(),
        null, new Fold(false, List.of(), List.of()), input.warnings(), preview,
        input.meta().exportReady());
  }

  /** 对照视图布局：各授权版本独立布局并排展示，差异只按调用方给出的差异标记叠加（红色虚线由前端读取）。 */
  public static ComparisonLayout layoutComparison(
      RenderInputProjection.ComparisonProjected projected, LayoutConfig config) {
    if (projected == null) throw new IllegalArgumentException("缺少对照投影");
    var lanes = new ArrayList<ComparisonLane>();
    boolean preview = false;
    for (var source : projected.lanes()) {
      var laneLayout = layout(source.input(), config);
      preview |= laneLayout.preview();
      var diffs = new ArrayList<DiffOverlay>();
      for (var mark : projected.marks()) {
        if (mark.versionId().equals(source.versionId()))
          diffs.add(new DiffOverlay(mark.relationId(), mark.codes()));
      }
      var diffRelationIds = diffs.stream().map(DiffOverlay::relationId).toList();
      var diffSet = new HashSet<>(diffRelationIds);
      var diffEdgeIds = laneLayout.edges().stream()
          .filter(e -> e.relationIds().stream().anyMatch(diffSet::contains))
          .map(LayoutEdge::id).toList();
      lanes.add(new ComparisonLane(source.versionId(), source.input(), laneLayout,
          List.copyOf(diffs), List.copyOf(diffRelationIds), diffEdgeIds));
    }
    return new ComparisonLayout(ALGORITHM_VERSION, List.copyOf(lanes), preview, false);
  }

  private static StyleCategory category(Node n) {
    if (n.kind() == NodeKind.PROPOSITION) return StyleCategory.PROPOSITION;
    if (n.kind() == NodeKind.NON_PROPOSITION) return StyleCategory.NON_PROPOSITION;
    return switch (n.relationKind()) {
      case S -> StyleCategory.SUPPORT;
      case A -> StyleCategory.OBJECTION;
      case J -> StyleCategory.COMBINATION;
      case M -> StyleCategory.MATCH;
      case I -> StyleCategory.IDENTITY;
    };
  }

  private List<LayoutEdge> links() {
    var result = new ArrayList<LayoutEdge>();
    g.operands.forEach((id, ops) -> {
      Node n = g.nodes.get(id);
      String center = visual.get(id);
      var style = new EdgeStyle(category(n), false, input.meta().preview());
      if (ops.getFirst().role() == Role.MEMBER) {
        for (Edge e : ops) {
          result.add(new LayoutEdge(e.id(), visual.get(e.from()), center, center,
              List.of(e.id()), List.of(id), false, style, n.expression(), n.symbol()));
        }
      } else {
        result.add(new LayoutEdge(ops.getFirst().id(), visual.get(g.source(id)), visual.get(g.target(id)),
            center, ops.stream().map(Edge::id).toList(), List.of(id), true, style, n.expression(), n.symbol()));
      }
    });
    return List.copyOf(result);
  }

  // Only outgoing support disqualifies a supported conclusion. Without support sinks
  // a directed sink or the last proposition is just a display anchor.
  private List<String> roots(List<LayoutEdge> links) {
    var supported = new HashSet<String>();
    var supporting = new HashSet<String>();
    var targets = new HashSet<String>();
    var sources = new HashSet<String>();
    for (var e : links) {
      if (!e.arrow()) continue;
      targets.add(e.to());
      sources.add(e.from());
      if (e.style().category() == StyleCategory.SUPPORT) {
        supported.add(e.to());
        supporting.add(e.from());
      }
    }
    var props = input.nodes().stream().filter(n -> n.kind() == NodeKind.PROPOSITION).map(Node::id).toList();
    var conclusions = props.stream().filter(id -> supported.contains(id) && !supporting.contains(id)).toList();
    if (!conclusions.isEmpty() || props.isEmpty()) return conclusions;
    var sinks = props.stream().filter(id -> targets.contains(id) && !sources.contains(id)).toList();
    return sinks.isEmpty() ? List.of(props.getLast()) : sinks;
  }

  private Map<String, Integer> layers(List<LayoutEdge> links, Set<String> roots) {
    var graph = new GraphDependencies();
    for (var e : links) {
      String center = e.relationNodeId();
      if (e.arrow() && roots.contains(e.from()) && !roots.contains(e.to())) {
        // An A/M leaving a conclusion is drawn downwards. Its arrow still points to target.
        graph.add(e.from(), center);
        graph.add(center, e.to());
      } else {
        if (e.arrow()) graph.add(e.to(), center);
        if (!center.equals(e.from()) && !roots.contains(e.from())) graph.add(center, e.from());
      }
    }
    return graph.layers();
  }

  private String label(Node n) {
    if (n.kind() == NodeKind.PROPOSITION) return "p" + n.displayNo();
    if (n.relationKind() != RelationKind.I) return n.label();
    return g.operands.get(n.id()).stream().map(e -> g.nodes.get(e.from()).label())
        .collect(Collectors.joining("/"));
  }

  private LayoutResult place(LayoutConfig config) {
    var links = links();
    var roots = roots(links);
    String root = roots.isEmpty() ? null : roots.getLast();
    var layers = layers(links, Set.copyOf(roots));
    boolean fold = input.nodes().size() > 60;
    boolean preview = input.meta().preview();
    var rows = new TreeMap<Integer, List<String>>();
    for (String id : origins.keySet())
      rows.computeIfAbsent(layers.getOrDefault(id, 0), k -> new ArrayList<>()).add(id);

    var placed = new ArrayList<LayoutNode>();
    var hidden = new ArrayList<String>();
    double width = config.viewportWidth();
    double height = config.viewportHeight();
    for (var row : rows.entrySet()) {
      int layer = row.getKey();
      boolean visible = !fold || layer < 3;
      for (String id : row.getValue()) {
        var ids = List.copyOf(origins.get(id));
        Node n = ids.size() == 1 ? g.nodes.get(id) : ids.stream().filter(i -> !id.equals(i))
            .map(g.nodes::get).findFirst().orElseThrow();
        var shape = n.kind() != NodeKind.RELATION ? NodeShape.RECTANGLE
            : n.relationKind() == RelationKind.I ? NodeShape.IDENTITY_BOX : NodeShape.CIRCLE;
        String label = label(n);
        double w = shape == NodeShape.CIRCLE ? 40 : Math.max(72, 28 + GraphDrawing.measure(label));
        var style = new NodeStyle(category(n), shape, n.kind() == NodeKind.NON_PROPOSITION, preview);
        placed.add(new LayoutNode(id, n.kind(), label, n.typeCode(), n.symbol(), n.expression(),
            layer, 0, 0, w, 40, visible, style, ids));
        if (!visible) hidden.addAll(ids);
      }
    }
    placed = arrange(placed, links);
    for (var node : placed) {
      width = Math.max(width, node.x() + node.width() + 24);
      height = Math.max(height, node.y() + node.height() + 24);
    }
    var hiddenIds = List.copyOf(hidden);
    var foldState = new Fold(fold, hiddenIds, hidden.isEmpty() ? List.of()
        : List.of(new FoldHint(root, hiddenIds, "展开全部")));
    Cycle cycle = null;
    if (input.cycle() != null) {
      var ids = Set.copyOf(input.cycle());
      cycle = new Cycle(input.cycle(), links.stream().filter(e -> e.arrow()
          && ids.contains(e.relationIds().getFirst())).map(LayoutEdge::id).toList());
    }
    return new LayoutResult(ALGORITHM_VERSION, width, height, root, List.copyOf(placed), links,
        cycle, foldState, input.warnings(), preview, input.meta().exportReady() && cycle == null);
  }

  // Preserve logical layers for folding. Physical rows can also contain a side attack
  // or an independent identity group. Only exclusive leaves may move with their owner.
  private ArrayList<LayoutNode> arrange(List<LayoutNode> nodes, List<LayoutEdge> links) {
    var uses = new HashMap<String, Integer>();
    input.edges().forEach(e -> uses.merge(e.from(), 1, Integer::sum));
    var byId = new HashMap<String, LayoutNode>();
    nodes.forEach(n -> byId.put(n.id(), n));
    var side = new LinkedHashMap<String, LayoutEdge>();
    var detached = new HashSet<String>();
    var identities = new ArrayList<LayoutNode>();
    for (var n : nodes) {
      if (n.style().shape() != NodeShape.IDENTITY_BOX || uses.containsKey(n.id())) continue;
      var members = g.operands.get(n.id());
      if (members.stream().allMatch(e -> uses.get(e.from()) == 1
          && g.nodes.get(e.from()).kind() == NodeKind.PROPOSITION)) {
        identities.add(n);
        detached.add(n.id());
        members.forEach(e -> detached.add(e.from()));
      }
    }
    for (var e : links) {
      if (e.style().category() == StyleCategory.OBJECTION
          && byId.get(e.to()).style().category() == StyleCategory.SUPPORT
          && byId.get(e.from()).kind() == NodeKind.PROPOSITION
          && uses.get(e.from()) == 1 && !uses.containsKey(e.relationNodeId())
          && side.putIfAbsent(e.to(), e) == null) {
        detached.add(e.from());
        detached.add(e.relationNodeId());
      }
    }

    var rows = new TreeMap<Integer, List<LayoutNode>>();
    var result = new ArrayList<LayoutNode>();
    double top = 24;
    for (var n : nodes) {
      if (n.kind() == NodeKind.NON_PROPOSITION) {
        result.add(at(n, 24, top));
        top += 64;
      } else if (!detached.contains(n.id())) {
        rows.computeIfAbsent(n.layer(), k -> new ArrayList<>()).add(n);
      }
    }

    // Measure from the leaves up. Shared children contribute to the centre of
    // each parent, but are placed once. Resolve conflicts in projection order.
    var children = new HashMap<String, List<String>>();
    for (var e : links) {
      for (var id : List.of(e.from(), e.to())) {
        var a = byId.get(id);
        var b = byId.get(e.relationNodeId());
        if (detached.contains(id) || detached.contains(b.id()) || a.layer() == b.layer()) continue;
        var parent = a.layer() < b.layer() ? a : b;
        children.computeIfAbsent(parent.id(), k -> new ArrayList<>()).add(parent == a ? b.id() : id);
      }
    }
    var centers = new HashMap<String, Double>();
    double right = 24;
    for (var row : rows.descendingMap().values()) {
      double left = 24;
      for (var n : row) {
        var span = children.getOrDefault(n.id(), List.of()).stream()
            .mapToDouble(centers::get).summaryStatistics();
        double ideal = span.getCount() == 0 ? left : (span.getMin() + span.getMax()) / 2;
        double x = Math.max(left, ideal - n.width() / 2);
        centers.put(n.id(), x + n.width() / 2);
        left = x + n.width() + 56;
        right = Math.max(right, left - 56);
      }
    }
    double bottom = top;
    for (var row : rows.values()) {
      double y = top + row.getFirst().layer() * 88;
      bottom = Math.max(bottom, y);
      double lane = right + 60;
      for (var n : row) {
        result.add(at(n, centers.get(n.id()) - n.width() / 2, y));
        var attack = side.get(n.id());
        if (attack != null) {
          var source = byId.get(attack.from());
          result.add(at(byId.get(attack.relationNodeId()), lane, y));
          result.add(at(source, lane + 96, y));
          lane += 152 + source.width();
        }
      }
      if (row.getFirst().layer() == rows.lastKey()) right = Math.max(right, lane - 60);
    }
    double x = rows.isEmpty() ? 24 : right + 56;
    for (var n : identities) {
      result.add(at(n, x, bottom));
      x += n.width() + 56;
    }
    // Keep original selectable endpoints for layout consumers. The drawing
    // replaces these exclusive members with the slash box and retains their IDs.
    for (var n : identities) {
      for (var member : g.operands.get(n.id())) {
        var p = byId.get(member.from());
        result.add(at(p, x, bottom));
        x += p.width() + 56;
      }
    }
    return result;
  }

  private static LayoutNode at(LayoutNode n, double x, double y) {
    return new LayoutNode(n.id(), n.kind(), n.label(), n.typeCode(), n.symbol(), n.expression(),
        n.layer(), x, y, n.width(), n.height(), n.visible(), n.style(), n.originNodeIds());
  }
}
