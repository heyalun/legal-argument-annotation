package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static cn.edu.nju.legalargument.relationrender.RenderInputProjection.IssueKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class RenderGraphBoundaryTest {
  @Test
  void outboundObjectionAndMatchDoNotDisqualifySupportConclusion() {
    for (var kind : List.of(RelationKind.A, RelationKind.M)) {
      var layout = layoutOk(snapshot(List.of(el("a", "SF", 1), el("b", "SM", 2), el("c", "GF", 3)),
          List.of(ent("s", RelationKind.S, "S(p1,p2)", src("a"), tgt("b")),
              ent("r", kind, kind + "(p2,p3)", src("b"), tgt("c")))));
      assertEquals("b", layout.rootId());
      assertEquals("b", onlyArrowOf(layout, "r").from());
      assertEquals("c", onlyArrowOf(layout, "r").to());
      assertTrue(layoutNode(layout, "r").layer() < layoutNode(layout, "c").layer());
    }
  }

  @Test
  void referenceCycleReportsBothEdgesAndExcludesDependent() {
    var result = RenderInputProjection.project(snapshot(List.of(el("p", "SF", 1)),
        List.of(ent("u", RelationKind.S, "S(v,p1)", srcRel("v"), tgt("p")),
            ent("v", RelationKind.S, "S(u,p1)", srcRel("u"), tgt("p")),
            ent("w", RelationKind.A, "A(p1,u)", src("p"), tgtRel("u")))));
    var issues = rejected(result).issues();
    assertEquals(2, issues.size());
    for (var issue : issues) {
      assertEquals(REFERENCE_CYCLE, issue.kind());
      assertTrue(issue.message().contains(CYCLE_MESSAGE));
      assertTrue(issue.message().contains("u") && issue.message().contains("v"));
      assertTrue(issue.message().contains("位次 1"));
    }
    assertEquals(List.of("u", "v"), issues.stream().map(RenderInputProjection.Issue::targetId).toList());
  }

  @Test
  void missingVersionsBlockFormalWithoutChangingPreviewFlag() {
    for (var pair : List.of(new String[]{null, FINAL_ID}, new String[]{R_REV, null},
        new String[]{" ", FINAL_ID})) {
      var s = snapshot(true, G_REV, D_REV, pair[0], pair[1], List.of(el("p", "SF", 1)), List.of());
      var meta = projectOk(s).meta();
      assertFalse(meta.preview());
      assertFalse(meta.exportReady());
      assertTrue(hasIssue(RenderInputProjection.projectFormal(s), MISSING_VERSION, null));
    }
  }

  @Test
  void fourPropositionsPlusTwoCirclesSurviveNesting() {
    var layout = layoutOk(snapshot(List.of(el("a", "SM", 1), el("b", "SF", 2),
        el("c", "GF", 3), el("d", "SF", 4)), List.of(
        ent("z", RelationKind.J, "J(p1,p2)", mem("a", 1), mem("b", 2)),
        ent("m", RelationKind.M, "M(J(p1,p2),p3)", srcRel("z"), tgt("c")),
        ent("s", RelationKind.S, "S(M(J(p1,p2),p3),p4)", srcRel("m"), tgt("d")))));
    assertEquals(6, layout.nodes().size());
    assertEquals(visualOf(layout, "z"), visualOf(layout, "m"));
    assertEquals("c", onlyArrowOf(layout, "s").from());
    assertEquals(4, layoutNode(layout, "a").layer());
  }

  @Test
  void semanticCycleExcludesTailAndKeepsLongExpression() {
    String expr = "S(" + " ".repeat(220) + "p1,p2)";
    var input = projectOk(snapshot(List.of(el("a", "SF", 1), el("b", "SF", 2), el("c", "SF", 3)),
        List.of(ent("r", RelationKind.S, expr, src("a"), tgt("b")),
            ent("q", RelationKind.A, "A(p2,p1)", src("b"), tgt("a")),
            ent("t", RelationKind.S, "S(p2,p3)", src("b"), tgt("c")))));
    assertEquals(Set.of("r", "q", "a", "b"), Set.copyOf(input.cycle()));
    var layout = layoutOk(input, VIEWPORT);
    assertEquals(2, layout.cycle().linkIds().size());
    assertEquals(expr, onlyArrowOf(layout, "r").expression());
    assertEquals("●", inputNode(input, "r").label());
  }

  @Test
  void reversedMatchIsRejected() {
    var s = snapshot(List.of(el("a", "GF", 1), el("b", "SF", 2)),
        List.of(ent("m", RelationKind.M, "M(p1,p2)", src("a"), tgt("b"))));
    assertTrue(hasIssue(RenderInputProjection.project(s), INVALID_OPERAND, "m"));
  }

  @Test
  void deepChainPreservesHiddenOrigins() {
    var elements = new ArrayList<RenderInputProjection.Element>();
    var relations = new ArrayList<RenderInputProjection.RelationEntry>();
    for (int i = 1; i <= 2001; i++) {
      elements.add(el("p" + i, "SF", i));
      if (i > 1) relations.add(ent("r" + i, RelationKind.S, "S(p" + (i-1) + ",p" + i + ")",
          src("p" + (i-1)), tgt("p" + i)));
    }
    var s = snapshot(elements, relations);
    long start = System.nanoTime();
    var input = ((RenderInputProjection.Projected) RenderInputProjection.project(s)).input();
    var layout = ArgumentGraphLayout.layout(input, VIEWPORT);
    long elapsed = System.nanoTime() - start;
    assertEquals(4001, layout.nodes().size());
    assertEquals(4000, input.edges().size());
    assertEquals(2000, layout.edges().size());
    assertEquals(3998, layout.fold().hiddenNodeIds().size());
    assertEquals(4000, layout.nodes().getLast().layer());
    System.out.println("F8 projection + layout (ns) = " + elapsed);
  }
}
