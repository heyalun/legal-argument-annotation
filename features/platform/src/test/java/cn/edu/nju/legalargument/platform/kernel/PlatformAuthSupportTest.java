package cn.edu.nju.legalargument.platform.kernel;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 会话令牌过期/吊销与初始管理员引导的单元测试（v1.32）。 */
class PlatformAuthSupportTest {

  private static final class MutableClock extends Clock {
    private Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Test
  void sessionTokenResolvesBeforeExpiryAndFailsAfterExpiry() {
    MutableClock clock = new MutableClock(Instant.parse("2026-12-26T00:00:00Z"));
    AuthSessionStore sessions = new AuthSessionStore(Duration.ofMinutes(5), clock);
    AuthSessionStore.Issued issued = sessions.create("u_creator");
    assertNotNull(issued.token());
    assertEquals(Instant.parse("2026-12-26T00:05:00Z"), issued.expiresAt());

    assertEquals(Optional.of("u_creator"), sessions.resolve(issued.token()));

    clock.advance(Duration.ofMinutes(4));
    assertEquals(Optional.of("u_creator"), sessions.resolve(issued.token()));

    clock.advance(Duration.ofMinutes(1));
    assertEquals(Optional.empty(), sessions.resolve(issued.token()));
  }

  @Test
  void revokedAndActorSessionsNoLongerResolve() {
    AuthSessionStore sessions = new AuthSessionStore();
    AuthSessionStore.Issued first = sessions.create("u_creator");
    AuthSessionStore.Issued second = sessions.create("u_creator");
    AuthSessionStore.Issued other = sessions.create("u_admin");

    sessions.revoke(first.token());
    assertEquals(Optional.empty(), sessions.resolve(first.token()));
    assertEquals(Optional.of("u_creator"), sessions.resolve(second.token()));

    sessions.revokeActor("u_creator");
    assertEquals(Optional.empty(), sessions.resolve(second.token()));
    assertEquals(Optional.of("u_admin"), sessions.resolve(other.token()));
  }

  @Test
  void adminBootstrapCreatesAccountManageAdminOnlyWhenAbsent() {
    PlatformStore store = new PlatformStore();
    new AdminAccountBootstrap(store, "root_admin", "RootPass@123").run();
    Actor created = store.findActor("root_admin").orElseThrow();
    assertTrue(created.enabled());
    assertTrue(created.hasSystemPermission(PlatformKernel.ACCOUNT_MANAGE));
    assertTrue(created.roles().isEmpty());
    assertTrue(PasswordHasher.matches("RootPass@123", created.passwordHash()));

    String previousHash = created.passwordHash();
    new AdminAccountBootstrap(store, "root_admin", "AnotherPass@456").run();
    assertEquals(previousHash, store.findActor("root_admin").orElseThrow().passwordHash());
  }

  @Test
  void adminBootstrapNoopWhenUnsetAndRejectsIncompleteConfig() {
    PlatformStore store = new PlatformStore();
    new AdminAccountBootstrap(store, "", "").run();
    assertTrue(store.actors().isEmpty());

    assertThrows(
        IllegalStateException.class,
        () -> new AdminAccountBootstrap(store, "root_admin", "").run());
    assertThrows(
        IllegalStateException.class,
        () -> new AdminAccountBootstrap(store, "", "RootPass@123").run());
    assertThrows(
        IllegalStateException.class,
        () -> new AdminAccountBootstrap(store, "root_admin", "short").run());
    assertFalse(store.findActor("root_admin").isPresent());
  }
}
