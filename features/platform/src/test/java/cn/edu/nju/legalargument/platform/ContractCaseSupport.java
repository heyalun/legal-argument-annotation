package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBridge;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.RelationBridge;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * 把 contracts/platform/negative-cases.json 的 given/when 翻译成平台内核的初始状态与 HTTP 请求。
 *
 * <p>仅用于契约测试：给定字段（state / activePRev / rRev / submitted / required / subFlags /
 * actorRoles / actorRolesAfterRevoke（v1.13 角色撤销后仅剩角色）/ assignedToActor / sameClass /
 * etagStale / priorReceiptExists / sameKey /
 * sameRequestHash / diffRate / threshold / verifyRounds / proportionDisputeRaised /
 * adjudicatorUnifiedCut / cutCount / medianDenominator / independentReports / recutPerformed /
 * adjudicatorBenchmarkCut / systemPermissions（v1.16 系统权限如 AUDIT_READ）/ auditEvents（v1.16 预置审计事件））
 * 逐项落进内存存储；未给出的按路径语义取合理默认（见各 if 分支注释）。
 */
final class ContractCaseSupport {

  static final String ACTOR_ID = "u_actor";
  static final String OTHER_ACTOR_ID = "u_other";
  static final String DEFAULT_WORK_ID = "w_2026_001";

  private static final Pattern WORK_IN_PATH = Pattern.compile("^/works/([^/]+)");
  private static final Pattern DRAFT_IN_PATH = Pattern.compile("^/works/[^/]+/drafts/([^/]+)");
  private static final Pattern RELEASE_IN_PATH = Pattern.compile("^/releases/([^/]+)");
  private static final Pattern TASK_IN_PATH = Pattern.compile("^/tasks/([^/]+)");

  private ContractCaseSupport() {}

  record Prepared(
      String workId,
      String draftId,
      String targetId,
      String taskId,
      MockHttpServletRequestBuilder request,
      PlatformStore.Snapshot before,
      String seededResponseJson) {}

