package cn.edu.nju.legalargument.platform.kernel;

import static cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Kind.*;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Kind;
import cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Message;
import cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Quote;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

@Service
public class TaskDiscussions {
  private static final Map<String, String> FEEDBACK_TYPES = Map.of(
      "DOCUMENT", "文书内容显示异常", "ASSIGNMENT", "需要核对任务分配", "ACCESS", "操作权限异常");
  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final DiscussionSource source;

  public TaskDiscussions(PlatformKernel kernel, PlatformStore store, DiscussionSource source) {
    this.kernel = kernel;
    this.store = store;
    this.source = source;
  }

  private record Scope(WorkItem work, DiscussionPolicy policy) {}

  private record Access(Task task, Actor actor, boolean owner, Map<String, Scope> scopes) {
    boolean allowed() {
      return owner || !scopes.isEmpty();
    }

    boolean announce() {
      return owner && !task.archived && scopes.values().stream().noneMatch(s -> s.policy.independentAuthor());
    }

    Scope require(String id) {
      if (id == null || !scopes.containsKey(id)) throw new ApiException("NOT_VISIBLE");
      return scopes.get(id);
    }

    TopicView project(TaskDiscussion topic) {
      if (topic.kind() == NOTICE) return new TopicView(topic, topic.etag(), "NOTICE", false, false);
      Scope scope = scopes.get(topic.workId());
      if (scope == null || !scope.policy.visible(topic)) return null;
      boolean open = topic.resolution() == null && !task.archived && scope.policy.current(topic);
      return new TopicView(topic, topic.etag(), open ? "OPEN" : topic.resolution() != null ? "RESOLVED" : "CLOSED",
          open && scope.policy.canReply(topic), open && scope.policy.canResolve(topic));
    }
  }

  public record TopicView(TaskDiscussion topic, String etag, String status, boolean canReply, boolean canResolve) {}

  private Access access(Actor actor, Task task) {
    boolean owner = actor.id().equals(task.createdBy) && actor.hasRole("TASK_CREATOR");
    var scopes = new LinkedHashMap<String, Scope>();
    if ("PUBLISHED".equals(task.status)) {
      for (String id : task.workIds) {
        WorkItem work = store.work(id);
        if (work == null || !task.id.equals(work.taskId)) continue;
        var policy = new DiscussionPolicy(kernel, actor, work, owner);
        if (policy.participant()) scopes.put(id, new Scope(work, policy));
      }
    }
    return new Access(task, actor, owner, scopes);
  }

  private Access authorized(Actor actor, String taskId) {
    Access access = access(actor, kernel.visibleTask(actor, taskId));
    if (!access.allowed()) throw new ApiException("NOT_VISIBLE");
    return access;
  }

  public Map<String, Long> counts(String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    var result = new LinkedHashMap<String, Long>();
    for (Task task : store.tasks().values()) {
      if (task.archived || task.discussions.isEmpty() || !kernel.taskVisibleTo(actor, task)) continue;
      Access access = access(actor, task);
      if (!access.allowed()) continue;
      long count = task.discussions.stream().map(access::project)
          .filter(v -> v != null && v.status.equals("OPEN")).count();
      if (count > 0) result.put(task.id, count);
    }
    return result;
  }

  public Object board(String actorHeader, String taskId) {
    Access access = authorized(kernel.authenticate(actorHeader), taskId);
    Task task = access.task;
    var works = new ArrayList<Map<String, Object>>();
    for (Scope scope : access.scopes.values()) {
      WorkItem w = scope.work;
      var doc = task.documents.stream()
          .filter(d -> Objects.equals(d.docId(), w.docId) && Objects.equals(d.dRev(), w.dRev))
          .findFirst().orElse(null);
      works.add(kernel.okBody("workId", w.id, "docId", w.docId, "dRev", w.dRev,
          "title", doc == null ? null : doc.title(), "caseNo", doc == null ? null : doc.caseNo(),
          "state", w.state, "etag", w.etag(), "canStart", task.archived ? null : scope.policy.canStart(),
          "canFeedback", !access.owner && !task.archived));
    }
    var topics = task.discussions.stream().map(access::project).filter(Objects::nonNull).toList();
    return kernel.okBody("taskId", task.id, "name", task.name, "etag", task.etag(), "archived", task.archived,
        "canAnnounce", access.announce(), "works", works, "topics", topics);
  }

  public Object source(String actorHeader, String taskId, String workId) {
    return source.read(authorized(kernel.authenticate(actorHeader), taskId).require(workId).work);
  }

  public enum Action { START_DISCUSSION, REPLY_DISCUSSION, RESOLVE_DISCUSSION }

