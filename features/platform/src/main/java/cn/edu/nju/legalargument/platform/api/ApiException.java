package cn.edu.nju.legalargument.platform.api;

import java.util.List;

/**
 * 业务异常：仅携带契约错误码（{@code contracts/platform/errors.json}）与可选 details，
 * HTTP 状态码由 {@link ErrorCatalog} 按错误码解析，不得在抛出处另写状态码。
 */
public class ApiException extends RuntimeException {

  private final String code;
  private final List<ErrorResponse.Detail> details;

  public ApiException(String code, List<ErrorResponse.Detail> details) {
    super(code);
    this.code = code;
    this.details = details == null ? List.of() : List.copyOf(details);
  }

  public ApiException(String code) {
    this(code, List.of());
  }

  public String code() {
    return code;
  }

  public List<ErrorResponse.Detail> details() {
    return details;
  }
}
