package cn.edu.nju.legalargument.platform.kernel;

import java.time.Instant;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

/**
 * 初始管理员引导（v1.32）：全新部署侧无任何账号时，通过环境变量
 * {@code LA_AUTH_BOOTSTRAP_ADMIN_ID} 与 {@code LA_AUTH_BOOTSTRAP_ADMIN_PASSWORD}
 * 创建一个仅持 {@code ACCOUNT_MANAGE} 的启用账号（不覆盖已存在账号，不记录明文口令）；
 * 未设置时不做任何事。
 */
@Component
public class AdminAccountBootstrap implements CommandLineRunner {

  private static final String USER_ID_PATTERN = "^[A-Za-z0-9._-]{1,128}$";

  private final PlatformStore store;
  private final String adminId;
  private final String adminPassword;

  public AdminAccountBootstrap(
      PlatformStore store,
      @Value("${la.auth.bootstrap-admin-id:}") String adminId,
      @Value("${la.auth.bootstrap-admin-password:}") String adminPassword) {
    this.store = store;
    this.adminId = adminId;
    this.adminPassword = adminPassword;
  }

  @Override
  public void run(String... args) {
    String id = adminId == null ? "" : adminId.trim();
    String password = adminPassword == null ? "" : adminPassword;
    if (id.isEmpty() && password.isEmpty()) {
      return;
    }
    if (id.isEmpty() || password.isBlank()) {
      throw new IllegalStateException(
          "初始管理员引导须同时设置 LA_AUTH_BOOTSTRAP_ADMIN_ID 与 LA_AUTH_BOOTSTRAP_ADMIN_PASSWORD");
    }
    if (!id.matches(USER_ID_PATTERN)) {
      throw new IllegalStateException("LA_AUTH_BOOTSTRAP_ADMIN_ID 须匹配 " + USER_ID_PATTERN);
    }
    int length = password.codePointCount(0, password.length());
    if (length < 8 || length > 128) {
      throw new IllegalStateException("LA_AUTH_BOOTSTRAP_ADMIN_PASSWORD 长度须为 8–128 个字符");
    }
    if (store.findActor(id).isPresent()) {
      return;
    }
    String now = Instant.now().toString();
    store.putActor(
        new Actor(
            id,
            Set.of(),
            null,
            Set.of(PlatformKernel.ACCOUNT_MANAGE),
            true,
            PasswordHasher.hash(password),
            now,
            now,
            "system",
            now,
            "system",
            1));
  }
}
