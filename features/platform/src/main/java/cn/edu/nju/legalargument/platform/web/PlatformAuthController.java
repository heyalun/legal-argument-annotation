package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuthSessionStore;
import cn.edu.nju.legalargument.platform.kernel.PasswordHasher;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 正式登录与会话入口（v1.32，契约只追加）：口令复用账号 PBKDF2-HMAC-SHA256 哈希校验；
 * 登录成功签发不透明会话令牌（仅返回一次），/me 读取当前主体，登出立即吊销令牌。
 * 登录与登出不写业务审计与幂等回执，不要求 Idempotency-Key / If-Match；令牌与口令不回显到任何日志或审计。
 */
@RestController
@RequestMapping("/api/v1/auth")
public class PlatformAuthController {

  private static final MediaType JSON_UTF8 =
      MediaType.parseMediaType("application/json; charset=UTF-8");
  private static final Pattern ACTOR_ID = Pattern.compile("^[A-Za-z0-9._-]{1,128}$");
  private static final Set<String> LOGIN_FIELDS = Set.of("actorId", "password");
  /** 未知账号或未设口令时仍执行一次哈希比较，避免通过响应时延枚举账号。 */
  private static final String DUMMY_HASH = PasswordHasher.hash("unused-timing-equalizer");

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final AuthSessionStore sessions;

  public PlatformAuthController(
      PlatformKernel kernel, PlatformStore store, AuthSessionStore sessions) {
    this.kernel = kernel;
    this.store = store;
    this.sessions = sessions;
  }

  @PostMapping("/login")
  public ResponseEntity<?> login(@RequestBody(required = false) String rawBody) {
    JsonNode payload = kernel.validatePayload(rawBody);
    requireObject(payload);
    checkKnownFields(payload);
    String actorId = requiredActorId(payload);
    String password = requiredPassword(payload);
    Actor actor = store.findActor(actorId).orElse(null);
    String hash = actor == null ? null : actor.passwordHash();
    boolean matched =
        hash == null || hash.isBlank()
            ? timingEqualize(password)
            : PasswordHasher.matches(password, hash);
    if (actor == null || !actor.enabled() || hash == null || hash.isBlank() || !matched) {
      throw new ApiException("UNAUTHENTICATED");
    }
    AuthSessionStore.Issued issued = sessions.create(actor.id());
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("token", issued.token());
    body.put("tokenType", "Bearer");
    body.put("expiresAt", issued.expiresAt().toString());
    body.put("actor", PlatformAccountController.accountView(actor));
    return noStoreOk(body);
  }

  @GetMapping("/me")
  public ResponseEntity<?> me(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    return noStoreOk(PlatformAccountController.accountView(actor));
  }

  @PostMapping("/logout")
  public ResponseEntity<?> logout(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Authorization", required = false) String authorization) {
    kernel.authenticate(actorHeader);
    String token = AuthSessionFilter.bearerToken(authorization);
    if (token == null) {
      throw new ApiException("UNAUTHENTICATED");
    }
    sessions.revoke(token);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loggedOut", true);
    return noStoreOk(body);
  }

  private static ResponseEntity<Object> noStoreOk(Object body) {
    return ResponseEntity.ok().contentType(JSON_UTF8).cacheControl(CacheControl.noStore()).body(body);
  }

  private static boolean timingEqualize(String password) {
    PasswordHasher.matches(password, DUMMY_HASH);
    return false;
  }

  private static void requireObject(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw invalidOperand("body", "请求体须为 JSON 对象", "object");
    }
  }

  private static void checkKnownFields(JsonNode payload) {
    Iterator<String> names = payload.fieldNames();
    while (names.hasNext()) {
      String field = names.next();
      if (!LOGIN_FIELDS.contains(field)) {
        throw invalidOperand(field, "未知字段：" + field, "contract");
      }
    }
  }

  private static String requiredActorId(JsonNode payload) {
    JsonNode node = payload.get("actorId");
    if (node == null || !node.isTextual() || !ACTOR_ID.matcher(node.asText()).matches()) {
      throw invalidOperand(
          "actorId", "actorId 必填且须匹配 ^[A-Za-z0-9._-]{1,128}$", "actorId");
    }
    return node.asText();
  }

  private static String requiredPassword(JsonNode payload) {
    JsonNode node = payload.get("password");
    if (node == null || !node.isTextual() || node.asText().isEmpty()) {
      throw invalidOperand("password", "password 必填且须为非空字符串", "string");
    }
    return node.asText();
  }

  private static ApiException invalidOperand(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }
}
