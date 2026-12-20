package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/**
 * 关系草稿中已保存的一条关系（v1.11 / issue #12）：固定基准 pRev、操作数、已存表达式与告警留档。
 * 字段与 contracts/platform/data-model.json RelationDraft.relations 对应。
 */
public class StoredRelation {

  public record Operand(String role, String kind, String id, int ordinal) {}

  public record Warning(String code, String message) {}

  public final String relationId;
  public final String kind;
  public final String pRev;
  public final List<Operand> operands;
  public final String expression;
  public final List<Warning> warnings;
  public final String exceptionReason;
  public final String confirmationReason;
  public final int seq;

  public StoredRelation(
      String relationId,
      String kind,
      String pRev,
      List<Operand> operands,
      String expression,
      List<Warning> warnings,
      String exceptionReason,
      String confirmationReason,
      int seq) {
    this.relationId = relationId;
    this.kind = kind;
    this.pRev = pRev;
    this.operands = List.copyOf(operands);
    this.expression = expression == null ? "" : expression;
    this.warnings = List.copyOf(warnings);
    this.exceptionReason = exceptionReason;
    this.confirmationReason = confirmationReason;
    this.seq = seq;
  }

  public String signature() {
    List<String> ops = new ArrayList<>();
    for (Operand o : operands) {
      ops.add(o.role() + ":" + o.kind() + ":" + o.id() + "@" + o.ordinal());
    }
    List<String> ws = new ArrayList<>();
    for (Warning w : warnings) {
      ws.add(w.code());
    }
    return relationId
        + "|"
        + kind
        + "|"
        + pRev
        + "|"
        + ops
        + "|"
        + expression
        + "|"
        + ws
        + "|"
        + exceptionReason
        + "|"
        + confirmationReason
        + "|"
        + seq;
  }
}
