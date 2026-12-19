package cn.edu.nju.legalargument.input;

import java.util.List;
import java.util.Map;

/**
 * 输入域契约执行结果（纯领域值对象，不依赖 Spring / HTTP / SQL）。
 *
 * <p>错误码必须严格来自 {@code contracts/platform/errors.json}，不得自造错误码。
 */
public record InputOutcome(
    int httpStatus,
    String errorCode,
    boolean persisted,
    List<Detail> details,
    Map<String, Object> attributes) {

  public InputOutcome {
    details = details == null ? List.of() : List.copyOf(details);
    attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
  }

  /** 对齐 {@code contracts/platform/errors.json} 的 {@code detailItemShape}。 */
  public record Detail(String field, String objectId, String reason, String expected) {}
}