  static Prepared prepare(
      JsonNode c,
      PlatformStore store,
      com.fasterxml.jackson.databind.ObjectMapper mapper,
      PlatformKernel kernel) {
    String id = c.path("id").asText();
    JsonNode g = c.path("given");
    JsonNode w = c.path("when");
    String method = w.path("method").asText();
    String path = w.path("path").asText();
    List<String> roles = roles(g, path);

    boolean sameClass = !g.has("sameClass") || g.get("sameClass").asBoolean();
    String actorClass = "CLASS_A";
    Set<String> sysPerms = systemPermissions(g);
    store.putActor(new Actor(ACTOR_ID, new LinkedHashSet<>(roles), actorClass, sysPerms));
    // v1.9：用例可声明额外已注册主体（userId → roles[]），用于人员有效性/双裁定者等守卫
    JsonNode seedActors = g.path("seedActors");
    if (seedActors.isObject()) {
      seedActors
          .fields()
          .forEachRemaining(
              e -> {
                Set<String> rset = new LinkedHashSet<>();
                for (JsonNode r : e.getValue()) {
                  rset.add(r.asText());
                }
                store.putActor(new Actor(e.getKey(), rset, null));
              });
    }

    String workId = null;
    String draftId = null;
    String targetId = null;
    String taskId = null;

    Matcher rm = RELEASE_IN_PATH.matcher(path);
    Matcher tm = TASK_IN_PATH.matcher(path);
    if (rm.find()) {
      String releaseId = rm.group(1);
      targetId = releaseId;
      store.putClassGroup(new ClassGroup("CLASS_A", "班级A", "u_teacher_a"));
      store.putClassGroup(new ClassGroup("CLASS_B", "班级B", "u_teacher_b"));
      store.putClassMember(new ClassMember("CLASS_A", ACTOR_ID, true));
      store.putRelease(new Release(releaseId, sameClass ? "CLASS_A" : "CLASS_B", "练习"));
    } else if (path.startsWith("/notifications")) {
      // v1.15（FR-F16-05）：通知列表用例直接按当前认证主体读取，不预置工作项
      targetId = "notifications";
    } else if (path.equals("/tasks") || path.startsWith("/tasks/")) {
      // 任务配置与发布用例（v1.8 / T01）：不生成工作项（由发布命令生成）
      if (tm.find()) {
        taskId = tm.group(1);
        targetId = taskId;
        seedTask(g, taskId, store);
      } else {
        targetId = "tasks";
      }
    } else {
      Matcher wm = WORK_IN_PATH.matcher(path);
      workId = wm.find() ? wm.group(1) : DEFAULT_WORK_ID;
      targetId = workId;
      WorkItem work = seedWork(c, g, workId, path, roles, store, kernel);
      Matcher dm = DRAFT_IN_PATH.matcher(path);
      if (dm.find()) {
        draftId = dm.group(1);
        seedDraft(work, g, draftId, roles, store);
      } else if (path.endsWith("/submissions") && w.has("body") && w.get("body").hasNonNull("draftId")) {
        // NC-25：提交请求体指向的草稿需先落入内存存储
        draftId = w.get("body").get("draftId").asText();
        seedDraft(work, g, draftId, roles, store);
      }
      if (g.hasNonNull("reopenRequest")) {
        String reqId = g.get("reopenRequest").asText();
        String requestPRev =
            g.hasNonNull("requestPRev") ? g.get("requestPRev").asText() : work.activePRev;
        ReopenRequest rr =
            new ReopenRequest(
                reqId, workId, "u_rel_adj", "根因位于命题轮", workId, requestPRev, "受影响关系 2 条", work.revision);
        rr.status = g.path("reopenRequestApproved").asBoolean(false) ? "APPROVED" : "SUBMITTED";
        store.putReopenRequest(rr);
      }
    }

    if (g.has("actorRolesAfterRevoke")) {
      // v1.13（issue #15）：模拟角色被撤销后的已注册主体（仅剩声明角色；历史分配保留在工作项）
      Set<String> remaining = new LinkedHashSet<>();
      for (JsonNode r : g.get("actorRolesAfterRevoke")) {
        remaining.add(r.asText());
      }
      store.putActor(new Actor(ACTOR_ID, remaining, null, sysPerms));
    }

    // v1.16（issue #24 第 2 项 / NC-75/76）：预置审计事件（objectId 缺省为默认工作项）
    JsonNode auditSeeds = g.path("auditEvents");
    if (auditSeeds.isArray()) {
      for (JsonNode a : auditSeeds) {
        String action = a.path("action").asText();
        store.appendAudit(
            new AuditEvent(
                a.path("id").asText(),
                a.path("actor").asText(),
                action,
                a.path("objectId").asText(DEFAULT_WORK_ID),
                a.path("detail").asText(action),
                a.path("at").asText("2026-12-21T00:00:00Z"),
                a.path("category").asText("OTHER"),
                null,
                null));
      }
    }

    String body = (method.equals("POST") || method.equals("PUT")) ? "{\"case\":\"" + id + "\"}" : "";
    if (w.has("body")) {
      JsonNode reqBody = w.get("body");
      if (workId != null
          && reqBody.isObject()
          && reqBody.has("submissionDigest")
          && "{{current}}".equals(reqBody.get("submissionDigest").asText())) {
        // v1.12 夹具占位：模拟客户端先 GET /works/{w} 取得当前提交集合摘要后随冻结请求携带（FZ-10，必填非空）
        ObjectNode copy = ((ObjectNode) reqBody).deepCopy();
        copy.put("submissionDigest", PropositionBridge.submissionDigest(store.work(workId)));
        reqBody = copy;
      }
      if (workId != null
          && reqBody.isObject()
          && reqBody.has("submissionDigest")
          && "{{currentRelation}}".equals(reqBody.get("submissionDigest").asText())) {
        // v1.17 夹具占位：模拟客户端先 GET /works/{w} 取得 relationSubmissionDigest 后随定稿请求携带
        ObjectNode copy = ((ObjectNode) reqBody).deepCopy();
        copy.put("submissionDigest", RelationBridge.submissionDigest(store, store.work(workId)));
        reqBody = copy;
      }
      try {
        body = mapper.writeValueAsString(reqBody);
      } catch (Exception e) {
        throw new IllegalStateException("无法序列化用例请求体：" + id, e);
      }
    }
    String url = (path.startsWith("/releases/") ? "/api/v1/teaching" : "/api/v1/annotation") + path;

    String idemKey = null;
    String ifMatch = null;
    List<String> declaredHeaders = new ArrayList<>();
    for (JsonNode h : w.path("headers")) {
      declaredHeaders.add(h.asText());
    }

    String seededResponseJson = null;
    if (g.path("priorReceiptExists").asBoolean(false) && (workId != null || taskId != null)) {
      idemKey = "idem-" + id;
      String key = idemKey;
      String receiptObjectId = taskId != null ? taskId : workId;
      String receiptAction = taskId != null ? "PUBLISH_TASK" : "FREEZE_PROPOSITION";
      boolean sameHash = g.path("sameRequestHash").asBoolean(false);
      String hash =
          sameHash
              ? RequestHasher.hash(method, url, body)
              : RequestHasher.hash(method, url, "{\"different\":true}");
      if (sameHash) {
        seededResponseJson =
            taskId != null
                ? "{\"taskId\":\""
                    + taskId
                    + "\",\"taskStatus\":\"PUBLISHED\",\"configLocked\":true,\"transition\":\"T01\",\"revision\":7}"
                : "{\"workId\":\""
                    + workId
                    + "\",\"state\":\"PENDING_RELATION_ANNOTATION\",\"pRev\":\"P-03\",\"revision\":7}";
      } else {
        seededResponseJson = "{}";
      }
      store.putReceipt(
          new Receipt(
              ACTOR_ID,
              receiptAction,
              receiptObjectId,
              key,
              hash,
              200,
              seededResponseJson,
              receiptObjectId,
              7));
    } else if (declaredHeaders.contains("Idempotency-Key")) {
      idemKey = "idem-" + id;
    }

    if (declaredHeaders.contains("If-Match")) {
      if (id.equals("NC-14")) {
        // 故意用过期 ETag：若回执重放发生在步骤 6 之后就会 412，用例要求步骤 3 直接重放
        ifMatch = "stale-etag";
      } else if (taskId != null && store.task(taskId) != null) {
        ifMatch = g.path("etagStale").asBoolean(false) ? "\"v1\"" : store.task(taskId).etag();
      } else if (draftId != null && store.draft(draftId) != null) {
        ifMatch = g.path("etagStale").asBoolean(false) ? "\"v1\"" : store.draft(draftId).etag();
      } else if (workId != null && store.work(workId) != null) {
        ifMatch = store.work(workId).etag();
      } else {
        ifMatch = "\"1\"";
      }
    }

    MockHttpServletRequestBuilder builder =
        switch (method) {
          case "GET" -> get(url);
          case "POST" -> post(url);
          case "PUT" -> put(url);
          case "DELETE" -> delete(url);
          default -> throw new IllegalArgumentException("未支持的 HTTP 方法：" + method);
        };
    builder.header("X-Actor-Id", ACTOR_ID);
    if (idemKey != null) {
      builder.header("Idempotency-Key", idemKey);
    }
    if (ifMatch != null) {
      builder.header("If-Match", ifMatch);
    }
    if (!body.isEmpty()) {
      builder.contentType(MediaType.APPLICATION_JSON).content(body.getBytes(StandardCharsets.UTF_8));
    }

    return new Prepared(workId, draftId, targetId, taskId, builder, store.snapshot(), seededResponseJson);
  }

