package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 仅修复旧版演示中尚无草稿、且各人切分完全一致的未绑定工作项。没有 HTTP 入口。 */
public final class PreviewBindingRecovery {
  private PreviewBindingRecovery() {}

  public static void repair(String workId, PlatformStore store, InputPlatformFacade input,
      PlatformKernel kernel, PlatformCommandController controller) {
    WorkItem work = Objects.requireNonNull(store.work(workId));
    if (store.propositionBinding(workId) != null) return;
    var submissions = input.listWorkCuts(workId).stream().filter(c -> c.submitted()
        && c.purpose().name().equals("PERSONAL")).toList();
    var report = input.getCutVerificationSnapshot(workId).orElseThrow();
    if (!"PENDING_ELEMENT_ANNOTATION".equals(work.state)
        || !"cRev_unified_auto".equals(work.unifiedCutVersion)
        || work.activePRev != null || work.submittedProposition != 0
        || store.drafts().values().stream().anyMatch(d -> workId.equals(d.workId))
        || input.findUnifiedCut(workId).isPresent()
        || !report.outcome().name().equals("PASS") || submissions.size() != report.cutCount()
        || submissions.isEmpty() || submissions.stream().map(c -> c.ownerId()).distinct().count() != submissions.size()) {
      throw new IllegalStateException("Not eligible for binding recovery");
    }
    var base = submissions.get(0);
    for (var c : submissions) {
      if (!c.reasoningBounds().equals(base.reasoningBounds()) || !c.dRev().equals(work.dRev)
          || !c.gRev().equals(work.gRev) || !c.internalCutOffsets().equals(base.internalCutOffsets())
          || !c.units().stream().map(u -> u.text()).toList().equals(base.units().stream().map(u -> u.text()).toList()))
        throw new IllegalStateException("Conflicting submissions require adjudication");
    }
    var result = input.buildUnifiedCut(new InputPlatformFacade.BuildUnifiedCutRequest(
        kernel.nextId("cRev_unified"), workId, work.unifiedCutBy, base.cRev(),
        submissions.stream().map(c -> c.cRev()).toList(), List.of("恢复已放行的一致切分"),
        InputPlatformFacade.UnifiedCutMode.NORMAL_PASS, null, Instant.now()));
    if (!result.ok()) throw new IllegalStateException(result.message());
    var exported = input.exportUnifiedCutForBinding(workId);
    if (!exported.ok()) throw new IllegalStateException(exported.message());
    var binding = controller.prepareBindingFromInput(work, Objects.requireNonNull(exported.data()));
    store.putPropositionBinding(binding);
    work.unifiedCutVersion = binding.cRev;
    work.revision++;
    store.appendAudit(new cn.edu.nju.legalargument.platform.kernel.AuditEvent(
        store.nextId("evt"), "system", "REPAIR_CUT_BINDING", workId,
        "恢复已放行的一致切分与命题绑定 " + binding.cRev, Instant.now().toString(), "OTHER", null, null));
  }
}
