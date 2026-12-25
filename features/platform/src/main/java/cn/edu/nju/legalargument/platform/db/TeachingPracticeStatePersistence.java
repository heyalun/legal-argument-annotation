package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeState;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.sql.SQLException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 教学 F10/F11 运行态持久化：配置教学库时启动恢复练习门面快照，写请求成功后整体落库；
 * 未配置教学库时保持纯内存模式。
 */
@Component
public class TeachingPracticeStatePersistence {

  private final TeachingPracticeFacade practice;
  private final ObjectMapper mapper;
  private final TeachingPracticeStateRepository repository;

  @Autowired
  public TeachingPracticeStatePersistence(
      TeachingPracticeFacade practice, ObjectMapper baseMapper, PlatformDatabaseBootstrap bootstrap) {
    this(
        practice,
        mapper(baseMapper),
        bootstrap != null
                && bootstrap.connected()
                && IsolationGuard.TEACHING.equals(bootstrap.side())
            ? new TeachingPracticeStateRepository(bootstrap::openConnection)
            : null);
  }

  public TeachingPracticeStatePersistence(
      TeachingPracticeFacade practice, TeachingPracticeStateRepository repository) {
    this(practice, mapper(null), repository);
  }

  TeachingPracticeStatePersistence(
      TeachingPracticeFacade practice, ObjectMapper mapper, TeachingPracticeStateRepository repository) {
    this.practice = practice;
    this.mapper = mapper;
    this.repository = repository;
    if (repository != null) {
      restore();
    }
  }

  private static ObjectMapper mapper(ObjectMapper base) {
    return (base == null ? JsonMapper.builder().findAndAddModules().build() : base.copy())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  }

  public boolean active() {
    return repository != null;
  }

  /** 从教学库恢复练习运行态；无记录时保留当前内存状态。 */
  public synchronized boolean restore() {
    if (repository == null) {
      return false;
    }
    try {
      String json = repository.load();
      if (json == null || json.isBlank()) {
        return false;
      }
      PracticeState state = mapper.readValue(json, PracticeState.class);
      practice.restoreState(state);
      return true;
    } catch (SQLException e) {
      throw new IllegalStateException("教学练习运行态恢复失败：" + e.getMessage(), e);
    } catch (Exception e) {
      throw new IllegalStateException("教学练习运行态反序列化失败：" + e.getMessage(), e);
    }
  }

  /** 将当前教学练习运行态整体落库（写请求成功后调用）；取快照与写库须按同一顺序执行。 */
  public synchronized void persist() {
    if (repository == null) {
      return;
    }
    try {
      repository.save(mapper.writeValueAsString(practice.exportState()));
    } catch (SQLException e) {
      throw new IllegalStateException("教学练习运行态持久化失败：" + e.getMessage(), e);
    } catch (Exception e) {
      throw new IllegalStateException("教学练习运行态序列化失败：" + e.getMessage(), e);
    }
  }
}
