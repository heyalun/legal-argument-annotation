package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import java.sql.SQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * PlatformStore 的 PostgreSQL 运行态持久化门面：配置本侧数据库时启动恢复、写请求成功后落库；
 * 未配置时保持纯内存模式（NOT_CONFIGURED），不改变测试与本地默认行为。
 */
@Component
public class PlatformStatePersistence {

  private final PlatformStore store;
  private final PlatformStateCodec codec;
  private final PlatformStateRepository repository;

  @Autowired
  public PlatformStatePersistence(
      PlatformStore store, PlatformStateCodec codec, PlatformDatabaseBootstrap bootstrap) {
    this(
        store,
        codec,
        bootstrap.connected()
            ? new PlatformStateRepository(bootstrap.side(), bootstrap::openConnection)
            : null);
  }

  PlatformStatePersistence(
      PlatformStore store, PlatformStateCodec codec, PlatformStateRepository repository) {
    this.store = store;
    this.codec = codec;
    this.repository = repository;
    if (repository != null) {
      restore();
    }
  }

  public boolean active() {
    return repository != null;
  }

  /** 从本侧数据库恢复快照；无记录时保持当前内存状态。 */
  public boolean restore() {
    if (repository == null) {
      return false;
    }
    try {
      String json = repository.load();
      if (json == null || json.isBlank()) {
        return false;
      }
      store.restoreState(codec.decode(json));
      return true;
    } catch (SQLException e) {
      throw new IllegalStateException("平台运行态恢复失败：" + e.getMessage(), e);
    }
  }

  /** 将当前内存状态整体落库（写请求成功后调用）。 */
  public void persist() {
    if (repository == null) {
      return;
    }
    try {
      repository.save(codec.encode(store.exportState()));
    } catch (SQLException e) {
      throw new IllegalStateException("平台运行态持久化失败：" + e.getMessage(), e);
    }
  }
}
