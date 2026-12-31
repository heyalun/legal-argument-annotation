package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutNode;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutResult;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.NodeShape;
import cn.edu.nju.legalargument.relationrender.GraphDrawing.Point;
import cn.edu.nju.legalargument.relationrender.RenderInput.NodeKind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Orthogonal routing for SVG and PNG. Keep in sync with the read-only graphRouting.ts. */
final class GraphRouting {
  private GraphRouting() {}

  // Keep lone premises below their conclusion when unrelated nodes widen its row.
  // Adjust only the drawing, leaving layout coordinates and saved offsets intact.
  static void alignColumns(LayoutResult layout, Map<String, LayoutNode> nodes) {
    if (layout.cycle() != null || layout.edges().isEmpty()) return;
    var counts = new HashMap<Double, Integer>();
    for (var node : layout.nodes()) counts.merge(node.y(), 1, Integer::sum);
    var uses = new HashMap<String, Integer>();
    for (var e : layout.edges()) {
      for (var id : List.of(e.from(), e.to(), e.relationNodeId())) uses.merge(id, 1, Integer::sum);
    }
    for (var edge : layout.edges()) {
      var a = nodes.get(edge.from());
      var b = nodes.get(edge.to());
      var via = nodes.get(edge.relationNodeId());
      if (!edge.arrow() || a == null || b == null || via == null
          || a.kind() != NodeKind.PROPOSITION || b.kind() != NodeKind.PROPOSITION
          || uses.get(a.id()) != 1 || uses.get(via.id()) != 1 || uses.get(b.id()) != 1
          || a.y() <= via.y() || via.y() <= b.y() || counts.get(a.y()) != 1
          || counts.get(via.y()) != 1) continue;
      double dx = GraphDrawing.cx(b) - GraphDrawing.cx(a);
      if (dx != 0 && GraphDrawing.cx(a) == GraphDrawing.cx(via)) {
        for (var n : List.of(a, via)) {
          nodes.put(n.id(), new LayoutNode(n.id(), n.kind(), n.label(), n.typeCode(), n.symbol(),
              n.expression(), n.layer(), n.x() + dx, n.y(), n.width(), n.height(),
              n.visible(), n.style(), n.originNodeIds()));
        }
      }
    }
  }

  // Route in a vertical frame, swapping both axes for side connections.
  private record Box(double left, double right, double top, double bottom) {
    static Box of(LayoutNode n, boolean sideways) {
      return sideways ? new Box(n.y(), n.y() + n.height(), n.x(), n.x() + n.width())
          : new Box(n.x(), n.x() + n.width(), n.y(), n.y() + n.height());
    }
  }

  private static boolean clear(List<Point> path, List<Box> boxes) {
    for (int i = 1; i < path.size(); i++) {
      var a = path.get(i - 1);
      var b = path.get(i);
      double left = Math.min(a.x(), b.x()), right = Math.max(a.x(), b.x());
      double top = Math.min(a.y(), b.y()), bottom = Math.max(a.y(), b.y());
      for (var box : boxes) {
        if (left < box.right && right > box.left && top < box.bottom && bottom > box.top)
          return false;
      }
    }
    return true;
  }

  private static List<Point> bridge(Point a, Point b, double y) {
    return a.x() == b.x() ? List.of(a, b)
        : List.of(a, new Point(a.x(), y), new Point(b.x(), y), b);
  }

  static List<Point> between(LayoutNode a, LayoutNode b, boolean arrow,
                             Iterable<LayoutNode> visible, double graphTop) {
    double gapY = Math.max(a.y(), b.y()) - Math.min(a.y() + a.height(), b.y() + b.height());
    double gapX = Math.max(a.x(), b.x()) - Math.min(a.x() + a.width(), b.x() + b.width());
    if (Math.max(gapX, gapY) <= 0) return List.of();
    boolean sideways = gapY < 12 && gapX > gapY;
    var path = route(a, b, arrow, visible, graphTop, sideways);
    return sideways ? path.stream().map(p -> new Point(p.y(), p.x())).toList() : path;
  }

  private static List<Point> route(LayoutNode a, LayoutNode b, boolean arrow,
                                   Iterable<LayoutNode> visible, double graphTop, boolean sideways) {
    var from = Box.of(a, sideways);
    var to = Box.of(b, sideways);
    double x = (from.left + from.right) / 2, u = (to.left + to.right) / 2;
    boolean down = from.top < to.top;
    double start = down ? from.bottom : from.top;
    double end = down ? to.top : to.bottom;
    double fromY = (from.top + from.bottom) / 2, toY = (to.top + to.bottom) / 2;
    var boxes = new ArrayList<Box>();
    for (var node : visible) {
      if (node == a || node == b) continue;
      var r = Box.of(node, sideways);
      if (r.top > Math.max(fromY, toY) + 8 || r.bottom < Math.min(fromY, toY) - 8) continue;
      boxes.add(new Box(r.left - 8, r.right + 8, r.top - 8, r.bottom + 8));
    }

    // Absorb small offsets at a rectangle, leaving circle ports on their axes.
    if (Math.abs(x - u) <= 6) {
      if (a.style().shape() != NodeShape.CIRCLE) x = u;
      else if (b.style().shape() != NodeShape.CIRCLE) u = x;
    }
    var first = new Point(x, start);
    var last = new Point(u, end);
    if (x != u && !sideways && !arrow && b.style().shape() == NodeShape.CIRCLE
        && (x < to.left - 8 || x > to.right + 8)) {
      var elbow = List.of(first, new Point(x, toY), new Point(x < u ? to.left : to.right, toY));
      if (clear(elbow, boxes)) return elbow;
    }
    var middle = bridge(first, last, (start + end) / 2);
    if (clear(middle, boxes)) return middle;

    // Try the two inter-row gaps, then the nearest free side of a blocking box.
    double mid = (x + u) / 2;
    double limit = sideways ? graphTop - 12 : 12;
    var lanes = new TreeSet<>(Comparator.comparingDouble((Double p) -> Math.abs(p - mid))
        .thenComparingDouble(Double::doubleValue));
    for (var box : List.of(from, to)) {
      if (box.left - 12 >= limit) lanes.add(box.left - 12);
      if (box.right + 12 >= limit) lanes.add(box.right + 12);
    }
    for (var r : boxes) {
      if (r.left - 4 >= limit) lanes.add(r.left - 4);
      if (r.right + 4 >= limit) lanes.add(r.right + 4);
    }
    double step = (end - start) / 3;
    double[] insets = {Math.clamp(step, -24, 24), Math.clamp(step, -12, 12)};
    if (x != u) {
      for (double inset : insets) {
        for (double y : new double[] {start + inset, end - inset}) {
          var path = bridge(first, last, y);
          if (clear(path, boxes)) return path;
        }
      }
    }
    for (double lane : lanes) {
      if (lane == x || lane == u) continue;
      for (double inset : insets) {
        double near = start + inset, far = end - inset;
        var path = List.of(first, new Point(x, near), new Point(lane, near),
            new Point(lane, far), new Point(u, far), last);
        if (clear(path, boxes)) return path;
      }
      // If the target is crowded, leave room for the arrow by entering from the side.
      if ((lane > from.left - 12 && lane < from.right + 12)
          || (lane > to.left - 12 && lane < to.right + 12)) continue;
      double exit = lane < x ? from.left : from.right;
      double enter = lane < u ? to.left : to.right;
      var side = List.of(new Point(exit, fromY), new Point(lane, fromY),
          new Point(lane, toY), new Point(enter, toY));
      if (clear(side, boxes)) return side;
    }
    return middle;
  }
}
