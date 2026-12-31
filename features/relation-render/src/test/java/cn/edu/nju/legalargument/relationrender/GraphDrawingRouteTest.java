package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.*;
import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.S;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.GraphDrawing.Point;
import java.util.List;
import org.junit.jupiter.api.Test;

class GraphDrawingRouteTest {
  private final RenderInput input = projectOk(snapshot(
      List.of(el("P1", "SF", 1), el("P2", "SF", 2), el("P3", "SF", 3), el("P4", "SF", 4)),
      List.of(ent("R1", S, "S(p1,p2)", src("P1"), tgt("P2")))));
  private final LayoutResult layout = layoutOk(input, VIEWPORT);

  private LayoutNode at(String id, double x, double y) {
    var n = layoutNode(layout, id);
    return new LayoutNode(id, n.kind(), n.label(), n.typeCode(), n.symbol(), n.expression(),
        n.layer(), x, y, n.width(), n.height(), true, n.style(), n.originNodeIds());
  }

  private GraphDrawing draw(LayoutNode... nodes) {
    return new GraphDrawing(input, new LayoutResult(layout.algorithmVersion(), 2000, 600,
        layout.rootId(), List.of(nodes), layout.edges(), null, layout.fold(), List.of(), false, true));
  }

  @Test
  void distantIsolatesDoNotStretchEitherHalfOfSupport() {
    var drawing = draw(at("P1", 88, 488), at("R1", 106.5, 300), at("P2", 88, 152),
        at("P3", 420, 226), at("P4", 1800, 240));
    var source = drawing.routes.getFirst();
    var target = drawing.routes.getLast();
    assertEquals(List.of(new Point(126.5, 488), new Point(126.5, 340)), source.points());
    assertEquals(List.of(new Point(126.5, 300), new Point(126.5, 192)), target.points());
    assertTrue(source.head().isEmpty());
    assertEquals(target.points().getLast(), target.head().getFirst());
  }

  @Test
  void sparseGraphCentresThePremiseUnderItsActualConclusion() {
    var drawing = draw(at("P1", 24, 264), at("R1", 40, 176), at("P2", 920, 88),
        at("P3", 24, 88), at("P4", 1688, 88));
    assertEquals(2, drawing.routes.size());
    for (var route : drawing.routes) {
      assertEquals(2, route.points().size());
      assertTrue(route.points().stream().allMatch(p -> p.x() == 956));
    }
  }

  @Test
  void tightSpaceLeavesRoomForArrowAtSideOfTarget() {
    var route = draw(at("P1", 88, 488), at("R1", 106.5, 300), at("P2", 88, 152),
        at("P3", 88, 202), at("P4", 1800, 240)).routes.getLast();
    var tip = route.head().getFirst();
    assertEquals(172, tip.y());
    assertTrue(tip.x() == 88 || tip.x() == 160);
    assertTrue(route.points().stream().allMatch(p -> p.x() < 220));
  }

  @Test
  void blockedColumnTakesLocalDetourAndKeepsArrowOnTarget() {
    var drawing = draw(at("P1", 88, 488), at("R1", 106.5, 300), at("P2", 88, 152),
        at("P3", 88, 226), at("P4", 1800, 240));
    var route = drawing.routes.getLast();
    assertEquals(new Point(126.5, 192), route.head().getFirst());
    assertTrue(route.points().stream().allMatch(p -> p.x() > 0 && p.x() < 220));
    for (int i = 1; i < route.points().size(); i++) {
      var a = route.points().get(i - 1);
      var b = route.points().get(i);
      assertTrue((a.x() == b.x()) != (a.y() == b.y()));
      assertTrue(Math.max(a.x(), b.x()) < 88 || Math.min(a.x(), b.x()) > 160
          || Math.max(a.y(), b.y()) < 226 || Math.min(a.y(), b.y()) > 266);
    }
  }
}
