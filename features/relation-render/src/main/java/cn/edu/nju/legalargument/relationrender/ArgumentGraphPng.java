package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import cn.edu.nju.legalargument.relationrender.RenderInput.NodeKind;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

/** Full formal graph only. The platform owns encoding, metadata and export gates. */
public final class ArgumentGraphPng {
  private ArgumentGraphPng() {}

  private static final Font FONT = new Font(Font.SANS_SERIF, Font.PLAIN, 15);
  private static final Stroke SOLID = new BasicStroke(2);
  private static final Stroke DASH = new BasicStroke(2, BasicStroke.CAP_BUTT,
      BasicStroke.JOIN_ROUND, 10, new float[]{6, 4}, 0);

  private record Box(LayoutNode node, String label, double x, double y, double w, double h) {
    double cx() { return x + w / 2; }
    double cy() { return y + h / 2; }
    boolean circle() { return node.style().shape() == NodeShape.CIRCLE; }

    Point2D boundary(double tx, double ty) {
      double dx = tx - cx(), dy = ty - cy();
      double scale = circle() ? Math.hypot(dx / w, dy / h)
          : Math.max(Math.abs(dx / w), Math.abs(dy / h));
      return new Point2D.Double(cx() + dx / (2 * scale), cy() + dy / (2 * scale));
    }
  }

  private record Link(Box a, Box b, EdgeStyle style, boolean arrow, double lane) {}
  private record Line(String text, Color color, int y) {}

