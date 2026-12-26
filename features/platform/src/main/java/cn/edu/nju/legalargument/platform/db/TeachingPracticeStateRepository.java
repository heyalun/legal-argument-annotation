package cn.edu.nju.legalargument.platform.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** 教学练习门面运行态快照读写（教学库单行，供 F10/F11 重启恢复）。 */
public final class TeachingPracticeStateRepository {

  public static final String TABLE = "teaching_practice_state";
  private static final String SIDE = "TEACHING";

  @FunctionalInterface
  public interface ConnectionProvider {
    Connection open() throws SQLException;
  }

  private final ConnectionProvider connections;

  public TeachingPracticeStateRepository(ConnectionProvider connections) {
    this.connections = connections;
  }

  /** 读取教学练习快照；尚无记录返回 null。 */
  public String load() throws SQLException {
    String sql = "SELECT state::text FROM " + TABLE + " WHERE side = ?";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql)) {
      ps.setString(1, SIDE);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next() ? rs.getString(1) : null;
      }
    }
  }

  /** 原子覆盖教学练习快照并递增修订号。 */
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
      ps.setString(1, SIDE);
      ps.setString(2, json);
      ps.executeUpdate();
    }
  }
}
