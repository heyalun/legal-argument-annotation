package cn.edu.nju.legalargument.platform.kernel;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * 平台内核的内存态存储（契约测试与骨架阶段）。
 *
 * <p>正式实现接 PostgreSQL 时，本类接口（工作项、草稿、回执、审计、迁移记录）即持久化边界；
 * 语义以 contracts/platform/ 为准。线程安全容器 + 单进程内足够支撑契约测试与冒烟。
 */
@Component
public class PlatformStore {

  private final Map<String, Actor> actors = new ConcurrentHashMap<>();
  private final Map<String, WorkItem> works = new ConcurrentHashMap<>();
  private final Map<String, Task> tasks = new ConcurrentHashMap<>();
  private final Map<String, Draft> drafts = new ConcurrentHashMap<>();
  /** 命题工作区绑定（v1.11 / issue #12）：workId → 绑定（冻结前提与冻结快照）。 */
  private final Map<String, PropositionBinding> propositionBindings = new ConcurrentHashMap<>();

  private final Map<String, Release> releases = new ConcurrentHashMap<>();
  /** 教学班级与成员（设计表 6-3；班级对象授权基础）。 */
  private final Map<String, ClassGroup> classGroups = new ConcurrentHashMap<>();
  private final Map<String, ClassMember> classMembers = new ConcurrentHashMap<>();
  /** 班级成员授予历史（v1.27）：grantId → 独立授予记录，撤回仅改指定记录且历史保留。 */
  private final Map<String, TeachingGrant> grants = new ConcurrentHashMap<>();
  private final Map<String, Receipt> receipts = new ConcurrentHashMap<>();
  private final Map<String, ReopenRequest> reopenRequests = new ConcurrentHashMap<>();
  /** 导出作业（F8）：jobId → 作业与分卷内容；仅成功导出写入。 */
  private final Map<String, ExportJob> exportJobs = new ConcurrentHashMap<>();
  /** 定稿快照（T08）：finalId → 不可变快照（两轮版本与关系裁定链）；仅定稿成功写入。 */
  private final Map<String, FinalSnapshot> finalSnapshots = new ConcurrentHashMap<>();
  /** 正式比对报告（v1.19）：reportId → 不可变报告；仅报告保存成功写入，只追加不覆盖。 */
  private final Map<String, CompareReport> compareReports = new ConcurrentHashMap<>();
  /** 比对报告保存原子区锁：同键幂等判断与报告/审计/回执写入须在同一临界区内完成。 */
  private final Object compareReportLock = new Object();
  /** 裁定认定记录（v1.24）：workId|round|adjudicatorId → 当前认定记录（每次保存整份替换为不可变新记录）。 */
  private final Map<String, AdjudicationRecord> adjudicationRecords = new ConcurrentHashMap<>();
  /** 认定记录保存原子区锁：同键幂等判断与记录/审计/回执写入须在同一临界区内完成。 */
  private final Object adjudicationRecordLock = new Object();
  private final List<AuditEvent> auditEvents = new CopyOnWriteArrayList<>();
  private final List<TransitionRecord> transitions = new CopyOnWriteArrayList<>();
  /** 站内通知（v1.15 / FR-F16-05）：只追加。 */
  private final List<Notification> notifications = new CopyOnWriteArrayList<>();
  private final AtomicLong seq = new AtomicLong();

  public void reset() {
    actors.clear();
    works.clear();
    tasks.clear();
    drafts.clear();
    propositionBindings.clear();
    releases.clear();
    classGroups.clear();
    classMembers.clear();
    grants.clear();
    receipts.clear();
    reopenRequests.clear();
    exportJobs.clear();
    finalSnapshots.clear();
    compareReports.clear();
    adjudicationRecords.clear();
    auditEvents.clear();
    transitions.clear();
    notifications.clear();
    seq.set(0);
  }

  public void putActor(Actor actor) {
    actors.put(actor.id(), actor);
  }

  public Optional<Actor> findActor(String id) {
    return Optional.ofNullable(id == null ? null : actors.get(id));
  }

  /** 账号列表（v1.29）：按 userId 字典序升序返回全部主体/账号记录。 */
  public List<Actor> actors() {
    return actors.values().stream().sorted(Comparator.comparing(Actor::id)).toList();
  }

