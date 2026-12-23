package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台侧命题工作区绑定（v1.11 / issue #12）：按 workId 持有命题域冻结所需的上游事实与领域状态，
 * 使 T06 在同一事务内调用 {@link PropositionWorkspace#freezeForPlatform}，关系轮以
 * {@link PropositionWorkspace#findFrozenVersion} 精确读取当前 ACTIVE 冻结快照。
 *
 * <p>docId 为权威文书 ID（取自 WorkItem.docId），不得用 workId 或 dRev 替代。
 */
public class PropositionBinding {

  public final String workId;
  public final String taskId;
  public final String docId;
  public final String dRev;
  public final String gRev;
  public final String cRev;
  /** 裁判理由范围原文（UTF-16 代码单元）。 */
  public final String text;
  /** 统一切割版单元（半开区间）。 */
  public final List<TextInterval> cutUnits;
  public final Set<String> enabledLabelCodes;

  /** 当前命题要素草稿/冻结前统一命题集。 */
  public List<PropositionElement> draft = new ArrayList<>();
  /** 已保存的命题裁定依据（FZ-09）。 */
  public PropositionWorkspace.DecisionDraft decisionDraft;
  /** 冻结版本历史（含 ACTIVE 与 SUPERSEDED；不可变记录）。 */
  public List<PropositionWorkspace.FrozenVersion> versions = new ArrayList<>();
  /** 命题域冻结幂等回执。 */
  public List<PropositionWorkspace.FreezeReceipt> receipts = new ArrayList<>();
  /** 正式命题写入的个人草稿（按标注员，draftId 对齐平台草稿 ID）。 */
  public Map<String, PropositionWorkspace.PersonalDraft> personalDrafts = new LinkedHashMap<>();
  /** 正式命题提交的不变快照（仅追加）。 */
  public List<PropositionWorkspace.Submission> submissions = new ArrayList<>();
  /** 命题域修订号（FreezeCommand.expectedRevision）。 */
  public long revision = 1;

  public PropositionBinding(
      String workId,
      String taskId,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      String text,
      List<TextInterval> cutUnits,
      Set<String> enabledLabelCodes) {
    this.workId = workId;
    this.taskId = taskId;
    this.docId = docId;
    this.dRev = dRev;
    this.gRev = gRev;
    this.cRev = cRev;
    this.text = text == null ? "" : text;
    this.cutUnits = cutUnits == null ? List.of() : List.copyOf(cutUnits);
    this.enabledLabelCodes = enabledLabelCodes == null ? Set.of() : Set.copyOf(enabledLabelCodes);
  }

  /** 状态签名（平台零副作用断言用）：覆盖动态字段（草稿、裁定依据、冻结历史与回执）。 */
  public String signature() {
    StringBuilder sb = new StringBuilder();
    sb.append(workId)
        .append('|')
        .append(taskId)
        .append('|')
        .append(docId)
        .append('|')
        .append(dRev)
        .append('|')
        .append(gRev)
        .append('|')
        .append(cRev)
        .append('|')
        .append(revision)
        .append('|');
    if (decisionDraft != null) {
      sb.append(decisionDraft.decisionId())
          .append(';')
          .append(decisionDraft.reason())
          .append(';')
          .append(decisionDraft.guideClauses());
    }
    sb.append('|');
    for (PropositionElement e : draft) {
      sb.append(e.elementId())
          .append(':')
          .append(e.displayNo())
          .append(':')
          .append(e.start16())
          .append('-')
          .append(e.end16())
          .append(':')
          .append(e.typeCode())
          .append(':')
          .append(e.quoteHash())
          .append(';');
    }
    sb.append('|');
    for (PropositionWorkspace.FrozenVersion v : versions) {
      sb.append(v.pRev())
          .append(':')
          .append(v.sequence())
          .append(':')
          .append(v.status())
          .append(':')
          .append(v.frozenAt())
          .append(':')
          .append(v.decisionId())
          .append(';');
    }
    sb.append('|').append(receipts.size());
    sb.append("|PD|");
    for (Map.Entry<String, PropositionWorkspace.PersonalDraft> entry :
        personalDrafts.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .toList()) {
      PropositionWorkspace.PersonalDraft pd = entry.getValue();
      sb.append(entry.getKey())
          .append(':')
          .append(pd.draftId())
          .append(':')
          .append(pd.ownerId())
          .append(':')
          .append(pd.rowVersion())
          .append(':')
          .append(pd.submitted())
          .append(':');
      appendElements(sb, pd.elements());
    }
    sb.append("|SUB|");
    for (PropositionWorkspace.Submission submission : submissions) {
      sb.append(submission.submissionId())
          .append(':')
          .append(submission.ownerId())
          .append(':')
          .append(submission.submittedAt())
          .append(':');
      appendElements(sb, submission.elements());
    }
    return sb.toString();
  }

  private static void appendElements(
      StringBuilder sb, List<PropositionElement> elements) {
    for (PropositionElement e : elements) {
      sb.append(e.elementId())
          .append(':')
          .append(e.displayNo())
          .append(':')
          .append(e.start16())
          .append('-')
          .append(e.end16())
          .append(':')
          .append(e.typeCode())
          .append(':')
          .append(e.quoteHash())
          .append(';');
    }
  }
}
