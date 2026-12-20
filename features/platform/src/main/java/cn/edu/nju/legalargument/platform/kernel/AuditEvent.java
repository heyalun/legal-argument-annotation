package cn.edu.nju.legalargument.platform.kernel;

/**
 * 审计事件（FR-F16-01~04：操作人、时间、对象、变更前后值；只追加）。at 为 UTC ISO-8601 时间。
 *
 * <p>v1.9：补 category（FR-F16-02 五类强制审计：EXPORT / FREEZE / UNFREEZE / FINALIZE /
 * PERSONNEL_CHANGE，其余 OTHER）与 before / after 变更前后值（人员变更等）。
 */
public record AuditEvent(
    String id,
    String actor,
    String action,
    String objectId,
    String detail,
    String at,
    String category,
    Object before,
    Object after) {

  public AuditEvent(
      String id, String actor, String action, String objectId, String detail, String at) {
    this(id, actor, action, objectId, detail, at, "OTHER", null, null);
  }
}