  public void putWork(WorkItem work) {
    works.put(work.id, work);
  }

  public WorkItem work(String id) {
    return id == null ? null : works.get(id);
  }

  public Map<String, WorkItem> works() {
    return works;
  }

  public void putTask(Task task) {
    tasks.put(task.id, task);
  }

  public Task task(String id) {
    return id == null ? null : tasks.get(id);
  }

  public Map<String, Task> tasks() {
    return tasks;
  }

  public void putDraft(Draft draft) {
    drafts.put(draft.id, draft);
  }

  public Draft draft(String id) {
    return id == null ? null : drafts.get(id);
  }

  public Map<String, Draft> drafts() {
    return drafts;
  }

  public void putPropositionBinding(PropositionBinding binding) {
    propositionBindings.put(binding.workId, binding);
  }

  public PropositionBinding propositionBinding(String workId) {
    return workId == null ? null : propositionBindings.get(workId);
  }

  public void putRelease(Release release) {
    releases.put(release.id(), release);
  }

  public Release release(String id) {
    return id == null ? null : releases.get(id);
  }

  public List<Release> listReleases() {
    return releases.values().stream().sorted(Comparator.comparing(Release::id)).toList();
  }

  public void putClassGroup(ClassGroup group) {
    classGroups.put(group.groupId(), group);
  }

  public ClassGroup classGroup(String groupId) {
    return groupId == null ? null : classGroups.get(groupId);
  }

  public List<ClassGroup> listClassGroups() {
    return classGroups.values().stream().sorted(Comparator.comparing(ClassGroup::groupId)).toList();
  }

  public void putClassMember(ClassMember member) {
    classMembers.put(classMemberKey(member.groupId(), member.userId()), member);
  }

  public ClassMember classMember(String groupId, String userId) {
    if (groupId == null || userId == null) {
      return null;
    }
    return classMembers.get(classMemberKey(groupId, userId));
  }

  public boolean isActiveClassMember(String groupId, String userId) {
    ClassMember member = classMember(groupId, userId);
    return (member != null && member.active()) || hasActiveGrant(groupId, userId);
  }

  private static String classMemberKey(String groupId, String userId) {
    return groupId + "|" + userId;
  }

  public void putGrant(TeachingGrant grant) {
    grants.put(grant.grantId(), grant);
  }

  public TeachingGrant grant(String grantId) {
    return grantId == null ? null : grants.get(grantId);
  }

  public List<TeachingGrant> activeGrants(String groupId, String userId) {
    if (groupId == null || userId == null) {
      return List.of();
    }
    return grants.values().stream()
        .filter(
            g ->
                g.active()
                    && Objects.equals(g.groupId(), groupId)
                    && Objects.equals(g.userId(), userId))
        .sorted(java.util.Comparator.comparing(TeachingGrant::grantId))
        .toList();
  }

  public boolean hasActiveGrant(String groupId, String userId) {
    if (groupId == null || userId == null) {
      return false;
    }
    return grants.values().stream()
        .anyMatch(
            g ->
                g.active()
                    && Objects.equals(g.groupId(), groupId)
                    && Objects.equals(g.userId(), userId));
  }

  public Receipt findReceipt(String principal, String action, String objectId, String key) {
    return receipts.get(Receipt.mapKey(principal, action, objectId, key));
  }

  public void putReceipt(Receipt receipt) {
    receipts.put(
        Receipt.mapKey(
            receipt.principal(), receipt.action(), receipt.objectId(), receipt.key()),
        receipt);
  }

  public int receiptCount() {
    return receipts.size();
  }

  public void putReopenRequest(ReopenRequest request) {
    reopenRequests.put(request.id, request);
  }

  public ReopenRequest reopenRequest(String id) {
    return id == null ? null : reopenRequests.get(id);
  }

  public int reopenRequestCount() {
    return reopenRequests.size();
  }

  public void putExportJob(ExportJob job) {
    exportJobs.put(job.jobId, job);
  }

  public List<ExportJob> personalExports(String actorId, String workId) {
    return exportJobs.values().stream()
        .filter(j -> actorId.equals(j.actorId) && workId.equals(j.workId))
        .sorted(Comparator.comparing((ExportJob j) -> java.time.Instant.parse(j.exportedAt))
            .thenComparing(j -> j.jobId).reversed())
        .toList();
  }

