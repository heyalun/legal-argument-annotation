package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/**
 * 人员变更记录（platform v1.9；FR-F14-08、FR-F16-02、FR-F2-09、R-TASK-11、设计 §3.7.2）。
 *
 * <p>记录某工作项某一轮人员分配变更的操作人、时间、对象、变更前后值与兼任标记；
 * 随工作项审计一并只追加保存，变更后立即生效。
 */
public class PersonnelChange {

  public final String id;
  public final String taskId;
  public final String workId;
  /** PROPOSITION | RELATION */
  public final String round;

  public final List<String> beforeAnnotators;
  public final List<String> afterAnnotators;
  public final String beforeAdjudicator;
  public final String afterAdjudicator;
  /** 变更前该轮兼任确认标记（v1.10：继承发布配置或上次人员变更值）。 */
  public final boolean beforeCoAssignmentAcknowledged;
  public final boolean coAssignmentAcknowledged;
  public final String actor;
  public final String at;
  public final String reason;

  public PersonnelChange(
      String id,
      String taskId,
      String workId,
      String round,
      List<String> beforeAnnotators,
      List<String> afterAnnotators,
      String beforeAdjudicator,
      String afterAdjudicator,
      boolean beforeCoAssignmentAcknowledged,
      boolean coAssignmentAcknowledged,
      String actor,
      String at,
      String reason) {
    this.id = id;
    this.taskId = taskId;
    this.workId = workId;
    this.round = round;
    this.beforeAnnotators =
        beforeAnnotators == null ? List.of() : List.copyOf(new ArrayList<>(beforeAnnotators));
    this.afterAnnotators =
        afterAnnotators == null ? List.of() : List.copyOf(new ArrayList<>(afterAnnotators));
    this.beforeAdjudicator = beforeAdjudicator;
    this.afterAdjudicator = afterAdjudicator;
    this.beforeCoAssignmentAcknowledged = beforeCoAssignmentAcknowledged;
    this.coAssignmentAcknowledged = coAssignmentAcknowledged;
    this.actor = actor;
    this.at = at;
    this.reason = reason;
  }

  /** 快照签名（用于断言被拒请求无持久化副作用）。 */
  public String signature() {
    return id
        + ">"
        + taskId
        + ">"
        + workId
        + ">"
        + round
        + ">"
        + beforeAnnotators
        + ">"
        + afterAnnotators
        + ">"
        + beforeAdjudicator
        + ">"
        + afterAdjudicator
        + ">"
        + beforeCoAssignmentAcknowledged
        + ">"
        + coAssignmentAcknowledged
        + ">"
        + actor
        + ">"
        + at
        + ">"
        + reason;
  }
}