  public ResponseEntity<?> write(String actorHeader, String taskId, String topicId, Action action,
      String ifMatch, String key, String uri, String rawBody) {
    Actor actor = kernel.authenticate(actorHeader);
    Task task = kernel.visibleTask(actor, taskId);
    synchronized (task) {
      Access access = authorized(actor, taskId);
      TopicView existing = topicId == null ? null : task.discussions.stream()
          .filter(t -> t.id().equals(topicId)).findFirst().map(access::project)
          .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
      JsonNode body = kernel.validatePayload(rawBody);
      if (body == null || !body.isObject()) throw invalid("请填写讨论内容。");
      // Replaying a start receipt must not reveal a topic id after assignment revocation.
      if (existing == null && body.has("workId")) access.require(body.get("workId").asText(null));
      String objectId = existing == null ? taskId : topicId;
      String hash = RequestHasher.hash("POST", uri, rawBody);
      var prior = kernel.checkIdempotency(actor, action.name(), objectId, key, hash);
      if (prior != null) return kernel.replay(prior);
      if (task.archived) throw new ApiException("STAGE_CLOSED", "任务已归档，讨论区只读。");
      TaskDiscussion updated;
      if (action == Action.START_DISCUSSION) {
        updated = start(access, body, ifMatch);
      } else {
        if (!existing.status.equals("OPEN")) throw new ApiException("STAGE_CLOSED", "此讨论已结束。");
        boolean replying = action == Action.REPLY_DISCUSSION;
        if (!(replying ? existing.canReply : existing.canResolve)) throw new ApiException("SCOPE_DENIED");
        kernel.requireIfMatch(ifMatch, existing.etag);
        updated = respond(access, existing.topic, body, replying);
      }
      var next = new ArrayList<>(task.discussions);
      if (existing != null) next.remove(existing.topic);
      next.add(0, updated);
      task.discussions = List.copyOf(next);
      var response = kernel.okBody("topicId", updated.id(), "revision", updated.revision());
      kernel.recordAudit(actor, action.name(), updated.id(), "任务讨论", "OTHER",
          existing == null ? null : existing.topic.revision(), updated.revision());
      kernel.recordSuccess(actor, action.name(), objectId, key, hash, 200, response, updated.revision());
      return kernel.jsonOk(response);
    }
  }

  private TaskDiscussion start(Access access, JsonNode body, String ifMatch) {
    Kind kind;
    try {
      kind = Kind.valueOf(body.path("kind").asText(""));
    } catch (IllegalArgumentException ex) {
      throw invalid("请选择讨论类型。");
    }
    if (kind == NOTICE) {
      if (!access.announce()) throw new ApiException("SCOPE_DENIED", "当前身份不能发布任务公告。");
      kernel.requireIfMatch(ifMatch, access.task.etag());
      only(body, "kind", "text");
      return create(access, kind, null, "任务公告", text(body, "text", 2000), null);
    }
    Scope scope = access.require(body.path("workId").asText(null));
    if (kind == FEEDBACK) {
      if (access.owner) throw new ApiException("SCOPE_DENIED");
      kernel.requireIfMatch(ifMatch, scope.work.etag());
      only(body, "kind", "workId", "reason");
      String title = FEEDBACK_TYPES.get(body.path("reason").asText(""));
      if (title == null) throw invalid("请从列表中选择反馈事项。");
      return create(access, kind, scope, title, "请任务创建者协助核查此文书。", null);
    }
    if (scope.policy.canStart() != kind) {
      throw new ApiException("SCOPE_DENIED", "当前阶段或身份尚不能发起这类讨论，请刷新查看。");
    }
    kernel.requireIfMatch(ifMatch, scope.work.etag());
    only(body, "kind", "workId", "title", "text", "quote");
    Quote quote = null;
    if (body.has("quote")) {
      JsonNode range = body.get("quote");
      only(range, "dRev", "start16", "end16");
      if (!range.path("start16").isInt() || !range.path("end16").isInt() || !range.path("dRev").isTextual()) {
        throw invalid("请重新选择原文。");
      }
      quote = source.quote(scope.work, range.get("dRev").textValue(),
          range.get("start16").intValue(), range.get("end16").intValue());
    }
    return create(access, kind, scope, text(body, "title", 80), text(body, "text", 2000), quote);
  }

  private TaskDiscussion create(Access access, Kind kind, Scope scope, String title, String text, Quote quote) {
    String id = kernel.nextId("topic");
    String role = scope == null ? "任务创建者" : scope.policy.role(kind);
    return new TaskDiscussion(id, kind, scope == null ? null : scope.work.id,
        scope == null ? null : scope.policy.roundRef(kind), title,
        message(access, role, text), quote, List.of(), null, null);
  }

  private TaskDiscussion respond(Access access, TaskDiscussion topic, JsonNode body, boolean replying) {
    String role = access.require(topic.workId()).policy.role(topic.kind());
    if (replying) {
      only(body, "text");
      return topic.reply(message(access, role, text(body, "text", 2000)));
    }
    if (topic.kind() == FEEDBACK) {
      only(body);
      return topic.resolve(message(access, role, "已处理该反馈。"), null);
    }
    if (body.has("acceptedReplyId")) {
      only(body, "acceptedReplyId");
      String id = text(body, "acceptedReplyId", 120);
      if (topic.replies().stream().noneMatch(r -> r.id().equals(id))) throw invalid("请选择本话题中的回复。");
      return topic.resolve(message(access, role, "已采纳此回复。"), id);
    }
    only(body, "text");
    return topic.resolve(message(access, role, text(body, "text", 2000)), null);
  }

  private Message message(Access access, String role, String text) {
    return new Message(kernel.nextId("msg"), access.actor.id(), role, text, Instant.now().toString());
  }

  private static void only(JsonNode body, String... fields) {
    if (!body.isObject()) throw invalid("请检查提交的内容。");
    var names = body.fieldNames();
    var allowed = Set.of(fields);
    while (names.hasNext()) {
      if (!allowed.contains(names.next())) throw invalid("提交中包含当前操作不支持的内容。");
    }
  }

  private static String text(JsonNode body, String name, int limit) {
    JsonNode field = body.path(name);
    String value = field.isTextual() ? field.textValue().strip() : "";
    if (value.isBlank() || value.length() > limit || value.codePoints().anyMatch(c ->
          c >= 0xd800 && c <= 0xdfff || Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
      throw invalid("请填写有效内容，长度不超过 " + limit + " 字。");
    }
    return value;
  }

  private static ApiException invalid(String message) {
    return new ApiException("VALIDATION_FAILED", message);
  }
}
