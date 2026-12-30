package cn.edu.nju.legalargument.platform.teaching;

import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.db.PlatformDatabaseBootstrap;
import cn.edu.nju.legalargument.platform.db.TeachingLearningStateRepository;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.relationrender.LearningService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 教学 F9 学习中心平台装配：每次请求从认证主体与教学库当前状态构造 {@link LearningService.View}，
 * 仅暴露已发布教学快照与有效对象授予，本人进度按主体 + 幂等键去重并持久化到教学库。
 *
 * <p>练习标准的 {@code published=true} 不作为示例授予；未发布或未授予的示例一律不可见。
 */
@Service
public class PlatformLearningService {

  public static final String GUIDE_VERSION = "v1.2";
  public static final String DICTIONARY_VERSION = "v1.4";
  public static final String DEFAULT_G_REV = "gRev-v1.2";

  public record PublishedExample(
      LearningService.Example example, String publishedBy, String publishedAt) {}

  public record LearningObjectGrant(
      String grantId,
      String subject,
      String classId,
      LearningService.Version version,
      String grantedBy,
      String grantedAt,
      boolean active,
      String revokedBy,
      String revokedAt,
      String expiresAt,
      String reason,
      String revocationReason,
      long revision) {

    public String etag() {
      return "\"" + revision + "\"";
    }
  }

  public record SavedProgress(
      String subject, LearningService.Progress progress, String idempotencyKey, String savedAt) {}

  public record LearningState(
      List<PublishedExample> published,
      List<LearningObjectGrant> grants,
      List<SavedProgress> progress,
      long sequence) {}

  private final PlatformStore store;
  private final TeachingPracticeFacade practice;
  private final Clock clock;
  private final TeachingLearningStateRepository repository;
  private final ObjectMapper mapper;
  private final Object lock = new Object();

  private final List<PublishedExample> published = new ArrayList<>();
  private final List<LearningObjectGrant> grants = new ArrayList<>();
  private final List<SavedProgress> progress = new ArrayList<>();
  private long sequence;

  @Autowired
  public PlatformLearningService(
      PlatformStore store,
      TeachingPracticeFacade practice,
      PlatformDatabaseBootstrap bootstrap,
      ObjectMapper baseMapper) {
    this(
        store,
        practice,
        Clock.systemUTC(),
        mapper(baseMapper),
        bootstrap != null
                && bootstrap.connected()
                && IsolationGuard.TEACHING.equals(bootstrap.side())
            ? new TeachingLearningStateRepository(bootstrap::openConnection)
            : null);
  }

  public PlatformLearningService(
      PlatformStore store,
      TeachingPracticeFacade practice,
      Clock clock,
      TeachingLearningStateRepository repository) {
    this(store, practice, clock, mapper(null), repository);
  }

  PlatformLearningService(
      PlatformStore store,
      TeachingPracticeFacade practice,
      Clock clock,
      ObjectMapper mapper,
      TeachingLearningStateRepository repository) {
    this.store = Objects.requireNonNull(store);
    this.practice = Objects.requireNonNull(practice);
    this.clock = Objects.requireNonNull(clock);
    this.mapper = mapper;
    this.repository = repository;
    if (repository != null) {
      restore();
    }
  }

  private static ObjectMapper mapper(ObjectMapper base) {
    ObjectMapper result =
        base == null ? JsonMapper.builder().findAndAddModules().build() : base.copy();
    return result.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
  }

  /** 仅测试用：清空内存态（不影响教学库快照）。 */
  public synchronized void reset() {
    published.clear();
    grants.clear();
    progress.clear();
    sequence = 0;
  }

  private void restore() {
    try {
      String json = repository.load();
      if (json == null || json.isBlank()) {
        return;
      }
      LearningState state = mapper.readValue(json, LearningState.class);
      published.clear();
      grants.clear();
      progress.clear();
      if (state.published() != null) {
        published.addAll(state.published());
      }
      if (state.grants() != null) {
        grants.addAll(state.grants());
      }
      if (state.progress() != null) {
        progress.addAll(state.progress());
      }
      sequence = state.sequence();
    } catch (SQLException e) {
      throw new IllegalStateException("教学学习中心运行态恢复失败：" + e.getMessage(), e);
    } catch (Exception e) {
      throw new IllegalStateException("教学学习中心运行态反序列化失败：" + e.getMessage(), e);
    }
  }

