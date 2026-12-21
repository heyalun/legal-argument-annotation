package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.*;
import cn.edu.nju.legalargument.relationrender.RenderInput.*;
import java.util.stream.Collectors;

/** Coordinates are top-left pixels. Inputs come from RenderInputProjection. */
public final class ArgumentGraphLayout {
  public static final String ALGORITHM_VERSION = "1.0";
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
    if (input.view() != View.FULL || !"1.0".equals(input.schemaVersion()))
      throw new IllegalArgumentException("仅支持 FULL 1.0");
    return new ArgumentGraphLayout(input).place(config);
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
      double x = 24;
      double y = 24 + layer * 96.0;
      for (String id : row.getValue()) {
        var ids = List.copyOf(origins.get(id));
        Node n = ids.size() == 1 ? g.nodes.get(id) : ids.stream().filter(i -> !id.equals(i))
            .map(g.nodes::get).findFirst().orElseThrow();
        var shape = n.kind() != NodeKind.RELATION ? NodeShape.RECTANGLE
            : n.relationKind() == RelationKind.I ? NodeShape.IDENTITY_BOX : NodeShape.CIRCLE;
        String label = label(n);
        double w = shape == NodeShape.CIRCLE ? 40 : Math.max(64, 24 + 12.0 * label.length());
        var style = new NodeStyle(category(n), shape, n.kind() == NodeKind.NON_PROPOSITION, preview);
        placed.add(new LayoutNode(id, n.kind(), label, n.typeCode(), n.symbol(), n.expression(),
            layer, x, y, w, 40, visible, style, ids));
        if (!visible) hidden.addAll(ids);
        x += w + 32;
      }
      width = Math.max(width, x);
      height = Math.max(height, y + 64);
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
}
