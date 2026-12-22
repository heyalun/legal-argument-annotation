package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.xml.sax.InputSource;

class ArgumentGraphSvgTest {
  @Test
  void foldedPreviewOnlyShowsCompleteRelations() {
    var elements = new java.util.ArrayList<>(List.of(
        el("P1", "SF", 1), el("P2", "SF", 2), el("P3", "GF", 3),
        el("P4", "SF", 4), el("P5", "SF", 5)));
    for (int i = 6; i <= 56; i++) elements.add(el("N" + i, "IS", i));
    var input = projectOk(snapshot(false, G_REV, D_REV, null, null, elements,
        List.of(ent("R1", J, "J(p1,p2)", mem("P1", 1), mem("P2", 2)),
            ent("R2", M, "M(J(p1,p2),p3)", srcRel("R1"), tgt("P3")),
            ent("R3", S, "S(p3,p4)", src("P3"), tgt("P4")),
            ent("R4", A, "A(p5,S(p3,p4))", src("P5"), tgtRel("R3")),
            ent("R5", I, "I(p1,p2)", mem("P1", 1), mem("P2", 2)))));
    var layout = layoutOk(input, VIEWPORT);
    assertEquals(61, input.nodes().size());
    assertTrue(layout.preview() && layout.fold().folded());
    assertTrue(layoutNode(layout, "R4").visible());
    assertFalse(layoutNode(layout, "P5").visible());
    var svg = ArgumentGraphSvg.render(input, layout).svg();
    assertFalse(svg.contains("data-node=\"R4\""), "orphan objection");
    assertFalse(svg.contains("data-node=\"R5\""), "identity reveals hidden members");
    assertFalse(svg.contains("p1/p2") || svg.contains("p5,") || svg.contains("data-node=\"P5\""));
    assertTrue(svg.contains(">S(p3,p4)</text>"));
    assertEquals(2, svg.split(">\\[1\\]</text>").length - 1);
    assertEquals(1, svg.split("<polygon").length - 1);
  }

  @Test
  void mergedMatchAndAttackOnSupport() throws Exception {
    var input = projectOk(snapshot(List.of(
        el("P1", "SF", 1), el("P2", "SF", 2), el("P3", "GF", 3),
        el("P4", "SF", 4), el("P5", "SF", 5), el("N6", "IS", 6)),
        List.of(ent("R1", J, "J(p1,p2)", mem("P1", 1), mem("P2", 2)),
            ent("R2", M, "M(J(p1,p2),p3)", srcRel("R1"), tgt("P3")),
            ent("R3", S, "S(p3,p4)", src("P3"), tgt("P4")),
            ent("R4", A, "A(p5,S(p3,p4))", src("P5"), tgtRel("R3")),
            ent("R5", I, "I(p1,p2) <&\"'>", mem("P1", 1), mem("P2", 2)))));
    var layout = layoutOk(input, VIEWPORT);
    var svg = ArgumentGraphSvg.render(input, layout).svg();
    var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(new InputSource(new StringReader(svg)));
    assertEquals(3, doc.getElementsByTagName("circle").getLength());
    assertEquals(1, doc.getElementsByTagName("path").getLength());
    var arrows = doc.getElementsByTagName("polygon");
    assertEquals(3, arrows.getLength());
    var support = layoutNode(layout, "R3");
    var tip = arrows.item(2).getAttributes().getNamedItem("points").getNodeValue().split("[, ]");
    assertEquals(20, Math.hypot(Double.parseDouble(tip[0]) - support.x() - 20,
        Double.parseDouble(tip[1]) - support.y() - 20), 1e-6);
    assertTrue(svg.contains(">p1/p2</text>"));
    for (String id : List.of("P1", "P2")) {
      assertTrue(svg.contains("data-node=\"" + id + "\""));
      var drawing = new GraphDrawing(input, layout);
      assertTrue(drawing.routes.stream().anyMatch(r -> r.edge().from().equals(id)
          && r.edge().to().equals("R5") && !r.points().isEmpty()
          && !r.edge().originEdgeIds().isEmpty()));
    }
    assertTrue(svg.contains("stroke-dasharray"));
    assertTrue(doc.getDocumentElement().getTextContent().contains("I(p1,p2) <&\"'>"));
  }

  @Test
  void fullExportIncludesFoldedRows() {
    var elements = new java.util.ArrayList<RenderInputProjection.Element>();
    var relations = new java.util.ArrayList<RenderInputProjection.RelationEntry>();
    for (int i = 1; i <= 31; i++) {
      elements.add(el("P" + i, "SF", i));
      if (i > 1) relations.add(ent("R" + i, S, "S(p" + (i - 1) + ",p" + i + ")",
          src("P" + (i - 1)), tgt("P" + i)));
    }
    var input = projectOk(snapshot(elements, relations));
    var layout = layoutOk(input, VIEWPORT);
    assertTrue(layout.fold().folded());
    assertEquals(30, ArgumentGraphSvg.render(input, layout).svg().split("<polygon").length - 1);
  }
}
