package cn.edu.nju.legalargument.platform.kernel;

/**
 * 定稿前回退申请（设计 V5.0 §3.7.3、gates.json U1、P-04 三步链）：
 * 关系裁定者提交（记录原因、目标工作项、原 pRev 与影响预览）→ 任务创建者审批 → 命题裁定者建立新稿（T09）。
 * 审批只对原申请的工作项、原 pRev 与已批准动作有效；执行前已定稿、已换基准或申请被撤销则审批失效。
 */
public class ReopenRequest {

  public final String id;
  public final String workId;
  public final String requestedBy;
  public final String reason;
  public final String targetWorkId;
  /** 申请关联的原 pRev（审批只对该 pRev 有效）。 */
  public final String originalPRev;
  public final String impactPreview;
  /** 申请提交时的工作项修订号（设计 §3.7.3；关联原 pRev、申请与批准动作）。 */
  public final long workItemRevisionAtRequest;

  /** SUBMITTED | APPROVED | EXECUTED | CANCELLED */
  public String status = "SUBMITTED";

  public String approvedBy;
  public String executedBy;

  public ReopenRequest(
      String id,
      String workId,
      String requestedBy,
      String reason,
      String targetWorkId,
      String originalPRev,
      String impactPreview,
      long workItemRevisionAtRequest) {
    this.id = id;
    this.workId = workId;
    this.requestedBy = requestedBy;
    this.reason = reason;
    this.targetWorkId = targetWorkId;
    this.originalPRev = originalPRev;
    this.impactPreview = impactPreview;
    this.workItemRevisionAtRequest = workItemRevisionAtRequest;
  }
}
