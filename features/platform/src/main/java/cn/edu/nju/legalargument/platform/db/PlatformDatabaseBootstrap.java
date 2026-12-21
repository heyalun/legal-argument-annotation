package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Optional;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 启动时按部署侧别接入本侧 PostgreSQL 并执行迁移（FR-F16-06、ISO-01/ISO-02、设计 §6.8.3）。
 *
 * <p>未配置本侧 {@code FORMAL_DB_*} / {@code TEACHING_DB_*} 时跳过（本地默认仍为内存态，健康检查报
 * {@code NOT_CONFIGURED}）；配置后连接本侧独立实例并执行 {@link MigrationRunner}，连接或迁移失败即拒绝启动。
 * 教学侧进程只读取 {@code TEACHING_DB_*}，正式侧进程只读取 {@code FORMAL_DB_*}；跨侧凭据由 {@link IsolationGuard} 拦截。
 */
@Component
public class PlatformDatabaseBootstrap {

  public static final String NOT_CONFIGURED = "NOT_CONFIGURED";
  public static final String CONNECTED = "CONNECTED";

  private final String side;
  private final String status;

  public PlatformDatabaseBootstrap(IsolationGuard isolationGuard, Environment environment) {
    this.side = isolationGuard.side();
    Optional<DatabaseSettings.Settings> settings =
        DatabaseSettings.resolve(side, environment::getProperty);
    if (settings.isEmpty()) {
      this.status = NOT_CONFIGURED;
      return;
    }
    DatabaseSettings.Settings s = settings.get();
    try (Connection connection =
        DriverManager.getConnection(s.url(), s.user(), s.password())) {
      MigrationRunner.migrate(side, connection);
      this.status = CONNECTED;
    } catch (SQLException e) {
      throw new IllegalStateException(
          "数据库连接或迁移失败（"
              + side
              + "，SQLState "
              + e.getSQLState()
              + "）；请检查本侧独立实例连接配置与迁移脚本（ISO-01/ISO-02）",
          e);
    } catch (RuntimeException e) {
      throw new IllegalStateException("数据库迁移失败（" + side + "）：" + e.getMessage(), e);
    }
  }

  public String side() {
    return side;
  }

  public String status() {
    return status;
  }

  /** 仅本侧数据库返回真实状态；另一侧始终为 NOT_CONFIGURED，不暴露跨侧配置。 */
  public String formalDatabaseStatus() {
    return IsolationGuard.FORMAL.equals(side) ? status : NOT_CONFIGURED;
  }

  public String teachingDatabaseStatus() {
    return IsolationGuard.TEACHING.equals(side) ? status : NOT_CONFIGURED;
  }
}
