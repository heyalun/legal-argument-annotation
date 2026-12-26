package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.CutRevisionEditor;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 平台内核：按 contracts/platform/gates.json 的 7 步判定顺序执行公共约束。
 *
 * <ol>
 *   <li>AUTHENTICATION：未认证 → 401 UNAUTHENTICATED
 *   <li>VISIBILITY：目标不可见（含回执读取资格）→ 404 NOT_VISIBLE，不泄露存在性
 *   <li>IDEMPOTENCY：缺键 400；同键同摘要重放原回执；同键异摘要 409 KEY_REUSED
 *   <li>WRITE_SCOPE：角色权限矩阵 ∩ 任务/轮次分配 → 403 SCOPE_DENIED
 *   <li>STATE_GATE：状态门禁 / 只读锁 / 跳步 → 409 STAGE_CLOSED
 *   <li>VERSION：缺 If-Match 428；过期 412 REV_CONFLICT；基准变化 409 BASE_CHANGED
 *   <li>PAYLOAD：字段/结构非法 → 422 INVALID_OPERAND
 * </ol>
 *
 * <p>认证方式自 v1.32 起为登录会话令牌（{@code Authorization: Bearer <token>}）：会话过滤器校验令牌后
 * 写入已验证主体请求属性，{@link #authenticate(String)} 据此放行；本地联调与既有契约测试可通过
 * {@code la.auth.allow-legacy-actor-header=true} 临时恢复 {@code X-Actor-Id} 骨架占位（默认关闭）。
 * 判定顺序不变。
 */
@Service
public class PlatformKernel {

  private static final Set<String> EARLY_STATES =
      Set.of("PENDING_CUT", "CUT_VERIFYING", "CUT_ALIGNING");
  private static final Set<String> FROZEN_PROPOSITION_STATES =
      Set.of("PENDING_RELATION_ANNOTATION", "PENDING_RELATION_ADJUDICATION", "FINALIZED");
  private static final MediaType JSON_UTF8 = MediaType.parseMediaType("application/json; charset=UTF-8");

  public static final String PROPOSITION_ANNOTATOR_ROLE = "PROPOSITION_ANNOTATOR";
  public static final String PROPOSITION_ADJUDICATOR_ROLE = "PROPOSITION_ADJUDICATOR";
  public static final String RELATION_ANNOTATOR_ROLE = "RELATION_ANNOTATOR";
  public static final String RELATION_ADJUDICATOR_ROLE = "RELATION_ADJUDICATOR";
  public static final String TEACHER_ROLE = "TEACHER";
  public static final String STUDENT_ROLE = "STUDENT";

  /** 站内通知类型（v1.15 / FR-F16-05）。 */
  public static final String NOTIFICATION_TASK_ASSIGNED = "TASK_ASSIGNED";
  public static final String NOTIFICATION_STAGE_ADVANCED = "STAGE_ADVANCED";
  public static final String NOTIFICATION_DEADLINE_APPROACHING = "DEADLINE_APPROACHING";
  public static final Set<String> NOTIFICATION_KINDS =
      Set.of(
          NOTIFICATION_TASK_ASSIGNED,
          NOTIFICATION_STAGE_ADVANCED,
          NOTIFICATION_DEADLINE_APPROACHING);

  /** 系统权限：审计日志读取与导出（v1.16 / issue #24 第 2 项 / R-ROLE-05、R-ROLE-07，单列不入七类业务角色）。 */
  public static final String AUDIT_READ = "AUDIT_READ";

  /** 系统权限：全场备份与恢复（v1.28 / FR-F16-08、UC31 / R-ROLE-05、R-ROLE-08，单列不入七类业务角色）。 */
  public static final String BACKUP_RESTORE = "BACKUP_RESTORE";

  /** 系统权限：账号创建与维护（v1.29 / FR-F14-09、设计 §8.4.1 / R-ROLE-05、R-ROLE-09，单列不入七类业务角色）。 */
  public static final String ACCOUNT_MANAGE = "ACCOUNT_MANAGE";

  /** 临近截止提醒窗口（小时）：[deadlineAt-24h, deadlineAt)。 */
  public static final long DEADLINE_REMIND_HOURS = 24;

  private final PlatformStore store;
  private final ContractCatalog catalog;
  private final ObjectMapper mapper;
  private final boolean allowLegacyActorHeader;

  public PlatformKernel(
      PlatformStore store,
      ContractCatalog catalog,
      ObjectMapper mapper,
      @Value("${la.auth.allow-legacy-actor-header:false}") boolean allowLegacyActorHeader) {
    this.store = store;
    this.catalog = catalog;
    this.mapper = mapper;
    this.allowLegacyActorHeader = allowLegacyActorHeader;
  }

  // ---------- 步骤 1：认证 ----------

  public Actor authenticate(String actorHeader) {
    if (actorHeader == null || actorHeader.isBlank()) {
      throw new ApiException("UNAUTHENTICATED");
    }
    String actorId = actorHeader.trim();
    if (!allowLegacyActorHeader && !actorId.equals(verifiedSessionActorId())) {
      throw new ApiException("UNAUTHENTICATED");
    }
    return store
        .findActor(actorId)
        .filter(Actor::enabled)
        .orElseThrow(() -> new ApiException("UNAUTHENTICATED"));
  }

  private static String verifiedSessionActorId() {
    RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
    if (attributes instanceof ServletRequestAttributes servletAttributes) {
      Object value =
          servletAttributes.getRequest().getAttribute(AuthSessionStore.REQUEST_ATTRIBUTE);
      if (value instanceof String actorId && !actorId.isBlank()) {
        return actorId;
      }
    }
    return null;
  }

  // ---------- 步骤 2：可见性 ----------

  /** 工作项不可见或不存在统一 404 NOT_VISIBLE（FR-F14-05，不区分不存在与无权）。 */
  public WorkItem visibleWork(Actor actor, String workId) {
    WorkItem work = store.work(workId);
    if (work == null || !effectivelyVisibleTo(actor, work)) {
      throw new ApiException("NOT_VISIBLE");
    }
    return work;
  }

  /**
   * 有效可见性（v1.13 / issue #15 意见 2）：被分配到本工作项某一角色，且当前仍持有该角色
   * （已分配 ∩ 已注册主体且持对应角色）。角色被撤销后不再可见，与 {@link #effectiveAssigned} 同口径；
   * 只读判断，不写任何分配集合。
   */
  public boolean effectivelyVisibleTo(Actor actor, WorkItem work) {
    if (actor == null || work == null) {
      return false;
    }
    for (String role : actor.roles()) {
      if (work.hasAssignment(role, actor.id())) {
        return true;
      }
    }
    return false;
  }

  /**
   * 任务不可见或不存在统一 404 NOT_VISIBLE。
   *
   * <p>v1.10（按丙 2026-12-20 复核意见 1）：DRAFT 任务按草稿配置（创建者与配置人员）可见；
   * 已发布（PUBLISHED）任务保留发布时配置快照，但可见性改由「创建者 + 当前各工作项有效分配」派生：
   * 被移出人员立即失去任务可见性，新分配人员可见；多案任务中仍持有任一案分配者可见（明细仅返回其可见工作项）。
   * v1.13（issue #15 意见 2）：PUBLISHED 可见性按当前有效分配（角色仍持有）；DRAFT 配置人员同样须持对应角色。
   */
  public Task visibleTask(Actor actor, String taskId) {
    Task task = store.task(taskId);
    if (task == null || !taskVisibleTo(actor, task)) {
      throw new ApiException("NOT_VISIBLE");
    }
    return task;
  }

  /** 教学练习发布不可见或不存在统一 404 NOT_VISIBLE（FR-F14-04/05、V-01/V-02）。 */
  public Release visibleTeachingRelease(Actor actor, String releaseId) {
    Release release = store.release(releaseId);
    if (release == null || !teachingReleaseVisibleTo(actor, release)) {
      throw new ApiException("NOT_VISIBLE");
    }
    return release;
  }

  /**
   * 教学练习对象级授权（P-02/V-01/V-05）：教师仅可见本人任课班级的练习，学生仅可见本人当前有效所在班级的练习；
   * 角色只是能力上限，非教学角色不因已认证自动放行，兼任按各自身份对应的对象关系分别判定。
   */
  public boolean teachingReleaseVisibleTo(Actor actor, Release release) {
    if (actor == null || release == null) {
      return false;
    }
    ClassGroup group = store.classGroup(release.classId());
    if (group == null) {
      return false;
    }
    if (actor.hasRole(TEACHER_ROLE) && Objects.equals(group.teacherId(), actor.id())) {
      return true;
    }
    return actor.hasRole(STUDENT_ROLE)
        && Objects.equals(actor.classId(), release.classId())
        && store.isActiveClassMember(release.classId(), actor.id());
  }

  /** 教学域教师角色上限：无当前 TEACHER 角色 403 SCOPE_DENIED（兼任不扩权，R-ROLE-02/03）。 */
  public void requireTeacherRole(Actor actor, String operation, String objectId) {
    if (actor != null && actor.hasRole(TEACHER_ROLE)) {
      return;
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "operation",
                objectId,
                "当前角色不具备教学班级授予/撤回权限（须当前 TEACHER 角色）",
                operation)));
  }

  /**
   * 班级成员授予的委派依据（v1.27 / UC04）：仅目标班级任课教师可授予；未知班级与异班统一 403 SCOPE_DENIED，
   * 不泄露班级存在性，仅持业务角色或兼任其他角色不自动取得授予权。
   */
  public ClassGroup requireTaughtClass(Actor actor, String groupId, String operation) {
    requireTeacherRole(actor, operation, groupId);
    ClassGroup group = store.classGroup(groupId);
    if (group == null || !Objects.equals(group.teacherId(), actor.id())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "groupId",
                  groupId,
                  "仅目标班级任课教师具备该班级成员授予的委派依据",
                  operation)));
    }
    return group;
  }

  public boolean taskVisibleTo(Actor actor, Task task) {
    if (task == null || actor == null) {
      return false;
    }
    if (actor.id().equals(task.createdBy)) {
      return true;
    }
    if ("DRAFT".equals(task.status)) {
      return taskConfigVisibleTo(actor, task);
    }
    for (String workId : task.workIds) {
      WorkItem work = store.work(workId);
      if (work != null && effectivelyVisibleTo(actor, work)) {
        return true;
      }
    }
    return false;
  }

  /** DRAFT 任务配置可见性：配置中列出的标注员/裁定者且当前仍持有对应角色（v1.13）。 */
  private static boolean taskConfigVisibleTo(Actor actor, Task task) {
    if (actor == null || task == null) {
      return false;
    }
    return (task.proposition.annotatorIds().contains(actor.id())
            && actor.hasRole(PROPOSITION_ANNOTATOR_ROLE))
        || (actor.id().equals(task.proposition.adjudicatorId())
            && actor.hasRole(PROPOSITION_ADJUDICATOR_ROLE))
        || (task.relation.annotatorIds().contains(actor.id())
            && actor.hasRole(RELATION_ANNOTATOR_ROLE))
        || (actor.id().equals(task.relation.adjudicatorId())
            && actor.hasRole(RELATION_ADJUDICATOR_ROLE));
  }

  /** 仅校验角色权限矩阵（尚未绑定对象的操作，如新建任务 CREATE_TASK）。 */
  public void requireRoleScope(Actor actor, String operation) {
    for (String role : actor.roles()) {
      if (catalog.roleAllowed(role, operation)) {
        return;
      }
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "operation", null, "当前角色不具备该操作权限（角色矩阵未允许）", operation)));
  }

  /**
   * 本任务配置者校验（v1.8 / UC03 前置条件、R-TASK-11）：操作者须在角色矩阵中具备该操作权限，
   * 且为本任务创建者（创建成功仅自动取得本任务配置权，其他被分配角色不扩权，R-ROLE-02）。
   */
  public void requireTaskConfigureScope(Actor actor, Task task, String operation) {
    boolean roleAllowed = false;
    for (String role : actor.roles()) {
      if (catalog.roleAllowed(role, operation)) {
        roleAllowed = true;
        break;
      }
    }
    if (!roleAllowed) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "operation", task.id, "当前角色不具备该操作权限（角色矩阵未允许）", operation)));
    }
    if (!actor.id().equals(task.createdBy)) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "taskId",
                  task.id,
                  "仅本任务配置者（任务创建者本人）可执行该操作",
                  operation)));
    }
  }

  /**
   * 个人草稿可见性：仅草稿所有者本人可见（同轮标注员互不可见彼此结果，FR-F4-10）；
   * 他人草稿与不存在同为 404 NOT_VISIBLE，不泄露存在性（gates.json 步骤 2）。
   */
  public Draft visibleDraft(Actor actor, WorkItem work, String draftId) {
    Draft draft = store.draft(draftId);
    if (draft == null || !draft.workId.equals(work.id) || !draft.ownerId.equals(actor.id())) {
      throw new ApiException("NOT_VISIBLE");
    }
    return draft;
  }

  // ---------- 有效人员与应提交人数（v1.9：每次推进按事务中当前有效分配计算，设计 §3.1.1、BR04） ----------

  public static String annotatorRole(boolean propositionRound) {
    return propositionRound ? PROPOSITION_ANNOTATOR_ROLE : RELATION_ANNOTATOR_ROLE;
  }

  public static String adjudicatorRole(boolean propositionRound) {
    return propositionRound ? PROPOSITION_ADJUDICATOR_ROLE : RELATION_ADJUDICATOR_ROLE;
  }

  public Actor actorOrNull(String userId) {
    return userId == null ? null : store.findActor(userId).orElse(null);
  }

  /** 有效分配 = 已分配到该角色 ∩ 已注册主体且持有该角色（丙 2026-12-20 复核意见 2）。 */
  public java.util.Set<String> effectiveAssigned(WorkItem work, String role) {
    java.util.Set<String> out = new java.util.LinkedHashSet<>();
    // 只读查询：不得用 assigned(role)（会 computeIfAbsent 写入空集合，破坏被拒请求零副作用）
    java.util.Set<String> raw = work.assignments.get(role);
    if (raw == null) {
      return out;
    }
    for (String id : raw) {
      Actor a = actorOrNull(id);
      if (a != null && a.hasRole(role)) {
        out.add(id);
      }
    }
    return out;
  }

  public int effectiveRequired(WorkItem work, boolean propositionRound) {
    return effectiveAssigned(work, annotatorRole(propositionRound)).size();
  }

  public int effectiveSubmitted(WorkItem work, boolean propositionRound) {
    java.util.Set<String> ann = effectiveAssigned(work, annotatorRole(propositionRound));
    java.util.Set<String> subs =
        propositionRound ? work.propositionSubmitters : work.relationSubmitters;
    int count = 0;
    for (String id : subs) {
      if (ann.contains(id)) {
        count++;
      }
    }
    return count;
  }

  /** 成功提交/冻结/人员变更后重算缓存的应提交与已提交人数（只在提交成功路径调用）。 */
  public void recalcStaffCounts(WorkItem work) {
    work.requiredProposition = effectiveRequired(work, true);
    work.submittedProposition = effectiveSubmitted(work, true);
    work.requiredRelation = effectiveRequired(work, false);
    work.submittedRelation = effectiveSubmitted(work, false);
  }

  /**
   * 轮次有效人员齐备条件：有效标注员 ≥ 2 且有效裁定者恰为 1（每轮单裁定者，设计表 6-2 RoleAssignment）。
   * 只读校验，不修改工作项（被拒请求必须零副作用）。
   */
  public List<String> roundStaffProblems(WorkItem work, boolean propositionRound) {
    String roundZh = propositionRound ? "命题轮" : "关系轮";
    List<String> problems = new java.util.ArrayList<>();
    int ann = effectiveAssigned(work, annotatorRole(propositionRound)).size();
    int adj = effectiveAssigned(work, adjudicatorRole(propositionRound)).size();
    if (ann < 2) {
      problems.add(roundZh + "有效标注员不少于 2 人（当前 " + ann + " 人）");
    }
    if (adj != 1) {
      problems.add(roundZh + "有效裁定者恰为 1 人（当前 " + adj + " 人）");
    }
    return problems;
  }

  /** 关系轮是否已开始（已冻结进入关系轮；T09 解冻后回到待命题裁定、activePRev 清空则视为未开始）。 */
  public boolean relationRoundStarted(WorkItem work) {
    return work.activePRev != null
        || "PENDING_RELATION_ANNOTATION".equals(work.state)
        || "PENDING_RELATION_ADJUDICATION".equals(work.state)
        || "FINALIZED".equals(work.state);
  }

  public boolean propositionRoundStarted(WorkItem work) {
    return !isEarlyState(work.state);
  }

  /** 校验单个人员是否为有效人员（已注册且持有对应角色）；无效时返回详情与消息。 */
  public List<ErrorResponse.Detail> invalidStaffUser(
      String userId, String role, String field, List<String> messages) {
    Actor a = actorOrNull(userId);
    if (a == null) {
      String m = "人员 " + userId + " 未注册，不是有效人员（须为已注册主体且持有 " + role + " 角色）";
      messages.add(m);
      return List.of(new ErrorResponse.Detail(field, userId, m, role));
    }
    if (!a.hasRole(role)) {
      String m = "人员 " + userId + " 不具备 " + role + " 角色，不是有效人员";
      messages.add(m);
      return List.of(new ErrorResponse.Detail(field, userId, m, role));
    }
    return List.of();
  }

  /** 任务配置（草稿/发布）人员有效性：所有出现的标注员/裁定者须为已注册主体且持对应角色（v1.9）。 */
  public List<String> taskStaffProblems(Task task) {
    List<String> problems = new java.util.ArrayList<>();
    collectRoundStaffProblems(
        task.proposition, true, "rounds.proposition", problems, null, null);
    collectRoundStaffProblems(
        task.relation, false, "rounds.relation", problems, null, null);
    return problems;
  }

  /** 创建/更新任务草稿时的人员有效性校验；无效人员一次全部列出（422 VALIDATION_FAILED）。 */
  public void requireValidTaskStaff(TaskConfigCodec.Config config) {
    List<String> messages = new ArrayList<>();
    List<ErrorResponse.Detail> details = new ArrayList<>();
    collectRoundStaffProblems(
        config.proposition(), true, "rounds.proposition", messages, details, null);
    collectRoundStaffProblems(
        config.relation(), false, "rounds.relation", messages, details, null);
    if (!details.isEmpty()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          details,
          "任务配置人员含无效人员（须为已注册主体且持有对应角色）：" + String.join("；", messages));
    }
  }

  private void collectRoundStaffProblems(
      TaskConfigCodec.Round round,
      boolean propositionRound,
      String prefix,
      List<String> messages,
      List<ErrorResponse.Detail> details,
      String unused) {
    if (round == null) {
      return;
    }
    String annRole = annotatorRole(propositionRound);
    String adjRole = adjudicatorRole(propositionRound);
    List<String> annIds = Task.distinct(round.annotatorIds());
    for (String id : annIds) {
      // annotatorId 字段路径
      List<ErrorResponse.Detail> d =
          invalidStaffUser(id, annRole, prefix + ".annotatorIds", messages);
      if (details != null) {
        details.addAll(d);
      }
    }
    String adj = round.adjudicatorId();
    if (adj != null && !adj.isBlank()) {
      List<ErrorResponse.Detail> d =
          invalidStaffUser(adj.trim(), adjRole, prefix + ".adjudicatorId", messages);
      if (details != null) {
        details.addAll(d);
      }
    }
  }

  // ---------- 步骤 3：幂等回执 ----------

  /**
   * 返回既有成功回执（同键同摘要 → 调用方直接重放，不再走步骤 4–7）；无回执返回 null；
   * 缺键 400；同键异摘要 409 KEY_REUSED。
   */
  public Receipt checkIdempotency(
      Actor actor, String action, String objectId, String key, String requestHash) {
    if (key == null || key.isBlank()) {
      throw new ApiException("IDEMPOTENCY_KEY_REQUIRED");
    }
    Receipt prior = store.findReceipt(actor.id(), action, objectId, key.trim());
    if (prior == null) {
      return null;
    }
    if (prior.requestHash().equals(requestHash)) {
      return prior;
    }
    throw new ApiException(
        "KEY_REUSED",
        List.of(
            new ErrorResponse.Detail(
                null, objectId, "同一幂等键携带了不同的业务载荷摘要", "修改内容后使用新的幂等键")));
  }

  public ResponseEntity<String> replay(Receipt receipt) {
    return ResponseEntity.status(receipt.httpStatus())
        .contentType(JSON_UTF8)
        .body(receipt.responseJson());
  }

  // ---------- 步骤 4：写权限 ----------

  /** 只读判定某主体是否具备「角色上限 ∩ 任务/轮次分配」的操作权限（不抛异常、无副作用）。 */
  public boolean hasEffectiveOperation(Actor actor, WorkItem work, String operation) {
    if (actor == null || work == null) {
      return false;
    }
    for (String role : actor.roles()) {
      if (catalog.roleAllowed(role, operation) && work.hasAssignment(role, actor.id())) {
        return true;
      }
    }
    return false;
  }

  /** 权限三层之「角色上限 ∩ 任务/轮次分配」；兼任不扩权（R-ROLE-02）。 */
  public void requireWriteScope(Actor actor, WorkItem work, String operation) {
    if (hasEffectiveOperation(actor, work, operation)) {
      return;
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "operation",
                work.id,
                "当前角色不具备该操作权限或未被分配到本任务/轮次",
                operation)));
  }

  // ---------- 步骤 5：状态门禁 ----------

  /** 冻结门禁 G1：没有有效 pRev 不得进入关系标注 / 写关系。 */
  public void requireRelationOpen(WorkItem work) {
    if (work.activePRev == null) {
      throw gateException("G1", work);
    }
  }

  /** 定稿门禁 G2：未定稿不得导出。 */
  public void requireFinalized(WorkItem work) {
    if (work.rRev == null || !"FINALIZED".equals(work.state)) {
      throw gateException("G2", work);
    }
  }

  /** 只读锁 L1：命题集冻结后对所有角色（含命题裁定者）只读。 */
  public void requirePropositionEditable(WorkItem work) {
    if (work.activePRev != null || FROZEN_PROPOSITION_STATES.contains(work.state)) {
      throw gateException("L1", work);
    }
    if (EARLY_STATES.contains(work.state)) {
      throw rejectStage(work, "统一切割版已确定（完成切割校验）", "完成切割校验后进入要素标注");
    }
  }

  /** 只读锁 L2：关系集定稿后只读。 */
  public void requireRelationEditable(WorkItem work) {
    if ("FINALIZED".equals(work.state)) {
      throw gateException("L2", work);
    }
    if (!"PENDING_RELATION_ANNOTATION".equals(work.state)
        && !"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
      throw rejectStage(work, "命题集冻结（生成 pRev）并进入关系标注", "完成命题裁定冻结后进入关系标注");
    }
  }

  /**
   * 归档任务只读封存门禁（v1.14 / FR-F16-09）：所属任务已归档时，该任务下全部写命令在写权限检查后
   * 统一 409 STAGE_CLOSED，且不得产生任何副作用（不写迁移/审计/回执/修订号）。只读查询不受影响。
   */
  public void requireNotArchived(WorkItem work) {
    if (work == null || work.taskId == null) {
      return;
    }
    Task task = store.task(work.taskId);
    if (task == null || !task.archived) {
      return;
    }
    throw new ApiException(
        "STAGE_CLOSED",
        List.of(
            new ErrorResponse.Detail("taskId", task.id, "当前状态：任务已归档（只读封存）", null),
            new ErrorResponse.Detail(null, work.id, "缺失的前置条件：任务未归档", null),
            new ErrorResponse.Detail(
                null,
                task.id,
                "可执行的下一步：由本任务创建者恢复归档（POST /tasks/" + task.id + "/unarchive）后再执行写操作",
                null)),
        "当前状态：任务已归档（只读封存）；缺失的前置条件：任务未归档；可执行的下一步：由本任务创建者恢复归档后再执行写操作。");
  }

  /** 固定文案的门禁/只读锁拒绝（gates.json 的 message 原样使用）。 */
  public ApiException gateException(String gateId, WorkItem work) {
    ContractCatalog.Gate gate = catalog.gate(gateId);
    return new ApiException(
        gate.errorCode(),
        List.of(new ErrorResponse.Detail(null, work.id, gate.message(), null)),
        gate.message());
  }

  /**
   * 状态门禁/跳步拒绝（FR-F15-09、gates.json rejectMessageRule）：
   * 必须报告当前状态、缺失的前置条件与可执行的下一步。
   */
  public ApiException rejectStage(WorkItem work, String missing, String next) {
    String stateZh = catalog.stateName(work.state);
    String message =
        "当前状态：" + stateZh + "；缺失的前置条件：" + missing + "；可执行的下一步：" + next + "。";
    List<ErrorResponse.Detail> details =
        List.of(
            new ErrorResponse.Detail("state", work.id, "当前状态：" + stateZh, null),
            new ErrorResponse.Detail(null, work.id, "缺失的前置条件：" + missing, null),
            new ErrorResponse.Detail(null, work.id, "可执行的下一步：" + next, null));
    return new ApiException("STAGE_CLOSED", details, message);
  }

  // ---------- 步骤 6：版本 ----------

  public void requireIfMatch(String ifMatch, String currentEtag) {
    if (ifMatch == null || ifMatch.isBlank()) {
      throw new ApiException("PRECONDITION_REQUIRED");
    }
    if (!normalizeEtag(ifMatch).equals(normalizeEtag(currentEtag))) {
      throw new ApiException("REV_CONFLICT");
    }
  }

  /** 请求基准 pRev 与当前活跃 pRev 不同 → 409 BASE_CHANGED。 */
  public void requireBasePRev(JsonNode payload, WorkItem work) {
    if (payload != null
        && payload.hasNonNull("basePRev")
        && work.activePRev != null
        && !payload.get("basePRev").asText().equals(work.activePRev)) {
      throw new ApiException("BASE_CHANGED");
    }
  }

  /**
   * 关系草稿提交的基准校验（v1.7 / NC-30/31）：以草稿服务端绑定的 pRev（boundPRev）与当前活跃 pRev 比较；
   * 请求中的 basePRev 不能替代草稿绑定，旧 pRev 草稿即使省略或改写请求 basePRev 亦 409 BASE_CHANGED。
   */
  public void requireRelationDraftBound(WorkItem work, Draft draft) {
    if (!"RELATION".equals(draft.kind)) {
      return;
    }
    if (work.activePRev == null || !Objects.equals(work.activePRev, draft.boundPRev)) {
      throw draftBaseChanged(work, draft);
    }
  }

  /**
   * 关系草稿写入（保存 / 新增关系）的基准校验（v1.7 / NC-32）：首次写入（boundPRev 为空）可绑定当前活跃 pRev，
   * 调用方在所有校验通过、正式写入时把 boundPRev 置为 activePRev；已绑定旧 pRev 则 409 BASE_CHANGED。
   *
   * @return true 表示本次写入需把草稿绑定到当前活跃 pRev
   */
  public boolean relationDraftNeedsBinding(WorkItem work, Draft draft) {
    if (!"RELATION".equals(draft.kind)) {
      return false;
    }
    if (draft.boundPRev == null) {
      if (work.activePRev == null) {
        throw draftBaseChanged(work, draft);
      }
      return true;
    }
    if (!Objects.equals(work.activePRev, draft.boundPRev)) {
      throw draftBaseChanged(work, draft);
    }
    return false;
  }

  private ApiException draftBaseChanged(WorkItem work, Draft draft) {
    return new ApiException(
        "BASE_CHANGED",
        List.of(
            new ErrorResponse.Detail(
                "boundPRev",
                draft.id,
                "关系草稿绑定的基准 pRev（"
                    + draft.boundPRev
                    + "）已不是当前活跃 pRev，须新建或迁移草稿后在当前基准提交",
                work.activePRev)));
  }

  private static String normalizeEtag(String value) {
    String s = value.trim();
    if (s.startsWith("W/")) {
      s = s.substring(2);
    }
    if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
      s = s.substring(1, s.length() - 1);
    }
    return s;
  }

  // ---------- 步骤 7：载荷 ----------

  public JsonNode validatePayload(String rawBody) {
    if (rawBody == null || rawBody.isBlank()) {
      return null;
    }
    try {
      JsonNode node = mapper.readTree(rawBody);
      if (node != null && !node.isObject() && !node.isArray()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(new ErrorResponse.Detail(null, null, "请求体应为 JSON 对象或数组", null)));
      }
      return node;
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(null, null, "请求体不是合法 JSON", null)));
    }
  }

  // ---------- 写入留痕 ----------

  public void recordTransition(
      String transitionId, String action, String fromState, String toState, Actor actor, String reason) {
    store.appendTransition(
        new TransitionRecord(transitionId, action, fromState, toState, actor.id(), reason));
  }

  public void recordAudit(Actor actor, String action, String objectId, String detail) {
    recordAudit(actor, action, objectId, detail, "OTHER", null, null);
  }

  /** v1.9：带强制审计类别与变更前后值的审计记录（FR-F16-01/02）。 */
  public void recordAudit(
      Actor actor,
      String action,
      String objectId,
      String detail,
      String category,
      Object before,
      Object after) {
    store.appendAudit(
        new AuditEvent(
            store.nextId("evt"),
            actor.id(),
            action,
            objectId,
            detail,
            java.time.Instant.now().toString(),
            category == null ? "OTHER" : category,
            before,
            after));
  }

  public void recordSuccess(
      Actor actor,
      String action,
      String objectId,
      String key,
      String requestHash,
      int httpStatus,
      Map<String, Object> response,
      long revision) {
    store.putReceipt(
        new Receipt(
            actor.id(),
            action,
            objectId,
            key.trim(),
            requestHash,
            httpStatus,
            toJson(response),
            objectId,
            revision));
  }

  public String toJson(Object value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("无法序列化响应", e);
    }
  }

  public Map<String, Object> okBody(Object... keyValues) {
    Map<String, Object> body = new LinkedHashMap<>();
    for (int i = 0; i + 1 < keyValues.length; i += 2) {
      body.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
    }
    return body;
  }

  public ResponseEntity<Object> jsonOk(Object body) {
    return ResponseEntity.ok().contentType(JSON_UTF8).body(body);
  }

  public boolean isEarlyState(String state) {
    return EARLY_STATES.contains(state);
  }

  public String nextId(String prefix) {
    return store.nextId(prefix);
  }

  public ReopenRequest reopenRequest(String id) {
    return store.reopenRequest(id);
  }

  public void saveReopenRequest(ReopenRequest request) {
    store.putReopenRequest(request);
  }

  /** 任务（草稿/已发布）入库（v1.8）。 */
  public void saveTask(Task task) {
    store.putTask(task);
  }

  /** 发布任务时生成工作项入库（v1.8 / T01）。 */
  public void saveWork(WorkItem work) {
    store.putWork(work);
  }

  // ---------- 站内通知（v1.15；FR-F16-05、IF-CM-04、SR-F16-03、FR-F15-11） ----------

  public boolean isValidNotificationKind(String kind) {
    return kind != null && NOTIFICATION_KINDS.contains(kind);
  }

  public Task taskOf(WorkItem work) {
    return work == null || work.taskId == null ? null : store.task(work.taskId);
  }

  /** 本人通知列表（按创建顺序）；kind 为空返回全部类型。 */
  public List<Notification> notificationsOf(String recipientId, String kind) {
    List<Notification> out = new ArrayList<>();
    if (recipientId == null) {
      return out;
    }
    for (Notification n : store.notifications()) {
      if (n.recipientId().equals(recipientId) && (kind == null || kind.equals(n.kind()))) {
        out.add(n);
      }
    }
    return out;
  }

  private void recordNotification(
      String recipientId,
      String kind,
      String taskId,
      String workId,
      String transitionId,
      String message) {
    store.appendNotification(
        new Notification(
            nextId("ntf"),
            recipientId,
            kind,
            taskId,
            workId,
            transitionId,
            message,
            Instant.now().toString()));
  }

  /**
   * 发布任务有效被分配者（TASK_ASSIGNED 接收人）：两轮有效标注员与有效裁定者按 userId 去重
   * （已注册主体且持对应角色）。
   */
  public List<String> effectiveTaskAssignees(Task task) {
    LinkedHashSet<String> out = new LinkedHashSet<>();
    if (task == null) {
      return new ArrayList<>();
    }
    addEffectiveAssignees(out, task.proposition.annotatorIds(), PROPOSITION_ANNOTATOR_ROLE);
    if (task.proposition.adjudicatorId() != null) {
      addEffectiveAssignees(
          out, List.of(task.proposition.adjudicatorId()), PROPOSITION_ADJUDICATOR_ROLE);
    }
    addEffectiveAssignees(out, task.relation.annotatorIds(), RELATION_ANNOTATOR_ROLE);
    if (task.relation.adjudicatorId() != null) {
      addEffectiveAssignees(
          out, List.of(task.relation.adjudicatorId()), RELATION_ADJUDICATOR_ROLE);
    }
    return new ArrayList<>(out);
  }

  private void addEffectiveAssignees(Set<String> out, List<String> ids, String role) {
    if (ids == null) {
      return;
    }
    for (String id : ids) {
      Actor a = actorOrNull(id);
      if (a != null && a.hasRole(role)) {
        out.add(id);
      }
    }
  }

  /**
   * TASK_ASSIGNED 站内通知：发布（workId=null，transitionId=T01）或人员变更（workId=工作项）成功时
   * 向有效被分配者各写 1 条（已存在同接收人通知不去重——一次成功事件一次通知；同键重放在入口已返回）。
   */
  public void notifyTaskAssigned(Task task, String workId, Collection<String> recipients) {
    if (task == null || recipients == null) {
      return;
    }
    String scope =
        workId == null
            ? "已发布，你被分配参与本轮标注/裁定"
            : "工作项 " + workId + " 的分配已新增你（人员变更）";
    for (String recipientId : new LinkedHashSet<>(recipients)) {
      if (recipientId == null || recipientId.isBlank()) {
        continue;
      }
      recordNotification(
          recipientId,
          NOTIFICATION_TASK_ASSIGNED,
          task.id,
          workId,
          workId == null ? "T01" : null,
          "任务分配通知：任务「" + task.name + "」（" + task.id + "）" + scope + "。");
    }
  }

  /**
   * STAGE_ADVANCED 站内通知（FR-F15-11 / FR-F16-05）：状态迁移成功后向目标状态受影响的当前有效角色写通知。
   * 映射：CUT_VERIFYING / PENDING_ELEMENT_ANNOTATION → 命题标注员；CUT_ALIGNING → 命题标注员 + 命题裁定者；
   * PENDING_PROPOSITION_ADJUDICATION → 命题裁定者；PENDING_RELATION_ANNOTATION → 关系标注员；
   * PENDING_RELATION_ADJUDICATION → 关系裁定者；FINALIZED → 任务创建者（持 TASK_CREATOR）与两轮有效裁定者。
   */
  public void notifyStageAdvanced(
      WorkItem work, Actor actor, String transitionId, String fromState, String toState) {
    if (work == null || toState == null) {
      return;
    }
    LinkedHashSet<String> recipients = new LinkedHashSet<>();
    switch (toState) {
      case "CUT_VERIFYING", "PENDING_ELEMENT_ANNOTATION" ->
          recipients.addAll(effectiveAssigned(work, PROPOSITION_ANNOTATOR_ROLE));
      case "CUT_ALIGNING" -> {
        recipients.addAll(effectiveAssigned(work, PROPOSITION_ANNOTATOR_ROLE));
        recipients.addAll(effectiveAssigned(work, PROPOSITION_ADJUDICATOR_ROLE));
      }
      case "PENDING_PROPOSITION_ADJUDICATION" ->
          recipients.addAll(effectiveAssigned(work, PROPOSITION_ADJUDICATOR_ROLE));
      case "PENDING_RELATION_ANNOTATION" ->
          recipients.addAll(effectiveAssigned(work, RELATION_ANNOTATOR_ROLE));
      case "PENDING_RELATION_ADJUDICATION" ->
          recipients.addAll(effectiveAssigned(work, RELATION_ADJUDICATOR_ROLE));
      case "FINALIZED" -> {
        Task task = taskOf(work);
        if (task != null && task.createdBy != null) {
          Actor creator = actorOrNull(task.createdBy);
          if (creator != null && creator.hasRole("TASK_CREATOR")) {
            recipients.add(creator.id());
          }
        }
        recipients.addAll(effectiveAssigned(work, PROPOSITION_ADJUDICATOR_ROLE));
        recipients.addAll(effectiveAssigned(work, RELATION_ADJUDICATOR_ROLE));
      }
      default -> {}
    }
    String message =
        "阶段推进通知：工作项 "
            + work.id
            + " 状态由「"
            + (fromState == null ? "—" : catalog.stateName(fromState))
            + "」推进为「"
            + catalog.stateName(toState)
            + "」（"
            + transitionId
            + "）。";
    for (String recipientId : recipients) {
      recordNotification(
          recipientId, NOTIFICATION_STAGE_ADVANCED, work.taskId, work.id, transitionId, message);
    }
  }

  private boolean isDeadlineRecipient(Actor actor, Task task) {
    if (actor == null || task == null) {
      return false;
    }
    if (actor.id().equals(task.createdBy) && actor.hasRole("TASK_CREATOR")) {
      return true;
    }
    for (String workId : task.workIds) {
      WorkItem work = store.work(workId);
      if (work != null && effectivelyVisibleTo(actor, work)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 临近截止提醒（v1.15 / FR-F16-05；v1.16 / issue #26 并发唯一）：本人调用 GET /notifications 时按当前时间结算——
   * 任务 PUBLISHED、未归档且配置 deadlineAt，当 now ∈ [deadlineAt-24h, deadlineAt) 时向本人幂等补投 1 条
   * DEADLINE_APPROACHING（每任务每接收人至多 1 条）；仅当本人为该任务创建者（持 TASK_CREATOR）或
   * 任一工作项当前有效分配人员。写入经 {@link PlatformStore#appendNotificationIfAbsent(Notification)}：
   * 以原子去重键 (recipientId, taskId, kind=DEADLINE_APPROACHING) 检查并追加，并发查询也只写 1 条、
   * 无部分写入。该补投只新增通知，不改工作项、草稿、版本记录、审计或回执。
   */
  public void materializeDeadlineReminders(Actor actor) {
    if (actor == null) {
      return;
    }
    Instant now = Instant.now();
    for (Task task : store.tasks().values()) {
      if (!"PUBLISHED".equals(task.status) || task.archived || task.deadlineAt == null) {
        continue;
      }
      Instant deadline;
      try {
        deadline = Instant.parse(task.deadlineAt);
      } catch (Exception e) {
        continue;
      }
      Instant windowStart = deadline.minus(Duration.ofHours(DEADLINE_REMIND_HOURS));
      if (now.isBefore(windowStart) || !now.isBefore(deadline)) {
        continue;
      }
      if (!isDeadlineRecipient(actor, task)) {
        continue;
      }
      // 原子去重键 (recipientId, taskId, kind)：先查后写在同一互斥区内完成（issue #26），
      // 不存在则仅写一次；通知 ID 由原子序号生成，重复竞态未写入者不会留下任何记录。
      Notification reminder =
          new Notification(
              nextId("ntf"),
              actor.id(),
              NOTIFICATION_DEADLINE_APPROACHING,
              task.id,
              null,
              null,
              "截止提醒：任务「" + task.name + "」（" + task.id + "）临近截止时间 " + task.deadlineAt + "，请及时完成标注与裁定。",
              Instant.now().toString());
      store.appendNotificationIfAbsent(reminder);
    }
  }

  // ---------- 审计读取授权（v1.16 / issue #24 第 2 项：系统权限单列，不因业务角色自动获得） ----------

  public boolean hasSystemPermission(Actor actor, String permission) {
    return actor != null && actor.hasSystemPermission(permission);
  }

  /** 是否可读取全量审计留痕（持系统权限 AUDIT_READ，R-ROLE-07 / V-08）。 */
  public boolean canReadAllAudit(Actor actor) {
    return hasSystemPermission(actor, AUDIT_READ);
  }

  /**
   * 审计列表 / 详情 / JSON/CSV 导出统一权限校验（v1.16）：认证（401）之后、参数校验（422）之前，
   * 未持系统权限 AUDIT_READ 一律 403 SCOPE_DENIED，不返回任何事件、零副作用（V-08）。
   */
  public void requireAuditRead(Actor actor) {
    if (canReadAllAudit(actor)) {
      return;
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "systemPermission",
                null,
                "当前主体不具备系统审计读取权限（须持系统权限 AUDIT_READ，业务角色不自动获得）",
                AUDIT_READ)));
  }

  /**
   * 全场备份 / 恢复统一权限校验（v1.28 / FR-F16-08、UC31）：认证（401）之后、载荷校验之前，
   * 未持系统权限 BACKUP_RESTORE 一律 403 SCOPE_DENIED，不返回任何状态且零副作用（R-ROLE-08、V-12）。
   */
  public void requireBackupRestore(Actor actor) {
    if (hasSystemPermission(actor, BACKUP_RESTORE)) {
      return;
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "systemPermission",
                "system",
                "当前主体不具备全场备份与恢复权限（须持系统权限 BACKUP_RESTORE，业务角色与 AUDIT_READ 不自动获得）",
                BACKUP_RESTORE)));
  }

  /**
   * 账号管理统一权限校验（v1.29 / FR-F14-09、设计 §8.4.1）：认证（401）之后、载荷校验之前，
   * 未持系统权限 ACCOUNT_MANAGE 一律 403 SCOPE_DENIED，不返回任何账号信息且零副作用（R-ROLE-09、V-13）。
   */
  public void requireAccountManage(Actor actor) {
    if (hasSystemPermission(actor, ACCOUNT_MANAGE)) {
      return;
    }
    throw new ApiException(
        "SCOPE_DENIED",
        List.of(
            new ErrorResponse.Detail(
                "systemPermission",
                "accounts",
                "当前主体不具备账号管理权限（须持系统权限 ACCOUNT_MANAGE，业务角色、AUDIT_READ 与 BACKUP_RESTORE 不自动获得）",
                ACCOUNT_MANAGE)));
  }

  // ---------- 命题冻结与关系校验接线（v1.11 / issue #12） ----------

  /** 绑定命题工作区（上游统一切割版、命题草稿与裁定依据接入后调用；测试可直接注入）。 */
  public void bindProposition(PropositionBinding binding) {
    store.putPropositionBinding(binding);
  }

  /**
   * 从输入域统一切割版投影构建并绑定命题工作区（issue #62）：投影经唯一坐标适配边界
   * {@link PropositionBindingAdapter} 归一，已声明 {@code REASONING_LOCAL} 的投影原样透传。
   */
  public PropositionBinding bindProposition(
      String taskId,
      InputPlatformFacade.PropositionBindingCutPayload payload,
      Set<String> enabledLabelCodes) {
    if (payload == null) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "payload", null, "统一切割版投影不能为空", "PropositionBindingCutPayload")),
          "命题绑定投影不能为空");
    }
    List<TextInterval> intervals = new ArrayList<>();
    List<CutRevisionEditor.CutUnit> units =
        payload.cutUnits() == null ? List.of() : payload.cutUnits();
    for (CutRevisionEditor.CutUnit unit : units) {
      intervals.add(unit == null ? null : unit.interval());
    }
    return bindProposition(
        payload.workId(),
        taskId,
        payload.docId(),
        payload.dRev(),
        payload.gRev(),
        payload.cRev(),
        payload.reasoningText(),
        payload.reasoningRange(),
        intervals,
        payload.coordinateBasis() == null ? null : payload.coordinateBasis().name(),
        enabledLabelCodes);
  }

  /**
   * 经 {@link PropositionBindingAdapter} 构建并绑定命题工作区（issue #62）：全文绝对坐标按同版
   * {@code reasoningRange} 恰好减一次，{@code REASONING_LOCAL} 原样透传不二次减偏移。
   */
  public PropositionBinding bindProposition(
      String workId,
      String taskId,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      String sourceText,
      TextInterval reasoningRange,
      List<TextInterval> cutUnits,
      String coordinateBasis,
      Set<String> enabledLabelCodes) {
    PropositionBinding binding =
        PropositionBindingAdapter.bind(
            workId,
            taskId,
            docId,
            dRev,
            gRev,
            cRev,
            sourceText,
            reasoningRange,
            cutUnits,
            coordinateBasis,
            enabledLabelCodes);
    store.putPropositionBinding(binding);
    return binding;
  }

  public PropositionBinding propositionBinding(String workId) {
    return store.propositionBinding(workId);
  }

  /**
   * 提交集合摘要（FZ-10）：按事务中当前已归集的命题提交者与提交草稿确定性计算；
   * 提交集合或人员变化后摘要随之变化。客户端经 GET /works/{w} 读取并在冻结时携带（必填）。
   */
  public String submissionDigest(WorkItem work) {
    return PropositionBridge.submissionDigest(work);
  }

  /**
   * 事务中当前有效分配与提交集合 → 命题域冻结前提（v1.11/v1.12）：人数按有效分配归集，
   * 关系轮标注员数与裁定者取当前有效分配；`noIssueAcknowledged` 只取请求中显式确认的 true
   * （FZ-12：全文无 IS 须显式确认，缺失/null/false 均不得替代）；FZ-01/FZ-02/FZ-10 由命题域冻结再校验。
   */
  public PropositionWorkspace.Prerequisites propositionPrerequisites(
      WorkItem work, boolean noIssueAcknowledged) {
    java.util.Set<String> propAnnotators = effectiveAssigned(work, PROPOSITION_ANNOTATOR_ROLE);
    java.util.Set<String> relAnnotators = effectiveAssigned(work, RELATION_ANNOTATOR_ROLE);
    java.util.Set<String> relAdjudicators = effectiveAssigned(work, RELATION_ADJUDICATOR_ROLE);
    String relationAdjudicatorId =
        relAdjudicators.isEmpty() ? null : relAdjudicators.iterator().next();
    boolean hasOpenDifficultIssue = store.hasOpenAdjudicationIssue(work.id, "PROPOSITION");
    return new PropositionWorkspace.Prerequisites(
        effectiveSubmitted(work, true),
        effectiveRequired(work, true),
        relAnnotators.size(),
        relationAdjudicatorId,
        submissionDigest(work),
        new ArrayList<>(propAnnotators),
        new ArrayList<>(work.propositionSubmissionDrafts),
        java.util.Set.of(),
        hasOpenDifficultIssue,
        true,
        0.0,
        java.util.Set.of(),
        noIssueAcknowledged);
  }

  // ---------- 关系定稿接线（v1.17 / FR-F7-08 / 设计 §3.5.2） ----------

  /**
   * 定稿提交集合摘要：按当前活跃 pRev 上事务中当前有效关系标注员的已提交集合与已归集提交草稿确定性计算；
   * 提交或人员变化后摘要随之变化。客户端经 GET /works/{w} 的 relationSubmissionDigest 读取并在定稿时携带。
   */
  public String relationSubmissionDigest(WorkItem work) {
    return RelationBridge.submissionDigest(store, work);
  }

  /**
   * 权威关系草稿（v1.17）：当前唯一有效关系裁定者在本工作项当前活跃 pRev 上的关系定稿草稿
   * （kind=RELATION、operation=ADJUDICATE_RELATION、boundPRev=activePRev；旧 pRev 草稿视为历史不参与）。
   * 0 份 → 权威关系集为空集（零关系）；多于 1 份 → 由调用方按 409 STAGE_CLOSED 拒绝，不得任选其一。
   */
  public List<Draft> authoritativeRelationDrafts(WorkItem work) {
    if (work == null || work.activePRev == null) {
      return List.of();
    }
    Set<String> adjudicators = effectiveAssigned(work, RELATION_ADJUDICATOR_ROLE);
    if (adjudicators.size() != 1) {
      return List.of();
    }
    String adjudicatorId = adjudicators.iterator().next();
    List<Draft> out = new ArrayList<>();
    for (Draft draft : store.drafts().values()) {
      if ("RELATION".equals(draft.kind)
          && work.id.equals(draft.workId)
          && adjudicatorId.equals(draft.ownerId)
          && "ADJUDICATE_RELATION".equals(draft.operation)
          && work.activePRev.equals(draft.boundPRev)) {
        out.add(draft);
      }
    }
    out.sort(java.util.Comparator.comparing(d -> d.id));
    return out;
  }
}
