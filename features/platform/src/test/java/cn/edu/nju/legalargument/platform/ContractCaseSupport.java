package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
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
 * actorRoles / assignedToActor / sameClass / etagStale / priorReceiptExists / sameKey /
 * sameRequestHash / diffRate / threshold / verifyRounds / proportionDisputeRaised /
 * adjudicatorUnifiedCut / cutCount / medianDenominator / independentReports / recutPerformed /
 * adjudicatorBenchmarkCut）逐项落进内存存储；未给出的按路径语义取合理默认（见各 if 分支注释）。
 */
final class ContractCaseSupport {

  static final String ACTOR_ID = "u_actor";
  static final String OTHER_ACTOR_ID = "u_other";
  static final String DEFAULT_WORK_ID = "w_2026_001";

  private static final Pattern WORK_IN_PATH = Pattern.compile("^/works/([^/]+)");
  private static final Pattern DRAFT_IN_PATH = Pattern.compile("^/works/[^/]+/drafts/([^/]+)");
  private static final Pattern RELEASE_IN_PATH = Pattern.compile("^/releases/([^/]+)");

  private ContractCaseSupport() {}

  record Prepared(
      String workId,
      String draftId,
      String targetId,
      MockHttpServletRequestBuilder request,
      PlatformStore.Snapshot before,
      String seededResponseJson) {}

  static Prepared prepare(JsonNode c, PlatformStore store, com.fasterxml.jackson.databind.ObjectMapper mapper) {
    String id = c.path("id").asText();
    JsonNode g = c.path("given");
    JsonNode w = c.path("when");
    String method = w.path("method").asText();
    String path = w.path("path").asText();
    List<String> roles = roles(g, path);

    boolean sameClass = !g.has("sameClass") || g.get("sameClass").asBoolean();
    String actorClass = "CLASS_A";
    store.putActor(new Actor(ACTOR_ID, new LinkedHashSet<>(roles), actorClass));

    String workId = null;
    String draftId = null;
    String targetId = null;

    Matcher rm = RELEASE_IN_PATH.matcher(path);
    if (rm.find()) {
      String releaseId = rm.group(1);
      targetId = releaseId;
      store.putRelease(new Release(releaseId, sameClass ? "CLASS_A" : "CLASS_B", "练习"));
    } else {
      Matcher wm = WORK_IN_PATH.matcher(path);
      workId = wm.find() ? wm.group(1) : DEFAULT_WORK_ID;
      targetId = workId;
      WorkItem work = seedWork(c, g, workId, path, roles, store);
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

    String body = (method.equals("POST") || method.equals("PUT")) ? "{\"case\":\"" + id + "\"}" : "";
    if (w.has("body")) {
      try {
        body = mapper.writeValueAsString(w.get("body"));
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
    if (g.path("priorReceiptExists").asBoolean(false) && workId != null) {
      idemKey = "idem-" + id;
      String key = idemKey;
      boolean sameHash = g.path("sameRequestHash").asBoolean(false);
      String hash =
          sameHash
              ? RequestHasher.hash(method, url, body)
              : RequestHasher.hash(method, url, "{\"different\":true}");
      seededResponseJson =
          sameHash
              ? "{\"workId\":\""
                  + workId
                  + "\",\"state\":\"PENDING_RELATION_ANNOTATION\",\"pRev\":\"P-03\",\"revision\":7}"
              : "{}";
      store.putReceipt(
          new Receipt(
              ACTOR_ID,
              "FREEZE_PROPOSITION",
              workId,
              key,
              hash,
              200,
              seededResponseJson,
              workId,
              7));
    } else if (declaredHeaders.contains("Idempotency-Key")) {
      idemKey = "idem-" + id;
    }

    if (declaredHeaders.contains("If-Match")) {
      if (id.equals("NC-14")) {
        // 故意用过期 ETag：若回执重放发生在步骤 6 之后就会 412，用例要求步骤 3 直接重放
        ifMatch = "stale-etag";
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

    return new Prepared(workId, draftId, targetId, builder, store.snapshot(), seededResponseJson);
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
    if (path.startsWith("/releases/")) {
      return List.of("STUDENT");
    }
    if (path.startsWith("/audit-events")) {
      return List.of("TASK_CREATOR");
    }
    return List.of("PROPOSITION_ANNOTATOR");
  }

  private static WorkItem seedWork(
      JsonNode c, JsonNode g, String workId, String path, List<String> roles, PlatformStore store) {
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

    store.putWork(work);
    return work;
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
    draft.content = "seed";
    store.putDraft(draft);
  }
}
