package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 定稿前回退三步链（gates.json U1、states.json T09、P-04、设计 §3.7.3）：
 * 关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿；以及各步的角色限制。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformReopenFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    store.putActor(new Actor("u_rel", new LinkedHashSet<>(Set.of("RELATION_ADJUDICATOR")), null));
    store.putActor(new Actor("u_creator", new LinkedHashSet<>(Set.of("TASK_CREATOR")), null));
    store.putActor(
        new Actor("u_prop", new LinkedHashSet<>(Set.of("PROPOSITION_ADJUDICATOR")), null));
    // v1.9：冻结/定稿前按有效分配校验两轮人员（≥2 标注员 + 恰 1 裁定者）
    store.putActor(new Actor("u_p1", new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.putActor(new Actor("u_p2", new LinkedHashSet<>(Set.of("PROPOSITION_ANNOTATOR")), null));
    store.putActor(
        new Actor("u_r1", new LinkedHashSet<>(Set.of("RELATION_ANNOTATOR")), null));
    store.putActor(
        new Actor("u_r2", new LinkedHashSet<>(Set.of("RELATION_ANNOTATOR")), null));

    WorkItem work = new WorkItem("w_flow", "PENDING_RELATION_ADJUDICATION");
    work.activePRev = "P-03";
    work.revision = 1;
    work.assigned("RELATION_ADJUDICATOR").add("u_rel");
    work.assigned("RELATION_ANNOTATOR").add("u_r1");
    work.assigned("RELATION_ANNOTATOR").add("u_r2");
    work.assigned("TASK_CREATOR").add("u_creator");
    work.assigned("PROPOSITION_ADJUDICATOR").add("u_prop");
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p1");
    work.assigned("PROPOSITION_ANNOTATOR").add("u_p2");
    store.putWork(work);
    // v1.11：w_flow 已有活跃 pRev P-03 → 绑定命题工作区并预置 P-03 冻结历史（重冻结生成新 pRev）
    PropositionTestSupport.attach(store, work);
  }

  @Test
  void threeStepReopenChainExecutesT09() throws Exception {
    String base = "/api/v1/annotation/works/w_flow/reopen-requests";
    String body = "{\"reason\":\"根因位于命题轮\",\"impactPreview\":\"受影响关系 2 条\"}";

    // 第一步：关系裁定者提交回退申请（不改变主状态）
    MvcResult submitted =
        mvc.perform(
                post(base)
                    .header("X-Actor-Id", "u_rel")
                    .header("Idempotency-Key", "k-reopen-1")
                    .header("If-Match", "\"1\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode submitBody = mapper.readTree(submitted.getResponse().getContentAsString(StandardCharsets.UTF_8));
    String requestId = submitBody.path("requestId").asText();
    assertTrue(requestId.startsWith("rr_"), "应返回申请号：" + submitBody);
    assertEquals("SUBMITTED", submitBody.path("status").asText());
    assertEquals("P-03", submitBody.path("originalPRev").asText());
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work("w_flow").state, "申请不改变主状态");
    assertEquals(1, store.reopenRequestCount());

    // 幂等重放：同键同摘要返回同一申请号，不重复建申请、不重复写审计
    int auditAfterSubmit = store.auditEvents().size();
    MvcResult replayed =
        mvc.perform(
                post(base)
                    .header("X-Actor-Id", "u_rel")
                    .header("Idempotency-Key", "k-reopen-1")
                    .header("If-Match", "\"1\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andReturn();
    assertEquals(
        requestId,
        mapper
            .readTree(replayed.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("requestId")
            .asText());
    assertEquals(1, store.reopenRequestCount(), "重放不得重复建申请");
    assertEquals(auditAfterSubmit, store.auditEvents().size(), "重放不得重复写审计");

    // 第二步：任务创建者审批
    MvcResult approved =
        mvc.perform(
                post(base + "/" + requestId + "/approve")
                    .header("X-Actor-Id", "u_creator")
                    .header("Idempotency-Key", "k-reopen-2")
                    .header("If-Match", "\"1\""))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode approveBody = mapper.readTree(approved.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("APPROVED", approveBody.path("status").asText());
    assertEquals("APPROVED", store.reopenRequest(requestId).status);
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work("w_flow").state, "审批不改变主状态");

    // 第三步：命题裁定者建立新稿（T09）
    // v1.13（issue #15 意见 4）：预置关系轮已结束子标记，T09 执行后应清除并仅保留 PROPOSITION_REVISION_FLAG
    store.work("w_flow").subFlags.add("ADJUDICATION_DRAFT");
    store.work("w_flow").subFlags.add("PENDING_RECHECK");
    MvcResult executed =
        mvc.perform(
                post(base + "/" + requestId + "/execute")
                    .header("X-Actor-Id", "u_prop")
                    .header("Idempotency-Key", "k-reopen-3")
                    .header("If-Match", "\"1\""))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode execBody = mapper.readTree(executed.getResponse().getContentAsString(StandardCharsets.UTF_8));
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", execBody.path("state").asText());
    assertEquals("P-03", execBody.path("archivedPRev").asText());
    assertTrue(execBody.path("relationsPendingReview").asBoolean());
    assertTrue(execBody.path("activePRev").isNull(), "活动关系基准指针应清空");

    WorkItem work = store.work("w_flow");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", work.state);
    assertTrue(work.subFlags.contains("PROPOSITION_REVISION_FLAG"), "应附命题修订标记");
    // v1.13（issue #15 意见 4）：回退后清除关系轮已结束子标记，仅保留命题修订标记
    assertEquals(
        java.util.Set.of("PROPOSITION_REVISION_FLAG"),
        work.subFlags,
        "T09 应清除关系轮已结束子标记（ADJUDICATION_DRAFT / PENDING_RECHECK）");
    assertEquals(1, execBody.path("subFlags").size(), "响应 subFlags 仅含命题修订标记：" + execBody);
    assertEquals("PROPOSITION_REVISION_FLAG", execBody.path("subFlags").get(0).asText());
    assertNull(work.activePRev, "应清空活跃 pRev");
    assertEquals("P-03", work.archivedPRev, "旧 pRev 应保留为历史");
    assertTrue(work.relationsPendingReview, "受影响关系应置待复核");
    assertEquals("EXECUTED", store.reopenRequest(requestId).status);

    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals("T09")
                        && t.action().equals("APPROVE_ROLLBACK_BEFORE_FINALIZE")
                        && t.fromState().equals("PENDING_RELATION_ADJUDICATION")
                        && t.toState().equals("PENDING_PROPOSITION_ADJUDICATION")),
        "应写入 T09 状态变更版本记录");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(e -> e.action().equals("UNFREEZE") && e.objectId().equals("w_flow")),
        "解冻应写入强制审计（FR-F16-02）");
  }

  @Test
  void stepRolesAreEnforced() throws Exception {
    String base = "/api/v1/annotation/works/w_flow/reopen-requests";

    // 非关系裁定者不能提交回退申请
    mvc.perform(
            post(base)
                .header("X-Actor-Id", "u_prop")
                .header("Idempotency-Key", "k-role-1")
                .header("If-Match", "\"1\""))
        .andExpect(status().isForbidden());

    // 先由关系裁定者提交、再由非任务创建者审批 → 403
    MvcResult submitted =
        mvc.perform(
                post(base)
                    .header("X-Actor-Id", "u_rel")
                    .header("Idempotency-Key", "k-role-2")
                    .header("If-Match", "\"1\""))
            .andExpect(status().isOk())
            .andReturn();
    String requestId =
        mapper
            .readTree(submitted.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("requestId")
            .asText();
    mvc.perform(
            post(base + "/" + requestId + "/approve")
                .header("X-Actor-Id", "u_rel")
                .header("Idempotency-Key", "k-role-3")
                .header("If-Match", "\"1\""))
        .andExpect(status().isForbidden());

    // 任务创建者审批后，非命题裁定者不能执行
    mvc.perform(
            post(base + "/" + requestId + "/approve")
                .header("X-Actor-Id", "u_creator")
                .header("Idempotency-Key", "k-role-4")
                .header("If-Match", "\"1\""))
        .andExpect(status().isOk());
    mvc.perform(
            post(base + "/" + requestId + "/execute")
                .header("X-Actor-Id", "u_creator")
                .header("Idempotency-Key", "k-role-5")
                .header("If-Match", "\"1\""))
        .andExpect(status().isForbidden());

    assertNotNull(store.work("w_flow"));
    assertEquals("PENDING_RELATION_ADJUDICATION", store.work("w_flow").state, "越权请求不得改变状态");
  }

  @Test
  void rollbackRecordsWorkItemRevisionAndRefreezeCreatesNewPRev() throws Exception {
    String base = "/api/v1/annotation/works/w_flow/reopen-requests";
    String body = "{\"reason\":\"根因位于命题轮\",\"impactPreview\":\"受影响关系 2 条\"}";

    MvcResult submitted =
        mvc.perform(
                post(base)
                    .header("X-Actor-Id", "u_rel")
                    .header("Idempotency-Key", "k-ref-1")
                    .header("If-Match", "\"1\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode submitBody =
        mapper.readTree(submitted.getResponse().getContentAsString(StandardCharsets.UTF_8));
    String requestId = submitBody.path("requestId").asText();
    assertEquals(1L, submitBody.path("workItemRevision").asLong(), "回退申请应记录申请时的工作项修订号");
    assertEquals(1L, store.reopenRequest(requestId).workItemRevisionAtRequest);

    mvc.perform(
            post(base + "/" + requestId + "/approve")
                .header("X-Actor-Id", "u_creator")
                .header("Idempotency-Key", "k-ref-2")
                .header("If-Match", "\"1\""))
        .andExpect(status().isOk());
    mvc.perform(
            post(base + "/" + requestId + "/execute")
                .header("X-Actor-Id", "u_prop")
                .header("Idempotency-Key", "k-ref-3")
                .header("If-Match", "\"1\""))
        .andExpect(status().isOk());
    WorkItem work = store.work("w_flow");
    assertEquals("P-03", work.archivedPRev, "T09 后旧 pRev 应归档为历史");

    // T09 解冻后再次冻结：全部命题提交齐备（模型注入有效提交者），必须生成新 pRev，不得复用 P-03
    work.propositionSubmitters.add("u_p1");
    work.propositionSubmitters.add("u_p2");
    MvcResult view =
        mvc.perform(get("/api/v1/annotation/works/w_flow").header("X-Actor-Id", "u_prop"))
            .andExpect(status().isOk())
            .andReturn();
    String digest =
        mapper
            .readTree(view.getResponse().getContentAsString(StandardCharsets.UTF_8))
            .path("submissionDigest")
            .asText();
    MvcResult refrozen =
        mvc.perform(
                post("/api/v1/annotation/works/w_flow/freeze")
                    .header("X-Actor-Id", "u_prop")
                    .header("Idempotency-Key", "k-ref-freeze")
                    .header("If-Match", work.etag())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"confirm\":true,\"submissionDigest\":\""
                            + digest
                            + "\",\"noIssueAcknowledged\":true}"))
            .andExpect(status().isOk())
            .andReturn();
    JsonNode freezeBody =
        mapper.readTree(refrozen.getResponse().getContentAsString(StandardCharsets.UTF_8));
    String newPRev = freezeBody.path("pRev").asText();
    assertEquals("P-03", work.archivedPRev, "归档基准保持为旧 P-03");
    assertTrue(newPRev.startsWith("pRev-"), "重新冻结应返回命题域真实冻结 pRev：" + newPRev);
    assertTrue(!"P-03".equals(newPRev), "重新冻结不得复用被归档的旧 pRev");
    assertEquals(2, work.pRevSequence, "冻结序号应递增");
    assertEquals(2, freezeBody.path("pRevSequence").asInt());
    assertEquals(newPRev, work.activePRev, "活跃 pRev 指向新版本");
    assertEquals("PENDING_RELATION_ANNOTATION", work.state);
    assertEquals(0, work.submittedRelation, "新一轮关系轮按新 pRev 重新归集提交");
    assertTrue(work.relationSubmitters.isEmpty());
    cn.edu.nju.legalargument.platform.kernel.PropositionBinding binding =
        store.propositionBinding("w_flow");
    assertNotNull(binding, "命题绑定应存在");
    assertTrue(
        binding.versions.stream().anyMatch(v -> v.pRev().equals("P-03") && "SUPERSEDED".equals(v.status())),
        "旧 P-03 应保留为历史且状态 SUPERSEDED");
    assertTrue(
        binding.versions.stream().anyMatch(v -> v.pRev().equals(newPRev) && "ACTIVE".equals(v.status())),
        "新 pRev 应为 ACTIVE 冻结快照");
  }
}
