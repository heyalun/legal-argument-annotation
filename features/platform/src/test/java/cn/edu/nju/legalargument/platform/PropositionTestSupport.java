package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台测试用命题工作区种子（v1.11 / issue #12）：在内存存储上绑定一份与工作项 taskId/docId/dRev/gRev
 * 一致的默认命题工作区（三要素 p1 SF / p2 SF / p3 SM 覆盖两切割单元 + 已保存裁定依据），
 * 工作项已有 activePRev 或 archivedPRev 时预置对应冻结历史（供 T09 后重冻结与关系校验）。
 */
final class PropositionTestSupport {

  static final String TEXT = "甲事实。乙事实。";
  static final Set<String> ENABLED =
      Set.of(
          "IS", "AS", "SS", "JG", "JD", "Non-O", "SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U",
          "GM-M", "GM-O");
  static final String REASON = "统一裁定";
  static final List<String> GUIDE_CLAUSES = List.of("指南 §4.2");

  private PropositionTestSupport() {}

  /** 测试夹具：模拟关系草稿已在当前 graphRevision 完成图示刷新与人工核查（新流程用 API 覆盖）。 */
  static void markGraphReviewed(Draft draft) {
    draft.graphRefreshedRevision = draft.graphRevision;
    draft.graphReviewedRevision = draft.graphRevision;
    draft.graphReviewedBy = draft.ownerId;
    draft.graphReviewedAt = "2026-12-22T00:00:00Z";
  }

  /** 测试夹具：提交请求体；关系草稿附带当前 graphRevision 与空关系显式确认。 */
  static String submissionBody(Draft draft) {
    if ("RELATION".equals(draft.kind)) {
      return "{\"draftId\":\""
          + draft.id
          + "\",\"graphRevision\":"
          + draft.graphRevision
          + ",\"noRelationConfirmed\":true}";
    }
    return "{\"draftId\":\"" + draft.id + "\"}";
  }

  static PropositionBinding attach(PlatformStore store, WorkItem work) {
    String taskId = work.taskId == null ? "t_2026_001" : work.taskId;
    String docId = work.docId == null ? "doc_001" : work.docId;
    // 绑定与工作项外键保持一致（docId 只取 WorkItem.docId；种子工作项补齐默认值）
    work.taskId = taskId;
    work.docId = docId;
    PropositionBinding binding =
        new PropositionBinding(
            work.id,
            taskId,
            docId,
            work.dRev,
            work.gRev,
            "cRev_unified_auto",
            TEXT,
            List.of(new TextInterval(0, 4), new TextInterval(4, 8)),
            ENABLED);
    binding.draft = new ArrayList<>(defaultElements());
    binding.decisionDraft =
        new PropositionWorkspace.DecisionDraft("dec_seed", REASON, GUIDE_CLAUSES);
    String historyPRev = work.activePRev != null ? work.activePRev : work.archivedPRev;
    if (historyPRev != null && !historyPRev.isBlank()) {
      int seq = Math.max(1, work.pRevSequence);
      Map<String, Integer> counts = new LinkedHashMap<>();
      for (PropositionElement e : binding.draft) {
        counts.merge(e.typeCode(), 1, Integer::sum);
      }
      binding.versions =
          new ArrayList<>(
              List.of(
                  new PropositionWorkspace.FrozenVersion(
                      historyPRev,
                      work.id,
                      taskId,
                      work.dRev,
                      work.gRev,
                      "cRev_unified_auto",
                      seq,
                      "ACTIVE",
                      "2026-12-19T00:00:00Z",
                      "u_adj_prop",
                      List.of("u_ann_2", "u_ann_3"),
                      List.of("sub_seed_1", "sub_seed_2"),
                      "dec_seed",
                      REASON,
                      GUIDE_CLAUSES,
                      binding.draft,
                      counts,
                      0.0,
                      "1.0")));
    }
    binding.revision = 1;
    store.putPropositionBinding(binding);
    return binding;
  }

  static List<PropositionElement> defaultElements() {
    return List.of(
        new PropositionElement(
            "p1", 1, 0, 4, "SF", PropositionWorkspace.hash(TEXT.substring(0, 4)), Set.of(), List.of()),
        new PropositionElement(
            "p2", 2, 4, 8, "SF", PropositionWorkspace.hash(TEXT.substring(4, 8)), Set.of(), List.of()),
        new PropositionElement(
            "p3", 3, 4, 8, "SM", PropositionWorkspace.hash(TEXT.substring(4, 8)), Set.of(), List.of()));
  }
}
