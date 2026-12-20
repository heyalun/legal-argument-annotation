package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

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
 * <p>认证方式在骨架阶段为请求头 {@code X-Actor-Id}（用户目录由 {@link PlatformStore} 提供），
 * 正式接入会话认证后只替换 {@link #authenticate(String)} 的解析来源，判定顺序不变。
 */
@Service
public class PlatformKernel {

  private static final Set<String> EARLY_STATES =
      Set.of("PENDING_CUT", "CUT_VERIFYING", "CUT_ALIGNING");
  private static final Set<String> FROZEN_PROPOSITION_STATES =
      Set.of("PENDING_RELATION_ANNOTATION", "PENDING_RELATION_ADJUDICATION", "FINALIZED");
  private static final MediaType JSON_UTF8 = MediaType.parseMediaType("application/json; charset=UTF-8");

  private final PlatformStore store;
  private final ContractCatalog catalog;
  private final ObjectMapper mapper;

  public PlatformKernel(PlatformStore store, ContractCatalog catalog, ObjectMapper mapper) {
    this.store = store;
    this.catalog = catalog;
    this.mapper = mapper;
  }

  // ---------- 步骤 1：认证 ----------

  public Actor authenticate(String actorHeader) {
    if (actorHeader == null || actorHeader.isBlank()) {
      throw new ApiException("UNAUTHENTICATED");
    }
    return store
        .findActor(actorHeader.trim())
        .orElseThrow(() -> new ApiException("UNAUTHENTICATED"));
  }

  // ---------- 步骤 2：可见性 ----------

  /** 工作项不可见或不存在统一 404 NOT_VISIBLE（FR-F14-05，不区分不存在与无权）。 */
  public WorkItem visibleWork(Actor actor, String workId) {
    WorkItem work = store.work(workId);
    if (work == null || !work.visibleTo(actor)) {
      throw new ApiException("NOT_VISIBLE");
    }
    return work;
  }

  /** 任务不可见或不存在统一 404 NOT_VISIBLE（v1.8：任务创建者与已分配人员可见）。 */
  public Task visibleTask(Actor actor, String taskId) {
    Task task = store.task(taskId);
    if (task == null || !task.visibleTo(actor)) {
      throw new ApiException("NOT_VISIBLE");
    }
    return task;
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

  /** 权限三层之「角色上限 ∩ 任务/轮次分配」；兼任不扩权（R-ROLE-02）。 */
  public void requireWriteScope(Actor actor, WorkItem work, String operation) {
    for (String role : actor.roles()) {
      if (!catalog.roleAllowed(role, operation)) {
        continue;
      }
      if (work.assigned(role).contains(actor.id())) {
        return;
      }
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
    store.appendAudit(
        new AuditEvent(
            store.nextId("evt"), actor.id(), action, objectId, detail, java.time.Instant.now().toString()));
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
}
