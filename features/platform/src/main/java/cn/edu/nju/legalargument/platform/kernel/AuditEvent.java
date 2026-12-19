package cn.edu.nju.legalargument.platform.kernel;

/** 审计事件（FR-F16-01~04：操作人、时间、对象、变更前后值；只追加）。at 为 UTC ISO-8601 时间。 */
public record AuditEvent(String id, String actor, String action, String objectId, String detail, String at) {}
