package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import java.util.*;

/** SVG fragment for ExportBridge. Use Layer dimensions for the outer SVG and viewBox. */
public final class ArgumentGraphSvg {
  private ArgumentGraphSvg() {}

  public record Layer(double width, double height, String svg) {}

  /** FULL exports include all folded rows. Previews follow the layout's visibility. */
  public static Layer render(RenderInput input, LayoutResult layout) {
    boolean full = layout.exportReady() && !layout.preview();
    Set<String> hidden = full ? Set.of() : hiddenOrigins(input, layout);
    var nodes = new LinkedHashMap<String, LayoutNode>();
    var originals = new HashMap<String, RenderInput.Node>();
    input.nodes().forEach(n -> originals.put(n.id(), n));
    double right = 0;
    for (var n : layout.nodes()) {
      // A shared J/M symbol survives while at least one origin is complete.
      if (!full && (!n.visible() || n.originNodeIds().stream().allMatch(hidden::contains))) continue;
      nodes.put(n.id(), n);
      right = Math.max(right, n.x() + n.width());
    }

    var graph = new StringBuilder("<g font-family=\"sans-serif\" font-size=\"14\">\n");
    var labels = new LinkedHashMap<String, LayoutEdge>();
    double lane = right + 24;
    for (var e : layout.edges()) {
      if (!Collections.disjoint(e.relationIds(), hidden)) continue;
      var a = nodes.get(e.from());
      var b = nodes.get(e.to());
      var via = nodes.get(e.relationNodeId());
      if (!endpoint(a) || !endpoint(b) || !endpoint(via)) continue;
      String color = color(e.style().category());
      graph.append("<g stroke=\"").append(color).append("\" fill=\"").append(color)
          .append("\" stroke-width=\"2\" data-edge=\"").append(xml(e.id()))
          .append("\" data-origin=\"").append(xml(String.join(" ", e.originEdgeIds()))).append("\"")
          .append(opacity(e.style().translucent())).append("><title>")
          .append(xml(e.expression())).append("</title>");
      if (a != via && b != via) lane = segment(graph, a, via, false, e.style().dashed(), lane);
      lane = segment(graph, b == via ? a : via, b, e.arrow(), e.style().dashed(), lane);
      graph.append("</g>\n");
      // Member edges share one expression. A merged J/M can have several expressions.
      for (String id : e.relationIds()) labels.putIfAbsent(id, e);
    }

    var keys = new HashMap<String, Integer>();
    double column = lane + 40;
    double y = 24;
    double width = Math.max(layout.canvasWidth(), right + 36);
    for (var entry : labels.entrySet()) {
      var e = entry.getValue();
      int key = keys.computeIfAbsent(e.relationNodeId(), k -> keys.size() + 1);
      String color = color(e.style().category());
      graph.append("<g fill=\"").append(color).append("\"")
          .append(opacity(e.style().translucent())).append(">");
      text(graph, column, y + 15, "[" + key + "]", false);
      String value = e.expression();
      // Bound each line even with full-width glyphs. Never split a surrogate pair.
      for (int start = 0; start < value.length();) {
        int end = Math.min(value.length(), start + 48);
        if (Character.isHighSurrogate(value.charAt(end - 1)) && end < value.length()) end--;
        text(graph, column + 52, y + 15, value.substring(start, end), false);
        width = Math.max(width, column + 76 + 15 * (end - start));
        y += 21;
        start = end;
      }
      graph.append("</g>\n");
      y += 9;
    }
    for (var n : nodes.values()) {
      String label = n.kind() == RenderInput.NodeKind.PROPOSITION
          ? "p" + originals.get(n.id()).displayNo() : n.label();
      node(graph, n, label, keys.get(n.id()));
    }
    return new Layer(width, Math.max(layout.canvasHeight(), y + 24), graph.append("</g>").toString());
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

  private static boolean endpoint(LayoutNode n) {
    return n != null && n.kind() != RenderInput.NodeKind.NON_PROPOSITION;
  }

  private static double cx(LayoutNode n) { return n.x() + n.width() / 2; }
  private static double cy(LayoutNode n) { return n.y() + n.height() / 2; }

  // Distance from center to the boundary along a unit vector.
  private static double radius(LayoutNode n, double ux, double uy) {
    return n.style().shape() == NodeShape.CIRCLE ? n.width() / 2
        : 0.5 / Math.max(Math.abs(ux) / n.width(), Math.abs(uy) / n.height());
  }

  private static double segment(StringBuilder out, LayoutNode a, LayoutNode b,
                              boolean arrow, boolean dashed, double lane) {
    double dx = cx(b) - cx(a), dy = cy(b) - cy(a);
    double length = Math.hypot(dx, dy);
    if (length == 0) return lane;
    double ux = dx / length, uy = dy / length;
    // F8-A rows are 96px apart. Bypass intermediate rows in a separate side lane.
    if (Math.abs(a.layer() - b.layer()) > 1) {
      double sign = Math.signum(dy);
      double offset = 39 + (lane % 16);
      double y1 = cy(a) + sign * offset, y2 = cy(b) - sign * offset;
      double tip = cy(b) - sign * b.height() / 2;
      out.append("<polyline fill=\"none\" points=\"")
          .append(cx(a)).append(",").append(cy(a) + sign * a.height() / 2)
          .append(" ").append(cx(a)).append(",").append(y1)
          .append(" ").append(lane).append(",").append(y1)
          .append(" ").append(lane).append(",").append(y2)
          .append(" ").append(cx(b)).append(",").append(y2)
          .append(" ").append(cx(b)).append(",").append(tip)
          .append("\"").append(dash(dashed)).append("/>");
      if (arrow) arrowhead(out, cx(b), tip, 0, sign);
      return lane + 10;
    }
    double start = radius(a, ux, uy), end = radius(b, ux, uy);
    double x = cx(b) - ux * end, y = cy(b) - uy * end;
    out.append("<line x1=\"").append(cx(a) + ux * start).append("\" y1=\"")
        .append(cy(a) + uy * start).append("\" x2=\"").append(x).append("\" y2=\"")
        .append(y).append("\"").append(dash(dashed)).append("/>");
    if (arrow) arrowhead(out, x, y, ux, uy);
    return lane;
  }

  private static void arrowhead(StringBuilder out, double x, double y, double ux, double uy) {
      double bx = x - 11 * ux, by = y - 11 * uy;
      out.append("<polygon stroke=\"none\" points=\"").append(x).append(',').append(y)
          .append(' ').append(bx - 5 * uy).append(',').append(by + 5 * ux)
          .append(' ').append(bx + 5 * uy).append(',').append(by - 5 * ux).append("\"/>");
  }

  private static void node(StringBuilder out, LayoutNode n, String label, Integer key) {
    var category = n.style().category();
    String ink = color(category);
    double x = cx(n), y = cy(n);
    out.append("<g data-node=\"").append(xml(n.id())).append("\" fill=\"").append(ink)
        .append("\"").append(opacity(n.style().translucent())).append(">");
    if (n.style().shape() == NodeShape.CIRCLE) {
      out.append("<circle cx=\"").append(x).append("\" cy=\"").append(y)
          .append("\" r=\"").append(n.width() / 2).append("\" fill=\"")
          .append(category == StyleCategory.SUPPORT ? ink : "white")
          .append("\" stroke=\"").append(ink).append("\" stroke-width=\"2\"/>");
      if (category == StyleCategory.MATCH || category == StyleCategory.COMBINATION) {
        out.append("<path stroke=\"").append(ink).append("\" stroke-width=\"3\" d=\"M")
            .append(x - 10).append(' ').append(y).append("h20 M")
            .append(x).append(' ').append(y - 10).append("v20\"/>");
      }
    } else {
      boolean gray = category == StyleCategory.NON_PROPOSITION;
      out.append("<rect x=\"").append(n.x()).append("\" y=\"").append(n.y())
          .append("\" width=\"").append(n.width()).append("\" height=\"").append(n.height())
          .append("\" fill=\"").append(gray ? "#f3f4f6" : "white").append("\" stroke=\"")
          .append(gray ? "#abb4c0" : ink).append("\"").append(dash(n.style().dashed())).append("/>");
      text(out, x, y + 5, label, true);
    }
    if (key != null) {
      out.append("<g font-size=\"12\"><rect fill=\"white\" x=\"")
          .append(n.x() + n.width() - 2).append("\" y=\"").append(n.y() - 16)
          .append("\" width=\"34\" height=\"14\"/>");
      text(out, n.x() + n.width() + 15, n.y() - 4, "[" + key + "]", true);
      out.append("</g>");
    }
    out.append("</g>\n");
  }

  private static void text(StringBuilder out, double x, double y, String s, boolean center) {
    out.append("<text x=\"").append(x).append("\" y=\"").append(y).append("\"")
        .append(center ? " text-anchor=\"middle\"" : "").append(">")
        .append(xml(s)).append("</text>");
  }

  private static String dash(boolean dashed) { return dashed ? " stroke-dasharray=\"6 4\"" : ""; }
  private static String opacity(boolean translucent) { return translucent ? " opacity=\"0.55\"" : ""; }

  private static String color(StyleCategory category) {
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

  private static String xml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;");
  }
}
