package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/** FR-F9-04. Regenerate only on explicit request, using the same projection and drawing as F8. */
class TeachingLegendTest {
  @Test
  void teachingAssetTracksRenderer() throws Exception {
    // Synthetic complete fixture for full contrast. No platform export or case metadata.
    var input = projectOk(snapshot(List.of(
        el("P1", "SF", 1), el("P2", "SF", 2), el("P3", "GF", 3),
        el("P4", "SF", 4), el("P5", "SF", 5), el("P6", "SF", 6), el("P7", "SF", 7)),
        List.of(
            ent("R1", J, "J(p1,p2)", mem("P1", 1), mem("P2", 2)),
            ent("R2", M, "M(J(p1,p2),p3)", srcRel("R1"), tgt("P3")),
            ent("R3", S, "S(M(J(p1,p2),p3),p4)", srcRel("R2"), tgt("P4")),
            ent("R4", A, "A(p5,S(M(J(p1,p2),p3),p4))", src("P5"), tgtRel("R3")),
            ent("R5", I, "I(p6,p7)", mem("P6", 1), mem("P7", 2)))));
    var layout = layoutOk(input, VIEWPORT);
    var layer = ArgumentGraphSvg.render(input, layout);
    var svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + layer.width()
        + " " + layer.height() + "\">\n<title>关系教学示例 · " + G_REV + "</title>\n"
        + layer.svg() + "\n</svg>\n";
    var file = Path.of("../../frontend/src/features/relation-render/teaching.svg");
    if (Boolean.getBoolean("generateLegend")) Files.writeString(file, svg);
    var checkedIn = Files.readString(file).replace("\r\n", "\n");
    // GraphDrawing measures the caption column with the host's logical SansSerif.
    // Keep every path, label, position and the height under exact comparison.
    assertEquals(withoutCaptionWidth(svg), withoutCaptionWidth(checkedIn));
  }

  private static String withoutCaptionWidth(String svg) {
    var width = java.util.regex.Pattern.compile("viewBox=\"0 0 ([0-9.]+) ").matcher(svg);
    assertTrue(width.find());
    assertTrue(Double.parseDouble(width.group(1)) >= 780, "caption column clipped");
    return width.replaceFirst("viewBox=\"0 0 WIDTH ");
  }
}