  /** 任务用例的初始状态（v1.8）：直接落配置，绕过草稿保存校验（例如故意缺兼任确认的 NC-36）。 */
  private static void seedTask(JsonNode g, String taskId, PlatformStore store) {
    Task task = new Task(taskId);
    task.createdBy = g.hasNonNull("taskCreatedBy") ? g.get("taskCreatedBy").asText() : ACTOR_ID;
    JsonNode cfg = g.path("task");
    if (cfg.isObject()) {
      if (cfg.hasNonNull("name")) {
        task.name = cfg.get("name").asText();
      }
      task.guideRevisionId =
          cfg.hasNonNull("guideRevisionId") ? cfg.get("guideRevisionId").asText() : null;
      List<TaskConfigCodec.Doc> docs = new ArrayList<>();
      for (JsonNode d : cfg.path("documents")) {
        docs.add(
            new TaskConfigCodec.Doc(
                d.path("docId").asText(),
                d.path("dRev").asText(),
                d.path("title").asText(""),
                d.path("caseNo").asText("")));
      }
      task.documents = docs;
      if (cfg.has("diffThreshold")) {
        task.diffThreshold = cfg.get("diffThreshold").asDouble();
      }
      if (cfg.has("cutToleranceChars")) {
        task.cutToleranceChars = cfg.get("cutToleranceChars").asInt();
      }
      if (cfg.hasNonNull("advanceMode")) {
        task.advanceMode = cfg.get("advanceMode").asText();
      }
      task.proposition = seedRound(cfg.path("rounds").path("proposition"));
      task.relation = seedRound(cfg.path("rounds").path("relation"));
      // v1.15（FR-F16-05）：临近截止提醒用例可给出 deadlineInMinutes（相对当前）或显式 deadlineAt
      if (cfg.has("deadlineInMinutes")) {
        task.deadlineAt =
            java.time.Instant.now()
                .plusSeconds(cfg.get("deadlineInMinutes").asLong() * 60L)
                .toString();
      } else if (cfg.hasNonNull("deadlineAt")) {
        task.deadlineAt = cfg.get("deadlineAt").asText();
      }
      // v1.9：种子任务配置的人员均视为已注册并持对应角色（正负用例关注缺项/权限/门禁，而非未注册）
      for (String id : Task.distinct(task.proposition.annotatorIds())) {
        ensureActor(store, id, "PROPOSITION_ANNOTATOR");
      }
      if (task.proposition.adjudicatorId() != null) {
        ensureActor(store, task.proposition.adjudicatorId(), "PROPOSITION_ADJUDICATOR");
      }
      for (String id : Task.distinct(task.relation.annotatorIds())) {
        ensureActor(store, id, "RELATION_ANNOTATOR");
      }
      if (task.relation.adjudicatorId() != null) {
        ensureActor(store, task.relation.adjudicatorId(), "RELATION_ADJUDICATOR");
      }
    }
    task.status = g.path("taskStatus").asText("DRAFT");
    if ("PUBLISHED".equals(task.status)) {
      task.publishedAt = "2026-12-19T00:00:00Z";
      task.configLocked = true;
    }
    task.revision = 1;
    if (g.path("taskArchived").asBoolean(false)) {
      task.archived = true;
      task.archivedAt = "2026-12-20T00:00:00Z";
      task.archivedBy = task.createdBy;
    }
    store.putTask(task);
    // v1.14（FR-F16-09 / NC-66~68）：按任务归档用例可由 given.taskWorks 预先落工作项（附可选逐角色分配）
    JsonNode taskWorks = g.path("taskWorks");
    if (taskWorks.isArray()) {
      for (JsonNode tw : taskWorks) {
        String wid = tw.path("workId").asText();
        WorkItem w = new WorkItem(wid, tw.path("state").asText("PENDING_CUT"));
        w.taskId = task.id;
        w.docId = tw.path("docId").asText("doc_001");
        w.dRev = "D-01";
        w.gRev = task.guideRevisionId == null ? "G-01" : task.guideRevisionId;
        w.advanceMode = task.advanceMode;
        JsonNode assign = tw.path("assign");
        if (assign.isObject()) {
          assign
              .fields()
              .forEachRemaining(
                  e -> {
                    for (JsonNode idn : e.getValue()) {
                      w.assigned(e.getKey()).add(idn.asText());
                      ensureActor(store, idn.asText(), e.getKey());
                    }
                  });
        }
        store.putWork(w);
        task.workIds.add(wid);
      }
    }
  }

