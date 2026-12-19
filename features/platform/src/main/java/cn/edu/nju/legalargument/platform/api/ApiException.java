package cn.edu.nju.legalargument.platform.api;

import java.util.List;

/**
 * 业务异常：仅携带契约错误码（{@code contracts/platform/errors.json}）与可选 details，
 * HTTP 状态码由 {@link ErrorCatalog} 按错误码解析，不得在抛出处另写状态码。
 *
 * <p>message 可选：门禁/只读锁等场景的固定文案以 gates.json 为准（IF-UI-05 同一原因同一句文案），
 * 未给出时回落到 errors.json 的中文名。
 */
public class ApiException extends RuntimeException {

  private final String code;
  private final List<ErrorResponse.Detail> details;
  private final String messageOverride;

  public ApiException(String code, List<ErrorResponse.Detail> details) {
    this(code, details, null);
  }

  public ApiException(String code) {
    this(code, List.of(), null);
  }

  public ApiException(String code, List<ErrorResponse.Detail> details, String messageOverride) {
    super(code);
    this.code = code;
    this.details = details == null ? List.of() : List.copyOf(details);
    this.messageOverride = messageOverride;
  }

  public ApiException(String code, String messageOverride) {
    this(code, List.of(), messageOverride);
  }

  public String code() {
    return code;
  }

  public List<ErrorResponse.Detail> details() {
    return details;
  }

  /** 契约固定文案；null 表示使用 errors.json 的默认文案。 */
  public String messageOverride() {
    return messageOverride;
  }
}
