package cn.edu.nju.legalargument.platform.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** 教学 F9 学习中心运行态快照读写（教学库单行，供已发布示例、对象授予与本人进度恢复）。 */
public final class TeachingLearningStateRepository {

  public static final String TABLE = "teaching_learning_state";
  private static final String SIDE = "TEACHING";

  @FunctionalInterface
  public interface ConnectionProvider {
    Connection open() throws SQLException;
  }

  private final ConnectionProvider connections;

  public TeachingLearningStateRepository(ConnectionProvider connections) {
    this.connections = connections;
  }

  /** 读取教学学习中心快照；尚无记录返回 null。 */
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

  /** 原子覆盖教学学习中心快照并递增修订号。 */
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
