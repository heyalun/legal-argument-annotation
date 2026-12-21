package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * 本侧数据库连接配置解析（ISO-02：按部署侧别只读取本侧凭据键）。
 *
 * <p>三个键（URL / USER / PASSWORD）全空视为未配置（保持内存态本地运行与测试）；
 * 只配置一部分时 fail closed，报错只列键名、不回显取值。
 */
public final class DatabaseSettings {

  public record Settings(String side, String url, String user, String password) {
    @Override
    public String toString() {
      return "DatabaseSettings[side=" + side + ", url=<redacted>, user=<redacted>, password=<redacted>]";
    }
  }

  private DatabaseSettings() {}

  public static Optional<Settings> resolve(String side, Function<String, String> lookup) {
    String normalized = MigrationCatalog.normalizeSide(side);
    List<String> keys =
        IsolationGuard.FORMAL.equals(normalized)
            ? IsolationGuard.FORMAL_CREDENTIAL_KEYS
            : IsolationGuard.TEACHING_CREDENTIAL_KEYS;
    String url = trim(lookup.apply(keys.get(0)));
    String user = trim(lookup.apply(keys.get(1)));
    String password = lookup.apply(keys.get(2));
    boolean hasUrl = url != null && !url.isBlank();
    boolean hasUser = user != null && !user.isBlank();
    boolean hasPassword = password != null && !password.isBlank();
    if (!hasUrl && !hasUser && !hasPassword) {
      return Optional.empty();
    }
    List<String> missing = new ArrayList<>();
    if (!hasUrl) {
      missing.add(keys.get(0));
    }
    if (!hasUser) {
      missing.add(keys.get(1));
    }
    if (!hasPassword) {
      missing.add(keys.get(2));
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException(
          "数据库配置不完整：侧别 "
              + normalized
              + " 需同时配置 "
              + String.join("、", keys)
              + "（缺少 "
              + String.join("、", missing)
              + "）；不得只注入部分连接凭据（ISO-02）");
    }
    return Optional.of(new Settings(normalized, url, user, password));
  }

  private static String trim(String value) {
    return value == null ? null : value.trim();
  }
}
