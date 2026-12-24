package cn.edu.nju.legalargument.platform.kernel;

/**
 * 教学班级成员授予与撤回历史（v1.27，设计 §6.4 POST /grants、UC V1.1 §5.3 UC04）：
 * 同一 (groupId, userId, scope) 可并存多条独立授予；撤回只改指定 grantId，历史保留只追加语义。
 */
public record TeachingGrant(
    String grantId,
    String groupId,
    String userId,
    String scope,
    String grantedBy,
    String grantedAt,
    boolean active,
    String revokedBy,
    String revokedAt,
    String reason,
    String revocationReason,
    long revision) {

  public String etag() {
    return "\"" + revision + "\"";
  }

  public String signature() {
    return grantId
        + "|"
        + groupId
        + "|"
        + userId
        + "|"
        + scope
        + "|"
        + grantedBy
        + "|"
        + grantedAt
        + "|"
        + active
        + "|"
        + revokedBy
        + "|"
        + revokedAt
        + "|"
        + reason
        + "|"
        + revocationReason
        + "|"
        + revision;
  }
}
