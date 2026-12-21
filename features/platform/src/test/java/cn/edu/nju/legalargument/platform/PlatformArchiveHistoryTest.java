package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * platform v1.14（FR-F16-04 审计导出、FR-F16-09 按任务归档/恢复与按文书历史版本清单导出）。
 *
 * <p>覆盖：归档只读封存（不改工作项与版本记录、写 ARCHIVE_TASK 审计、归档期间写命令 409 零副作用、
 * 只读访问与历史版本清单保持、恢复后重新可写、幂等重放、草稿任务/非创建者/重复归档拒绝）、历史版本清单
 * JSON/CSV 与不可见 404、审计导出的筛选/JSON/CSV（UTF-8 BOM + RFC 4180）/非法格式 422/零副作用。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformArchiveHistoryTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  private static final String CREATOR = "u_creator";
  private static final String ANNOTATOR = "u_ann";

  @BeforeEach
  void reset() {
    store.reset();
    store.putActor(
        new Actor(
            CREATOR, new LinkedHashSet<>(Set.of("TASK_CREATOR")), null, Set.of("AUDIT_READ")));
    store.putActor(new Actor(ANNOTATOR, new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.putActor(new Actor("u_other", new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
  }

  private Task publishedTask(String taskId, String creator) {
    Task task = new Task(taskId);
    task.name = "任务";
    task.guideRevisionId = "G-01";
    task.status = "PUBLISHED";
    task.publishedAt = "2026-12-20T00:00:00Z";
    task.configLocked = true;
    task.createdBy = creator;
    task.revision = 1;
    store.putTask(task);
    return task;
  }

  private WorkItem work(String workId, String taskId, String state) {
    WorkItem w = new WorkItem(workId, state);
    w.taskId = taskId;
    w.docId = "doc_001";
    w.dRev = "D-01";
    w.gRev = "G-01";
    w.assigned("PROPOSITION_ANNOTATOR").add(ANNOTATOR);
    w.assigned("TASK_CREATOR").add(CREATOR);
    store.putWork(w);
    return w;
  }

  private Draft propDraft(String draftId, String workId, String owner) {
    Draft d = new Draft(draftId, workId, owner, "PROPOSITION", "ANNOTATE_PROPOSITION");
    d.revision = 1;
    d.content = "seed";
    store.putDraft(d);
    return d;
  }

  private MvcResult perform(MockHttpServletRequestBuilder b) throws Exception {
    return mvc.perform(b).andReturn();
  }

  private JsonNode json(MvcResult r) throws Exception {
    String raw = r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    return raw.isBlank() ? mapper.nullNode() : mapper.readTree(raw);
  }

  @Test
  void archiveFreezesWritesKeepsReadsAndUnarchiveRestores() throws Exception {
    Task task = publishedTask("t_arch", CREATOR);
    task.workIds.add("w_arch");
    WorkItem w = work("w_arch", "t_arch", "PENDING_ELEMENT_ANNOTATION");
    propDraft("d_prop_1", "w_arch", ANNOTATOR);
    var beforeArchive = store.snapshot();

    // 归档：仅创建者；If-Match + Idempotency-Key
    MvcResult res =
        perform(
            post("/api/v1/annotation/tasks/t_arch/archive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-arch")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode body = json(res);
    assertTrue(body.path("archived").asBoolean());
    assertFalse(body.path("archivedAt").asText().isBlank());
    assertEquals("PUBLISHED", body.path("taskStatus").asText());
    assertEquals(2, body.path("revision").asInt());
    assertTrue(task.archived);
    assertEquals(CREATOR, task.archivedBy);
    assertEquals("PENDING_ELEMENT_ANNOTATION", store.work("w_arch").state, "归档不得改变工作项主状态");
    assertEquals(beforeArchive.works(), store.snapshot().works(), "归档不得改工作项修订/版本/提交计数");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    "ARCHIVE_TASK".equals(e.action())
                        && "t_arch".equals(e.objectId())
                        && "OTHER".equals(e.category())
                        && String.valueOf(e.after()).contains("archived=true")),
        "归档应写 ARCHIVE_TASK 审计（before/after）");

    // 同键同摘要重放：回原回执，不重复写审计（即使 If-Match 已过期，回执查询先于版本校验）
    int auditsAfterArchive = store.auditEvents().size();
    MvcResult replay =
        perform(
            post("/api/v1/annotation/tasks/t_arch/archive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-arch")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(200, replay.getResponse().getStatus());
    assertEquals(body.toString(), json(replay).toString(), "重放应返回原回执");
    assertEquals(auditsAfterArchive, store.auditEvents().size(), "重放不得重复写审计");

    // 重复归档（新键）→ 409 STAGE_CLOSED，零副作用
    var beforeDup = store.snapshot();
    MvcResult dup =
        perform(
            post("/api/v1/annotation/tasks/t_arch/archive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-arch-2")
                .header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(409, dup.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(dup).path("error").path("code").asText());
    assertEquals(beforeDup, store.snapshot(), "重复归档被拒不得产生副作用");

    // 归档期间写命令 → 409 STAGE_CLOSED，零副作用（保存草稿本应 200）
    MvcResult blocked =
        perform(
            put("/api/v1/annotation/works/w_arch/drafts/d_prop_1")
                .header("X-Actor-Id", ANNOTATOR)
                .header("Idempotency-Key", "k-save-1")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"修改尝试\"}"));
    assertEquals(409, blocked.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(blocked).path("error").path("code").asText());
    assertEquals(beforeDup, store.snapshot(), "归档期间被拒写命令不得产生任何副作用");
    assertEquals("seed", store.draft("d_prop_1").content);

    // 只读访问与历史版本清单保持可用
    assertEquals(
        200,
        perform(get("/api/v1/annotation/works/w_arch").header("X-Actor-Id", ANNOTATOR))
            .getResponse()
            .getStatus());
    JsonNode hist =
        json(
            perform(
                get("/api/v1/annotation/works/w_arch/history")
                    .header("X-Actor-Id", ANNOTATOR)));
    assertTrue(hist.path("taskArchived").asBoolean(), "归档任务的工作项历史清单仍只读可读");
    JsonNode taskView =
        json(perform(get("/api/v1/annotation/tasks/t_arch").header("X-Actor-Id", CREATOR)));
    assertTrue(taskView.path("archived").asBoolean(), "GET /tasks/{id} 应返回 archived=true");

    // 非创建者（已分配标注员可见任务）归档 → 403 SCOPE_DENIED
    // （先恢复再断言权限，使任务处于未归档可归档状态）
    MvcResult un =
        perform(
            post("/api/v1/annotation/tasks/t_arch/unarchive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-unarch")
                .header("If-Match", "\"2\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(200, un.getResponse().getStatus(), un.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertFalse(task.archived);
    assertEquals(3, task.revision);
    assertTrue(
        store.auditEvents().stream().anyMatch(e -> "UNARCHIVE_TASK".equals(e.action())),
        "恢复应写 UNARCHIVE_TASK 审计");

    // 恢复后写入重新可用
    MvcResult saved =
        perform(
            put("/api/v1/annotation/works/w_arch/drafts/d_prop_1")
                .header("X-Actor-Id", ANNOTATOR)
                .header("Idempotency-Key", "k-save-2")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"恢复后可写\"}"));
    assertEquals(200, saved.getResponse().getStatus(), saved.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals(2, store.draft("d_prop_1").revision);
    assertNotNull(w);

    // 未归档任务恢复 → 409；非创建者归档 → 403
    var beforeUn = store.snapshot();
    MvcResult unAgain =
        perform(
            post("/api/v1/annotation/tasks/t_arch/unarchive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-unarch-2")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(409, unAgain.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(unAgain).path("error").path("code").asText());
    assertEquals(beforeUn, store.snapshot());

    MvcResult denied =
        perform(
            post("/api/v1/annotation/tasks/t_arch/archive")
                .header("X-Actor-Id", ANNOTATOR)
                .header("Idempotency-Key", "k-arch-ann")
                .header("If-Match", "\"3\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(403, denied.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());
    assertEquals(beforeUn, store.snapshot(), "非创建者归档被拒不得产生副作用");

    // 草稿任务不可归档 → 409 STAGE_CLOSED
    Task draftTask = new Task("t_draft");
    draftTask.createdBy = CREATOR;
    draftTask.revision = 1;
    store.putTask(draftTask);
    var beforeDraft = store.snapshot();
    MvcResult draftRes =
        perform(
            post("/api/v1/annotation/tasks/t_draft/archive")
                .header("X-Actor-Id", CREATOR)
                .header("Idempotency-Key", "k-arch-draft")
                .header("If-Match", "\"1\"")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"));
    assertEquals(409, draftRes.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(draftRes).path("error").path("code").asText());
    assertEquals(beforeDraft, store.snapshot(), "草稿任务归档被拒不得产生副作用");
  }

  @Test
  void workHistoryListsVersionsAndExportsCsvWithoutSideEffects() throws Exception {
    Task task = publishedTask("t_hist", CREATOR);
    WorkItem w = work("w_hist", "t_hist", "FINALIZED");
    w.activePRev = "P-04";
    w.archivedPRev = "P-03";
    w.rRev = "R-01";
    w.pRevSequence = 2;
    w.pRevHistory.add("P-03");
    w.pRevHistory.add("P-04");
    w.revision = 9;
    store.appendAudit(
        new AuditEvent(
            "evt_h1", CREATOR, "FREEZE_PROPOSITION", "w_hist", "冻结命题", "2026-12-20T01:02:03Z",
            "FREEZE", null, Map.of("pRev", "P-04")));
    store.appendAudit(
        new AuditEvent(
            "evt_h2", CREATOR, "FINALIZE_RELATION", "w_hist", "关系定稿", "2026-12-20T02:00:00Z",
            "FINALIZE", null, null));
    store.appendAudit(
        new AuditEvent(
            "evt_h3", ANNOTATOR, "SUBMIT_DRAFT", "w_hist", "提交个人草稿", "2026-12-20T02:30:00Z"));
    store.appendAudit(
        new AuditEvent("evt_x", CREATOR, "FREEZE_PROPOSITION", "w_other", "其他工作项", "2026-12-20T03:00:00Z"));
    var before = store.snapshot();

    MvcResult res =
        perform(get("/api/v1/annotation/works/w_hist/history").header("X-Actor-Id", ANNOTATOR));
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode body = json(res);
    assertEquals("w_hist", body.path("workId").asText());
    assertEquals("t_hist", body.path("taskId").asText());
    assertEquals("doc_001", body.path("docId").asText());
    assertEquals("FINALIZED", body.path("state").asText());
    assertFalse(body.path("taskArchived").asBoolean());
    assertEquals("P-04", body.path("activePRev").asText());
    assertEquals("P-03", body.path("archivedPRev").asText());
    assertEquals("R-01", body.path("rRev").asText());
    assertEquals(2, body.path("pRevSequence").asInt());
    JsonNode pHist = body.path("pRevHistory");
    assertEquals(2, pHist.size(), "历史清单应含 P-03 与 P-04：" + pHist);
    assertEquals("P-03", pHist.get(0).path("pRev").asText());
    assertEquals("ARCHIVED", pHist.get(0).path("status").asText(), "旧 pRev 归档为 ARCHIVED");
    assertEquals("P-04", pHist.get(1).path("pRev").asText());
    assertEquals("ACTIVE", pHist.get(1).path("status").asText());
    assertEquals(2, pHist.get(1).path("sequence").asInt());
    JsonNode rHist = body.path("rRevHistory");
    assertEquals(1, rHist.size());
    assertEquals("R-01", rHist.get(0).path("rRev").asText());
    assertEquals("ACTIVE", rHist.get(0).path("status").asText());
    // v1.16（issue #24 第 2 项）：ANNOTATOR 未持 AUDIT_READ → 历史清单附带审计仅本人操作事件
    JsonNode audits = body.path("auditEvents");
    assertEquals(1, audits.size(), "未持 AUDIT_READ 仅返回本人操作事件：" + audits);
    assertEquals("evt_h3", audits.get(0).path("id").asText());
    assertEquals(before, store.snapshot(), "历史版本清单只读，不得有副作用");

    // 持 AUDIT_READ 的运维/创建者主体可见该工作项全部审计事件（含他人操作）
    MvcResult fullRes =
        perform(get("/api/v1/annotation/works/w_hist/history").header("X-Actor-Id", CREATOR));
    assertEquals(200, fullRes.getResponse().getStatus(), fullRes.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode fullAudits = json(fullRes).path("auditEvents");
    assertEquals(3, fullAudits.size(), "持 AUDIT_READ 应返回 objectId=w_hist 的全部审计事件：" + fullAudits);
    assertEquals("evt_h1", fullAudits.get(0).path("id").asText());
    assertEquals("evt_h2", fullAudits.get(1).path("id").asText());
    assertEquals("evt_h3", fullAudits.get(2).path("id").asText());

    // CSV：UTF-8 BOM + 表头 + PROPOSITION/RELATION/AUDIT 行（ANNOTATOR 仅本人审计）
    MvcResult csvRes =
        perform(
            get("/api/v1/annotation/works/w_hist/history")
                .header("X-Actor-Id", ANNOTATOR)
                .param("format", "csv"));
    assertEquals(200, csvRes.getResponse().getStatus());
    assertTrue(
        csvRes.getResponse().getContentType().startsWith("text/csv"),
        "CSV Content-Type 应为 text/csv：" + csvRes.getResponse().getContentType());
    String csv = csvRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csv.startsWith("\uFEFF"), "CSV 应以 UTF-8 BOM 开头");
    assertTrue(csv.contains("versionType,versionId,sequence,status,recordedAt,detail"), "CSV 表头缺失：" + csv);
    assertTrue(csv.contains("PROPOSITION,P-03,1,ARCHIVED,,"), "应含归档版本行：" + csv);
    assertTrue(csv.contains("PROPOSITION,P-04,2,ACTIVE,,"), "应含活跃版本行：" + csv);
    assertTrue(csv.contains("RELATION,R-01,1,ACTIVE,,"), "应含关系版本行：" + csv);
    assertTrue(csv.contains("AUDIT,evt_h3,,OTHER,2026-12-20T02:30:00Z,SUBMIT_DRAFT 提交个人草稿"), "应含本人审计留痕行：" + csv);
    assertFalse(csv.contains("evt_h1"), "未持 AUDIT_READ 的 CSV 不得含他人审计行：" + csv);

    // 持 AUDIT_READ 的创建者 CSV 含该工作项全部审计行
    String csvFull =
        perform(
                get("/api/v1/annotation/works/w_hist/history")
                    .header("X-Actor-Id", CREATOR)
                    .param("format", "csv"))
            .getResponse()
            .getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csvFull.contains("AUDIT,evt_h1,,FREEZE,2026-12-20T01:02:03Z,FREEZE_PROPOSITION 冻结命题"), "应含审计留痕行：" + csvFull);
    assertTrue(csvFull.contains("AUDIT,evt_h3,,"), "应含他人提交行：" + csvFull);
    assertEquals(before, store.snapshot(), "CSV 导出不得有副作用");

    // 非法格式 → 422 INVALID_OPERAND；不可见主体 → 404 NOT_VISIBLE；未认证 → 401
    MvcResult badFormat =
        perform(
            get("/api/v1/annotation/works/w_hist/history")
                .header("X-Actor-Id", ANNOTATOR)
                .param("format", "xml"));
    assertEquals(422, badFormat.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(badFormat).path("error").path("code").asText());

    MvcResult invisible =
        perform(get("/api/v1/annotation/works/w_hist/history").header("X-Actor-Id", "u_other"));
    assertEquals(404, invisible.getResponse().getStatus());
    String invisibleRaw = invisible.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertEquals("NOT_VISIBLE", json(invisible).path("error").path("code").asText());
    assertFalse(invisibleRaw.contains("w_hist"), "404 不得泄露工作项是否存在：" + invisibleRaw);

    assertEquals(
        401,
        perform(get("/api/v1/annotation/works/w_hist/history")).getResponse().getStatus());
  }

  @Test
  void auditExportFiltersJsonCsvAndWritesNothing() throws Exception {
    store.appendAudit(
        new AuditEvent(
            "evt_1", "u_a", "FREEZE_PROPOSITION", "w_1", "冻结,含\"引号\"", "2026-12-20T08:00:00Z",
            "FREEZE", null, Map.of("pRev", "P-01")));
    store.appendAudit(
        new AuditEvent(
            "evt_2", "u_b", "FINALIZE_RELATION", "w_1", "关系定稿", "2026-12-20T09:00:00Z",
            "FINALIZE", null, null));
    store.appendAudit(
        new AuditEvent(
            "evt_3", "u_a", "UNFREEZE", "w_2", "解冻命题", "2026-12-20T10:00:00Z",
            "UNFREEZE", null, null));
    var before = store.snapshot();

    // JSON：按 actor 筛选
    MvcResult res =
        perform(
            get("/api/v1/annotation/audit-events/export")
                .header("X-Actor-Id", CREATOR)
                .param("actor", "u_a"));
    assertEquals(200, res.getResponse().getStatus(), res.getResponse().getContentAsString(StandardCharsets.UTF_8));
    JsonNode body = json(res);
    assertEquals("json", body.path("format").asText());
    assertFalse(body.path("exportedAt").asText().isBlank());
    assertEquals("u_a", body.path("filter").path("actor").asText());
    assertEquals(2, body.path("total").asInt());
    assertEquals("evt_1", body.path("events").get(0).path("id").asText());
    assertEquals("evt_3", body.path("events").get(1).path("id").asText());

    // JSON：category + 时间区间 [from, to)
    MvcResult filtered =
        perform(
            get("/api/v1/annotation/audit-events/export")
                .header("X-Actor-Id", CREATOR)
                .param("category", "FREEZE")
                .param("from", "2026-12-20T07:00:00Z")
                .param("to", "2026-12-20T09:00:00Z"));
    assertEquals(200, filtered.getResponse().getStatus());
    JsonNode fb = json(filtered);
    assertEquals(1, fb.path("total").asInt());
    assertEquals("evt_1", fb.path("events").get(0).path("id").asText());
    assertEquals("FREEZE", fb.path("events").get(0).path("category").asText());
    assertEquals("P-01", fb.path("events").get(0).path("after").path("pRev").asText());

    // CSV：UTF-8 BOM、表头、RFC 4180 转义（含逗号/引号的 detail 与 JSON before/after）
    MvcResult csvRes =
        perform(
            get("/api/v1/annotation/audit-events/export")
                .header("X-Actor-Id", CREATOR)
                .param("actor", "u_a")
                .param("format", "csv"));
    assertEquals(200, csvRes.getResponse().getStatus());
    assertTrue(csvRes.getResponse().getContentType().startsWith("text/csv"));
    String disposition = csvRes.getResponse().getHeader("Content-Disposition");
    assertNotNull(disposition);
    assertTrue(disposition.startsWith("attachment; filename=\"audit-events-"), disposition);
    assertTrue(disposition.endsWith(".csv\""), disposition);
    String csv = csvRes.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertTrue(csv.startsWith("\uFEFF"), "CSV 应以 UTF-8 BOM 开头");
    assertTrue(csv.contains("id,actor,action,category,objectId,detail,at,before,after"), csv);
    assertTrue(csv.contains("\"冻结,含\"\"引号\"\"\""), "含逗号与引号的 detail 应按 RFC 4180 转义：" + csv);
    assertTrue(csv.contains("\"{\"\"pRev\"\":\"\"P-01\"\"}\""), "after 列应为转义后的紧凑 JSON：" + csv);
    assertTrue(csv.contains("evt_3,u_a,UNFREEZE,UNFREEZE,w_2,解冻命题,2026-12-20T10:00:00Z,,"), csv);

    assertEquals(before, store.snapshot(), "导出只读，不得追加审计或改动任何记录");

    // 非法格式 / 非法时间 → 422 INVALID_OPERAND（必报 format / time 字段）
    MvcResult badFormat =
        perform(
            get("/api/v1/annotation/audit-events/export")
                .header("X-Actor-Id", CREATOR)
                .param("format", "xml"));
    assertEquals(422, badFormat.getResponse().getStatus());
    String badFormatRaw = badFormat.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertEquals("INVALID_OPERAND", json(badFormat).path("error").path("code").asText());
    assertTrue(badFormatRaw.contains("format"), "422 应报告 format 字段：" + badFormatRaw);

    MvcResult badTime =
        perform(
            get("/api/v1/annotation/audit-events/export")
                .header("X-Actor-Id", CREATOR)
                .param("from", "not-a-time"));
    assertEquals(422, badTime.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(badTime).path("error").path("code").asText());
    assertEquals(before, store.snapshot(), "被拒导出不得有副作用");

    assertEquals(
        401,
        perform(get("/api/v1/annotation/audit-events/export")).getResponse().getStatus());
  }
}