  private void persist() {
    if (repository == null) {
      return;
    }
    try {
      LearningState state =
          new LearningState(
              List.copyOf(published), List.copyOf(grants), List.copyOf(progress), sequence);
      repository.save(mapper.writeValueAsString(state));
    } catch (SQLException e) {
      throw new IllegalStateException("教学学习中心运行态持久化失败：" + e.getMessage(), e);
    } catch (Exception e) {
      throw new IllegalStateException("教学学习中心运行态序列化失败：" + e.getMessage(), e);
    }
  }

  /** 发布或切换当前教学示例快照；同一 exampleId 只保留当前版本。 */
  public PublishedExample publishExample(
      LearningService.Example example, String publishedBy) {
    Objects.requireNonNull(example, "example");
    if (publishedBy == null || publishedBy.isBlank()) {
      throw new IllegalArgumentException("publishedBy 不能为空");
    }
    synchronized (lock) {
      String now = clock.instant().toString();
      published.removeIf(p -> p.example().version().exampleId().equals(example.version().exampleId()));
      PublishedExample record = new PublishedExample(example, publishedBy.trim(), now);
      published.add(record);
      persist();
      return record;
    }
  }

  /** 新增独立对象授予；显式个人授予 classId 为空，班级授予须绑定有效班级与主体。 */
  public LearningObjectGrant grantObject(
      String subject,
      String classId,
      LearningService.Version version,
      String grantedBy,
      String expiresAt,
      String reason) {
    if (subject == null || subject.isBlank() || version == null) {
      throw new IllegalArgumentException("对象授予缺少主体或版本");
    }
    if (grantedBy == null || grantedBy.isBlank()) {
      throw new IllegalArgumentException("对象授予缺少授予人");
    }
    if (expiresAt != null && !expiresAt.isBlank()) {
      Instant.parse(expiresAt);
    } else {
      expiresAt = null;
    }
    synchronized (lock) {
      String now = clock.instant().toString();
      sequence += 1;
      LearningObjectGrant grant =
          new LearningObjectGrant(
              "lgr_" + sequence,
              subject.trim(),
              classId == null || classId.isBlank() ? null : classId.trim(),
              version,
              grantedBy.trim(),
              now,
              true,
              null,
              null,
              expiresAt,
              reason,
              null,
              1);
      grants.add(grant);
      persist();
      return grant;
    }
  }

  /** 撤回指定对象授予（仅改该条，历史保留）。 */
  public LearningObjectGrant revokeObject(String grantId, String revokedBy, String reason) {
    synchronized (lock) {
      LearningObjectGrant existing =
          grants.stream()
              .filter(g -> g.grantId().equals(grantId))
              .findFirst()
              .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
      if (!existing.active()) {
        throw new ApiException("NOT_VISIBLE");
      }
      LearningObjectGrant revoked =
          new LearningObjectGrant(
              existing.grantId(),
              existing.subject(),
              existing.classId(),
              existing.version(),
              existing.grantedBy(),
              existing.grantedAt(),
              false,
              revokedBy,
              clock.instant().toString(),
              existing.expiresAt(),
              existing.reason(),
              reason,
              existing.revision() + 1);
      int index = grants.indexOf(existing);
      grants.set(index, revoked);
      persist();
      return revoked;
    }
  }

  // ==================== F9 七条路由 ====================

  public LearningService.Entries entries(Actor actor, String gRev) {
    return call(actor, gRev, service -> service.entries(gRev));
  }

  public List<LearningService.Summary> examples(Actor actor, String gRev, String typeCode) {
    return call(actor, gRev, service -> service.examples(gRev, typeCode));
  }

  public List<LearningService.Summary> search(Actor actor, String gRev, String q) {
    String query = q == null ? "" : q;
    return call(actor, gRev, service -> service.search(gRev, query));
  }

