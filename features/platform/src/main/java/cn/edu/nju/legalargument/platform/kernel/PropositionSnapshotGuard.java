package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 命题绑定与 ACTIVE 冻结命题快照的统一守卫（v1.22，issue #66 / PR #68 复核 / issue #49 口径）：
 * 新增读取、预览、核查、提交与关系写入一律复用同一基准——绑定 workId/taskId/docId/dRev/gRev 与
 * 工作项一致，冻结版本按 (workId, activePRev) 精确读取且 ACTIVE、冻结 workId/taskId、dRev/gRev
 * 与绑定 cRev 全部一致；整份绑定缺失保留 409 STAGE_CLOSED，绑定/快照失配统一 409 BASE_CHANGED。
 */
public final class PropositionSnapshotGuard {

  private PropositionSnapshotGuard() {}

  /** 读取命题绑定并校验 workId/taskId/docId/dRev/gRev 与工作项一致；绑定缺失 409 STAGE_CLOSED。 */
  public static PropositionBinding requireBinding(
      PlatformKernel kernel, WorkItem work, String subject, String next) {
    PropositionBinding binding = kernel.propositionBinding(work.id);
    if (binding == null) {
      throw kernel.rejectStage(
          work,
          subject + "所需的命题工作区已绑定（统一切割版与命题草稿已接入）",
          next);
    }
    boolean consistent =
        Objects.equals(work.id, binding.workId)
            && Objects.equals(work.taskId, binding.taskId)
            && work.docId != null
            && !work.docId.isBlank()
            && Objects.equals(work.docId, binding.docId)
            && Objects.equals(work.dRev, binding.dRev)
            && Objects.equals(work.gRev, binding.gRev);
    if (!consistent) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "docId",
                  work.id,
                  "命题绑定与工作项的 taskId/docId/dRev/gRev 不一致（docId 须为 WorkItem.docId）",
                  work.docId)));
    }
    return binding;
  }

  /** 精确读取当前 ACTIVE 冻结快照并校验冻结 work/task 归属、dRev/gRev 与绑定 cRev 一致。 */
  public static PropositionWorkspace.FrozenVersion requireActiveFrozen(
      WorkItem work, PropositionBinding binding) {
    PropositionWorkspace workspace =
        PropositionBridge.workspace(
            binding, work.state, work.activePRev, emptyPrerequisites(), Clock.systemUTC());
    PropositionWorkspace.FrozenVersion frozen =
        workspace.findFrozenVersion(work.id, work.activePRev).orElse(null);
    boolean valid =
        frozen != null
            && "ACTIVE".equals(frozen.status())
            && Objects.equals(work.activePRev, frozen.pRev())
            && Objects.equals(work.id, frozen.workId())
            && Objects.equals(work.taskId, frozen.taskId())
            && Objects.equals(work.docId, binding.docId)
            && Objects.equals(work.dRev, frozen.dRev())
            && Objects.equals(work.gRev, frozen.gRev());
    if (!valid) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "pRev",
                  work.id,
                  "当前活跃 pRev 无对应 ACTIVE 冻结命题快照（或绑定/文书/指南版本不一致），不得回退其他版本继续",
                  work.activePRev)));
    }
    if (!Objects.equals(binding.cRev, frozen.cRev())) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "cRev",
                  work.id,
                  "命题绑定的统一切割版 cRev 与活跃冻结命题快照不一致",
                  frozen.cRev())));
    }
    return frozen;
  }

  private static PropositionWorkspace.Prerequisites emptyPrerequisites() {
    return new PropositionWorkspace.Prerequisites(
        0, 0, 0, null, "", List.of(), List.of(), Set.of(), false, true, 0.0, Set.of(), true);
  }
}