  private static TaskConfigCodec.Round seedRound(JsonNode node) {
    List<String> annotators = new ArrayList<>();
    for (JsonNode id : node.path("annotatorIds")) {
      annotators.add(id.asText());
    }
    String adjudicator =
        node.hasNonNull("adjudicatorId") ? node.get("adjudicatorId").asText() : null;
    boolean ack = node.path("coAssignmentAcknowledged").asBoolean(false);
    return new TaskConfigCodec.Round(annotators, adjudicator, ack);
  }

  private static Set<String> systemPermissions(JsonNode g) {
    Set<String> perms = new LinkedHashSet<>();
    for (JsonNode p : g.path("systemPermissions")) {
      perms.add(p.asText());
    }
    return perms;
  }

  private static List<String> roles(JsonNode g, String path) {
    List<String> roles = new ArrayList<>();
    if (g.has("actorRoles")) {
      for (JsonNode r : g.get("actorRoles")) {
        roles.add(r.asText());
      }
    }
    if (!roles.isEmpty()) {
      return roles;
    }
    // 用例未给 actorRoles 时按路径语义取默认角色（与 negative-cases.json 各条意图一致）
    if (path.contains("/freeze") || path.contains("/cut-verify-pass")) {
      return List.of("PROPOSITION_ADJUDICATOR");
    }
    if (path.contains("/finalize")) {
      return List.of("RELATION_ADJUDICATOR");
    }
    if (path.contains("/advance-confirm")) {
      return List.of("PROPOSITION_ADJUDICATOR");
    }
    if (path.contains("/reopen-requests")) {
      if (path.endsWith("/approve")) {
        return List.of("TASK_CREATOR");
      }
      if (path.endsWith("/execute")) {
        return List.of("PROPOSITION_ADJUDICATOR");
      }
      return List.of("RELATION_ADJUDICATOR");
    }
    if (path.contains("/drafts/d_rel") || path.contains("/relations")) {
      return List.of("RELATION_ANNOTATOR");
    }
    if (path.contains("/drafts/d_prop")) {
      return List.of("PROPOSITION_ANNOTATOR");
    }
    if (path.contains("/exports")) {
      return List.of("RELATION_ADJUDICATOR");
    }
    if (path.startsWith("/works/")) {
      return List.of("PROPOSITION_ANNOTATOR");
    }
    if (path.startsWith("/tasks")) {
      return List.of("TASK_CREATOR");
    }
    if (path.startsWith("/releases/")) {
      return List.of("STUDENT");
    }
    if (path.startsWith("/audit-events")) {
      return List.of("TASK_CREATOR");
    }
    return List.of("PROPOSITION_ANNOTATOR");
  }

