package cn.edu.nju.legalargument.platform.api;

import java.util.List;

/**
 * 统一错误响应外壳（契约 {@code contracts/platform/errors.json} → {@code envelope.shape}）：
 * {@code {"error":{"code","message","correlationId","details":[]}}}。
 *
 * <p>一个响应只有一个唯一错误码；同一原因在不同位置使用同一句文案。
 */
public record ErrorResponse(ApiError error) {

  public record ApiError(String code, String message, String correlationId, List<Detail> details) {}

  /** {@code details} 条目：字段、关联对象、可读原因、期望值（均可选）。 */
  public record Detail(String field, String objectId, String reason, String expected) {}
}
