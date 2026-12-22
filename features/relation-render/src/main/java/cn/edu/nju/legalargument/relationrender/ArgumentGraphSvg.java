package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import static cn.edu.nju.legalargument.relationrender.GraphDrawing.*;
import java.util.*;

/** SVG fragment for ExportBridge. Use Layer dimensions for the outer SVG and viewBox. */
public final class ArgumentGraphSvg {
  private ArgumentGraphSvg() {}

  public record Layer(double width, double height, String svg) {}

  /** FULL exports include all folded rows. Previews follow the layout's visibility. */
  public static Layer render(RenderInput input, LayoutResult layout) {
    var drawing = new GraphDrawing(input, layout);
    var graph = new StringBuilder("<g font-family=\"sans-serif\" font-size=\"16\">\n");
    for (var route : drawing.routes) {
      var e = route.edge();
      String color = color(e.style().category());
      graph.append("<g stroke=\"").append(color).append("\" fill=\"").append(color)
          .append("\" stroke-width=\"2\" data-edge=\"").append(xml(e.id()))
          .append("\" data-origin=\"").append(xml(String.join(" ", e.originEdgeIds()))).append("\"")
          .append(opacity(e.style().translucent())).append("><title>")
          .append(xml(e.expression())).append("</title>");
      if (!route.points().isEmpty())
        graph.append("<polyline fill=\"none\" points=\"").append(points(route.points()))
            .append("\"").append(dash(e.style().dashed())).append("/>");
      if (!route.head().isEmpty())
        graph.append("<polygon stroke=\"none\" points=\"").append(points(route.head())).append("\"/>");
      graph.append("</g>\n");
    }
    for (var n : drawing.nodes.values()) {
      var ids = new ArrayList<>(n.originNodeIds());
      ids.addAll(drawing.members.getOrDefault(n.id(), List.of()));
      node(graph, n, n.label(), String.join(" ", ids));
    }
    if (!drawing.captions.isEmpty()) {
      graph.append("<line stroke=\"#dce2eb\" x1=\"").append(drawing.divider)
          .append("\" x2=\"").append(drawing.divider).append("\" y1=\"").append(drawing.top)
          .append("\" y2=\"").append(drawing.height - 24).append("\"/>");
      for (var line : drawing.captions) {
        graph.append("<g fill=\"").append(color(line.category())).append("\"")
            .append(opacity(layout.preview())).append(">");
        text(graph, line.x(), line.y(), line.text(), false);
        graph.append("</g>");
      }
    }
    return new Layer(drawing.width, drawing.height, graph.append("</g>").toString());
  }

  private static String points(List<Point> path) {
    var result = new StringJoiner(" ");
    for (var p : path) result.add(p.x() + "," + p.y());
    return result.toString();
  }

  private static void node(StringBuilder out, LayoutNode n, String label, String origins) {
    var category = n.style().category();
    String ink = color(category);
    double x = cx(n), y = cy(n);
    out.append("<g data-node=\"").append(xml(n.id())).append("\" data-origin=\"").append(xml(origins)).append("\" fill=\"").append(ink)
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
    out.append("</g>\n");
  }

  private static void text(StringBuilder out, double x, double y, String s, boolean center) {
    out.append("<text x=\"").append(x).append("\" y=\"").append(y).append("\"")
        .append(center ? " text-anchor=\"middle\"" : "").append(">")
        .append(xml(s)).append("</text>");
  }

  private static String dash(boolean dashed) { return dashed ? " stroke-dasharray=\"6 4\"" : ""; }
  private static String opacity(boolean translucent) { return translucent ? " opacity=\"0.55\"" : ""; }

  private static String xml(String s) {
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;");
  }
}