  public LearningService.Example detail(Actor actor, String gRev, String exampleId) {
    return call(actor, gRev, service -> service.detail(gRev, exampleId));
  }

  public LearningService.Occurrences occurrences(
      Actor actor, String gRev, String exampleId, String typeCode) {
    return call(actor, gRev, service -> service.occurrences(gRev, exampleId, typeCode));
  }

  public List<LearningService.Progress> progress(Actor actor, String gRev) {
    return call(actor, gRev, service -> service.progress(gRev));
  }

  public void saveProgress(Actor actor, LearningService.Progress progress, String idempotencyKey) {
    try {
      new LearningService(teaching(actor, progress.gRev()))
          .save(progress, idempotencyKey);
    } catch (LearningService.Denied denied) {
      throw new ApiException(denied.getMessage());
    }
  }

  private <T> T call(
      Actor actor, String gRev, Function<LearningService, T> operation) {
    try {
      return operation.apply(new LearningService(teaching(actor, gRev)));
    } catch (LearningService.Denied denied) {
      throw new ApiException(denied.getMessage());
    }
  }

  private LearningService.Teaching teaching(Actor actor, String requestedRev) {
    return new LearningService.Teaching() {
      @Override
      public <T> T transaction(Function<LearningService.View, T> request) {
        synchronized (lock) {
          ViewImpl view = new ViewImpl(actor, requestedRev);
          T result = request.apply(view);
          if (view.changed) {
            persist();
          }
          return result;
        }
      }
    };
  }

  private final class ViewImpl implements LearningService.View {
    private final Actor actor;
    private final Set<String> activeClasses;
    private final List<LearningService.Grant> effectiveGrants;
    private final LearningService.Guide binding;
    private final Instant now;
    private boolean changed;

    private ViewImpl(Actor actor, String requestedRev) {
      this.actor = actor;
      this.now = clock.instant();
      this.activeClasses = activeClassSet(actor);
      this.effectiveGrants = effectiveGrantsFor(actor, activeClasses, now);
      boolean teachingRole =
          actor.hasRole(PlatformKernel.TEACHER_ROLE) || actor.hasRole(PlatformKernel.STUDENT_ROLE);
      if (!teachingRole) {
        this.binding = null;
      } else {
        boolean progressAllowed = !activeClasses.isEmpty() || !effectiveGrants.isEmpty();
        this.binding =
            new LearningService.Guide(
                bindingGRev(activeClasses, requestedRev),
                GUIDE_VERSION,
                DICTIONARY_VERSION,
                true,
                progressAllowed);
      }
    }

    @Override
    public String principal() {
      return actor.id();
    }

    @Override
    public LearningService.Guide binding() {
      return binding;
    }

    @Override
    public List<LearningService.Grant> effectiveGrants() {
      return List.copyOf(effectiveGrants);
    }

    @Override
    public Set<String> activeClasses() {
      return Set.copyOf(activeClasses);
    }

    @Override
    public List<LearningService.Example> published() {
      return published.stream().map(PublishedExample::example).toList();
    }

    @Override
    public List<LearningService.Progress> ownProgress() {
      return progress.stream()
          .filter(p -> p.subject().equals(actor.id()))
          .sorted(Comparator.comparing(SavedProgress::savedAt))
          .map(SavedProgress::progress)
          .toList();
    }

    @Override
    public void saveOwn(LearningService.Progress progress, String idempotencyKey) {
      boolean duplicate =
          PlatformLearningService.this.progress.stream()
              .anyMatch(
                  p ->
                      p.subject().equals(actor.id())
                          && Objects.equals(p.idempotencyKey(), idempotencyKey));
      if (duplicate) {
        return;
      }
      if (progress.version() != null) {
        Set<String> currentClasses = activeClassSet(actor);
        List<LearningService.Grant> currentGrants =
            effectiveGrantsFor(actor, currentClasses, clock.instant());
        boolean publishedVersion =
            published.stream().anyMatch(p -> p.example().version().equals(progress.version()));
        if (!publishedVersion
            || currentGrants.stream().noneMatch(g -> g.version().equals(progress.version()))) {
          throw new ApiException("NOT_VISIBLE");
        }
      }
      PlatformLearningService.this.progress.removeIf(
          p ->
              p.subject().equals(actor.id())
                  && Objects.equals(p.progress().gRev(), progress.gRev())
                  && Objects.equals(p.progress().entryKey(), progress.entryKey()));
      PlatformLearningService.this.progress.add(
          new SavedProgress(
              actor.id(), progress, idempotencyKey, clock.instant().toString()));
      changed = true;
    }
  }

