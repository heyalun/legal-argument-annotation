package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.contract.ContractCatalog;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuthSessionStore;
import cn.edu.nju.legalargument.platform.kernel.PasswordHasher;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员账号创建与维护入口（v1.29，FR-F14-09、设计 §8.4.1；R-ROLE-09、V-13）。
 *
 * <p>列表只读；创建/维护/重置分别要求系统权限 ACCOUNT_MANAGE 与幂等回执，维护/重置另须 If-Match 账号 ETag；
 * 密码仅以 PBKDF2-HMAC-SHA256 加盐哈希保存，明文仅出现在创建/重置请求体中，任何响应、审计与回执不回显；
 * 不提供自助注册；停用账号下一次认证即 401，角色与系统权限变更立即生效。
 */
@RestController
@RequestMapping("/api/v1/annotation/system")
public class PlatformAccountController {

  private static final String ACTION_CREATE = "CREATE_ACCOUNT";
  private static final String ACTION_UPDATE = "UPDATE_ACCOUNT";
  private static final String ACTION_RESET = "RESET_ACCOUNT_PASSWORD";
  private static final String ACCOUNTS_COLLECTION = "accounts";
  private static final String CATEGORY_PERSONNEL_CHANGE = "PERSONNEL_CHANGE";
  private static final Pattern USER_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final int MAX_CLASS_ID_LENGTH = 128;
  private static final Set<String> CREATE_FIELDS =
      Set.of("userId", "password", "roles", "classId", "systemPermissions", "active");
  private static final Set<String> UPDATE_FIELDS =
      Set.of("roles", "classId", "systemPermissions", "active");
  private static final Set<String> RESET_FIELDS = Set.of("password");

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final ContractCatalog catalog;
  private final AuthSessionStore sessions;

  public PlatformAccountController(
      PlatformKernel kernel,
      PlatformStore store,
      ContractCatalog catalog,
      AuthSessionStore sessions) {
    this.kernel = kernel;
    this.store = store;
    this.catalog = catalog;
    this.sessions = sessions;
  }

  @GetMapping("/accounts")
  public ResponseEntity<?> listAccounts(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    kernel.requireAccountManage(actor);
    List<Map<String, Object>> accounts =
        store.actors().stream().map(PlatformAccountController::accountView).toList();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("accounts", accounts);
    body.put("total", accounts.size());
    return kernel.jsonOk(body);
  }

