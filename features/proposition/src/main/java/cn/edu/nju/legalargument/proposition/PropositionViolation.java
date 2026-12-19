package cn.edu.nju.legalargument.proposition;

import java.util.List;

/** Domain rejection. The platform owns conversion to its HTTP error envelope. */
public final class PropositionViolation extends RuntimeException {
  public record Detail(String field, String objectId, String reason, String expected) {}

  private final String code;
  private final List<Detail> details;

  public PropositionViolation(String code, String message, List<Detail> details) {
    super(message);
    this.code = code;
    this.details = List.copyOf(details);
  }

  public String code() {
    return code;
  }

  public List<Detail> details() {
    return details;
  }

  static PropositionViolation validation(String rule, String field, String objectId, String reason) {
    return new PropositionViolation("VALIDATION_FAILED", reason,
        List.of(new Detail(field, objectId, rule + " " + reason, null)));
  }

  static PropositionViolation invalidOperand(String field, String reason) {
    return new PropositionViolation("INVALID_OPERAND", reason,
        List.of(new Detail(field, null, reason, null)));
  }

  static PropositionViolation scopeDenied(String reason) {
    return new PropositionViolation("SCOPE_DENIED", reason, List.of());
  }

  static PropositionViolation baseChanged(String reason) {
    return new PropositionViolation("BASE_CHANGED", reason, List.of());
  }

  static PropositionViolation stageClosed(String state, String missing, String next) {
    String message = "当前状态：" + state + "；缺失的前置条件：" + missing
        + "；可执行的下一步：" + next;
    return new PropositionViolation("STAGE_CLOSED", message,
        List.of(new Detail("state", null, missing, next)));
  }
}
