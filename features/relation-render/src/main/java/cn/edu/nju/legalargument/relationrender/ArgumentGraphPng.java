package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import static cn.edu.nju.legalargument.relationrender.GraphDrawing.*;
import cn.edu.nju.legalargument.relationrender.GraphDrawing.Point;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.util.List;

/** Full formal graph only. The platform owns encoding, metadata and export gates. */
public final class ArgumentGraphPng {
  private ArgumentGraphPng() {}

  private static final Stroke SOLID = new BasicStroke(2);
  private static final Stroke DASH = new BasicStroke(2, BasicStroke.CAP_BUTT,
      BasicStroke.JOIN_ROUND, 10, new float[]{6, 4}, 0);

  public static BufferedImage render(RenderInput input, LayoutResult layout) {
    if (input.view() != RenderInput.View.FULL || input.meta().preview() || layout.preview()
        || !input.meta().exportReady() || !layout.exportReady() || layout.cycle() != null)
      throw new IllegalArgumentException("仅支持可正式导出的完整图");

    var drawing = new GraphDrawing(input, layout);
    var image = new BufferedImage(drawing.width, drawing.height, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setFont(FONT);
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, image.getWidth(), image.getHeight());
      g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
      for (var route : drawing.routes) {
        g.setColor(Color.decode(color(route.edge().style().category())));
        g.setStroke(route.edge().style().dashed() ? DASH : SOLID);
        if (!route.points().isEmpty()) g.draw(path(route.points()));
        if (!route.head().isEmpty()) g.fill(path(route.head()));
      }
      for (var n : drawing.nodes.values()) drawNode(g, n);
      if (!drawing.captions.isEmpty()) {
        g.setColor(new Color(0xdce2eb));
        g.setStroke(new BasicStroke(1));
        g.draw(new Line2D.Double(drawing.divider, drawing.top, drawing.divider, drawing.height - 24));
        for (var line : drawing.captions) {
          g.setColor(Color.decode(color(line.category())));
          g.drawString(line.text(), (float) line.x(), (float) line.y());
        }
      }
    } finally {
      g.dispose();
    }
    return image;
  }

  private static Path2D path(List<Point> points) {
    var path = new Path2D.Double();
    path.moveTo(points.getFirst().x(), points.getFirst().y());
    for (int i = 1; i < points.size(); i++) path.lineTo(points.get(i).x(), points.get(i).y());
    return path;
  }

  private static void drawNode(Graphics2D g, LayoutNode n) {
    var style = n.style();
    var category = style.category();
    Color ink = Color.decode(color(category));
    boolean circle = style.shape() == NodeShape.CIRCLE;
    Shape shape = circle ? new Ellipse2D.Double(n.x(), n.y(), n.width(), n.height())
        : new Rectangle2D.Double(n.x(), n.y(), n.width(), n.height());
    g.setColor(switch (category) {
      case SUPPORT -> ink;
      case NON_PROPOSITION -> new Color(0xf3f4f6);
      default -> Color.WHITE;
    });
    g.fill(shape);
    g.setStroke(style.dashed() ? DASH : SOLID);
    g.setColor(style.dashed() ? new Color(0xabb4c0) : ink);
    g.draw(shape);
    g.setColor(ink);
    if (!circle) {
      g.drawString(n.label(), (float) (cx(n) - measure(n.label()) / 2.0), (float) cy(n) + 5);
    } else if (category == StyleCategory.COMBINATION || category == StyleCategory.MATCH) {
      g.setStroke(new BasicStroke(3));
      g.draw(new Line2D.Double(cx(n) - 10, cy(n), cx(n) + 10, cy(n)));
      g.draw(new Line2D.Double(cx(n), cy(n) - 10, cx(n), cy(n) + 10));
    }
  }
}
