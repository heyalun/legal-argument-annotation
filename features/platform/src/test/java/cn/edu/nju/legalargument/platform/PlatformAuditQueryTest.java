package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 审计日志筛选查询（FR-F16-04）与只读资源约束（FR-F16-03、IF-SW-05）。 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformAuditQueryTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;

  @BeforeEach
  void seed() {
    store.reset();
    store.putActor(new Actor("u_admin", new LinkedHashSet<>(Set.of("TASK_CREATOR")), null));
    store.appendAudit(
        new AuditEvent("evt_1", "u_a", "FREEZE_PROPOSITION", "w_1", "冻结命题", "2026-12-19T08:00:00Z"));
    store.appendAudit(
        new AuditEvent("evt_2", "u_b", "FINALIZE_RELATION", "w_1", "关系定稿", "2026-12-19T09:00:00Z"));
    store.appendAudit(
        new AuditEvent("evt_3", "u_a", "UNFREEZE", "w_2", "解冻命题", "2026-12-19T10:00:00Z"));
  }

  @Test
  void filtersByActorObjectActionAndTimeRange() throws Exception {
    mvc.perform(get("/api/v1/annotation/audit-events").header("X-Actor-Id", "u_admin"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(3));

    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", "u_admin")
                .param("actor", "u_a"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(2))
        .andExpect(jsonPath("$.events[0].id").value("evt_1"));

    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", "u_admin")
                .param("objectId", "w_1")
                .param("action", "FINALIZE_RELATION"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.total").value(1))
        .andExpect(jsonPath("$.events[0].id").value("evt_2"));

    // 时间区间 [from, to)：只含 09:00 与 10:00 两条
    mvc.perform(
            get("/api/v1/annotation/audit-events")
                .header("X-Actor-Id", "u_admin")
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
                .header("X-Actor-Id", "u_admin")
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
                .header("X-Actor-Id", "u_admin")
                .param("from", "not-a-time"))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("INVALID_OPERAND"));

    mvc.perform(
            delete("/api/v1/annotation/audit-events/evt_1")
                .header("X-Actor-Id", "u_admin"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.error.code").value("METHOD_NOT_ALLOWED"));
  }
}