  @PostMapping("/accounts")
  public ResponseEntity<?> createAccount(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = ACTION_CREATE;
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    synchronized (store) {
      Receipt prior =
          kernel.checkIdempotency(actor, action, ACCOUNTS_COLLECTION, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireAccountManage(actor);
      JsonNode payload = kernel.validatePayload(rawBody);
      AccountCreateInput input = parseCreate(payload);
      if (store.findActor(input.userId()).isPresent()) {
        throw validationFailed(
            "userId", input.userId(), "账号 userId 已存在，不能重复创建", "未被占用的 userId");
      }
      validatePasswordPolicy(input.password());
      String now = Instant.now().toString();
      Actor created =
          new Actor(
              input.userId(),
              input.roles(),
              input.classId(),
              input.systemPermissions(),
              input.active(),
              PasswordHasher.hash(input.password()),
              now,
              now,
              actor.id(),
              now,
              actor.id(),
              1);
      store.putActor(created);
      Map<String, Object> view = accountView(created);
      kernel.recordAudit(
          actor,
          ACTION_CREATE,
          created.id(),
          "管理员创建账号（" + created.id() + "）",
          CATEGORY_PERSONNEL_CHANGE,
          null,
          view);
      kernel.recordSuccess(
          actor, action, ACCOUNTS_COLLECTION, idemKey, requestHash, 200, view, created.revision());
      return kernel.jsonOk(view);
    }
  }

  @PutMapping("/accounts/{userId}")
  public ResponseEntity<?> updateAccount(
      @PathVariable String userId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = ACTION_UPDATE;
    String requestHash = RequestHasher.hash("PUT", request.getRequestURI(), rawBody);
    synchronized (store) {
      Receipt prior = kernel.checkIdempotency(actor, action, userId, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireAccountManage(actor);
      Actor existing = requireAccount(userId);
      kernel.requireIfMatch(ifMatch, existing.etag());
      JsonNode payload = kernel.validatePayload(rawBody);
      AccountUpdateInput input = parseUpdate(payload);
      String now = Instant.now().toString();
      Actor updated =
          new Actor(
              existing.id(),
              input.roles(),
              input.classId(),
              input.systemPermissions(),
              input.active(),
              existing.passwordHash(),
              existing.passwordUpdatedAt(),
              existing.createdAt(),
              existing.createdBy(),
              now,
              actor.id(),
              existing.revision() + 1);
      store.putActor(updated);
      if (!updated.enabled()) {
        sessions.revokeActor(userId);
      }
      Map<String, Object> before = accountView(existing);
      Map<String, Object> after = accountView(updated);
      kernel.recordAudit(
          actor,
          ACTION_UPDATE,
          userId,
          "管理员维护账号（" + userId + "）",
          CATEGORY_PERSONNEL_CHANGE,
          before,
          after);
      kernel.recordSuccess(
          actor, action, userId, idemKey, requestHash, 200, after, updated.revision());
      return kernel.jsonOk(after);
    }
  }

  @PostMapping("/accounts/{userId}/password-resets")
  public ResponseEntity<?> resetPassword(
      @PathVariable String userId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = ACTION_RESET;
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    synchronized (store) {
      Receipt prior = kernel.checkIdempotency(actor, action, userId, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireAccountManage(actor);
      Actor existing = requireAccount(userId);
      kernel.requireIfMatch(ifMatch, existing.etag());
      JsonNode payload = kernel.validatePayload(rawBody);
      String password = parsePasswordOnly(payload);
      validatePasswordPolicy(password);
      String now = Instant.now().toString();
      Actor updated =
          new Actor(
              existing.id(),
              existing.roles(),
              existing.classId(),
              existing.systemPermissions(),
              existing.active(),
              PasswordHasher.hash(password),
              now,
              existing.createdAt(),
              existing.createdBy(),
              now,
              actor.id(),
              existing.revision() + 1);
      store.putActor(updated);
      sessions.revokeActor(userId);
      Map<String, Object> before = accountView(existing);
      Map<String, Object> after = accountView(updated);
      kernel.recordAudit(
          actor,
          ACTION_RESET,
          userId,
          "管理员重置账号密码（" + userId + "）",
          CATEGORY_PERSONNEL_CHANGE,
          before,
          after);
      kernel.recordSuccess(
          actor, action, userId, idemKey, requestHash, 200, after, updated.revision());
      return kernel.jsonOk(after);
    }
  }

  private Actor requireAccount(String userId) {
    return store
        .findActor(userId)
        .orElseThrow(
            () ->
                new ApiException(
                    "NOT_VISIBLE",
                    List.of(
                        new ErrorResponse.Detail(
                            "userId", userId, "目标账号不存在", "已存在的 userId"))));
  }

  private void validatePasswordPolicy(String password) {
    int min = catalog.passwordMinLength();
    int max = catalog.passwordMaxLength();
    int length = password.codePointCount(0, password.length());
    if (password.isBlank() || length < min || length > max) {
      throw validationFailed(
          "password",
          null,
          "密码须为非空白且长度在 " + min + "–" + max + " 个 Unicode 码点之间（当前 " + length + "）",
          min + "–" + max);
    }
  }

  private AccountCreateInput parseCreate(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, CREATE_FIELDS);
    String userId = requiredUserId(payload);
    String password = requiredPassword(payload);
    Set<String> roles =
        payload.has("roles") ? parseRoleArray(payload.get("roles"), "roles") : Set.of();
    String classId = optionalClassId(payload);
    Set<String> systemPermissions =
        payload.has("systemPermissions")
            ? parseSystemPermissionArray(payload.get("systemPermissions"))
            : Set.of();
    boolean active = optionalActive(payload);
    return new AccountCreateInput(userId, password, roles, classId, systemPermissions, active);
  }

  private AccountUpdateInput parseUpdate(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, UPDATE_FIELDS);
    if (!payload.has("roles")) {
      throw invalidOperand("roles", "roles 必填（整份替换）", "array");
    }
    Set<String> roles = parseRoleArray(payload.get("roles"), "roles");
    if (!payload.has("systemPermissions")) {
      throw invalidOperand("systemPermissions", "systemPermissions 必填（整份替换）", "array");
    }
    Set<String> systemPermissions =
        parseSystemPermissionArray(payload.get("systemPermissions"));
    if (!payload.has("active")) {
      throw invalidOperand("active", "active 必填（整份替换）", "boolean");
    }
    JsonNode activeNode = payload.get("active");
    if (!activeNode.isBoolean()) {
      throw invalidOperand("active", "active 须为布尔值", "boolean");
    }
    String classId = optionalClassId(payload);
    return new AccountUpdateInput(roles, classId, systemPermissions, activeNode.asBoolean());
  }

  private String parsePasswordOnly(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, RESET_FIELDS);
    return requiredPassword(payload);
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

  private static String requiredUserId(JsonNode payload) {
    JsonNode node = payload.get("userId");
    if (node == null || !node.isTextual() || !USER_ID.matcher(node.asText()).matches()) {
      throw invalidOperand(
          "userId", "userId 必填且须匹配 ^[A-Za-z0-9._-]{1,128}$", "userId");
    }
    return node.asText();
  }

  private static String requiredPassword(JsonNode payload) {
    JsonNode node = payload.get("password");
    if (node == null || !node.isTextual()) {
      throw invalidOperand("password", "password 必填且须为字符串", "string");
    }
    return node.asText();
  }

  private Set<String> parseRoleArray(JsonNode node, String field) {
    if (node == null || !node.isArray()) {
      throw invalidOperand(field, field + " 须为七类角色代码数组", "array");
    }
    Set<String> result = new LinkedHashSet<>();
    for (JsonNode item : node) {
      if (!item.isTextual() || !catalog.isKnownRole(item.asText())) {
        throw invalidOperand(
            field,
            field + " 仅允许 roles.json 定义的七类角色代码（存在非法值：" + item + "）",
            String.join("|", catalog.roleCodes().stream().sorted().toList()));
      }
      result.add(item.asText());
    }
    return result;
  }

  private Set<String> parseSystemPermissionArray(JsonNode node) {
    String field = "systemPermissions";
    if (node == null || !node.isArray()) {
      throw invalidOperand(field, field + " 须为系统权限代码数组", "array");
    }
    Set<String> result = new LinkedHashSet<>();
    for (JsonNode item : node) {
      if (!item.isTextual() || !catalog.isKnownSystemPermission(item.asText())) {
        throw invalidOperand(
            field,
            field
                + " 仅允许 roles.json 定义的系统权限代码（存在非法值："
                + item
                + "）",
            String.join("|", catalog.systemPermissionCodes().stream().sorted().toList()));
      }
      result.add(item.asText());
    }
    return result;
  }

  private static String optionalClassId(JsonNode payload) {
    if (!payload.has("classId") || payload.get("classId").isNull()) {
      return null;
    }
    JsonNode node = payload.get("classId");
    if (!node.isTextual()) {
      throw invalidOperand("classId", "classId 须为字符串或 null", "string|null");
    }
    String value = node.asText().trim();
    if (value.isEmpty() || value.length() > MAX_CLASS_ID_LENGTH) {
      throw invalidOperand(
          "classId", "classId 须为非空白且不超过 " + MAX_CLASS_ID_LENGTH + " 字符的字符串", "non-blank string");
    }
    return value;
  }

  private static boolean optionalActive(JsonNode payload) {
    if (!payload.has("active")) {
      return true;
    }
    JsonNode node = payload.get("active");
    if (!node.isBoolean()) {
      throw invalidOperand("active", "active 须为布尔值", "boolean");
    }
    return node.asBoolean();
  }

  private static ApiException invalidOperand(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }

  private static ApiException validationFailed(
      String field, String objectId, String reason, String expected) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(new ErrorResponse.Detail(field, objectId, reason, expected)));
  }

  static Map<String, Object> accountView(Actor actor) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("userId", actor.id());
    view.put("roles", sortedCodes(actor.roles()));
    view.put("classId", actor.classId());
    view.put("systemPermissions", sortedCodes(actor.systemPermissions()));
    view.put("active", actor.enabled());
    view.put("createdAt", actor.createdAt());
    view.put("createdBy", actor.createdBy());
    view.put("updatedAt", actor.updatedAt());
    view.put("updatedBy", actor.updatedBy());
    view.put("passwordUpdatedAt", actor.passwordUpdatedAt());
    view.put("revision", actor.revision());
    view.put("etag", actor.etag());
    return view;
  }

  private static List<String> sortedCodes(Set<String> codes) {
    return codes.stream().sorted(Comparator.naturalOrder()).toList();
  }

  private record AccountCreateInput(
      String userId,
      String password,
      Set<String> roles,
      String classId,
      Set<String> systemPermissions,
      boolean active) {}

  private record AccountUpdateInput(
      Set<String> roles, String classId, Set<String> systemPermissions, boolean active) {}
}
