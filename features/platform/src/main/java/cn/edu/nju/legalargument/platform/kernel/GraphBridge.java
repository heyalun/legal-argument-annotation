package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import cn.edu.nju.legalargument.relationrender.RenderInput;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 平台 → 图示域桥接（FR-F8-01~04/07/09、NC-R-15/17）：以工作项权威快照装配
 * {@link RenderInputProjection.Snapshot}，经定稿投影与布局生成只读正式图示。
 *
 * <p>图示是派生物：不写任何状态、版本、审计或回执；未定稿由调用方按门禁拒绝（409 STAGE_CLOSED）。
 */
public final class GraphBridge {

  public static final double VIEWPORT_WIDTH = 1280;
  public static final double VIEWPORT_HEIGHT = 720;

  private GraphBridge() {}

  public static Map<String, Object> formalGraph(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    RenderInputProjection.Snapshot snapshot = snapshot(kernel, store, work);
    RenderInputProjection.Result projected = RenderInputProjection.projectFormal(snapshot);
    if (projected instanceof RenderInputProjection.Rejected rejected) {
      throw rejected(rejected.issues());
    }
    RenderInput input = ((RenderInputProjection.Projected) projected).input();
    ArgumentGraphLayout.LayoutResult layout =
        ArgumentGraphLayout.layout(
            input, new ArgumentGraphLayout.LayoutConfig(VIEWPORT_WIDTH, VIEWPORT_HEIGHT));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("renderInput", input);
    body.put("layout", layout);
    return body;
  }

  /**
   * 关系草稿预览图示（v1.22，issue #66 / UC06 步骤 4）：以当前 ACTIVE 冻结命题快照 + 指定本人草稿的
   * relations[] 装配预览投影（meta.preview=true，不要求定稿）。派生只读，不写状态或审计。
   */
  public static Map<String, Object> previewGraph(
      PlatformKernel kernel, PlatformStore store, WorkItem work, Draft draft) {
    RenderInputProjection.Snapshot snapshot = snapshot(kernel, store, work, draft.relations, false);
    RenderInputProjection.Result projected = RenderInputProjection.project(snapshot);
    if (projected instanceof RenderInputProjection.Rejected rejected) {
      throw rejected(rejected.issues());
    }
    RenderInput input = ((RenderInputProjection.Projected) projected).input();
    ArgumentGraphLayout.LayoutResult layout =
        ArgumentGraphLayout.layout(
            input, new ArgumentGraphLayout.LayoutConfig(VIEWPORT_WIDTH, VIEWPORT_HEIGHT));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("preview", true);
    body.put("renderInput", input);
    body.put("layout", layout);
    return body;
  }

  /** 由当前 ACTIVE 冻结命题快照、案号与权威关系定稿草稿装配图示投影输入。 */
  public static RenderInputProjection.Snapshot snapshot(
      PlatformKernel kernel, PlatformStore store, WorkItem work) {
    List<Draft> drafts = kernel.authoritativeRelationDrafts(work);
    if (drafts.size() > 1) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "draft",
                  work.id,
                  "存在多份权威关系定稿草稿，无法确定图示关系集",
                  "唯一一份")),
          "存在多份关系定稿草稿，暂无法生成图示");
    }
    List<StoredRelation> relations = drafts.isEmpty() ? List.of() : drafts.get(0).relations;
    boolean finalized = "FINALIZED".equals(work.state) && work.rRev != null && work.finalId != null;
    return snapshot(kernel, store, work, relations, finalized);
  }

  private static RenderInputProjection.Snapshot snapshot(
      PlatformKernel kernel,
      PlatformStore store,
      WorkItem work,
      List<StoredRelation> relations,
      boolean finalized) {
    if (work.activePRev == null) {
      throw baseChanged(work, "缺少当前活跃 pRev，无法生成图示");
    }
    PropositionBinding binding = kernel.propositionBinding(work.id);
    PropositionWorkspace.FrozenVersion frozen =
        binding == null
            ? null
            : binding.versions.stream()
                .filter(
                    v ->
                        work.activePRev.equals(v.pRev())
                            && "ACTIVE".equals(v.status())
                            && Objects.equals(work.dRev, v.dRev())
                            && Objects.equals(work.gRev, v.gRev()))
                .findFirst()
                .orElse(null);
    if (frozen == null) {
      throw baseChanged(work, "当前活跃 pRev 缺少 ACTIVE 冻结命题快照或版本不一致");
    }
    Task task = store.task(work.taskId);
    String caseNo = "";
    if (task != null) {
      for (TaskConfigCodec.Doc doc : task.documents) {
        if (Objects.equals(work.docId, doc.docId())) {
          caseNo = doc.caseNo();
          break;
        }
      }
    }
    RelationValidator.Scope scope = new RelationValidator.Scope(work.docId, work.activePRev);
    List<PropositionElement> ordered = new ArrayList<>(frozen.elements());
    ordered.sort(
        Comparator.comparingInt(PropositionElement::start16)
            .thenComparingInt(PropositionElement::displayNo)
            .thenComparing(PropositionElement::elementId));
    List<RenderInputProjection.Element> elements = new ArrayList<>();
    int sourceOrder = 0;
    for (PropositionElement e : ordered) {
      elements.add(
          new RenderInputProjection.Element(
              e.elementId(), scope, e.typeCode(), e.displayNo(), ++sourceOrder));
    }
    List<RenderInputProjection.RelationEntry> entries = new ArrayList<>();
    for (RelationFinalizeCheck.Entry entry :
        RelationBridge.entries(relations, work.docId, work.activePRev)) {
      entries.add(
          new RenderInputProjection.RelationEntry(entry.relation(), entry.savedExpression()));
    }
    String generatedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    return new RenderInputProjection.Snapshot(
        work.id,
        caseNo,
        scope,
        work.gRev,
        work.dRev,
        work.rRev,
        work.finalId,
        finalized,
        generatedAt,
        elements,
        entries);
  }

  private static ApiException rejected(List<RenderInputProjection.Issue> issues) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (RenderInputProjection.Issue issue : issues) {
      details.add(new ErrorResponse.Detail(issue.kind().name(), issue.targetId(), issue.message(), null));
    }
    boolean notFinalized =
        issues.stream()
            .anyMatch(i -> i.kind() == RenderInputProjection.IssueKind.NOT_FINALIZED);
    if (notFinalized) {
      return new ApiException("STAGE_CLOSED", details, "尚未定稿，暂无法生成正式图示");
    }
    boolean cycle =
        issues.stream()
            .anyMatch(
                i ->
                    i.kind() == RenderInputProjection.IssueKind.STRUCTURE_CYCLE
                        || i.kind() == RenderInputProjection.IssueKind.REFERENCE_CYCLE);
    String message =
        cycle
            ? "结构存在循环，请检查关系方向"
            : issues.isEmpty() ? "图示投影校验未通过" : issues.get(0).message();
    return new ApiException("VALIDATION_FAILED", details, message);
  }

  private static ApiException baseChanged(WorkItem work, String reason) {
    return new ApiException(
        "BASE_CHANGED",
        List.of(new ErrorResponse.Detail("pRev", work.id, reason, work.activePRev)),
        reason);
  }
}
