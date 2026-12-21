package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按部署侧别执行数据库迁移（设计 §6.8.3、FR-F16-06、ISO-01/ISO-02）。
 *
 * <ul>
 *   <li>只接收当前侧别的迁移目录；同一目标库记录已应用版本、脚本与 SHA-256 校验和，重复执行幂等；
 *   <li>以 {@code platform_database_meta.side} 与 {@code platform_schema_migration.side} 识别跨侧误连，
 *       已初始化库的侧别与当前部署不一致时 fail closed，不写入任何表；
 *   <li>已应用脚本校验和变化或目标库版本高于当前程序时 fail closed（迁移脚本不可改写、不降级运行）；
 *   <li>整个迁移在单个事务内执行并持有事务级 advisory lock，串行并发启动；失败整体回滚。
 * </ul>
 *
 * 仅依赖 JDBC，不绑定具体连接池；调用方提供已建立的本侧连接。
 */
public final class MigrationRunner {

  public static final String MIGRATION_TABLE = "platform_schema_migration";
  public static final String META_TABLE = "platform_database_meta";

  private static final long FORMAL_LOCK_KEY = 0x4C415F464F524D41L;
  private static final long TEACHING_LOCK_KEY = 0x4C415F5445414348L;

  public record Result(String side, List<Integer> appliedNow, List<Integer> alreadyApplied) {
    public Result {
      appliedNow = List.copyOf(appliedNow);
      alreadyApplied = List.copyOf(alreadyApplied);
    }

    public boolean changed() {
      return !appliedNow.isEmpty();
    }
  }

  private record Applied(int version, String script, String checksum, String side) {}

  private MigrationRunner() {}

  public static Result migrate(String side, Connection connection) throws SQLException {
    String normalized = MigrationCatalog.normalizeSide(side);
    List<MigrationCatalog.Script> scripts = MigrationCatalog.scriptsFor(normalized);
    boolean previousAutoCommit = connection.getAutoCommit();
    connection.setAutoCommit(false);
    try {
      acquireLock(connection, normalized);
      ensureMetadataTables(connection);

      String dbSide = readDatabaseSide(connection);
      if (dbSide != null && !dbSide.equals(normalized)) {
        throw sideMismatch(normalized, dbSide);
      }

      Map<Integer, Applied> applied = loadApplied(connection);
      Map<Integer, MigrationCatalog.Script> byVersion = new LinkedHashMap<>();
      for (MigrationCatalog.Script script : scripts) {
        byVersion.put(script.version(), script);
      }
      for (Applied row : applied.values()) {
        if (!normalized.equals(row.side())) {
          throw sideMismatch(normalized, row.side());
        }
        MigrationCatalog.Script expected = byVersion.get(row.version());
        if (expected == null) {
          throw new IllegalStateException(
              "迁移拒绝执行：目标库已应用 V"
                  + row.version()
                  + "，当前程序（"
                  + normalized
                  + "）不包含该版本脚本，禁止降级运行");
        }
        if (!expected.checksum().equals(row.checksum())
            || !expected.resource().equals(row.script())) {
          throw new IllegalStateException(
              "迁移拒绝执行：V"
                  + row.version()
                  + "（"
                  + row.script()
                  + "）校验和与已应用记录不一致；已应用迁移不可改写，请新增版本脚本");
        }
      }

      List<Integer> alreadyApplied = new ArrayList<>();
      List<Integer> appliedNow = new ArrayList<>();
      for (MigrationCatalog.Script script : scripts) {
        if (applied.containsKey(script.version())) {
          alreadyApplied.add(script.version());
          continue;
        }
        executeScript(connection, script);
        recordApplied(connection, normalized, script);
        appliedNow.add(script.version());
      }

      if (dbSide == null) {
        recordSide(connection, normalized);
      }
      connection.commit();
      return new Result(normalized, appliedNow, alreadyApplied);
    } catch (SQLException | RuntimeException e) {
      try {
        connection.rollback();
      } catch (SQLException rollbackFailure) {
        e.addSuppressed(rollbackFailure);
      }
      throw e;
    } finally {
      try {
        connection.setAutoCommit(previousAutoCommit);
      } catch (SQLException ignored) {
        // 连接即将关闭；恢复失败不掩盖迁移结果或原始异常
      }
    }
  }