  private Set<String> activeClassSet(Actor actor) {
    Set<String> result = new LinkedHashSet<>();
    for (ClassGroup group : store.listClassGroups()) {
      boolean isTeacher =
          actor.hasRole(PlatformKernel.TEACHER_ROLE)
              && Objects.equals(group.teacherId(), actor.id());
      boolean isStudent =
          actor.hasRole(PlatformKernel.STUDENT_ROLE)
              && Objects.equals(actor.classId(), group.groupId())
              && store.isActiveClassMember(group.groupId(), actor.id());
      if (isTeacher || isStudent) {
        result.add(group.groupId());
      }
    }
    return result;
  }

  private List<LearningService.Grant> effectiveGrantsFor(
      Actor actor, Set<String> activeClasses, Instant now) {
    List<LearningService.Grant> result = new ArrayList<>();
    for (LearningObjectGrant grant : grants) {
      if (!grant.active()
          || grant.revokedAt() != null
          || !grant.subject().equals(actor.id())
          || (grant.classId() != null && !activeClasses.contains(grant.classId()))
          || expired(grant, now)) {
        continue;
      }
      result.add(new LearningService.Grant(grant.subject(), grant.classId(), grant.version()));
    }
    return result;
  }

  private static boolean expired(LearningObjectGrant grant, Instant now) {
    if (grant.expiresAt() == null || grant.expiresAt().isBlank()) {
      return false;
    }
    try {
      return !Instant.parse(grant.expiresAt()).isAfter(now);
    } catch (DateTimeParseException e) {
      return true;
    }
  }

  private String bindingGRev(Set<String> activeClasses, String requestedRev) {
    Set<String> known = knownGuideRevs(activeClasses);
    if (requestedRev != null && !requestedRev.isBlank() && known.contains(requestedRev)) {
      return requestedRev;
    }
    if (known.isEmpty() || known.contains(DEFAULT_G_REV)) {
      return DEFAULT_G_REV;
    }
    return known.iterator().next();
  }

  private Set<String> knownGuideRevs(Set<String> activeClasses) {
    Set<String> result = new TreeSet<>();
    for (String classId : activeClasses) {
      for (StandardSetRecord set : practice.listStandardSetsByClass(classId)) {
        if (set.gRev() != null && !set.gRev().isBlank()) {
          result.add(set.gRev());
        }
      }
      for (PracticeReleaseRecord release : practice.listReleasesByClass(classId)) {
        if (release.gRev() != null && !release.gRev().isBlank()) {
          result.add(release.gRev());
        }
      }
    }
    return result;
  }

  /** 读取已发布示例快照与授予（供平台内部装配与测试断言）。 */
  public List<PublishedExample> publishedExamples() {
    synchronized (lock) {
      return List.copyOf(published);
    }
  }

  public List<LearningObjectGrant> objectGrants() {
    synchronized (lock) {
      return List.copyOf(grants);
    }
  }

  public Optional<LearningObjectGrant> objectGrant(String grantId) {
    synchronized (lock) {
      return grants.stream().filter(g -> g.grantId().equals(grantId)).findFirst();
    }
  }

  /** 单机教学演示的学习进度快照。 */
  public LearningState localState() {
    synchronized(lock) { return new LearningState(List.copyOf(published),List.copyOf(grants),List.copyOf(progress),sequence); }
  }
  public void loadLocal(LearningState s) {
    synchronized(lock) {
      published.clear(); published.addAll(s.published());
      grants.clear(); grants.addAll(s.grants());
      progress.clear(); progress.addAll(s.progress());
      sequence=s.sequence();
    }
  }

}