  public static BufferedImage render(RenderInput input, LayoutResult layout) {
    if (input.view() != RenderInput.View.FULL || input.meta().preview() || layout.preview()
        || !input.meta().exportReady() || !layout.exportReady() || layout.cycle() != null)
      throw new IllegalArgumentException("仅支持可正式导出的完整图");

    Graphics2D probe = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics();
    FontMetrics fm;
    try {
      fm = probe.getFontMetrics(FONT);
    } finally {
      probe.dispose();
    }
    var numbers = new HashMap<String, Integer>();
    input.nodes().forEach(n -> numbers.put(n.id(), n.displayNo()));
    var boxes = new LinkedHashMap<String, Box>();
    var rowEnds = new HashMap<Integer, Double>();
    double right = 0, bottom = 0;
    // Preserve F8-A rows and order. Only expand spacing when actual glyphs need it.
    for (var n : layout.nodes()) {
      String label = n.kind() == NodeKind.PROPOSITION ? "p" + numbers.get(n.id()) : n.label();
      double w = n.style().shape() == NodeShape.CIRCLE ? n.width()
          : Math.max(n.width(), fm.stringWidth(label) + 24);
      double x = Math.max(n.x(), rowEnds.getOrDefault(n.layer(), 0.0));
      boxes.put(n.id(), new Box(n, label, x, n.y(), w, n.height()));
      rowEnds.put(n.layer(), x + w + 32);
      right = Math.max(right, x + w);
      bottom = Math.max(bottom, n.y() + n.height());
    }

    var links = new ArrayList<Link>();
    var labels = new LinkedHashMap<String, LayoutEdge>();
    double lane = right + 40;
    for (var e : layout.edges()) {
      Box a = boxes.get(e.from()), b = boxes.get(e.to()), via = boxes.get(e.relationNodeId());
      if (!endpoint(a) || !endpoint(b) || !endpoint(via)) continue;
      if (a != via && b != via) lane = connect(links, a, via, e.style(), false, lane);
      lane = connect(links, b == via ? a : via, b, e.style(), e.arrow(), lane);
      for (String id : e.relationIds()) labels.putIfAbsent(id, e);
    }

    // One key per visual node, one caption per source relation (including merged J/M).
    var keys = new HashMap<String, Integer>();
    var lines = new ArrayList<Line>();
    int y = 24, column = (int) Math.ceil(lane + 24);
    double width = Math.max(layout.canvasWidth(), right + 40);
    for (var e : labels.values()) {
      int key = keys.computeIfAbsent(e.relationNodeId(), k -> keys.size() + 1);
      String prefix = "[" + key + "]  ";
      String value = e.expression();
      for (int start = 0; start < value.length();) {
        int end = start;
        int length = fm.stringWidth(prefix);
        while (end < value.length() && length < 420) {
          int cp = value.codePointAt(end);
          length += fm.charWidth(cp);
          end += Character.charCount(cp);
        }
        String text = prefix + value.substring(start, end);
        lines.add(new Line(text, color(e.style().category()), y + fm.getAscent()));
        width = Math.max(width, column + fm.stringWidth(text) + 24);
        y += fm.getHeight() + 3;
        start = end;
        prefix = "       ";
      }
      y += 9;
    }
    double height = Math.max(layout.canvasHeight(), Math.max(bottom + 32, y + 16));
    var image = new BufferedImage((int) Math.ceil(width), (int) Math.ceil(height),
        BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setFont(FONT);
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, image.getWidth(), image.getHeight());
      for (var link : links) drawLink(g, link);
      for (var box : boxes.values()) drawNode(g, box, keys.get(box.node.id()));
      for (var line : lines) {
        g.setColor(line.color);
        g.drawString(line.text, column, line.y);
      }
    } finally {
      g.dispose();
    }
    return image;
  }

  private static boolean endpoint(Box b) {
    return b != null && b.node.kind() != NodeKind.NON_PROPOSITION;
  }

  private static double connect(List<Link> links, Box a, Box b, EdgeStyle style,
                                boolean arrow, double lane) {
    if (a == b) return lane;
    boolean bypass = Math.abs(a.node.layer() - b.node.layer()) != 1;
    links.add(new Link(a, b, style, arrow, bypass ? lane : 0));
    return bypass ? lane + 14 : lane;
  }

  private static void drawLink(Graphics2D g, Link link) {
    Box a = link.a, b = link.b;
    g.setColor(color(link.style.category()));
    g.setStroke(link.style.dashed() ? DASH : SOLID);
    var path = new Path2D.Double();
    Point2D start, end;
    if (link.lane > 0) {
      // Route around intervening layers in the free strip between rows.
      int sign = a.cy() <= b.cy() ? 1 : -1;
      double ay = a.cy() + sign * 36, by = b.cy() - sign * 36;
      start = a.boundary(a.cx(), ay);
      end = b.boundary(b.cx(), by);
      path.moveTo(start.getX(), start.getY());
      path.lineTo(a.cx(), ay);
      path.lineTo(link.lane, ay);
      path.lineTo(link.lane, by);
      path.lineTo(b.cx(), by);
    } else if (Math.abs(a.cx() - b.cx()) > 50) {
      // Leave and enter vertically so a wide diagonal cannot cut across a neighbour.
      double mid = (a.cy() + b.cy()) / 2;
      double shift = Math.copySign(link.arrow ? 11 : 28, b.cx() - a.cx());
      start = a.boundary(a.cx() + shift, mid);
      end = b.boundary(b.cx() - shift, mid);
      path.moveTo(start.getX(), start.getY());
      double dy = Math.copySign(13, b.cy() - a.cy());
      path.lineTo(a.cx() + shift, mid - dy);
      path.lineTo(b.cx() - shift, mid + dy);
    } else {
      start = a.boundary(b.cx(), b.cy());
      end = b.boundary(a.cx(), a.cy());
      path.moveTo(start.getX(), start.getY());
    }
    Point2D prev = path.getCurrentPoint();
    double x = end.getX(), y = end.getY();
    path.lineTo(x, y);
    g.draw(path);
    if (link.arrow) {
      double angle = Math.atan2(y - prev.getY(), x - prev.getX());
      double dx = Math.cos(angle), dy = Math.sin(angle);
      var head = new Path2D.Double();
      head.moveTo(x, y);
      head.lineTo(x - 12 * dx + 5 * dy, y - 12 * dy - 5 * dx);
      head.lineTo(x - 12 * dx - 5 * dy, y - 12 * dy + 5 * dx);
      head.closePath();
      g.fill(head);
    }
  }

  private static void drawNode(Graphics2D g, Box b, Integer key) {
    var style = b.node.style();
    var category = style.category();
    Color ink = color(category);
    Shape shape = b.circle() ? new Ellipse2D.Double(b.x, b.y, b.w, b.h)
        : new Rectangle2D.Double(b.x, b.y, b.w, b.h);
    g.setColor(switch (category) {
      case SUPPORT -> ink;
      case NON_PROPOSITION -> new Color(0xf1f3f5);
      default -> Color.WHITE;
    });
    g.fill(shape);
    g.setStroke(style.dashed() ? DASH : SOLID);
    g.setColor(ink);
    g.draw(shape);
    FontMetrics fm = g.getFontMetrics();
    if (!b.circle()) {
      g.drawString(b.label, (float) (b.cx() - fm.stringWidth(b.label) / 2.0),
          (float) (b.cy() + (fm.getAscent() - fm.getDescent()) / 2.0));
    } else if (category == StyleCategory.COMBINATION || category == StyleCategory.MATCH) {
      g.draw(new Line2D.Double(b.cx() - 9, b.cy(), b.cx() + 9, b.cy()));
      g.draw(new Line2D.Double(b.cx(), b.cy() - 9, b.cx(), b.cy() + 9));
    }
    if (key != null) {
      String text = "[" + key + "]";
      int x = (int) (b.x + b.w + 3), y = (int) b.cy() + 5;
      g.setColor(Color.WHITE);
      g.fillRect(x - 1, y - fm.getAscent(), fm.stringWidth(text) + 2, fm.getHeight());
      g.setColor(ink);
      g.drawString(text, x, y);
    }
  }

  private static Color color(StyleCategory category) {
    return new Color(switch (category) {
      case SUPPORT -> 0x176749;
      case OBJECTION -> 0xb33435;
      case MATCH -> 0x175faf;
      case COMBINATION -> 0x7544a2;
      case IDENTITY -> 0x915309;
      case NON_PROPOSITION -> 0x606b78;
      case PROPOSITION -> 0x23354b;
    });
  }
}
