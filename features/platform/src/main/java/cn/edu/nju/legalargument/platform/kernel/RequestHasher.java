package cn.edu.nju.legalargument.platform.kernel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 幂等请求摘要（api-conventions.json Idempotency-Key：「规范化业务载荷生成 requestHash 摘要」）。
 * 同一方法、路径与规范化载荷 → 同一摘要；键相同而摘要不同即 KEY_REUSED。
 */
public final class RequestHasher {

  private RequestHasher() {}

  public static String hash(String method, String path, String body) {
    String canonical =
        (method == null ? "" : method.toUpperCase())
            + "\n"
            + (path == null ? "" : path)
            + "\n"
            + (body == null ? "" : body.trim());
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(md.digest(canonical.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
