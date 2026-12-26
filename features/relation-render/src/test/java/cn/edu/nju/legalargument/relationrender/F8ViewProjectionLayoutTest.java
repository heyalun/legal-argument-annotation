package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.F8GraphFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout.ComparisonLayout;
import cn.edu.nju.legalargument.relationrender.RenderInput.NodeKind;
import cn.edu.nju.legalargument.relationrender.RenderInput.View;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Comparison;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.ComparisonProjected;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.ComparisonVersion;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Difference;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.DiffMark;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.DiffSide;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Element;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.IssueKind;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Projected;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Rejected;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.Snapshot;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** F8 命题轮视图与标注对照视图投影/布局（FR-F8-06）；严格授权输入、缺数据拒绝、FULL 不回归。 */
class F8ViewProjectionLayoutTest {

  private static final List<Element> ELEMENTS = List.of(
      el("P-01", "SF", 1), el("P-02", "GM-L", 2), el("P-03", "SM-C", 3),
      el("N-01", "IS", 4), el("N-02", "Non-O", 5));

  private static RenderInput projectRound(Snapshot s) {
    var result = RenderInputProjection.project(s, View.PROPOSITION_ROUND);
    assertInstanceOf(Projected.class, result, "命题轮投影应成功，实际=" + result);
    return ((Projected) result).input();
  }

  @Test
  void propositionRoundProjectsOnlyFrozenPropositionsWithoutRelations() {
    var relations = List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")));
    var input = projectRound(snapshot(ELEMENTS, relations));

    assertEquals(View.PROPOSITION_ROUND, input.view());
    assertEquals(List.of("P-01", "P-02", "P-03"),
        input.nodes().stream().map(RenderInput.Node::id).toList(),
        "只保留命题，剔除六类非命题与全部关系节点");
    assertEquals(List.of("SF", "GM-L", "SM-C"),
        input.nodes().stream().map(RenderInput.Node::typeCode).toList(),
        "类型编码保留供类型分布统计，不进入命题框");
    assertTrue(input.nodes().stream().allMatch(n -> n.kind() == NodeKind.PROPOSITION));
    assertTrue(input.nodes().stream().allMatch(n -> n.label().matches("p\\d+")));
    assertTrue(input.edges().isEmpty(), "命题轮视图不显示关系，不得输出任何结构边");
    assertNull(input.cycle());
    assertTrue(input.warnings().isEmpty());
    assertTrue(RenderInputProjection.diagnose(input).isEmpty());

    var meta = input.meta();
    assertEquals(WORK_ID, meta.workId());
    assertEquals("P-03", meta.pRev());
    assertEquals(G_REV, meta.gRev());
    assertEquals(D_REV, meta.dRev());
    assertFalse(meta.exportReady(), "命题轮视图非正式，不得标记可导出");
    assertFalse(meta.preview(), "已定稿快照的命题轮视图不是未定稿预览");
    assertNull(meta.rRev(), "命题轮视图不携带正式关系版本");
    assertNull(meta.finalId(), "命题轮视图不携带定稿标识");
    var formal = RenderInputProjection.projectFormal(snapshot(ELEMENTS, relations));
    assertInstanceOf(Projected.class, formal, "FULL 正式投影回归：" + formal);
    assertEquals(View.FULL, ((Projected) formal).input().view());
    assertEquals(projectOk(snapshot(ELEMENTS, relations)), ((Projected) formal).input(),
        "FULL 正式投影保持原样");
  }

  @Test
  void propositionRoundPreviewCarriesNoFormalVersionAndRejectsBadElements() {
    var unfinalized = snapshot(false, G_REV, D_REV, "R-99", "F-99", ELEMENTS, List.of());
    var preview = projectRound(unfinalized);
    assertTrue(preview.meta().preview(), "未定稿命题轮视图保持预览标记");
    assertFalse(preview.meta().exportReady());
    assertNull(preview.meta().rRev());
    assertNull(preview.meta().finalId());

    var cross = RenderInputProjection.project(
        snapshot(List.of(el("P-01", "SF", 1), elIn(OTHER_REV_SCOPE, "P-02", "GF", 2, 2)),
            List.of()), View.PROPOSITION_ROUND);
    assertTrue(hasIssue(cross, IssueKind.CROSS_VERSION, "P-02"));
    var unknown = RenderInputProjection.project(
        snapshot(List.of(el("P-01", "GM-C", 1)), List.of()), View.PROPOSITION_ROUND);
    assertTrue(hasIssue(unknown, IssueKind.INVALID_TYPE_CODE, "P-01"));
    var duplicate = RenderInputProjection.project(
        snapshot(List.of(el("P-01", "SF", 1), el("P-01", "GF", 2)), List.of()),
        View.PROPOSITION_ROUND);
    assertTrue(hasIssue(duplicate, IssueKind.DUPLICATE_ID, "P-01"));
  }

