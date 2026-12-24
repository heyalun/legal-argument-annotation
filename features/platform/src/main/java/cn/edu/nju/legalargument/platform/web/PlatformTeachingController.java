package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.TeachingGrant;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 教学域班级成员授予管理写入口（v1.27，设计 §6.4 POST /grants、/grants/{id}/revoke；UC V1.1 §5.3 UC04）。
 *
 * <p>授予须目标班级任课教师且仍持当前 TEACHER 角色；同一 (groupId, userId, scope) 可并存多条独立授予；
 * 撤回仅限原授予人且只影响指定 grantId，其他独立授予与历史保留。授予/撤回即时影响有效班级成员资格并写入
 * PERSONNEL_CHANGE 审计（before/after 含授予视图与 classMemberActive），拒绝零副作用。
 */
@RestController
@RequestMapping("/api/v1/teaching")
public class PlatformTeachingController {

  private static final String ACTION_GRANT = "GRANT_CLASS_MEMBER";
  private static final String ACTION_REVOKE = "REVOKE_CLASS_MEMBER";
  private static final String SCOPE_CLASS_MEMBER = "CLASS_MEMBER";
  private static final int MAX_ID_LENGTH = 128;
  private static final int MAX_REASON_LENGTH = 500;
  private static final Set<String> CREATE_FIELDS = Set.of("groupId", "userId", "scope", "reason");
  private static final Set<String> REVOKE_FIELDS = Set.of("reason");

  private final PlatformKernel kernel;
  private final PlatformStore store;

  public PlatformTeachingController(PlatformKernel kernel, PlatformStore store) {
    this.kernel = kernel;
    this.store = store;
  }

  @PostMapping("/grants")
  public ResponseEntity<?> createGrant(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = ACTION_GRANT;
    String collection = "grants";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, collection, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTeacherRole(actor, action, collection);
    JsonNode payload = kernel.validatePayload(rawBody);
    GrantCreateInput input = parseCreate(payload);
    ClassGroup group = kernel.requireTaughtClass(actor, input.groupId(), action);
    validateGrantee(input.userId(), group.groupId());

    String now = Instant.now().toString();
    String grantId = store.nextId("grant");
    TeachingGrant grant =
        new TeachingGrant(
            grantId,
            input.groupId(),
            input.userId(),
            SCOPE_CLASS_MEMBER,
            actor.id(),
            now,
            true,
            null,
            null,
            input.reason(),
            null,
            1);
    store.putGrant(grant);
    activateMembership(grant.groupId(), grant.userId());
    boolean memberActive = store.isActiveClassMember(grant.groupId(), grant.userId());
    Map<String, Object> view = grantView(grant, memberActive);
    kernel.recordAudit(
        actor,
        "GRANT",
        grantId,
        "授予班级成员资格（" + grant.groupId() + " → " + grant.userId() + "）",
        "PERSONNEL_CHANGE",
        null,
        view);
    kernel.recordSuccess(actor, action, collection, idemKey, requestHash, 200, view, grant.revision());
    return kernel.jsonOk(view);
  }

