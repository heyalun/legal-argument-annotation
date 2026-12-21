package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * 两库隔离启动自检（v1.16；FR-F16-06、ISO-02、isolation.json deployment）：
 *
 * <p>教学侧进程不得加载正式库连接/凭据，正式侧对称拒绝教学库凭据；未声明按 FORMAL，非法取值 fail closed；
 * 报错只列键名不回显值；键名与侧别配置和 contracts/platform/isolation.json 一致。
 */
class PlatformIsolationGuardTest {

  private static Function<String, String> only(String key, String value) {
    return k -> key.equals(k) ? value : null;
  }

  @Test
  void teachingSideRejectsEveryFormalCredentialKeyWithoutEchoingValues() {
    for (String key : IsolationGuard.FORMAL_CREDENTIAL_KEYS) {
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class,
              () -> IsolationGuard.verify("TEACHING", only(key, "super-secret-value")));
      assertTrue(e.getMessage().contains("教学侧"), e.getMessage());
      assertTrue(e.getMessage().contains(key), "报错应列明违规键名：" + e.getMessage());
      assertFalse(e.getMessage().contains("super-secret-value"), "报错不得回显凭据值：" + e.getMessage());
    }
    // 同时含教学库自身凭据 + 正式库凭据：仍拒绝（只查跨侧键）
    IllegalStateException e =
        assertThrows(
            IllegalStateException.class,
            () ->
                IsolationGuard.verify(
                    "TEACHING",
                    k ->
                        "TEACHING_DB_PASSWORD".equals(k)
                            ? "teaching-secret"
                            : ("FORMAL_DB_PASSWORD".equals(k) ? "formal-secret" : null)));
    assertTrue(e.getMessage().contains("FORMAL_DB_PASSWORD"), e.getMessage());
    assertFalse(e.getMessage().contains("formal-secret"), e.getMessage());
    assertFalse(e.getMessage().contains("teaching-secret"), e.getMessage());
  }

  @Test
  void formalSideRejectsTeachingCredentialKeys() {
    for (String key : IsolationGuard.TEACHING_CREDENTIAL_KEYS) {
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class,
              () -> IsolationGuard.verify("FORMAL", only(key, "secret-value")));
      assertTrue(e.getMessage().contains("正式侧"), e.getMessage());
      assertTrue(e.getMessage().contains(key), e.getMessage());
      assertFalse(e.getMessage().contains("secret-value"), e.getMessage());
    }
  }

  @Test
  void sameSideCredentialsPassAndBlankSideDefaultsToFormal() {
    assertEquals(
        "TEACHING",
        IsolationGuard.verify(
            " teaching ", only("TEACHING_DB_PASSWORD", "teaching-secret")));
    assertEquals(
        "FORMAL", IsolationGuard.verify(null, only("FORMAL_DB_PASSWORD", "formal-secret")));
    assertEquals(
        "FORMAL", IsolationGuard.verify("   ", k -> null));
    // 空白值视为未配置（不误报）
    assertEquals(
        "TEACHING", IsolationGuard.verify("TEACHING", only("FORMAL_DB_PASSWORD", "   ")));
  }

  @Test
  void unknownSideFailsClosed() {
    for (String bad : new String[] {"COMBINED", "ADMIN", "BOTH"}) {
      IllegalStateException e =
          assertThrows(IllegalStateException.class, () -> IsolationGuard.verify(bad, k -> null));
      assertTrue(e.getMessage().contains("FORMAL") && e.getMessage().contains("TEACHING"), e.getMessage());
    }
  }

  @Test
  void guardConstantsMatchIsolationContract() throws Exception {
    try (var in =
        new org.springframework.core.io.ClassPathResource("contracts/platform/isolation.json")
            .getInputStream()) {
      JsonNode d = new ObjectMapper().readTree(in).path("deployment");
      assertEquals(IsolationGuard.SIDE_PROPERTY, d.path("sideProperty").asText());
      assertEquals(IsolationGuard.SIDE_ENV_VAR, d.path("sideEnvVar").asText());
      assertEquals(IsolationGuard.DEFAULT_SIDE, d.path("default").asText());
      List<String> formal = new ArrayList<>();
      d.path("formalCredentialKeys").forEach(n -> formal.add(n.asText()));
      List<String> teaching = new ArrayList<>();
      d.path("teachingCredentialKeys").forEach(n -> teaching.add(n.asText()));
      assertEquals(IsolationGuard.FORMAL_CREDENTIAL_KEYS, formal);
      assertEquals(IsolationGuard.TEACHING_CREDENTIAL_KEYS, teaching);
      List<String> values = new ArrayList<>();
      d.path("values").forEach(n -> values.add(n.asText()));
      assertEquals(List.of("FORMAL", "TEACHING"), values);
    }
  }
}