  @Test
  void propositionRoundLayoutIsDeterministicGridWithoutEdges() {
    var input = projectRound(snapshot(ELEMENTS, List.of()));
    var layout = layoutOk(input, VIEWPORT);
    assertEquals(3, layout.nodes().size());
    assertTrue(layout.edges().isEmpty());
    assertNull(layout.rootId());
    assertNull(layout.cycle());
    assertFalse(layout.fold().folded());
    assertTrue(layout.warnings().isEmpty());
    assertFalse(layout.exportReady(), "命题轮视图布局不得可导出");
    assertFalse(layout.preview());
    assertEquals(List.of("P-01", "P-02", "P-03"),
        layout.nodes().stream().map(ArgumentGraphLayout.LayoutNode::id).toList());
    assertTrue(layout.nodes().stream().allMatch(n ->
        n.label().matches("p\\d+") && n.style().category() == ArgumentGraphLayout.StyleCategory.PROPOSITION
            && n.style().shape() == ArgumentGraphLayout.NodeShape.RECTANGLE && !n.style().dashed()));
    assertEquals(layout, layoutOk(input, VIEWPORT), "重复布局应逐项一致");
    assertTrue(layout.canvasWidth() >= VIEWPORT.viewportWidth());
    assertTrue(layout.canvasHeight() >= VIEWPORT.viewportHeight());

    var unfinalized = projectRound(
        snapshot(false, G_REV, D_REV, null, null, ELEMENTS, List.of()));
    var previewLayout = layoutOk(unfinalized, VIEWPORT);
    assertTrue(previewLayout.preview());
    assertTrue(previewLayout.nodes().stream().allMatch(n -> n.style().translucent()));
  }

  @Test
  void propositionRoundLayoutRejectsRelationsAndOtherViewsStaySupported() {
    var full = projectOk(snapshot(ELEMENTS, List.of(ent("R-01", RelationKind.S, "S(p1, p2)",
        src("P-01"), tgt("P-02")))));
    var badRound = new RenderInput("1.0", full.meta(), View.PROPOSITION_ROUND,
        full.nodes(), full.edges(), null, List.of());
    assertThrows(IllegalArgumentException.class, () -> ArgumentGraphLayout.layout(badRound, VIEWPORT));
    assertThrows(IllegalArgumentException.class, () -> ArgumentGraphLayout.layout(
        new RenderInput("2.0", full.meta(), View.FULL, full.nodes(), full.edges(), null,
            List.of()), VIEWPORT));
  }

  private static Comparison comparison(Snapshot a, Snapshot b, List<Difference> differences) {
    return new Comparison(List.of(new ComparisonVersion("u_a", a), new ComparisonVersion("u_b", b)),
        differences);
  }

  private static ComparisonProjected comparisonOk(Comparison comparison) {
    var result = RenderInputProjection.projectComparison(comparison);
    assertInstanceOf(ComparisonProjected.class, result, "对照投影应成功，实际=" + result);
    return (ComparisonProjected) result;
  }

  private static void rejectedComparison(Comparison comparison, IssueKind kind, String targetId) {
    var result = RenderInputProjection.projectComparison(comparison);
    assertInstanceOf(Rejected.class, result, "预期拒绝 " + kind);
    var issues = ((Rejected) result).issues();
    assertTrue(issues.stream().anyMatch(i -> i.kind() == kind
            && java.util.Objects.equals(i.targetId(), targetId)),
        "预期 " + kind + "/" + targetId + "，实际=" + issues);
  }

