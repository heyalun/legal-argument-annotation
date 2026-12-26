package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 迁移脚本目录（按部署侧别隔离，禁止混用）：正式库只加载 {@code db/migration/formal/}，
 * 教学库只加载 {@code db/migration/teaching/}（contracts/platform/isolation.json）。
 *
 * <p>脚本文件命名 {@code V<版本>__<描述>.sql}，随 jar 打包；新增脚本时在下方追加定义。
 * 已应用脚本的内容校验和一旦变化，启动即失败（迁移不可改写，设计 §6.8.3「先扩展再回填」）。
 */
public final class MigrationCatalog {

  public record Script(int version, String description, String resource, String checksum, String sql) {}

  private record Definition(int version, String description, String resource) {}

  private static final List<Definition> FORMAL_SCRIPTS =
      List.of(
          new Definition(
              1, "formal_core", "db/migration/formal/V1__formal_core.sql"),
          new Definition(
              2, "platform_store_state", "db/migration/formal/V2__platform_store_state.sql"));

  private static final List<Definition> TEACHING_SCRIPTS =
      List.of(
          new Definition(
              1, "teaching_core", "db/migration/teaching/V1__teaching_core.sql"),
          new Definition(
              2, "platform_store_state", "db/migration/teaching/V2__platform_store_state.sql"),
          new Definition(
              3, "class_member_grant", "db/migration/teaching/V3__class_member_grant.sql"),
          new Definition(
              4,
              "teaching_comparison_versions",
              "db/migration/teaching/V4__teaching_comparison_versions.sql"),
          new Definition(
              5,
              "teaching_practice_state",
              "db/migration/teaching/V5__teaching_practice_state.sql"),
          new Definition(
              6,
              "teaching_learning_state",
              "db/migration/teaching/V6__teaching_learning_state.sql"));

  private MigrationCatalog() {}

  public static List<Script> scriptsFor(String side) {
    String normalized = normalizeSide(side);
    List<Definition> definitions =
        IsolationGuard.FORMAL.equals(normalized) ? FORMAL_SCRIPTS : TEACHING_SCRIPTS;
    return definitions.stream().map(MigrationCatalog::load).toList();
  }

  public static String normalizeSide(String side) {
    if (side == null || side.isBlank()) {
      throw new IllegalArgumentException("迁移侧别不能为空");
    }
    String normalized = side.trim().toUpperCase(Locale.ROOT);
    if (!IsolationGuard.FORMAL.equals(normalized) && !IsolationGuard.TEACHING.equals(normalized)) {
      throw new IllegalArgumentException("迁移侧别仅支持 FORMAL 或 TEACHING");
    }
    return normalized;
  }

  private static Script load(Definition definition) {
    String sql;
    try (InputStream in =
        MigrationCatalog.class.getClassLoader().getResourceAsStream(definition.resource())) {
      if (in == null) {
        throw new IllegalStateException("缺少迁移脚本资源：" + definition.resource());
      }
      sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException("读取迁移脚本失败：" + definition.resource(), e);
    }
    if (sql.isBlank()) {
      throw new IllegalStateException("迁移脚本为空：" + definition.resource());
    }
    return new Script(
        definition.version(),
        definition.description(),
        definition.resource(),
        sha256(sql),
        sql);
  }

  static String sha256(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
