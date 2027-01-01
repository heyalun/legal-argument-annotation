package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.api.ApiException;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** Resolves quotes in the same coordinate system as the proposition editor. No personal drafts. */
@Component
final class DiscussionSource {
  record Source(String workId, String dRev, String text, List<TextInterval> units) {}

  private final PlatformStore store;
  private final InputPlatformFacade input;

  DiscussionSource(PlatformStore store, InputPlatformFacade input) {
    this.store = store;
    this.input = input;
  }

  Source read(WorkItem work) {
    PropositionBinding bound = store.propositionBinding(work.id);
    if (bound != null && work.id.equals(bound.workId) && work.taskId.equals(bound.taskId)
        && work.docId != null && work.docId.equals(bound.docId) && work.dRev != null
        && work.dRev.equals(bound.dRev) && !bound.text.isBlank()) {
      boolean unified = work.unifiedCutVersion != null && work.unifiedCutVersion.equals(bound.cRev);
      return new Source(work.id, work.dRev, bound.text, unified ? bound.cutUnits : List.of());
    }
    // CUT_ALIGNING precedes a unified cut. Only the original text is shared.
    if (work.docId != null && work.dRev != null) {
      var doc = input.findDocument(work.docId, work.dRev).orElse(null);
      TextInterval range = doc == null ? null : doc.reasoningInterval();
      if (range != null) {
        String full = input.findDocumentFullText(work.docId, work.dRev).orElse("");
        if (range.start16() >= 0 && range.end16() <= full.length() && range.end16() > range.start16()) {
          String text = full.substring(range.start16(), range.end16());
          if (!text.isBlank()) return new Source(work.id, work.dRev, text, List.of());
        }
      }
    }
    throw new ApiException("NOT_VISIBLE", "当前文书原文暂不可用，请刷新后重试。");
  }

  TaskDiscussion.Quote quote(WorkItem work, String dRev, int start, int end) {
    if (!Objects.equals(dRev, work.dRev)) {
      throw new ApiException("BASE_CHANGED", "文书版本已更新，请重新选择引文。");
    }
    String text = read(work).text();
    if (start < 0 || start >= end || end > text.length() || end - start > 500
        || Character.isLowSurrogate(text.charAt(start)) || Character.isHighSurrogate(text.charAt(end - 1))
        || text.substring(start, end).isBlank()) {
      throw new ApiException("VALIDATION_FAILED", "请从裁判理由中选择 1 至 500 字的完整原文。");
    }
    return new TaskDiscussion.Quote(dRev, start, end, text.substring(start, end));
  }
}
