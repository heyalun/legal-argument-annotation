package cn.edu.nju.legalargument.platform.kernel;

/**
 * 站内通知（v1.15；FR-F16-05、IF-CM-04、SR-F16-03、FR-F15-11）。
 *
 * <p>只追加、不提供修改/删除；与触发它的业务写入同事务生成，下一次登录/请求即可见。
 * {@code kind} ∈ TASK_ASSIGNED | STAGE_ADVANCED | DEADLINE_APPROACHING。
 */
public record Notification(
    String id,
    String recipientId,
    String kind,
    String taskId,
    String workId,
    String transitionId,
    String message,
    String createdAt) {

  /** 快照签名（用于「被拒请求零副作用」断言）。 */
  public String signature() {
    return String.join(
        "|",
        id,
        recipientId,
        kind,
        String.valueOf(taskId),
        String.valueOf(workId),
        String.valueOf(transitionId),
        message,
        createdAt);
  }
}