  public ExportJob exportJob(String jobId) {
    return jobId == null ? null : exportJobs.get(jobId);
  }

  public void putFinalSnapshot(FinalSnapshot snapshot) {
    finalSnapshots.put(snapshot.finalId, snapshot);
  }

  public FinalSnapshot finalSnapshot(String finalId) {
    return finalId == null ? null : finalSnapshots.get(finalId);
  }

  public Object compareReportLock() {
    return compareReportLock;
  }

  public void putCompareReport(CompareReport report) {
    if (compareReports.putIfAbsent(report.reportId, report) != null) {
      throw new IllegalStateException("比对报告不可覆盖：" + report.reportId);
    }
  }

  public CompareReport compareReport(String reportId) {
    return reportId == null ? null : compareReports.get(reportId);
  }

  /** 按写入顺序返回某工作项、某轮次的比对报告（只追加）。 */
  public List<CompareReport> compareReports(String workId, String round) {
    return compareReports.values().stream()
        .filter(r -> Objects.equals(r.workId, workId) && Objects.equals(r.round, round))
        .sorted(
            java.util.Comparator.comparingInt(
                r -> Integer.parseInt(r.reportId.substring(r.reportId.lastIndexOf('_') + 1))))
        .toList();
  }

  public Object adjudicationRecordLock() {
    return adjudicationRecordLock;
  }

  public void putAdjudicationRecord(AdjudicationRecord record) {
    adjudicationRecords.put(
        adjudicationRecordKey(record.workId, record.round, record.adjudicatorId), record);
  }

  public AdjudicationRecord adjudicationRecord(String workId, String round, String adjudicatorId) {
    if (workId == null || round == null || adjudicatorId == null) {
      return null;
    }
    return adjudicationRecords.get(adjudicationRecordKey(workId, round, adjudicatorId));
  }

  /** 按工作项与轮次列出已保存的认定记录（只用于汇总未决疑难等事实，不作为对裁定者公开的视图）。 */
  public List<AdjudicationRecord> adjudicationRecords(String workId, String round) {
    return adjudicationRecords.values().stream()
        .filter(
            r ->
                Objects.equals(r.workId, workId)
                    && Objects.equals(r.round, round))
        .sorted(java.util.Comparator.comparing(r -> r.adjudicatorId))
        .toList();
  }

  private static String adjudicationRecordKey(String workId, String round, String adjudicatorId) {
    return workId + "|" + round + "|" + adjudicatorId;
  }

  /**
   * FZ-08 未决事实（v1.25）：按 issueId 取当前工作项本轮各裁定者记录中更新时间最新的一条，
   * 最新仍为 OPEN 才视为未决。旧记录保留不删除；替代裁定者以同一 issueId 承接并显式 RESOLVED
   * 后以最新记录为准放行，撤权旧记录的 OPEN 不会因人员交接被忽略。
   */
  public boolean hasOpenAdjudicationIssue(String workId, String round) {
    Map<String, AdjudicationRecord.Issue> latestIssues = new LinkedHashMap<>();
    Map<String, AdjudicationRecord> latestRecords = new LinkedHashMap<>();
    for (AdjudicationRecord record : adjudicationRecords(workId, round)) {
      for (AdjudicationRecord.Issue issue : record.difficultIssues) {
        AdjudicationRecord.Issue prior = latestIssues.get(issue.issueId);
        if (prior == null
            || issueIsNewer(
                issue, record, prior, latestRecords.get(issue.issueId))) {
          latestIssues.put(issue.issueId, issue);
          latestRecords.put(issue.issueId, record);
        }
      }
    }
    for (AdjudicationRecord.Issue issue : latestIssues.values()) {
      if ("OPEN".equals(issue.status)) {
        return true;
      }
    }
    return false;
  }

  private static boolean issueIsNewer(
      AdjudicationRecord.Issue issue,
      AdjudicationRecord record,
      AdjudicationRecord.Issue priorIssue,
      AdjudicationRecord priorRecord) {
    int cmp = text(issue.updatedAt).compareTo(text(priorIssue.updatedAt));
    if (cmp != 0) {
      return cmp > 0;
    }
    cmp = text(record.savedAt).compareTo(text(priorRecord.savedAt));
    if (cmp != 0) {
      return cmp > 0;
    }
    cmp = Long.compare(record.revision, priorRecord.revision);
    if (cmp != 0) {
      return cmp > 0;
    }
    return record.id.compareTo(priorRecord.id) > 0;
  }

