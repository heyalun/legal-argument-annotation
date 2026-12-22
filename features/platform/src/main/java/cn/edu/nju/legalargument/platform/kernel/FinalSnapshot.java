package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定稿快照（FinalSnapshot，设计表 6-2）：T08 成功时与 rRev/finalId 同事务写入，固定工作项、两轮版本与
 * 关系轮裁定链（命题轮裁定见当前 ACTIVE 冻结快照）。写入后不可变，导出只读回放。
 */
public final class FinalSnapshot {

  public final String finalId;
  public final String workId;
  public final String taskId;
  public final String docId;
  public final String pRev;
  public final String rRev;
  public final String gRev;
  public final String dRev;
  public final String cRev;
  public final String finalizedAt;
  public final String finalizedBy;
  public final String submissionDigest;
  public final int relationCount;
  public final boolean manualConfirmationRequired;
  public final List<Map<String, Object>> warnings;
  public final List<String> participantIds;
  public final List<String> submitterIds;
  public final String sourceDraftId;
  public final List<StoredRelation> relations;

  public FinalSnapshot(
      String finalId,
      String workId,
      String taskId,
      String docId,
      String pRev,
      String rRev,
      String gRev,
      String dRev,
      String cRev,
      String finalizedAt,
      String finalizedBy,
      String submissionDigest,
      int relationCount,
      boolean manualConfirmationRequired,
      List<Map<String, Object>> warnings,
      List<String> participantIds,
      List<String> submitterIds,
      String sourceDraftId,
      List<StoredRelation> relations) {
    this.finalId = finalId;
    this.workId = workId;
    this.taskId = taskId;
    this.docId = docId;
    this.pRev = pRev;
    this.rRev = rRev;
    this.gRev = gRev;
    this.dRev = dRev;
    this.cRev = cRev;
    this.finalizedAt = finalizedAt;
    this.finalizedBy = finalizedBy;
    this.submissionDigest = submissionDigest;
    this.relationCount = relationCount;
    this.manualConfirmationRequired = manualConfirmationRequired;
    List<Map<String, Object>> copiedWarnings = new ArrayList<>();
    if (warnings != null) {
      for (Map<String, Object> warning : warnings) {
        copiedWarnings.add(new LinkedHashMap<>(warning));
      }
    }
    this.warnings = List.copyOf(copiedWarnings);
    this.participantIds = participantIds == null ? List.of() : List.copyOf(participantIds);
    this.submitterIds = submitterIds == null ? List.of() : List.copyOf(submitterIds);
    this.sourceDraftId = sourceDraftId;
    this.relations = relations == null ? List.of() : List.copyOf(relations);
  }

  public String signature() {
    StringBuilder sb = new StringBuilder();
    sb.append(finalId)
        .append('|')
        .append(workId)
        .append('|')
        .append(taskId)
        .append('|')
        .append(docId)
        .append('|')
        .append(pRev)
        .append('|')
        .append(rRev)
        .append('|')
        .append(gRev)
        .append('|')
        .append(dRev)
        .append('|')
        .append(cRev)
        .append('|')
        .append(finalizedAt)
        .append('|')
        .append(finalizedBy)
        .append('|')
        .append(submissionDigest)
        .append('|')
        .append(relationCount)
        .append('|')
        .append(manualConfirmationRequired)
        .append('|')
        .append(warnings)
        .append('|')
        .append(participantIds)
        .append('|')
        .append(submitterIds)
        .append('|')
        .append(sourceDraftId)
        .append('|')
        .append(relations.stream().map(StoredRelation::signature).toList());
    return sb.toString();
  }
}