  private static WorkItem seedWork(
      JsonNode c,
      JsonNode g,
      String workId,
      String path,
      List<String> roles,
      PlatformStore store,
      PlatformKernel kernel) {
    String id = c.path("id").asText();
    String state;
    if (g.has("state")) {
      state = g.get("state").asText();
    } else if (g.path("priorReceiptExists").asBoolean(false)
        && g.path("sameRequestHash").asBoolean(false)
        && path.contains("/freeze")) {
      // NC-14：冻结已成功（回执已存在）后的当前状态是待关系标注，用来证明重放在状态门禁之前
      state = "PENDING_RELATION_ANNOTATION";
    } else if (path.contains("/freeze")) {
      state = "PENDING_PROPOSITION_ADJUDICATION";
    } else if (path.contains("/finalize")) {
      state = "PENDING_RELATION_ADJUDICATION";
    } else if (path.contains("/cut-verify-pass")) {
      state = "CUT_VERIFYING";
    } else if (path.contains("/reopen-requests")) {
      state = "PENDING_RELATION_ANNOTATION";
    } else if (path.contains("/drafts/d_rel") || path.contains("/relations")) {
      state = "PENDING_RELATION_ANNOTATION";
    } else if (path.contains("/drafts/d_prop")) {
      state = "PENDING_ELEMENT_ANNOTATION";
    } else if (path.contains("/exports")) {
      state = "FINALIZED";
    } else {
      state = "PENDING_ELEMENT_ANNOTATION";
    }

    WorkItem work = new WorkItem(workId, state);

    int required = g.has("required") ? g.get("required").asInt() : 2;
    int submitted;
    if (g.has("submitted")) {
      submitted = g.get("submitted").asInt();
    } else if (state.equals("PENDING_PROPOSITION_ADJUDICATION")
        || state.equals("PENDING_RELATION_ADJUDICATION")) {
      submitted = required;
    } else {
      submitted = 0;
    }
    work.requiredProposition = required;
    work.requiredRelation = required;
    work.submittedProposition = submitted;
    work.submittedRelation = submitted;
    if (g.has("archivedPRev") && !g.get("archivedPRev").isNull()) {
      work.archivedPRev = g.get("archivedPRev").asText();
    }
    if (g.has("pRevSequence")) {
      work.pRevSequence = g.get("pRevSequence").asInt();
    }
    if (g.has("priorSubmitter") && !g.get("priorSubmitter").isNull()) {
      work.propositionSubmitters.add(g.get("priorSubmitter").asText());
    }
    if (g.has("priorRelationSubmitter") && !g.get("priorRelationSubmitter").isNull()) {
      work.relationSubmitters.add(g.get("priorRelationSubmitter").asText());
    }
    if (g.has("priorSubmissionDraft") && !g.get("priorSubmissionDraft").isNull()) {
      work.propositionSubmissionDrafts.add(g.get("priorSubmissionDraft").asText());
    }
    if (g.has("priorRelationSubmissionDraft") && !g.get("priorRelationSubmissionDraft").isNull()) {
      work.relationSubmissionDrafts.add(g.get("priorRelationSubmissionDraft").asText());
      work.relationSubmissionHistory.add(g.get("priorRelationSubmissionDraft").asText());
    }

    if (g.has("activePRev")) {
      work.activePRev = g.get("activePRev").isNull() ? null : g.get("activePRev").asText();
    } else if (state.equals("PENDING_RELATION_ANNOTATION")
        || state.equals("PENDING_RELATION_ADJUDICATION")
        || state.equals("FINALIZED")) {
      work.activePRev = "P-03";
    }
    if (g.has("rRev")) {
      work.rRev = g.get("rRev").isNull() ? null : g.get("rRev").asText();
    } else if (state.equals("FINALIZED")) {
      work.rRev = "R-01";
    }

    for (JsonNode f : g.path("subFlags")) {
      work.subFlags.add(f.asText());
    }
    if (g.has("advanceMode")) {
      work.advanceMode = g.get("advanceMode").asText();
    }

    boolean assignedToActor = !g.has("assignedToActor") || g.get("assignedToActor").asBoolean();
    for (String role : roles) {
      if (assignedToActor) {
        work.assigned(role).add(ACTOR_ID);
      } else {
        work.assigned(role).add(OTHER_ACTOR_ID);
      }
    }
    if (!roles.contains("TASK_CREATOR")) {
      work.assigned("TASK_CREATOR").add("u_creator");
    }
    // 命题轮始终物化（发布后命题轮人员齐备）
    materializeRound(
        store,
        work,
        "PROPOSITION_ANNOTATOR",
        "PROPOSITION_ADJUDICATOR",
        work.requiredProposition,
        work.submittedProposition,
        g.hasNonNull("priorSubmitter") ? g.get("priorSubmitter").asText() : null,
        work.propositionSubmitters);
    if (g.path("relationStaffRequired").asBoolean(false)) {
      // v1.8（NC-41/42）：任务发布生成的工作项要求冻结前关系轮人员补齐
      work.relationStaffRequired = true;
      work.requiredRelation = 2;
      boolean complete =
          !g.has("relationStaffComplete") || g.get("relationStaffComplete").asBoolean(true);
      work.assigned("RELATION_ANNOTATOR").add(OTHER_ACTOR_ID);
      if (complete) {
        work.assigned("RELATION_ANNOTATOR").add("u_rel_other");
        work.assigned("RELATION_ADJUDICATOR").add("u_rel_adj");
      }
    } else {
      // v1.9：守卫按有效分配（已注册主体 + 对应角色 + 分配）计算应提交人数；
      // 把 given.required / submitted / priorSubmitter 物化为真实分配与已注册人员
      materializeRound(
          store,
          work,
          "RELATION_ANNOTATOR",
          "RELATION_ADJUDICATOR",
          work.requiredRelation,
          work.submittedRelation,
          g.hasNonNull("priorRelationSubmitter") ? g.get("priorRelationSubmitter").asText() : null,
          work.relationSubmitters);
    }
    // 额外分配（如双裁定者负向用例）：role → [userId...]
    JsonNode extra = g.path("extraAssignments");
    if (extra.isObject()) {
      extra
          .fields()
          .forEachRemaining(
              e -> {
                for (JsonNode idNode : e.getValue()) {
                  work.assigned(e.getKey()).add(idNode.asText());
                }
              });
    }
    // 所有已分配人员注册为持有对应角色的主体（未显式声明者）
    for (var entry : work.assignments.entrySet()) {
      for (String uid : entry.getValue()) {
        ensureActor(store, uid, entry.getKey());
      }
    }
    // 物化后按有效分配校正缓存计数（正负用例的 given.required/submitted 与有效分配一致）
    work.requiredProposition = work.assigned("PROPOSITION_ANNOTATOR").size();
    work.submittedProposition = work.propositionSubmitters.size();
    work.requiredRelation = work.assigned("RELATION_ANNOTATOR").size();
    work.submittedRelation = work.relationSubmitters.size();

    // 切割校验上下文（NC-17 / NC-18 / NC-19）
    work.cut.cutCount = g.has("cutCount") ? g.get("cutCount").asInt() : 2;
    if (g.has("medianDenominator") && !g.get("medianDenominator").isNull()) {
      work.cut.medianDenominator = g.get("medianDenominator").asInt();
    }
    if (g.has("diffRate")) {
      work.cut.diffRate = g.get("diffRate").asDouble();
    }
    if (g.has("threshold")) {
      work.cut.threshold = g.get("threshold").asDouble();
    }
    if (g.has("verifyRounds")) {
      work.cut.verifyRounds = g.get("verifyRounds").asInt();
    }
    work.cut.proportionDisputeRaised = g.path("proportionDisputeRaised").asBoolean(false);
    work.cut.recutPerformed = g.path("recutPerformed").asBoolean(false);
    for (JsonNode r : g.path("independentReports")) {
      work.cut.independentReports.add(r.asText());
    }
    if (g.has("adjudicatorUnifiedCut") && !g.get("adjudicatorUnifiedCut").isNull()) {
      work.cut.adjudicatorUnifiedCut = g.get("adjudicatorUnifiedCut").asText();
    }
    if (g.has("adjudicatorBenchmarkCut") && !g.get("adjudicatorBenchmarkCut").isNull()) {
      work.cut.adjudicatorBenchmarkCut = g.get("adjudicatorBenchmarkCut").asText();
    }

    if (work.taskId == null) {
      work.taskId = "t_2026_001";
    }
    if (work.docId == null) {
      work.docId = "doc_001";
    }
    if (g.path("parentTaskArchived").asBoolean(false)) {
      // v1.14（FR-F16-09 / NC-69）：所属任务已归档（只读封存）的工作项
      Task parent = new Task(work.taskId);
      parent.status = "PUBLISHED";
      parent.publishedAt = "2026-12-20T00:00:00Z";
      parent.configLocked = true;
      parent.createdBy = "u_creator";
      parent.archived = true;
      parent.archivedAt = "2026-12-20T00:00:00Z";
      parent.archivedBy = "u_creator";
      parent.workIds.add(work.id);
      store.putTask(parent);
    }
    store.putWork(work);
    seedAdjudicatorRelations(work, g, store);
    // v1.26（issue #102 / NC-87~89）：物化当前有效关系裁定者的关系轮认定记录
    seedRelationAdjudicationRecord(work, g, store, kernel);
    // v1.11：为种子工作项绑定默认命题工作区（T06 真实冻结与关系校验均需要当前冻结快照）
    PropositionTestSupport.attach(store, work);
    return work;
  }