  private static String text(String value) {
    return value == null ? "" : value;
  }

  public void appendAudit(AuditEvent event) {
    auditEvents.add(event);
  }

  public List<AuditEvent> auditEvents() {
    return List.copyOf(auditEvents);
  }

  public void appendTransition(TransitionRecord record) {
    transitions.add(record);
  }

  public List<TransitionRecord> transitions() {
    return List.copyOf(transitions);
  }

  public void appendNotification(Notification notification) {
    notifications.add(notification);
  }

  /**
   * 临近截止提醒的原子去重写入（v1.16 / issue #26 / FR-F16-05）：仅对
   * {@code kind=DEADLINE_APPROACHING} 以固定键 {@code (recipientId, taskId, kind)} 做「检查 + 追加」，
   * 二者在同一互斥区内完成，并发本人查询也只写入 1 条且无部分写入；返回是否实际新增。
   *
   * <p>其他通知类型（TASK_ASSIGNED / STAGE_ADVANCED）仍按每次真实事件生成，不参与该固定键去重。
   * 正式接 PostgreSQL 时以唯一约束（recipient_id, task_id, kind）与同事务写入等价保证。
   */
  public synchronized boolean appendNotificationIfAbsent(Notification notification) {
    if (!PlatformKernel.NOTIFICATION_DEADLINE_APPROACHING.equals(notification.kind())) {
      notifications.add(notification);
      return true;
    }
    for (Notification existing : notifications) {
      if (PlatformKernel.NOTIFICATION_DEADLINE_APPROACHING.equals(existing.kind())
          && existing.recipientId().equals(notification.recipientId())
          && Objects.equals(existing.taskId(), notification.taskId())) {
        return false;
      }
    }
    notifications.add(notification);
    return true;
  }

  public List<Notification> notifications() {
    return List.copyOf(notifications);
  }

  public String nextId(String prefix) {
    return prefix + "_" + seq.incrementAndGet();
  }

  /** 运行态持久化导出（字段与内存容器一一对应，仅用于 PostgreSQL 恢复与审计后落库）。 */
  public State exportState() {
    return new State(
        new LinkedHashMap<>(actors),
        new LinkedHashMap<>(tasks),
        new LinkedHashMap<>(works),
        new LinkedHashMap<>(drafts),
        new LinkedHashMap<>(propositionBindings),
        new LinkedHashMap<>(releases),
        new LinkedHashMap<>(classGroups),
        new LinkedHashMap<>(classMembers),
        new LinkedHashMap<>(grants),
        new java.util.ArrayList<>(receipts.values()),
        new LinkedHashMap<>(reopenRequests),
        new LinkedHashMap<>(exportJobs),
        new LinkedHashMap<>(finalSnapshots),
        new LinkedHashMap<>(compareReports),
        adjudicationRecords.values().stream()
            .sorted(
                java.util.Comparator
                    .comparing((AdjudicationRecord r) -> r.workId)
                    .thenComparing(r -> r.round)
                    .thenComparing(r -> r.adjudicatorId))
            .toList(),
        List.copyOf(auditEvents),
        List.copyOf(transitions),
        List.copyOf(notifications),
        seq.get());
  }

