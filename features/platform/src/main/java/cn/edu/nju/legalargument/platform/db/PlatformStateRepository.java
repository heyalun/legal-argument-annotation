package cn.edu.nju.legalargument.platform.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** 平台运行态 JSON 快照读写（按部署侧别单行；使用 json 保留键序以稳定快照签名）。 */
public final class PlatformStateRepository {

  public static final String TABLE = "platform_store_state";

  @FunctionalInterface
  public interface ConnectionProvider {
    Connection open() throws SQLException;
  }

  private final String side;
  private final ConnectionProvider connections;

  public PlatformStateRepository(String side, ConnectionProvider connections) {
    this.side = MigrationCatalog.normalizeSide(side);
    this.connections = connections;
  }

  /** 读取本侧快照；尚无记录返回 null。 */
  public String load() throws SQLException {
    String sql = "SELECT state::text FROM " + TABLE + " WHERE side = ?";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql)) {
      ps.setString(1, side);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getString(1) : null;
      }
    }
  }

  /** 原子覆盖本侧快照并递增修订号。 */
  public void save(String json) throws SQLException {
    String sql =
        "INSERT INTO "
            + TABLE
            + " (side, state) VALUES (?, CAST(? AS json)) "
            + "ON CONFLICT (side) DO UPDATE SET state = EXCLUDED.state, "
            + "revision = "
            + TABLE
            + ".revision + 1, updated_at = now()";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql)) {
      ps.setString(1, side);
      ps.setString(2, json);
      ps.executeUpdate();
    }
  }
}