  /**
   * v1.17（FR-F7-08 / NC-80/81）：以 given.adjudicatorRelations 物化当前有效关系裁定者的关系定稿草稿
   * （kind=RELATION、operation=ADJUDICATE_RELATION、boundPRev=activePRev）；未给出即零关系。
   */
  private static void seedAdjudicatorRelations(WorkItem work, JsonNode g, PlatformStore store) {
    JsonNode relations = g.path("adjudicatorRelations");
    if (!relations.isArray()) {
      return;
    }
    String owner =
        g.hasNonNull("adjudicatorDraftOwner")
            ? g.get("adjudicatorDraftOwner").asText()
            : firstEffectiveAdjudicator(work, store);
    String draftId =
        g.hasNonNull("adjudicatorDraftId") ? g.get("adjudicatorDraftId").asText() : "d_adjud_rel";
    Draft draft = new Draft(draftId, work.id, owner, "RELATION", "ADJUDICATE_RELATION");
    draft.content = "seed";
    draft.boundPRev = work.activePRev;
    int seq = 0;
    for (JsonNode r : relations) {
      seq++;
      String relationId =
          r.hasNonNull("relationId") ? r.get("relationId").asText() : String.format("R-%02d", seq);
      List<StoredRelation.Operand> ops = new ArrayList<>();
      int ordinal = 0;
      for (JsonNode op : r.path("operands")) {
        ordinal++;
        ops.add(
            new StoredRelation.Operand(
                op.path("role").asText(),
                op.path("kind").asText(),
                op.path("id").asText(),
                ordinal));
      }
      String expression = r.hasNonNull("expression") ? r.get("expression").asText() : "";
      draft.relations.add(
          new StoredRelation(
              relationId,
              r.path("kind").asText(),
              work.activePRev,
              ops,
              expression,
              List.of(),
              r.hasNonNull("exceptionReason") ? r.get("exceptionReason").asText() : null,
              r.hasNonNull("confirmationReason") ? r.get("confirmationReason").asText() : null,
              seq));
    }
    draft.graphRevision = draft.relations.size();
    draft.graphDirty = !draft.relations.isEmpty();
    store.putDraft(draft);
  }

