package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 工作项（设计表 6-2 / states.json 8 主状态 + 4 子标记）。平台内核阶段以内存态承载，接口与语义按契约。 */
public class WorkItem {

  public final String id;
  public String state;

  /** 所属任务（v1.9 / 设计表 6-2：T01 发布时固定外键，后续不靠解析 workId 猜 taskId）。 */
  public String taskId;

  /** 所属文书（v1.9 / 设计表 6-2：T01 发布时固定外键，后续不靠解析 workId 猜 docId）。 */
  public String docId;

  /** 当前活跃 pRev；未冻结为 null。 */
  public String activePRev;

  /** 定稿后写入的 rRev；未定稿为 null。 */
  public String rRev;

  /** 定稿后写入的 finalId（FinalSnapshot 主键，与 rRev 同事务签发）；未定稿为 null。 */
  public String finalId;

  public String gRev = "G-01";
  public String dRev = "D-01";

  public int submittedProposition;
  public int requiredProposition = 2;
  public int submittedRelation;
  public int requiredRelation = 2;

  /** 命题轮已提交的有效标注员（按 userId 去重；同人补交不重复计数，v1.6 / NC-25）。 */
  public final Set<String> propositionSubmitters = new LinkedHashSet<>();

  /** 关系轮已提交的有效关系标注员（按 userId 去重，绑定当前 pRev）。 */
  public final Set<String> relationSubmitters = new LinkedHashSet<>();

  /** 已提交草稿历史（补交保留历史但不增加人数；v1.6）。 */
  public final List<String> propositionSubmissionDrafts = new ArrayList<>();

  public final List<String> relationSubmissionDrafts = new ArrayList<>();

  /** 全部轮次的关系提交草稿历史（含旧 pRev；换 pRev 保留，v1.7 / INV-12）。 */
  public final List<String> relationSubmissionHistory = new ArrayList<>();

  /** 冻结序号（每次成功冻结 +1）与已生成的 pRev 历史（重新冻结不得复用旧 pRev，v1.6 / NC-29）。 */
  public int pRevSequence;

  public final List<String> pRevHistory = new ArrayList<>();

  /** 阶段推进方式（FR-F2-05、FR-F15-07）：AUTO 条件满足即推进；MANUAL 人工确认后推进（默认）。 */
  public String advanceMode = "MANUAL";

  public final Set<String> subFlags = new LinkedHashSet<>();

  /** 角色 → 被分配到本工作项/轮次的用户 ID（权限第二层：分配/有效授予）。 */
  public final Map<String, Set<String>> assignments = new LinkedHashMap<>();

  /** 当前各轮兼任确认标记（v1.10；初值继承发布配置，人员变更后更新，作为审计 before 值）。 */
  public final Map<String, Boolean> roundCoAssignmentAck = new LinkedHashMap<>();

  public CutContext cut = new CutContext();

  /** 统一切割版（T03 三条 routes 放行后保存）。 */
  public String unifiedCutVersion;

  public String unifiedCutBy;

  /** 解冻/回退后归档的旧 pRev（保留为历史，不删除）；当前活跃 pRev 见 activePRev。 */
  public String archivedPRev;

  /** 解冻后受影响关系置待复核（PENDING_REVIEW，不占主状态；重新冻结后按差异迁移）。 */
  public boolean relationsPendingReview;

  /** 是否要求命题冻结前关系轮人员已补齐（v1.8：由任务发布 T01 生成的工作项为 true；FR-F2-07、T06）。 */
  public boolean relationStaffRequired;

  /** 人员变更记录（v1.9；FR-F14-08、FR-F16-02：只追加，含变更前后值与兼任标记）。 */
  public final List<PersonnelChange> personnelChanges = new ArrayList<>();

  public String disputeEscalationReason;
  public List<String> disputeReports = new ArrayList<>();
  public String disputeBenchmarkCut;
  public String disputeDecidedBy;
  public int verifyRounds;

  /** 工作项级并发修订（门禁命令的 ETag）。 */
  public long revision = 1;

  public WorkItem(String id, String state) {
    this.id = id;
    this.state = state;
  }

  public String etag() {
    return "\"" + revision + "\"";
  }

  public Set<String> assigned(String role) {
    return assignments.computeIfAbsent(role, r -> new LinkedHashSet<>());
  }

  /**
   * 只读查看某角色已分配用户（v1.10）：不得用 {@link #assigned(String)} 的 computeIfAbsent 读路径，
   * 否则被拒请求会写入空集合、破坏「无持久化副作用快照」。
   */
  public Set<String> assignedIds(String role) {
    Set<String> ids = assignments.get(role);
    return ids == null ? Set.of() : ids;
  }

  public boolean hasAssignment(String role, String userId) {
    return assignedIds(role).contains(userId);
  }

  /** 可见性（V-01）：被分配到本工作项任一角色即视为可读。 */
  public boolean visibleTo(Actor actor) {
    return assignments.values().stream().anyMatch(set -> set.contains(actor.id()));
  }
}
