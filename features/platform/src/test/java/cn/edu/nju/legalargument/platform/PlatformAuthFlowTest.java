package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuthSessionStore;
import cn.edu.nju.legalargument.platform.kernel.PasswordHasher;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 正式登录与会话认证（v1.32）：登录签发令牌、/me、Bearer 访问业务接口、无会话 X-Actor-Id 冒用被拒、
 * 登录失败/停用/载荷非法、登出吊销、停用与重置密码立即吊销会话。
 */
@SpringBootTest(properties = "la.auth.allow-legacy-actor-header=false")
@AutoConfigureMockMvc
class PlatformAuthFlowTest {

  private static final String PASSWORD = "Secret@123";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private AuthSessionStore sessions;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void reset() {
    store.reset();
    sessions.clear();
    putAccount("u_creator", roles("TASK_CREATOR"), Set.of("AUDIT_READ"), PASSWORD, true);
    putAccount("u_admin", roles(), Set.of(PlatformKernel.ACCOUNT_MANAGE), "AdminPass@123", true);
    putAccount("u_disabled", roles("TASK_CREATOR"), Set.of(), PASSWORD, false);
    putAccount("u_reset", roles("TASK_CREATOR"), Set.of(), PASSWORD, true);
    putAccount("u_nohash", roles("TASK_CREATOR"), Set.of(), null, true);
  }

  private static Set<String> roles(String... codes) {
    return new LinkedHashSet<>(java.util.Arrays.asList(codes));
  }

  private void putAccount(
      String id, Set<String> roles, Set<String> permissions, String password, boolean active) {
    String now = Instant.now().toString();
    store.putActor(
        new Actor(
            id,
            roles,
            null,
            permissions,
            active,
            password == null ? null : PasswordHasher.hash(password),
            password == null ? null : now,
            now,
            "test",
            now,
            "test",
            1));
  }

  private MvcResult login(String actorId, String password) throws Exception {
    String body =
        "{\"actorId\":\"" + actorId + "\",\"password\":\"" + password + "\"}";
    return mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8)))
        .andReturn();
  }

  private String tokenFor(String actorId, String password) throws Exception {
    MvcResult result = login(actorId, password);
    assertEquals(200, result.getResponse().getStatus());
    return json(result).get("token").asText();
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  @Test
  void loginIssuesTokenAndBearerSessionAuthenticatesRequests() throws Exception {
    MvcResult result = login("u_creator", PASSWORD);
    assertEquals(200, result.getResponse().getStatus());
    String cacheControl = result.getResponse().getHeader("Cache-Control");
    assertNotNull(cacheControl);
    assertTrue(cacheControl.contains("no-store"));
    JsonNode body = json(result);
    String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertFalse(raw.contains("passwordHash"));
    assertFalse(raw.contains(PASSWORD));
    assertEquals("Bearer", body.get("tokenType").asText());
    String token = body.get("token").asText();
    assertNotNull(token);
    assertFalse(token.isBlank());
    assertNotNull(body.get("expiresAt").asText());
    assertEquals("u_creator", body.path("actor").path("userId").asText());
    assertEquals("TASK_CREATOR", body.path("actor").path("roles").get(0).asText());

    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.userId").value("u_creator"));

    mvc.perform(get("/api/v1/annotation/tasks").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(0));
  }

  @Test
  void rawActorHeaderWithoutSessionIsRejected() throws Exception {
    mvc.perform(get("/api/v1/annotation/tasks").header("X-Actor-Id", "u_creator"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(get("/api/v1/annotation/tasks"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(
            get("/api/v1/annotation/tasks")
                .header("Authorization", "Bearer not-a-real-token")
                .header("X-Actor-Id", "u_creator"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
  }

  @Test
  void loginRejectsBadCredentialsDisabledAndUnknownWithoutLeaking() throws Exception {
    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_creator\",\"password\":\"WrongPass@1\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_missing\",\"password\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_disabled\",\"password\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_nohash\",\"password\":\"" + PASSWORD + "\"}"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
  }

  @Test
  void loginRejectsMalformedPayload() throws Exception {
    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_creator\"}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("INVALID_OPERAND"));

    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_creator\",\"password\":\"x\",\"extra\":true}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("INVALID_OPERAND"));

    mvc.perform(
            post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"actorId\":\"u_creator\",\"password\":123}"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("INVALID_OPERAND"));
  }

  @Test
  void logoutRevokesToken() throws Exception {
    String token = tokenFor("u_creator", PASSWORD);
    mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.loggedOut").value(true));

    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    mvc.perform(post("/api/v1/auth/logout").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
  }

  @Test
  void disablingAccountRevokesItsSessions() throws Exception {
    String creatorToken = tokenFor("u_creator", PASSWORD);
    String adminToken = tokenFor("u_admin", "AdminPass@123");
    String etag = store.findActor("u_creator").orElseThrow().etag();
    String body =
        "{\"roles\":[\"TASK_CREATOR\"],\"classId\":null,\"systemPermissions\":[\"AUDIT_READ\"],\"active\":false}";
    mvc.perform(
            put("/api/v1/annotation/system/accounts/u_creator")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", "idem-disable-1")
                .header("If-Match", etag)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body.getBytes(StandardCharsets.UTF_8)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(false));

    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + creatorToken))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
  }

  @Test
  void resettingPasswordRevokesSessionsAndSwitchesCredentials() throws Exception {
    String oldToken = tokenFor("u_reset", PASSWORD);
    String adminToken = tokenFor("u_admin", "AdminPass@123");
    String etag = store.findActor("u_reset").orElseThrow().etag();
    mvc.perform(
            post("/api/v1/annotation/system/accounts/u_reset/password-resets")
                .header("Authorization", "Bearer " + adminToken)
                .header("Idempotency-Key", "idem-reset-1")
                .header("If-Match", etag)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"NewPass@456\"}"))
        .andExpect(status().isOk());

    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + oldToken))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));

    assertEquals(401, login("u_reset", PASSWORD).getResponse().getStatus());
    assertEquals(200, login("u_reset", "NewPass@456").getResponse().getStatus());
  }
}
