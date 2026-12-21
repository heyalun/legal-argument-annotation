package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 审计日志筛选查询（FR-F16-04）、只读资源约束（FR-F16-03、IF-SW-05）与审计读取授权
 * （v1.16 / issue #24 第 2 项：系统权限 AUDIT_READ，业务角色不自动获得，撤权即时生效）。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformAuditQueryTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;

  private static final String ADMIN = "u_admin";
  private static final String BUSINESS = "u_business";
  private static final String ANNOTATOR = "u_annot";

  @BeforeEach
  void seed() {
    store.reset();
    store.putActor(
        new Actor(
            ADMIN, new LinkedHashSet<>(Set.of("TASK_CREATOR")), null, Set.of("AUDIT_READ")));
    store.putActor(
        new Actor(
            BUSINESS,
            new LinkedHashSet<>(Set.of("TASK_CREATOR", "PROPOSITION_ADJUDICATOR")),
            null));
    store.putActor(
        new Actor(ANNOTATOR, new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.appendAudit(
        new AuditEvent("evt_1", "u_a", "FREEZE_PROPOSITION", "w_1", "冻结命题", "2026-12-19T08:00:00Z"));
    store.appendAudit(
        new AuditEvent("evt_2", "u_b", "FINALIZE_RELATION", "w_1", "关系定稿", "2026-12-19T09:00:00Z"));
    store.appendAudit(
        new AuditEvent("evt_3", "u_a", "UNFREEZE", "w_2", "解冻命题", "2026-12-19T10:00:00Z"));
  }

  private MvcResult perform(String actor, String path, String... params) throws Exception {
    var req = get("/api/v1/annotation" + path).header("X-Actor-Id", actor);
    if (params.length > 0) {
      req = req.param(params[0], params[1]);
    }
    return mvc.perform(req).andReturn();
  }

  private static String body(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  @Test
  void filtersByActorObjectActionAndTimeRange() throws Exception {
    mvc.perform(get("/api/v1/annotation/audit-events").header("X-Actor-Id", ADMIN))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(3));

    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", ADMIN)
                .param("actor", "u_a"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(2))
        .andExpect(jsonPath("$.events[0].id").value("evt_1"));

    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", ADMIN)
                .param("objectId", "w_1")
                .param("action", "FINALIZE_RELATION"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.events[0].id").value("evt_2"));

    // 时间区间 [from, to)：只含 09:00 与 10:00 两条
    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", ADMIN)
                .param("from", "2026-12-19T08:30:00Z")
                .param("to", "2026-12-19T11:00:00Z"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(2))
        .andExpect(jsonPath("$.events[0].id").value("evt_2"))
        .andExpect(jsonPath("$.events[1].id").value("evt_3"));
  }

  @Test
  void filtersByCategoryAndExposesBeforeAfterForPersonnelChange() throws Exception {
    store.appendAudit(
        new AuditEvent(
            "evt_4",
            "u_c",
            "PERSONNEL_CHANGE",
            "w_1",
            "人员变更",
            "2026-12-19T11:00:00Z",
            "PERSONNEL_CHANGE",
            java.util.Map.of("annotatorIds", java.util.List.of()),
            java.util.Map.of("annotatorIds", java.util.List.of("u_x"))));
    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", ADMIN)
                .param("category", "PERSONNEL_CHANGE"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.events[0].id").value("evt_4"))
        .andExpect(jsonPath("$.events[0].category").value("PERSONNEL_CHANGE"))
        .andExpect(jsonPath("$.events[0].before.annotatorIds").isEmpty())
        .andExpect(jsonPath("$.events[0].after.annotatorIds[0]").value("u_x"));
  }

  @Test
  void invalidTimeReturns422AndWritesAreRejected405() throws Exception {
    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", ADMIN)
                .param("from", "not-a-time"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("INVALID_OPERAND"));

    mvc.perform(
            delete("/api/v1/annotation/audit-events/evt_1")
                .header("X-Actor-Id", ADMIN))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
  }

  /** v1.16（issue #24 第 2 项 / R-ROLE-07、V-08）：业务角色不自动获得审计读取，401/403 先于 422。 */
  @Test
  void businessRolesWithoutAuditReadAreDeniedAndLeakNothing() throws Exception {
    var before = store.snapshot();
    String[] paths = {
      "/audit-events",
      "/audit-events/evt_1",
      "/audit-events/export",
      "/audit-events/export?format=xml",
      "/audit-events?from=not-a-time"
    };
    for (String actor : new String[] {BUSINESS, ANNOTATOR}) {
      for (String p : paths) {
        String path = p.contains("?") ? p.substring(0, p.indexOf('?')) : p;
        String[] params =
            p.contains("?")
                ? new String[] {
                  p.substring(p.indexOf('?') + 1, p.indexOf('=')),
                  p.substring(p.indexOf('=') + 1)
                }
                : new String[0];
        MvcResult r = perform(actor, path, params);
        assertEquals(403, r.getResponse().getStatus(), actor + " " + p + " body=" + body(r));
        String raw = body(r);
        assertEquals("SCOPE_DENIED", com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
            .readTree(raw).path("error").path("code").asText(), raw);
        assertTrue(raw.contains("AUDIT_READ"), "403 应报告缺失系统权限 AUDIT_READ：" + raw);
        assertFalse(raw.contains("evt_1"), "未授权读取不得返回任何审计事件：" + raw);
        assertEquals(before, store.snapshot(), "被拒审计读取不得产生副作用");
      }
    }
    // 未认证 401 先于权限校验
    for (String p : new String[] {"/api/v1/annotation/audit-events",
        "/api/v1/annotation/audit-events/evt_1",
        "/api/v1/annotation/audit-events/export"}) {
      assertEquals(401, mvc.perform(get(p)).andReturn().getResponse().getStatus(), p);
    }
  }

  /** v1.16：审计详情须 AUDIT_READ；持权限但事件不存在 404 NOT_VISIBLE；缺权限 403 不泄露存在性。 */
  @Test
  void auditEventDetailRequiresPermissionAndHidesMissing() throws Exception {
    MvcResult ok = perform(ADMIN, "/audit-events/evt_1");
    assertEquals(200, ok.getResponse().getStatus(), body(ok));
    assertTrue(body(ok).contains("\"id\":\"evt_1\""), body(ok));

    MvcResult missing = perform(ADMIN, "/audit-events/evt_missing");
    assertEquals(404, missing.getResponse().getStatus());
    assertEquals(
        "NOT_VISIBLE",
        com.fasterxml.jackson.databind.json.JsonMapper.builder().build()
            .readTree(body(missing)).path("error").path("code").asText());

    MvcResult denied = perform(ANNOTATOR, "/audit-events/evt_1");
    assertEquals(403, denied.getResponse().getStatus());
    assertFalse(body(denied).contains("evt_1"), "缺权限不得回显事件内容：" + body(denied));
  }

  /** v1.16 / V-05：系统权限撤销后下一次读取与导出立即 403，恢复授予后重新可用。 */
  @Test
  void auditReadPermissionRevocationTakesEffectImmediately() throws Exception {
    assertEquals(200, perform(ADMIN, "/audit-events").getResponse().getStatus());
    assertEquals(200, perform(ADMIN, "/audit-events/export").getResponse().getStatus());

    // 撤销 AUDIT_READ（仍保留 TASK_CREATOR 业务角色）
    store.putActor(
        new Actor(ADMIN, new LinkedHashSet<>(Set.of("TASK_CREATOR")), null));
    MvcResult deniedList = perform(ADMIN, "/audit-events");
    assertEquals(403, deniedList.getResponse().getStatus(), body(deniedList));
    assertFalse(body(deniedList).contains("evt_1"));
    MvcResult deniedExport = perform(ADMIN, "/audit-events/export");
    assertEquals(403, deniedExport.getResponse().getStatus());
    MvcResult deniedDetail = perform(ADMIN, "/audit-events/evt_1");
    assertEquals(403, deniedDetail.getResponse().getStatus());

    // 恢复授予后重新可用
    store.putActor(
        new Actor(
            ADMIN, new LinkedHashSet<>(Set.of("TASK_CREATOR")), null, Set.of("AUDIT_READ")));
    assertEquals(200, perform(ADMIN, "/audit-events").getResponse().getStatus());
    assertEquals(200, perform(ADMIN, "/audit-events/export").getResponse().getStatus());
  }
}
