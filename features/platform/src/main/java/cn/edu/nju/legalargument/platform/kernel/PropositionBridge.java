package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 命题域 ↔ 平台桥接（v1.11 / issue #12）：按绑定事实重建领域工作区、在成功后提交领域状态、
 * 把领域拒绝按平台错误外壳原码映射（不新增错误码）。
 */
public final class PropositionBridge {

  private PropositionBridge() {}

  /**
   * 提交集合摘要（FZ-10）：按事务中当前已归集的命题提交者与提交草稿确定性计算；
   * 提交集合或人员变化后摘要随之变化。客户端经 GET /works/{w} 读取并在冻结时携带（必填）。
   */
  public static String submissionDigest(WorkItem work) {
    java.util.TreeSet<String> parts = new java.util.TreeSet<>();
    for (String id : work.propositionSubmitters) {
      parts.add("submitter:" + id);
    }
    for (String id : work.propositionSubmissionDrafts) {
      parts.add("draft:" + id);
    }
    return RequestHasher.hash("FREEZE_SUBMISSION_DIGEST", work.id, String.join("\n", parts));
  }

  /** 以平台绑定事实构造命题域工作区；冻结与快照读取均经此入口。 */
  public static PropositionWorkspace workspace(
      PropositionBinding binding,
      String state,
      String activePRev,
      PropositionWorkspace.Prerequisites prerequisites,
      Clock clock) {
    return workspace(binding, state, activePRev, prerequisites, binding.personalDrafts, clock);
  }

  /**
   * 以指定的个人草稿前置状态构造命题域工作区：个人标注写入与统一裁定稿隔离时只向领域暴露
   * 当前个人草稿视图，历史提交快照仍完整保留。
   */
  public static PropositionWorkspace workspace(
      PropositionBinding binding,
      String state,
      String activePRev,
      PropositionWorkspace.Prerequisites prerequisites,
      Map<String, PropositionWorkspace.PersonalDraft> personalDrafts,
      Clock clock) {
    PropositionWorkspace.Document document =
        new PropositionWorkspace.Document(
            binding.workId,
            binding.taskId,
            binding.dRev,
            binding.gRev,
            binding.cRev,
            binding.text,
            binding.cutUnits,
            binding.enabledLabelCodes);
    return new PropositionWorkspace(
        document,
        state,
        activePRev,
        binding.revision,
        binding.draft,
        prerequisites,
        binding.decisionDraft,
        binding.versions,
        binding.receipts,
        personalDrafts,
        binding.submissions,
        clock);
  }

  /** 事务提交：仅在命题域全部校验通过后由调用方写入绑定（失败不得调用）。 */
  public static void applySnapshot(PropositionBinding binding, PropositionWorkspace.Snapshot snapshot) {
    binding.draft = new ArrayList<>(snapshot.draft());
    binding.decisionDraft = snapshot.decisionDraft();
    binding.versions = new ArrayList<>(snapshot.versions());
    binding.receipts = new ArrayList<>(snapshot.receipts());
    binding.personalDrafts = new java.util.LinkedHashMap<>(snapshot.personalDrafts());
    binding.submissions = new ArrayList<>(snapshot.submissions());
    binding.revision = snapshot.revision();
  }

  /** 领域拒绝 → 平台 ApiException：错误码原样保留，details 逐项转换。 */
  public static ApiException toApiException(PropositionViolation violation) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (PropositionViolation.Detail d : violation.details()) {
      details.add(new ErrorResponse.Detail(d.field(), d.objectId(), d.reason(), d.expected()));
    }
    return new ApiException(violation.code(), details, violation.getMessage());
  }
}