  @PostMapping("/grants/{grantId}/revoke")
  public ResponseEntity<?> revokeGrant(
      @PathVariable String grantId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    TeachingGrant existing = store.grant(grantId);
    if (existing == null || !Objects.equals(existing.grantedBy(), actor.id())) {
      throw new ApiException("NOT_VISIBLE");
    }
    String action = ACTION_REVOKE;
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, grantId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTeacherRole(actor, action, grantId);
    if (!existing.active()) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "grantId", grantId, "该授予已撤回，不能重复撤回", "active")),
          "该授予已撤回，不能重复撤回");
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    String revocationReason = parseRevokeReason(payload);
    boolean beforeActive = store.isActiveClassMember(existing.groupId(), existing.userId());
    Map<String, Object> before = grantView(existing, beforeActive);
    String now = Instant.now().toString();
    TeachingGrant revoked =
        new TeachingGrant(
            existing.grantId(),
            existing.groupId(),
            existing.userId(),
            existing.scope(),
            existing.grantedBy(),
            existing.grantedAt(),
            false,
            actor.id(),
            now,
            existing.reason(),
            revocationReason,
            existing.revision() + 1);
    store.putGrant(revoked);
    boolean afterActive = recomputeMembership(revoked);
    Map<String, Object> after = grantView(revoked, afterActive);
    kernel.recordAudit(
        actor,
        "REVOKE",
        grantId,
        "撤回班级成员授予（仅影响本条授予 " + existing.groupId() + " → " + existing.userId() + "）",
        "PERSONNEL_CHANGE",
        before,
        after);
    kernel.recordSuccess(
        actor, action, grantId, idemKey, requestHash, 200, after, revoked.revision());
    return kernel.jsonOk(after);
  }

  private void activateMembership(String groupId, String userId) {
    ClassMember member = store.classMember(groupId, userId);
    if (member == null) {
      store.putClassMember(new ClassMember(groupId, userId, true, false));
    } else if (!member.externallyInitialized()) {
      store.putClassMember(new ClassMember(groupId, userId, true, false));
    }
  }

  private boolean recomputeMembership(TeachingGrant grant) {
    boolean hasActiveGrant = store.hasActiveGrant(grant.groupId(), grant.userId());
    ClassMember member = store.classMember(grant.groupId(), grant.userId());
    if (member != null && !member.externallyInitialized()) {
      store.putClassMember(
          new ClassMember(grant.groupId(), grant.userId(), hasActiveGrant, false));
    }
    return store.isActiveClassMember(grant.groupId(), grant.userId());
  }

  private void validateGrantee(String userId, String groupId) {
    Actor target = store.findActor(userId).orElse(null);
    if (target == null
        || !target.hasRole(PlatformKernel.STUDENT_ROLE)
        || !Objects.equals(target.classId(), groupId)) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "userId",
                  userId,
                  "受权人须为已注册且持 STUDENT 角色、classId 与目标班级一致的主体",
                  groupId)));
    }
  }

  private static GrantCreateInput parseCreate(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, CREATE_FIELDS);
    String groupId = requiredText(payload, "groupId");
    String userId = requiredText(payload, "userId");
    String scope = parseScope(payload);
    String reason = optionalReason(payload);
    return new GrantCreateInput(groupId, userId, scope, reason);
  }

  private static String parseRevokeReason(JsonNode payload) {
    if (payload == null) {
      return null;
    }
    requireObject(payload);
    checkKnownFields(payload, REVOKE_FIELDS);
    return optionalReason(payload);
  }

  private static void requireObject(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw invalidOperand("body", "请求体须为 JSON 对象", "object");
    }
  }

  private static void checkKnownFields(JsonNode payload, Set<String> known) {
    Iterator<String> names = payload.fieldNames();
    while (names.hasNext()) {
      String field = names.next();
      if (!known.contains(field)) {
        throw invalidOperand(field, "未知字段：" + field, "contract");
      }
    }
  }

  private static String requiredText(JsonNode payload, String field) {
    JsonNode node = payload.get(field);
    if (node == null || !node.isTextual()) {
      throw invalidOperand(field, field + " 必填且须为字符串", "non-blank string");
    }
    String value = node.asText().trim();
    if (value.isEmpty() || value.length() > MAX_ID_LENGTH) {
      throw invalidOperand(
          field, field + " 须为非空白且不超过 " + MAX_ID_LENGTH + " 字符的字符串", "non-blank string");
    }
    return value;
  }

  private static String parseScope(JsonNode payload) {
    if (!payload.has("scope")) {
      return SCOPE_CLASS_MEMBER;
    }
    JsonNode node = payload.get("scope");
    if (!node.isTextual() || !SCOPE_CLASS_MEMBER.equals(node.asText())) {
      throw invalidOperand("scope", "scope 仅支持 CLASS_MEMBER", SCOPE_CLASS_MEMBER);
    }
    return SCOPE_CLASS_MEMBER;
  }

  private static String optionalReason(JsonNode payload) {
    if (!payload.has("reason") || payload.get("reason").isNull()) {
      return null;
    }
    JsonNode node = payload.get("reason");
    if (!node.isTextual()) {
      throw invalidOperand("reason", "reason 须为字符串", "string");
    }
    String value = node.asText().trim();
    if (value.isEmpty() || value.length() > MAX_REASON_LENGTH) {
      throw invalidOperand(
          "reason",
          "reason 须为非空白且不超过 " + MAX_REASON_LENGTH + " 字符的字符串",
          "non-blank string");
    }
    return value;
  }

  private static ApiException invalidOperand(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }

  private static Map<String, Object> grantView(TeachingGrant grant, boolean classMemberActive) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("grantId", grant.grantId());
    view.put("groupId", grant.groupId());
    view.put("userId", grant.userId());
    view.put("scope", grant.scope());
    view.put("grantedBy", grant.grantedBy());
    view.put("grantedAt", grant.grantedAt());
    view.put("active", grant.active());
    view.put("revokedBy", grant.revokedBy());
    view.put("revokedAt", grant.revokedAt());
    view.put("reason", grant.reason());
    view.put("revocationReason", grant.revocationReason());
    view.put("revision", grant.revision());
    view.put("etag", grant.etag());
    view.put("classMemberActive", classMemberActive);
    return view;
  }

  private record GrantCreateInput(String groupId, String userId, String scope, String reason) {}
}