  @Test
  void comparisonProjectsAuthorizedLanesAndDiffOverlayOnlyFromGivenDiffs() {
    var a = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-02", RelationKind.S, "S(p3, p1)", src("P-03"), tgt("P-01"))));
    var b = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.A, "A(p1, p2)", src("P-01"), tgt("P-02")),
        ent("R-03", RelationKind.S, "S(p3, p1)", src("P-03"), tgt("P-01"))));
    var diffs = List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(
            new DiffSide("u_a", "R-01"), new DiffSide("u_b", "R-01"))),
        new Difference("RELATION_MISSING_OR_EXTRA", List.of(new DiffSide("u_a", "R-02"))),
        new Difference("RELATION_MISSING_OR_EXTRA", List.of(new DiffSide("u_b", "R-03"))));
    var projected = comparisonOk(new Comparison(
        List.of(new ComparisonVersion("u_b", b), new ComparisonVersion("u_a", a)), diffs));

    assertEquals(List.of("u_a", "u_b"),
        projected.lanes().stream().map(RenderInputProjection.ComparisonLane::versionId).toList(),
        "对照通道按版本标识稳定排序，不依赖输入顺序");
    assertEquals(2, projected.lanes().size());
    for (var lane : projected.lanes()) {
      var input = lane.input();
      assertEquals(View.COMPARISON, input.view());
      assertFalse(input.meta().exportReady(), "对照视图非正式，不得可导出");
      assertFalse(input.meta().preview());
      assertNull(input.meta().rRev());
      assertNull(input.meta().finalId());
      assertTrue(RenderInputProjection.diagnose(input).isEmpty());
      assertTrue(input.nodes().stream().anyMatch(n -> n.kind() == NodeKind.NON_PROPOSITION),
          "对照通道保留同版冻结非命题要素（不参与连线）");
    }
    assertEquals("S(p1, p2)", inputNode(projected.lanes().get(0).input(), "R-01").expression(),
        "已存表达式原样保留，不重排");
    assertEquals("A(p1, p2)", inputNode(projected.lanes().get(1).input(), "R-01").expression());

    var marks = projected.marks().stream()
        .map(m -> m.versionId() + "/" + m.relationId() + "=" + String.join(",", m.codes()))
        .toList();
    assertEquals(List.of(
        "u_a/R-01=RELATION_TYPE_MISMATCH",
        "u_a/R-02=RELATION_MISSING_OR_EXTRA",
        "u_b/R-01=RELATION_TYPE_MISMATCH",
        "u_b/R-03=RELATION_MISSING_OR_EXTRA"), marks);
  }

  @Test
  void comparisonMergesMultipleCodesAndAllowsEmptyDiffList() {
    var a = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    var b = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.A, "A(p2, p1)", src("P-02"), tgt("P-01"))));
    var projected = comparisonOk(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(
            new DiffSide("u_a", "R-01"), new DiffSide("u_b", "R-01"))),
        new Difference("DIRECTION_OR_TARGET_MISMATCH", List.of(
            new DiffSide("u_a", "R-01"), new DiffSide("u_b", "R-01"))))));
    for (var mark : projected.marks()) {
      assertEquals(List.of("RELATION_TYPE_MISMATCH", "DIRECTION_OR_TARGET_MISMATCH"), mark.codes(),
          "同一关系多条差异码按契约顺序合并去重");
    }

    var identical = comparisonOk(comparison(a, snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02")))), List.of()));
    assertTrue(identical.marks().isEmpty(), "授权差异为空表示无差异，不伪造差异边");
  }

  @Test
  void comparisonIsDeterministicAcrossInputOrderAndSupportsUpToFiveVersions() {
    var base = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    var other = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p2, p1)", src("P-02"), tgt("P-01"))));
    var diff = List.of(new Difference("DIRECTION_OR_TARGET_MISMATCH", List.of(
        new DiffSide("u_01", "R-01"), new DiffSide("u_05", "R-01"))));
    var versions = new ArrayList<ComparisonVersion>(List.of(
        new ComparisonVersion("u_01", base), new ComparisonVersion("u_02", other),
        new ComparisonVersion("u_03", other), new ComparisonVersion("u_04", other),
        new ComparisonVersion("u_05", base)));
    var first = comparisonOk(new Comparison(versions, diff));
    assertEquals(5, first.lanes().size());
    Collections.reverse(versions);
    assertEquals(first, comparisonOk(new Comparison(versions, diff)), "输入顺序不同结果应逐项一致");

    var layout = ArgumentGraphLayout.layoutComparison(first, VIEWPORT);
    assertEquals(5, layout.lanes().size());
    assertEquals(ArgumentGraphLayout.ALGORITHM_VERSION, layout.algorithmVersion());
    assertFalse(layout.exportReady());
    assertFalse(layout.preview());
    for (var lane : layout.lanes()) {
      var input = lane.renderInput();
      assertEquals(lane.layout().preview(), input.meta().preview());
      assertEquals(lane.layout().exportReady(), input.meta().exportReady());
      assertFalse(lane.layout().exportReady());
      assertWellFormed(lane.layout(), input, VIEWPORT);
      var expectedDiffRels = first.marks().stream()
          .filter(m -> m.versionId().equals(lane.versionId()))
          .map(DiffMark::relationId).toList();
      assertEquals(expectedDiffRels, lane.diffRelationIds());
      assertEquals(expectedDiffRels, lane.differences().stream()
          .map(ArgumentGraphLayout.DiffOverlay::relationId).toList());
      var arrowEdges = lane.layout().edges().stream()
          .filter(e -> e.relationIds().stream().anyMatch(expectedDiffRels::contains))
          .map(ArgumentGraphLayout.LayoutEdge::id).toList();
      assertEquals(arrowEdges, lane.diffEdgeIds(), "差异边只映射已存在关系的绘图边");
    }
    assertTrue(layout.lanes().stream().filter(l -> Set.of("u_01", "u_05").contains(l.versionId()))
        .allMatch(l -> !l.diffEdgeIds().isEmpty()));
    assertTrue(layout.lanes().stream().filter(l -> !Set.of("u_01", "u_05").contains(l.versionId()))
        .allMatch(l -> l.diffEdgeIds().isEmpty() && l.differences().isEmpty()));
  }

  @Test
  void comparisonRejectsMissingVersionsDiffsAndInconsistentBases() {
    var a = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    var b = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    List<Difference> okDiff = List.of();

    rejectedComparison(null, IssueKind.INVALID_INPUT, null);
    rejectedComparison(new Comparison(List.of(new ComparisonVersion("u_a", a)), okDiff),
        IssueKind.MISSING_VERSIONS, null);
    var six = new ArrayList<ComparisonVersion>();
    for (int i = 0; i < 6; i++) six.add(new ComparisonVersion("u_" + i, a));
    rejectedComparison(new Comparison(six, okDiff), IssueKind.MISSING_VERSIONS, null);
    rejectedComparison(new Comparison(
        List.of(new ComparisonVersion("u_a", a), new ComparisonVersion("u_a", b)), okDiff),
        IssueKind.DUPLICATE_ID, "u_a");
    rejectedComparison(new Comparison(
        List.of(new ComparisonVersion(" ", a), new ComparisonVersion("u_b", b)), okDiff),
        IssueKind.INVALID_INPUT, " ");
    rejectedComparison(new Comparison(
        List.of(new ComparisonVersion("u_a", a), new ComparisonVersion("u_b", null)), okDiff),
        IssueKind.INVALID_INPUT, "u_b");
    rejectedComparison(new Comparison(List.of(new ComparisonVersion("u_a", a),
        new ComparisonVersion("u_b", b)), null), IssueKind.MISSING_DIFF, null);

    var otherWork = new Snapshot("w_other", CASE_NO, SCOPE, G_REV, D_REV, R_REV, FINAL_ID, true,
        GENERATED_AT, ELEMENTS, List.of());
    rejectedComparison(comparison(a, otherWork, okDiff), IssueKind.CROSS_VERSION, "u_b");
    var otherElements = snapshot(List.of(el("P-01", "SF", 1), el("P-02", "GF", 2),
        el("P-03", "SM-C", 3), el("N-01", "IS", 4), el("N-02", "Non-O", 5)), List.of());
    rejectedComparison(comparison(a, otherElements, okDiff), IssueKind.CROSS_VERSION, "u_b");
    var unfinalized = snapshot(false, G_REV, D_REV, null, null, ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    rejectedComparison(comparison(a, unfinalized, okDiff), IssueKind.CROSS_VERSION, "u_b");
    var badLane = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("N-01"))));
    rejectedComparison(comparison(a, badLane, okDiff),
        IssueKind.NON_PROPOSITION_ENDPOINT, "R-01");
  }

  @Test
  void comparisonRejectsInvalidDiffReferencesInsteadOfIgnoringThem() {
    var a = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.S, "S(p1, p2)", src("P-01"), tgt("P-02"))));
    var b = snapshot(ELEMENTS, List.of(
        ent("R-01", RelationKind.A, "A(p1, p2)", src("P-01"), tgt("P-02"))));
    var sides = List.of(new DiffSide("u_a", "R-01"), new DiffSide("u_b", "R-01"));

    rejectedComparison(comparison(a, b, List.of(new Difference("GM-O_DIFF", sides))),
        IssueKind.INVALID_DIFF, null);
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", null))), IssueKind.INVALID_DIFF, null);
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(new DiffSide("u_x", "R-01"),
            new DiffSide("u_b", "R-01"))))), IssueKind.INVALID_DIFF, "R-01");
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(new DiffSide("u_a", "R-99"),
            new DiffSide("u_b", "R-01"))))), IssueKind.INVALID_DIFF, "R-99");
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(new DiffSide("u_a", "R-01"))))),
        IssueKind.INVALID_DIFF, null);
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_TYPE_MISMATCH", List.of(new DiffSide("u_a", "R-01"),
            new DiffSide("u_a", "R-01"))))), IssueKind.INVALID_DIFF, "R-01");
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_MISSING_OR_EXTRA", sides))), IssueKind.INVALID_DIFF, null);
    rejectedComparison(comparison(a, b, List.of(
        new Difference("RELATION_MISSING_OR_EXTRA", List.of(new DiffSide("u_a", null))))),
        IssueKind.INVALID_DIFF, null);
  }
}