  private static void acquireLock(Connection connection, String side) throws SQLException {
    long key = IsolationGuard.FORMAL.equals(side) ? FORMAL_LOCK_KEY : TEACHING_LOCK_KEY;
    try (PreparedStatement ps = connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
      ps.setLong(1, key);
      ps.execute();
    }
  }

  private static void ensureMetadataTables(Connection connection) throws SQLException {
    try (Statement st = connection.createStatement()) {
      st.execute(
          "CREATE TABLE IF NOT EXISTS "
              + MIGRATION_TABLE
              + " ("
              + "version integer PRIMARY KEY, "
              + "description text NOT NULL, "
              + "script text NOT NULL, "
              + "checksum char(64) NOT NULL CHECK (checksum ~ '^[0-9a-f]{64}$'), "
              + "side text NOT NULL CHECK (side IN ('FORMAL', 'TEACHING')), "
              + "applied_at timestamptz NOT NULL DEFAULT now())");
      st.execute(
          "CREATE TABLE IF NOT EXISTS "
              + META_TABLE
              + " ("
              + "singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton), "
              + "side text NOT NULL CHECK (side IN ('FORMAL', 'TEACHING')), "
              + "initialized_at timestamptz NOT NULL DEFAULT now())");
    }
  }

  private static String readDatabaseSide(Connection connection) throws SQLException {
    try (Statement st = connection.createStatement();
        ResultSet rs = st.executeQuery("SELECT side FROM " + META_TABLE + " WHERE singleton")) {
      return rs.next() ? rs.getString(1) : null;
    }
  }

  private static Map<Integer, Applied> loadApplied(Connection connection) throws SQLException {
    Map<Integer, Applied> applied = new LinkedHashMap<>();
    try (Statement st = connection.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT version, script, checksum, side FROM " + MIGRATION_TABLE + " ORDER BY version")) {
      while (rs.next()) {
        applied.put(
            rs.getInt(1),
            new Applied(
                rs.getInt(1), rs.getString(2), rs.getString(3).trim(), rs.getString(4)));
      }
    }
    return applied;
  }

  private static void executeScript(Connection connection, MigrationCatalog.Script script)
      throws SQLException {
    try (Statement st = connection.createStatement()) {
      st.execute(script.sql());
    }
  }

  private static void recordApplied(
      Connection connection, String side, MigrationCatalog.Script script) throws SQLException {
    try (PreparedStatement ps =
        connection.prepareStatement(
            "INSERT INTO "
                + MIGRATION_TABLE
                + " (version, description, script, checksum, side) VALUES (?, ?, ?, ?, ?)")) {
      ps.setInt(1, script.version());
      ps.setString(2, script.description());
      ps.setString(3, script.resource());
      ps.setString(4, script.checksum());
      ps.setString(5, side);
      ps.executeUpdate();
    }
  }

  private static void recordSide(Connection connection, String side) throws SQLException {
    try (PreparedStatement ps =
        connection.prepareStatement(
            "INSERT INTO "
                + META_TABLE
                + " (singleton, side) VALUES (true, ?) ON CONFLICT (singleton) DO NOTHING")) {
      ps.setString(1, side);
      ps.executeUpdate();
    }
  }

  private static IllegalStateException sideMismatch(String expected, String actual) {
    return new IllegalStateException(
        "数据库迁移拒绝执行：当前部署侧别为 "
            + expected
            + "，目标库已标记为 "
            + actual
            + "；两库必须使用独立实例与独立凭据，禁止跨侧迁移（ISO-01/ISO-02）");
  }
}
