package cn.edu.nju.legalargument.platform.kernel;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.stereotype.Component;

/**
 * 正式登录会话存储（v1.32）：登录成功签发 256 位随机不透明令牌，内存仅保存令牌 SHA-256 摘要；
 * 会话 8 小时固定过期，登出、停用账号或重置密码时立即失效。不写入平台运行态快照与整场备份。
 */
@Component
public class AuthSessionStore {

  /** 认证过滤器中已验证主体 ID 的请求属性名（内核按此校验会话来源）。 */
  public static final String REQUEST_ATTRIBUTE = AuthSessionStore.class.getName() + ".actorId";

  public static final Duration SESSION_TTL = Duration.ofHours(8);
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private final ConcurrentMap<String, Session> sessions = new ConcurrentHashMap<>();
  private final Duration ttl;
  private final Clock clock;

  public AuthSessionStore() {
    this(SESSION_TTL, Clock.systemUTC());
  }

  AuthSessionStore(Duration ttl, Clock clock) {
    this.ttl = ttl;
    this.clock = clock;
  }

  public record Issued(String token, String actorId, Instant expiresAt) {}

  private record Session(String actorId, Instant expiresAt) {}

  public Issued create(String actorId) {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String token = ENCODER.encodeToString(bytes);
    Instant expiresAt = clock.instant().plus(ttl);
    sessions.put(digest(token), new Session(actorId, expiresAt));
    return new Issued(token, actorId, expiresAt);
  }

  public Optional<String> resolve(String token) {
    if (token == null || token.isBlank()) {
      return Optional.empty();
    }
    String key = digest(token.trim());
    Session session = sessions.get(key);
    if (session == null) {
      return Optional.empty();
    }
    if (!clock.instant().isBefore(session.expiresAt())) {
      sessions.remove(key, session);
      return Optional.empty();
    }
    return Optional.of(session.actorId());
  }

  public void revoke(String token) {
    if (token != null && !token.isBlank()) {
      sessions.remove(digest(token.trim()));
    }
  }

  public void revokeActor(String actorId) {
    if (actorId != null) {
      sessions.values().removeIf(session -> session.actorId().equals(actorId));
    }
  }

  public void clear() {
    sessions.clear();
  }

  private static String digest(String token) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256")
              .digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