  /** 从持久化状态整体恢复；仅供 db 层启动加载调用。 */
  public void restoreState(State state) {
    reset();
    if (state == null) {
      return;
    }
    if (state.actors() != null) {
      actors.putAll(state.actors());
    }
    if (state.tasks() != null) {
      tasks.putAll(state.tasks());
    }
    if (state.works() != null) {
      works.putAll(state.works());
    }
    if (state.drafts() != null) {
      drafts.putAll(state.drafts());
    }
    if (state.propositionBindings() != null) {
      propositionBindings.putAll(state.propositionBindings());
    }
    if (state.releases() != null) {
      releases.putAll(state.releases());
    }
    if (state.classGroups() != null) {
      classGroups.putAll(state.classGroups());
    }
    if (state.classMembers() != null) {
      classMembers.putAll(state.classMembers());
    }
    if (state.grants() != null) {
      grants.putAll(state.grants());
    }
    if (state.receipts() != null) {
      for (Receipt receipt : state.receipts()) {
        putReceipt(receipt);
      }
    }
    if (state.reopenRequests() != null) {
      reopenRequests.putAll(state.reopenRequests());
    }
    if (state.exportJobs() != null) {
      exportJobs.putAll(state.exportJobs());
    }
    if (state.finalSnapshots() != null) {
      finalSnapshots.putAll(state.finalSnapshots());
    }
    if (state.compareReports() != null) {
      compareReports.putAll(state.compareReports());
    }
    if (state.adjudicationRecords() != null) {
      for (AdjudicationRecord record : state.adjudicationRecords()) {
        putAdjudicationRecord(record);
      }
    }
    if (state.auditEvents() != null) {
      auditEvents.addAll(state.auditEvents());
    }
    if (state.transitions() != null) {
      transitions.addAll(state.transitions());
    }
    if (state.notifications() != null) {
      notifications.addAll(state.notifications());
    }
    seq.set(state.sequence());
  }

  /** 可持久化的全量运行态（JSON 编解码见 db.PlatformStateCodec）。 */
  public record State(
      Map<String, Actor> actors,
      Map<String, Task> tasks,
      Map<String, WorkItem> works,
      Map<String, Draft> drafts,
      Map<String, PropositionBinding> propositionBindings,
      Map<String, Release> releases,
      Map<String, ClassGroup> classGroups,
      Map<String, ClassMember> classMembers,
      Map<String, TeachingGrant> grants,
      List<Receipt> receipts,
      Map<String, ReopenRequest> reopenRequests,
      Map<String, ExportJob> exportJobs,
      Map<String, FinalSnapshot> finalSnapshots,
      Map<String, CompareReport> compareReports,
      List<AdjudicationRecord> adjudicationRecords,
      List<AuditEvent> auditEvents,
      List<TransitionRecord> transitions,
      List<Notification> notifications,
      long sequence) {}

