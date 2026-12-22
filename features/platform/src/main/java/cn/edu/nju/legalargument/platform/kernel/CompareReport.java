package cn.edu.nju.legalargument.platform.kernel;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 正式比对报告（v1.19；FR-F5-12 / FR-F7-13、设计 §7.2.1 / §7.5.1 / §7.5.3）：
 * 命题轮或关系轮多方比对成功后同事务写入，固定工作项与版本标识、算法标识、参数、各版快照、
 * 两两比对结果与提交集合摘要；写入后不可变，回读时按当前提交集合计算是否仍为现行报告。
 */
public final class CompareReport {

  public final String reportId;
  public final String workId;
  public final String taskId;
  public final String round;
  public final String dRev;
  public final String gRev;
  public final String cRev;
  public final String pRev;
  public final String algorithmVersion;
  public final String submissionSetDigest;
  public final String createdAt;
  public final String createdBy;
  /** 报告完整响应体（不含随回读变化的 current 字段）；只读使用。 */
  public final Map<String, Object> body;

  public CompareReport(
      String reportId,
      String workId,
      String taskId,
      String round,
      String dRev,
      String gRev,
      String cRev,
      String pRev,
      String algorithmVersion,
      String submissionSetDigest,
      String createdAt,
      String createdBy,
      Map<String, Object> body) {
    this.reportId = reportId;
    this.workId = workId;
    this.taskId = taskId;
    this.round = round;
    this.dRev = dRev;
    this.gRev = gRev;
    this.cRev = cRev;
    this.pRev = pRev;
    this.algorithmVersion = algorithmVersion;
    this.submissionSetDigest = submissionSetDigest;
    this.createdAt = createdAt;
    this.createdBy = createdBy;
    this.body = new LinkedHashMap<>(body);
    this.body.put("current", true);
  }

  public String signature() {
    return reportId
        + '|'
        + workId
        + '|'
        + round
        + '|'
        + dRev
        + '|'
        + gRev
        + '|'
        + cRev
        + '|'
        + pRev
        + '|'
        + algorithmVersion
        + '|'
        + submissionSetDigest
        + '|'
        + createdAt
        + '|'
        + createdBy
        + '|'
        + body;
  }
}
