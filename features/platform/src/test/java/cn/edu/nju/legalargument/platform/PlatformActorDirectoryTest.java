package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 任务分配候选人目录（v1.33）：只读、认证 401 → CONFIGURE_ASSIGNMENT 角色矩阵 403 → 200；
 * 仅返回启用且持标注/裁定角色的账号，按 userId 升序、roles 升序，不含口令/哈希/系统权限/生命周期字段，零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformActorDirectoryTest {

  private static final String BASE = "/api/v1/annotation/actors";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    put("u_creator", Set.of("TASK_CREATOR"), Set.of("AUDIT_READ"), true);
    put("u_ann1", Set.of("PROPOSITION_ANNOTATOR"), Set.of(), true);
    put("u_ann2", Set.of("PROPOSITION_ANNOTATOR"), Set.of(), true);
    put("u_adj", Set.of("PROPOSITION_ADJUDICATOR"), Set.of(), true);
    put("u_rel1", Set.of("RELATION_ANNOTATOR"), Set.of(), true);
    put("u_rel2", Set.of("RELATION_ANNOTATOR"), Set.of(), true);
    put("u_rel_adj", Set.of("RELATION_ADJUDICATOR"), Set.of(), true);
    put(
        "u_dual",
        Set.of("RELATION_ADJUDICATOR", "PROPOSITION_ANNOTATOR"),
        Set.of(),
        true);
    put("u_disabled", Set.of("RELATION_ANNOTATOR"), Set.of(), false);
    put("u_creator_disabled", Set.of("TASK_CREATOR"), Set.of(), false);
    put("u_teacher", Set.of("TEACHER"), Set.of(), true);
    put("u_student", Set.of("STUDENT"), Set.of(), true);
    put("u_admin", Set.of(), Set.of("AUDIT_READ", "BACKUP_RESTORE", "ACCOUNT_MANAGE"), true);
  }

  private void put(String id, Set<String> roles, Set<String> permissions, boolean active) {
    String now = Instant.now().toString();
    store.putActor(
        new Actor(
            id,
            new LinkedHashSet<>(roles),
            null,
            new LinkedHashSet<>(permissions),
            active,
            null,
            null,
            now,
            "test",
            now,
            "test",
            1));
  }

  @Test
  void directoryRequiresAuthenticationAndConfigureAssignmentRole() throws Exception {
    mvc.perform(get(BASE))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    mvc.perform(get(BASE).header("X-Actor-Id", "u_missing"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    mvc.perform(get(BASE).header("X-Actor-Id", "u_disabled"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    mvc.perform(get(BASE).header("X-Actor-Id", "u_creator_disabled"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    for (String actor : List.of("u_ann1", "u_adj", "u_rel_adj", "u_teacher", "u_student", "u_admin")) {
      mvc.perform(get(BASE).header("X-Actor-Id", actor))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.error.code").value("SCOPE_DENIED"));
    }
    assertEquals(0, store.auditEvents().size());
    assertEquals(0, store.receiptCount());
  }

  @Test
  void directoryListsOnlyEnabledAssignableAccountsSortedAndMinimal() throws Exception {
    MvcResult result = mvc.perform(get(BASE).header("X-Actor-Id", "u_creator")).andReturn();
    assertEquals(200, result.getResponse().getStatus());
    String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertFalse(raw.contains("password"));
    assertFalse(raw.contains("pbkdf2"));
    assertFalse(raw.contains("systemPermissions"));
    assertFalse(raw.contains("etag"));
    assertFalse(raw.contains("u_admin"));
    assertFalse(raw.contains("u_teacher"));
    assertFalse(raw.contains("u_student"));
    assertFalse(raw.contains("u_disabled"));
    assertFalse(raw.contains("u_creator"));

    JsonNode body = mapper.readTree(raw);
    assertEquals(7, body.path("total").asInt());
    JsonNode actors = body.path("actors");
    assertEquals(7, actors.size());
    List<String> ids = new ArrayList<>();
    for (JsonNode entry : actors) {
      List<String> fields = new ArrayList<>();
      entry.fieldNames().forEachRemaining(fields::add);
      assertEquals(List.of("userId", "roles"), fields);
      assertTrue(entry.path("roles").isArray());
      ids.add(entry.path("userId").asText());
    }
    assertEquals(
        List.of("u_adj", "u_ann1", "u_ann2", "u_dual", "u_rel1", "u_rel2", "u_rel_adj"), ids);
    JsonNode dual = actors.get(3);
    List<String> dualRoles = new ArrayList<>();
    dual.path("roles").forEach(role -> dualRoles.add(role.asText()));
    assertEquals(List.of("PROPOSITION_ANNOTATOR", "RELATION_ADJUDICATOR"), dualRoles);
    assertEquals(0, store.auditEvents().size());
    assertEquals(0, store.receiptCount());
  }
}