  /**
   * v1.26（issue #102 / NC-87~89）：以 given.relationAdjudicationRecord 物化当前有效关系裁定者的关系轮认定记录。
   */
  private static void seedRelationAdjudicationRecord(
      WorkItem work, JsonNode g, PlatformStore store, PlatformKernel kernel) {
    JsonNode rec = g.path("relationAdjudicationRecord");
    if (!rec.isObject()) {
      return;
    }
    if (!g.has("adjudicatorRelations")) {
      // @TestFactory 动态用例共享同一内存 store：未给出权威关系草稿时清除前序用例遗留草稿，按零关系语义构造
      List<String> stale =
          store.drafts().values().stream()
              .filter(
                  d ->
                      work.id.equals(d.workId)
                          && "RELATION".equals(d.kind)
                          && "ADJUDICATE_RELATION".equals(d.operation))
              .map(d -> d.id)
              .toList();
      stale.forEach(id -> store.drafts().remove(id));
    }
    String owner = firstEffectiveAdjudicator(work, store);
    List<AdjudicationRecord.Item> items = new ArrayList<>();
    int n = 0;
    for (JsonNode item : rec.path("items")) {
      n++;
      String type = null;
      List<String> operands = new ArrayList<>();
      JsonNode signature = item.path("signature");
      if (signature.isObject()) {
        type = signature.path("type").asText("");
        for (JsonNode op : signature.path("operands")) {
          operands.add(op.asText(""));
        }
      }
      List<String> versionUserIds = new ArrayList<>();
      for (JsonNode u : item.path("versionUserIds")) {
        versionUserIds.add(u.asText());
      }
      AdjudicationRecord.Target target =
          new AdjudicationRecord.Target(
              "RELATION",
              item.path("differenceCode").asText("DIRECTION_OR_TARGET_MISMATCH"),
              null,
              item.hasNonNull("relationId") ? item.get("relationId").asText() : null,
              type == null || type.isBlank() ? null : type,
              type == null || type.isBlank() ? List.of() : operands,
              versionUserIds);
      List<String> clauses = new ArrayList<>();
      for (JsonNode c : item.path("guideClauses")) {
        clauses.add(c.asText());
      }
      if (clauses.isEmpty()) {
        clauses.add("指南 §5.1");
      }
      items.add(
          new AdjudicationRecord.Item(
              item.path("recordId").asText("adj_item_" + n),
              target,
              item.path("method").asText("ADOPT_ANNOTATOR"),
              item.hasNonNull("sourceSubmissionId") ? item.get("sourceSubmissionId").asText() : null,
              null,
              clauses,
              item.path("reason").asText("对照认定"),
              owner,
              "2026-12-24T00:00:00Z"));
    }
    String reportId = store.nextId("cr");
    String digest =
        rec.hasNonNull("reportDigest")
            ? rec.get("reportDigest").asText()
            : CompareBridge.relationReportDigest(kernel, store, work);
    store.putCompareReport(
        new CompareReport(
            reportId,
            work.id,
            work.taskId,
            work.docId,
            "RELATION",
            work.dRev,
            work.gRev,
            "cRev_unified_auto",
            work.activePRev,
            "rel-compare-v1",
            digest,
            "2026-12-24T00:00:00Z",
            owner,
            new LinkedHashMap<>()));
    store.putAdjudicationRecord(
        new AdjudicationRecord(
            rec.path("recordId").asText("adr_rel_seed"),
            work.id,
            "RELATION",
            owner,
            1,
            reportId,
            digest,
            items,
            List.of(),
            "2026-12-24T00:00:00Z"));
  }

  private static String firstEffectiveAdjudicator(WorkItem work, PlatformStore store) {
    for (String id : work.assignedIds("RELATION_ADJUDICATOR")) {
      Actor actor = store.findActor(id).orElse(null);
      if (actor != null && actor.hasRole("RELATION_ADJUDICATOR")) {
        return id;
      }
    }
    return "u_rel_adj";
  }

  private static void ensureActor(PlatformStore store, String userId, String role) {
    if (userId == null || userId.isBlank()) {
      return;
    }
    var existing = store.findActor(userId);
    if (existing.isEmpty()) {
      store.putActor(new Actor(userId, new LinkedHashSet<>(Set.of(role)), null));
      return;
    }
    if (!existing.get().hasRole(role)) {
      Set<String> roles = new LinkedHashSet<>(existing.get().roles());
      roles.add(role);
      store.putActor(new Actor(userId, roles, existing.get().classId()));
    }
  }