  /** 无副作用校验用的状态签名：任何业务写入都会改变它。 */
  public Snapshot snapshot() {
    Map<String, String> workSig = new TreeMap<>();
    works.forEach(
        (id, w) -> {
          StringBuilder sb = new StringBuilder();
          sb.append(w.state)
              .append('|')
              .append(w.taskId)
              .append('|')
              .append(w.docId)
              .append('|')
              .append(w.revision)
              .append('|')
              .append(w.activePRev)
              .append('|')
              .append(w.rRev)
              .append('|')
              .append(w.finalId)
              .append('|')
              .append(w.unifiedCutVersion)
              .append('|')
              .append(w.submittedProposition)
              .append('/')
              .append(w.requiredProposition)
              .append('|')
              .append(w.submittedRelation)
              .append('/')
              .append(w.requiredRelation)
              .append('|')
              .append(new java.util.TreeSet<>(w.subFlags))
              .append('|')
              .append(w.archivedPRev)
              .append('|')
              .append(w.relationsPendingReview)
              .append('|')
              .append(w.relationStaffRequired)
              .append('|')
              .append(w.disputeReports)
              .append('|')
              .append(w.pRevSequence)
              .append('|')
              .append(w.pRevHistory)
              .append('|')
              .append(new java.util.TreeSet<>(w.propositionSubmitters))
              .append('/')
              .append(new java.util.TreeSet<>(w.relationSubmitters))
              .append('|')
              .append(w.propositionSubmissionDrafts)
              .append('/')
              .append(w.relationSubmissionDrafts)
              .append('/')
              .append(w.relationSubmissionHistory)
              .append('|')
              .append(assignmentsSig(w))
              .append('|')
              .append(new TreeMap<>(w.roundCoAssignmentAck))
              .append('|')
              .append(
                  w.personnelChanges.stream().map(PersonnelChange::signature).toList());
          workSig.put(id, sb.toString());
        });
    Map<String, String> draftSig = new TreeMap<>();
    drafts.forEach(
        (id, d) ->
            draftSig.put(
                id,
                d.revision
                    + "|"
                    + d.submitted
                    + "|"
                    + (d.submissionId == null ? "" : d.submissionId)
                    + "|"
                    + (d.content == null ? "" : d.content)
                    + "|"
                    + d.boundPRev
                    + "|"
                    + d.graphRevision
                    + "|"
                    + d.graphDirty
                    + "|"
                    + d.graphRefreshedRevision
                    + "|"
                    + d.graphReviewedRevision
                    + "|"
                    + d.graphReviewedBy
                    + "|"
                    + d.graphReviewedAt
                    + "|"
                    + d.relations.stream().map(StoredRelation::signature).toList()));
    Map<String, String> bindingSig = new TreeMap<>();
    propositionBindings.forEach((id, b) -> bindingSig.put(id, b.signature()));
    Map<String, String> reopenSig = new TreeMap<>();
    reopenRequests.forEach(
        (id, r) ->
            reopenSig.put(
                id,
                r.status
                    + "|"
                    + r.originalPRev
                    + "|"
                    + r.approvedBy
                    + "|"
                    + r.workItemRevisionAtRequest));
    Map<String, String> taskSig = new TreeMap<>();
    tasks.forEach(
        (id, t) ->
            taskSig.put(
                id,
                t.status
                    + "|"
                    + t.publishedAt
                    + "|"
                    + t.configLocked
                    + "|"
                    + t.createdBy
                    + "|"
                    + t.revision
                    + "|"
                    + t.name
                    + "|"
                    + t.guideRevisionId
                    + "|"
                    + t.documents
                    + "|"
                    + t.enabledLabelCodes
                    + "|"
                    + t.cancelRequiredSubclassAcknowledged
                    + "|"
                    + t.diffThreshold
                    + "|"
                    + t.cutToleranceChars
                    + "|"
                    + t.advanceMode
                    + "|"
                    + t.proposition
                    + "|"
                    + t.relation
                    + "|"
                    + t.workIds
                    + "|"
                    + t.archived
                    + "|"
                    + t.archivedAt
                    + "|"
                    + t.archivedBy
                    + "|"
                    + t.deadlineAt
                    + "|"
                    + t.discussions));
    List<String> notificationSig = new java.util.ArrayList<>();
    for (Notification n : notifications) {
      notificationSig.add(n.signature());
    }
    Map<String, String> finalSig = new TreeMap<>();
    finalSnapshots.forEach((id, s) -> finalSig.put(id, s.signature()));
    Map<String, String> reportSig = new TreeMap<>();
    compareReports.forEach((id, r) -> reportSig.put(id, r.signature()));
    Map<String, String> adjudicationRecordSig = new TreeMap<>();
    adjudicationRecords.forEach((id, r) -> adjudicationRecordSig.put(id, r.signature()));
    Map<String, String> classGroupSig = new TreeMap<>();
    classGroups.forEach(
        (id, g) -> classGroupSig.put(id, g.groupId() + "|" + g.name() + "|" + g.teacherId()));
    Map<String, String> classMemberSig = new TreeMap<>();
    classMembers.forEach(
        (id, m) ->
            classMemberSig.put(
                id,
                m.groupId()
                    + "|"
                    + m.userId()
                    + "|"
                    + m.active()
                    + "|"
                    + m.externallyInitialized()));
    Map<String, String> grantSig = new TreeMap<>();
    grants.forEach((id, g) -> grantSig.put(id, g.signature()));
    return new Snapshot(
        workSig,
        draftSig,
        reopenSig,
        taskSig,
        auditEvents.size(),
        transitions.size(),
        receipts.size(),
        bindingSig,
        notificationSig,
        finalSig,
        reportSig,
        adjudicationRecordSig,
        classGroupSig,
        classMemberSig,
        grantSig);
  }

  private static String assignmentsSig(WorkItem w) {
    StringBuilder sb = new StringBuilder();
    new TreeMap<>(w.assignments)
        .forEach(
            (role, ids) -> sb.append(role).append('=').append(new java.util.TreeSet<>(ids)).append(';'));
    return sb.toString();
  }

  /** 状态签名（不可变）。 */
  public record Snapshot(
      Map<String, String> works,
      Map<String, String> drafts,
      Map<String, String> reopenRequests,
      Map<String, String> tasks,
      int audits,
      int transitions,
      int receipts,
      Map<String, String> propositionBindings,
      List<String> notifications,
      Map<String, String> finalSnapshots,
      Map<String, String> compareReports,
      Map<String, String> adjudicationRecords,
      Map<String, String> classGroups,
      Map<String, String> classMembers,
      Map<String, String> grants) {}
}
