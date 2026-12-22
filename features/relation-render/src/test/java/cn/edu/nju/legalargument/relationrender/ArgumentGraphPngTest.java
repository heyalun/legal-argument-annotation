package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.LayoutConfig;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ArgumentGraphPngTest {
  private static int rgb(BufferedImage image, double x, double y) {
    return image.getRGB((int) x, (int) y) & 0xffffff;
  }

  @Test
  void nestedFormalGraphWithMergedMatchAndLongLabels() throws IOException {
    var projected = projectOk(snapshot(List.of(
        el("P-01", "SM", 1), el("P-02", "SF", 2), el("P-03", "GM-L", 3),
        el("P-04", "SF", 4), el("P-05", "SF", 5), el("P-06", "SF", 6),
        el("P-07", "SF", 7), el("N-01", "IS", 8)), List.of(
        ent("R-01", RelationKind.J, "J(p1, p2)", mem("P-01", 1), mem("P-02", 2)),
        ent("R-02", RelationKind.M, "M(J(p1, p2), p3)", srcRel("R-01"), tgt("P-03")),
        ent("R-03", RelationKind.S, "S(M(J(p1, p2), p3), p4)", srcRel("R-02"), tgt("P-04")),
        ent("R-04", RelationKind.A, "A(p5, S(M(J(p1, p2), p3), p4))", src("P-05"), tgtRel("R-03")),
        ent("R-05", RelationKind.I, "I(p6, p7)", mem("P-06", 1), mem("P-07", 2)))));
    var nodes = projected.nodes().stream().map(n -> n.kind() == RenderInput.NodeKind.NON_PROPOSITION
        ? new RenderInput.Node(n.id(), n.kind(), "争议焦点：双方约定的合同履行期限是否已经届满？",
            n.typeCode(), n.displayNo(), null, null, null, false) : n).toList();
    var input = new RenderInput("1.0", projected.meta(), projected.view(), nodes,
        projected.edges(), null, projected.warnings());
    var layout = layoutOk(input, new LayoutConfig(320, 240));
    var image = ArgumentGraphPng.render(input, layout);
    if (System.getProperty("png.sample") != null)
      ImageIO.write(image, "png", new File(System.getProperty("png.sample")));

    var svg = ArgumentGraphSvg.render(input, layout);
    if (System.getProperty("svg.sample") != null)
      java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("svg.sample")),
          "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"" + svg.width()
          + "\" height=\"" + svg.height() + "\" viewBox=\"0 0 " + svg.width() + " " + svg.height()
          + "\">" + svg.svg() + "</svg>");
    assertEquals(svg.width(), image.getWidth());
    assertEquals(svg.height(), image.getHeight());
    assertFalse(svg.svg().contains("data-node=\"P-06\""));
    assertFalse(svg.svg().contains("data-node=\"P-07\""));
    assertTrue(svg.svg().contains(">p6/p7</text>"));
    assertEquals(2, svg.svg().split(">\\[1\\]</text>").length - 1);
    var s = visualOf(layout, "R-03");
    var a = visualOf(layout, "R-04");
    var m = visualOf(layout, "R-02");
    assertEquals(0x176749, rgb(image, s.x() + 20, s.y() + 20));
    assertEquals(0xffffff, rgb(image, a.x() + 20, a.y() + 20));
    assertEquals(0x175faf, rgb(image, m.x() + 20, m.y() + 20));
    assertEquals(0x175faf, rgb(image, m.x() + 27, m.y() + 20));
    assertTrue(image.getWidth() > layout.canvasWidth());
    assertEquals(s.y(), a.y());
    assertEquals(s.y(), visualOf(layout, "P-05").y());
    assertEquals(s.x(), m.x());
    assertEquals(GraphDrawing.cx(s), GraphDrawing.cx(visualOf(layout, "P-03")));
    assertEquals(GraphDrawing.cx(m), (GraphDrawing.cx(visualOf(layout, "P-01"))
        + GraphDrawing.cx(visualOf(layout, "P-02"))) / 2);
    var wide = ArgumentGraphSvg.render(input, layoutOk(input, VIEWPORT));
    assertEquals(svg, wide);
    assertTrue(svg.width() < VIEWPORT.viewportWidth());
    assertTrue(svg.height() < VIEWPORT.viewportHeight());
    var p4 = layoutNode(layout, "P-04");
    // A filled arrowhead is wider than the shaft near the target boundary.
    int widest = 0;
    for (int dy = 5; dy <= 12; dy++) {
      int green = 0;
      for (int x = 0; x < p4.width(); x++)
        if (rgb(image, p4.x() + x, p4.y() + p4.height() + dy) == 0x176749) green++;
      widest = Math.max(widest, green);
    }
    assertTrue(widest >= 5);
  }

  @Test
  void formalImageIncludesLastFoldedLayer() {
    var elements = new ArrayList<RenderInputProjection.Element>();
    var relations = new ArrayList<RenderInputProjection.RelationEntry>();
    for (int i = 1; i <= 31; i++) {
      elements.add(el("P-" + i, "SF", i));
      if (i > 1) relations.add(ent("R-" + i, RelationKind.S, "S(p" + (i - 1) + ", p" + i + ")",
          src("P-" + (i - 1)), tgt("P-" + i)));
    }
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, new LayoutConfig(320, 240));
    var hidden = layoutNode(layout, "P-1");
    assertFalse(hidden.visible());
    var image = ArgumentGraphPng.render(input, layout);
    assertEquals(0x23354b, rgb(image, hidden.x(), hidden.y() + 20));
  }
}