  /**
   * 物化单轮人员与提交者（v1.9）：确保有效标注员数 = required、有 1 名有效裁定者，
   * 提交者集合大小 = submitted（priorSubmitter 优先），并注册对应角色主体。
   */
  private static void materializeRound(
      PlatformStore store,
      WorkItem work,
      String annRole,
      String adjRole,
      int required,
      int submitted,
      String priorSubmitter,
      Set<String> submitters) {
    LinkedHashSet<String> ann = new LinkedHashSet<>(work.assigned(annRole));
    if (priorSubmitter != null && !priorSubmitter.isBlank()) {
      ann.add(priorSubmitter);
      submitters.add(priorSubmitter);
    }
    int n = 2;
    while (ann.size() < required) {
      String candidate = (annRole.startsWith("PROPOSITION") ? "u_ann_" : "u_relann_") + n;
      n++;
      if (!ann.contains(candidate)) {
        ann.add(candidate);
      }
    }
    work.assigned(annRole).clear();
    work.assigned(annRole).addAll(ann);
    for (String id : ann) {
      ensureActor(store, id, annRole);
    }
    if (work.assigned(adjRole).isEmpty()) {
      work.assigned(adjRole).add(annRole.startsWith("PROPOSITION") ? "u_adj_prop" : "u_rel_adj");
    }
    for (String id : work.assigned(adjRole)) {
      ensureActor(store, id, adjRole);
    }
    // 提交者：prior 优先，其后按标注员顺序补足到 submitted
    int want = Math.max(0, Math.min(submitted, ann.size()));
    if (submitters.size() < want) {
      java.util.List<String> ordered = new ArrayList<>();
      if (priorSubmitter != null && ann.contains(priorSubmitter)) {
        ordered.add(priorSubmitter);
      }
      for (String id : ann) {
        if (!ordered.contains(id)) {
          ordered.add(id);
        }
      }
      for (String id : ordered) {
        if (submitters.size() >= want) {
          break;
        }
        submitters.add(id);
      }
    }
  }

  private static void seedDraft(
      WorkItem work, JsonNode g, String draftId, List<String> roles, PlatformStore store) {
    String kind = draftId.contains("rel") ? "RELATION" : "PROPOSITION";
    String operation;
    if (kind.equals("PROPOSITION")) {
      // 裁定者本人的命题裁定草稿走 ADJUDICATE_PROPOSITION；标注员个人草稿走 ANNOTATE_PROPOSITION
      operation =
          roles.contains("PROPOSITION_ADJUDICATOR") && !roles.contains("PROPOSITION_ANNOTATOR")
              ? "ADJUDICATE_PROPOSITION"
              : "ANNOTATE_PROPOSITION";
    } else {
      operation =
          roles.contains("RELATION_ADJUDICATOR") && !roles.contains("RELATION_ANNOTATOR")
              ? "ADJUDICATE_RELATION"
              : "ANNOTATE_RELATION";
    }
    Draft draft = new Draft(draftId, work.id, ACTOR_ID, kind, operation);
    if (g.has("draftOwner") && !g.get("draftOwner").isNull()) {
      draft.ownerId = g.get("draftOwner").asText();
    }
    draft.revision = g.path("etagStale").asBoolean(false) ? 2 : 1;
    draft.submitted = g.path("draftSubmitted").asBoolean(false);
    if ("RELATION".equals(kind)) {
      // 关系草稿服务端绑定 pRev：用例可显式给 draftBoundPRev（如旧基准 P-03），否则按当前活跃 pRev 绑定
      draft.boundPRev =
          g.hasNonNull("draftBoundPRev")
              ? g.get("draftBoundPRev").asText()
              : work.activePRev;
    }
    draft.graphRevision = g.has("draftGraphRevision") ? g.get("draftGraphRevision").asLong() : 0L;
    draft.graphDirty = g.path("draftGraphDirty").asBoolean(false);
    if (g.path("draftGraphReviewed").asBoolean(false)
        || g.has("draftGraphReviewedRevision")) {
      draft.graphRefreshedRevision = draft.graphRevision;
      draft.graphReviewedRevision =
          g.has("draftGraphReviewedRevision")
              ? g.get("draftGraphReviewedRevision").asLong()
              : draft.graphRevision;
      draft.graphReviewedBy = ACTOR_ID;
      draft.graphReviewedAt = "2026-12-22T00:00:00Z";
    }
    if ("RELATION".equals(kind) && g.path("draftRelations").isArray()) {
      int seq = 0;
      for (JsonNode r : g.path("draftRelations")) {
        seq++;
        String relationId =
            r.hasNonNull("relationId") ? r.get("relationId").asText() : String.format("R-%02d", seq);
        List<StoredRelation.Operand> ops = new ArrayList<>();
        int ordinal = 0;
        for (JsonNode op : r.path("operands")) {
          ordinal++;
          ops.add(
              new StoredRelation.Operand(
                  op.path("role").asText(),
                  op.path("kind").asText(),
                  op.path("id").asText(),
                  ordinal));
        }
        draft.relations.add(
            new StoredRelation(
                relationId,
                r.path("kind").asText(),
                draft.boundPRev,
                ops,
                r.path("expression").asText(""),
                List.of(),
                r.hasNonNull("exceptionReason") ? r.get("exceptionReason").asText() : null,
                r.hasNonNull("confirmationReason") ? r.get("confirmationReason").asText() : null,
                seq));
      }
      if (!g.has("draftGraphRevision")) {
        draft.graphRevision = draft.relations.size();
      }
    }
    draft.content = "seed";
    store.putDraft(draft);
  }
}
