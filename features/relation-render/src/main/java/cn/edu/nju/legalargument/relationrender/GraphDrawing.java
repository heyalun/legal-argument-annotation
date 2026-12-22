package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.util.*;

/** Shared visible geometry. The editor canvas can be larger than the exported content. */
final class GraphDrawing {
  static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 16);
  private static final FontRenderContext METRICS = new FontRenderContext(null, true, true);
  static int measure(String s) {
    return (int) Math.ceil(FONT.getStringBounds(s, METRICS).getWidth());
  }

  record Point(double x, double y) {}
  record Route(LayoutEdge edge, List<Point> points, List<Point> head) {}
  record Caption(double x, double y, String text, StyleCategory category) {}
  final List<Route> routes = new ArrayList<>();
  final List<Caption> captions = new ArrayList<>();
  final Map<String, LayoutNode> nodes = new LinkedHashMap<>();
  final Map<String, List<String>> members = new HashMap<>();
  int width, height;
  double divider, top;
  private double lane;

  GraphDrawing(RenderInput input, LayoutResult layout) {
    Set<String> hidden = layout.exportReady() && !layout.preview()
        ? Set.of() : hiddenOrigins(input, layout);
    for (var n : layout.nodes()) {
      if (n.originNodeIds().stream().anyMatch(id -> !hidden.contains(id))) nodes.put(n.id(), n);
    }
    var owners = new HashMap<String, Integer>();
    input.edges().forEach(e -> owners.merge(e.from(), 1, Integer::sum));
    var groups = new LinkedHashMap<String, Map<String, LayoutEdge>>();
    for (var e : layout.edges()) {
      if (!Collections.disjoint(e.relationIds(), hidden) || !nodes.containsKey(e.from())
          || !nodes.containsKey(e.to()) || !nodes.containsKey(e.relationNodeId())) continue;
      groups.computeIfAbsent(e.relationNodeId(), k -> new LinkedHashMap<>())
          .put(e.relationIds().getFirst(), e);
      if (e.style().category() == StyleCategory.IDENTITY)
        members.computeIfAbsent(e.to(), k -> new ArrayList<>()).add(e.from());
    }
    members.entrySet().removeIf(entry -> owners.containsKey(entry.getKey())
        || entry.getValue().stream().anyMatch(id -> owners.get(id) != 1
            || nodes.get(id).kind() != RenderInput.NodeKind.PROPOSITION));
    members.values().forEach(ids -> ids.forEach(nodes::remove));

    double right = 0, bottom = 0;
    top = 24;
    for (var n : nodes.values()) {
      if (n.kind() == RenderInput.NodeKind.NON_PROPOSITION) {
        top = Math.max(top, n.y() + n.height() + 24);
        width = Math.max(width, (int) n.width() + 48);
      } else {
        right = Math.max(right, n.x() + n.width());
      }
      bottom = Math.max(bottom, n.y() + n.height());
    }
    lane = right + 48;
    for (var e : layout.edges()) {
      if (!Collections.disjoint(e.relationIds(), hidden)) continue;
      var a = nodes.get(e.from());
      var b = nodes.get(e.to());
      var via = nodes.get(e.relationNodeId());
      if (via == null || b == null) continue;
      if (a == null) {
        if (members.containsKey(b.id())) routes.add(new Route(e, List.of(), List.of()));
        continue;
      }
      if (a != via && b != via) connect(e, a, via, false);
      connect(e, b == via ? a : via, b, e.arrow());
    }
    divider = lane;
    width = Math.max(width, (int) right + 48);
    if (!groups.isEmpty()) legend(groups, bottom);
    height = Math.max(height, (int) bottom + 24);
    // The information strip spans the final drawing, independent of graph ranks.
    nodes.replaceAll((id, n) -> n.kind() != RenderInput.NodeKind.NON_PROPOSITION ? n
        : new LayoutNode(id, n.kind(), n.label(), n.typeCode(), n.symbol(), n.expression(),
            n.layer(), n.x(), n.y(), width - 48, n.height(), n.visible(), n.style(), n.originNodeIds()));
  }

  private void legend(Map<String, Map<String, LayoutEdge>> groups, double bottom) {
    double column = divider + 24;
    double y = top + 16;
    captions.add(new Caption(column, y, "关系表达式", StyleCategory.PROPOSITION));
    y += 36;
    int index = 0;
    for (var group : groups.entrySet()) {
      var n = nodes.get(group.getKey());
      var style = n.style().category();
      String key = "[" + (++index) + "]";
      String name = switch (style) {
        case MATCH -> group.getValue().size() > 1 ? "组合与匹配" : "匹配";
        case COMBINATION -> "组合";
        case SUPPORT -> "支持";
        case OBJECTION -> "反对";
        case IDENTITY -> "同一";
        default -> throw new IllegalStateException();
      };
      double badge = n.x() + n.width() + 4;
      captions.add(new Caption(badge, n.y() - 5, key, style));
      captions.add(new Caption(column, y, key, style));
      captions.add(new Caption(column + 54, y, name, style));
      width = Math.max(width, (int) column + 78 + measure(name));
      for (var e : group.getValue().values()) {
        String s = e.expression();
        for (int i = 0; i < s.length();) {
          int end = i;
          for (int count = 0; count < 38 && end < s.length(); count++)
            end += Character.charCount(s.codePointAt(end));
          String line = s.substring(i, end);
          y += 24;
          captions.add(new Caption(column + 54, y, line, StyleCategory.PROPOSITION));
          width = Math.max(width, (int) column + 78 + measure(line));
          i = end;
        }
      }
      height = (int) y + 30;
      y += Math.clamp((bottom - top) / groups.size() - 24, 34, 58);
    }
  }

  static double cx(LayoutNode n) { return n.x() + n.width() / 2; }
  static double cy(LayoutNode n) { return n.y() + n.height() / 2; }

  private void connect(LayoutEdge e, LayoutNode a, LayoutNode b, boolean arrow) {
    if (a == b) return;
    double x = cx(a), y = cy(a), u = cx(b), v = cy(b);
    double dx = Math.signum(u - x), dy = Math.signum(v - y);
    var path = new ArrayList<Point>();
    if (dy == 0) {
      path.add(new Point(x + dx * a.width() / 2, y));
      path.add(new Point(u - dx * b.width() / 2, v));
    } else {
      path.add(new Point(x, y + dy * a.height() / 2));
      if (Math.abs(v - y) > 88) {
        path.add(new Point(x, y + dy * 44));
        path.add(new Point(lane, y + dy * 44));
        path.add(new Point(lane, v - dy * 44));
        path.add(new Point(u, v - dy * 44));
        lane += 14;
      } else if (dx != 0 && !arrow && b.style().shape() == NodeShape.CIRCLE
          && Math.abs(x - u) > b.width() / 2
          && nodes.values().stream().noneMatch(n -> n != b && cy(n) == v
              && n.x() < Math.max(x,u) && n.x() + n.width() > Math.min(x,u))) {
        path.add(new Point(x, v));
        path.add(new Point(u - dx * b.width() / 2, v));
      } else if (dx != 0) {
        path.add(new Point(x, (y + v) / 2));
        path.add(new Point(u, (y + v) / 2));
      }
      if (path.getLast().y() != v) path.add(new Point(u, v - dy * b.height() / 2));
    }
    var tip = path.getLast();
    var prev = path.get(path.size() - 2);
    double ax = Math.signum(tip.x() - prev.x()), ay = Math.signum(tip.y() - prev.y());
    double bx = tip.x() - ax * 11, by = tip.y() - ay * 11;
    routes.add(new Route(e, path, arrow ? List.of(tip,
        new Point(bx - ay * 5, by + ax * 5), new Point(bx + ay * 5, by - ax * 5)) : List.of()));
  }

  // Projection edges point from each operand to its owner. Propagate hiding before
  // drawing so nested expressions and identity boxes cannot reveal folded operands.
  private static Set<String> hiddenOrigins(RenderInput input, LayoutResult layout) {
    var hidden = new HashSet<String>();
    for (var node : layout.nodes()) {
      if (!node.visible()) hidden.addAll(node.originNodeIds());
    }
    if (hidden.isEmpty()) return hidden;
    var owners = new HashMap<String, List<String>>();
    for (var edge : input.edges()) {
      owners.computeIfAbsent(edge.from(), k -> new ArrayList<>()).add(edge.to());
    }
    var pending = new ArrayDeque<>(hidden);
    while (!pending.isEmpty()) {
      for (String owner : owners.getOrDefault(pending.removeFirst(), List.of())) {
        if (hidden.add(owner)) pending.addLast(owner);
      }
    }
    return hidden;
  }

  static String color(StyleCategory category) {
    return switch (category) {
      case SUPPORT -> "#176749";
      case OBJECTION -> "#b33435";
      case MATCH -> "#175faf";
      case COMBINATION -> "#7544a2";
      case IDENTITY -> "#915309";
      case NON_PROPOSITION -> "#606b78";
      case PROPOSITION -> "#23354b";
    };
  }

}
