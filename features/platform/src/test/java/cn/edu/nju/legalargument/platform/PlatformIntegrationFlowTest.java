package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * issue #12 平台接线流程测试（v1.11）：
 *
 * <ol>
 *   <li>T06 冻结走命题域 {@code freezeForPlatform}：pRev 取真实冻结结果（pRev-*），冻结快照落入绑定，
 *       重放原回执无副作用；未确认/摘要不符/裁定依据不一致均按领域码映射且零写入；
 *   <li>F6 新增关系在首次绑定与写入前读取当前 ACTIVE 冻结快照、调用 {@code RelationValidator.validateCreate}：
 *       合法 S/J 保存内容、表达式、draftRevision 与 graphRevision/graphDirty 并可回读；
 *       非法端点、重复同型、S/A 冲突、需确认告警未附理由均 422 且零写入；非所有者回读 404；
 *   <li>缺失冻结快照不得回退其他版本（409 BASE_CHANGED）。
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformIntegrationFlowTest {

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    store.reset();
    putActor("creator", "TASK_CREATOR");
    putActor("p1", "PROPOSITION_ANNOTATOR");
    putActor("p2", "PROPOSITION_ANNOTATOR");
    putActor("pa", "PROPOSITION_ADJUDICATOR");
    putActor("r1", "RELATION_ANNOTATOR");
    putActor("r2", "RELATION_ANNOTATOR");
    putActor("ra", "RELATION_ADJUDICATOR");
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  private JsonNode json(MvcResult r) throws Exception {
    return mapper.readTree(r.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }

  private String raw(MvcResult r) throws Exception {
    return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
  }

  private MvcResult postJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    var req = post(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    if (body != null) {
      req = req.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return mvc.perform(req).andReturn();
  }

  private MvcResult getWith(String url, String actor) throws Exception {
    return mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
  }

  /** 创建并发布任务（命题轮 2+1、关系轮 2+1），返回 workId，并绑定默认命题工作区。 */
  private String createAndPublish(String keyPrefix) throws Exception {
    String body =
        "{"
            + "\"name\":\"合同纠纷文书标注任务\","
            + "\"guideRevisionId\":\"G-01\","
            + "\"documents\":[{\"docId\":\"doc_001\",\"dRev\":\"D-01\",\"title\":\"文书一\",\"caseNo\":\"(2023)苏0106民初18909号\"}],"
            + "\"diffThreshold\":0.10,"
            + "\"cutToleranceChars\":2,"
            + "\"advanceMode\":\"MANUAL\","
            + "\"rounds\":{"
            + "\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},"
            + "\"relation\":{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}"
            + "}}";
    MvcResult created =
        postJson("/api/v1/annotation/tasks", "creator", keyPrefix + "-create", null, body);
    assertEquals(200, created.getResponse().getStatus(), raw(created));
    String taskId = json(created).path("taskId").asText();
    Task task = store.task(taskId);
    MvcResult published =
        postJson(
            "/api/v1/annotation/tasks/" + taskId + "/publish",
            "creator",
            keyPrefix + "-publish",
            task.etag(),
            "{\"confirm\":true}");
    assertEquals(200, published.getResponse().getStatus(), raw(published));
    String workId = store.task(taskId).workIds.get(0);
    PropositionTestSupport.attach(store, store.work(workId));
    return workId;
  }

  /** 直接把工作项推进到待命题裁定并写入两位有效命题标注员的提交（模拟命题轮完成）。 */
  private void moveToPropositionAdjudication(String workId) {
    WorkItem work = store.work(workId);
    work.state = "PENDING_PROPOSITION_ADJUDICATION";
    work.propositionSubmitters.add("p1");
    work.propositionSubmitters.add("p2");
    work.propositionSubmissionDrafts.add("d_prop_p1");
    work.propositionSubmissionDrafts.add("d_prop_p2");
    work.submittedProposition = 2;
    work.revision++;
  }

  private MvcResult freeze(String workId, String actor, String key, String body) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/freeze",
        actor,
        key,
        store.work(workId).etag(),
        body);
  }

  /** 模拟客户端先 GET /works/{w} 读取当前提交集合摘要，再随冻结请求携带（FZ-10 必填）。 */
  private String digestOf(String workId, String actor) throws Exception {
    JsonNode view = json(getWith("/api/v1/annotation/works/" + workId, actor));
    return view.path("submissionDigest").asText();
  }

  /** 默认种子命题集无 IS，完整冻结请求须同时携带当前摘要与显式 noIssueAcknowledged=true。 */
  private String fullFreezeBody(String digest) {
    return "{\"confirm\":true,\"submissionDigest\":\""
        + digest
        + "\",\"noIssueAcknowledged\":true}";
  }

  @Test
  void t06FreezesThroughPropositionDomainWithRealPRevAndPersistsSnapshot() throws Exception {
    String workId = createAndPublish("k-fz");
    moveToPropositionAdjudication(workId);
    WorkItem work = store.work(workId);
    PropositionBinding binding = store.propositionBinding(workId);
    assertNotNull(binding);
    assertTrue(binding.versions.isEmpty(), "冻结前无冻结版本");
    assertEquals(1, binding.revision);

    // 冻结前读取：工作项视图给出当前提交集合摘要，供客户端随确认请求携带（FZ-10）
    JsonNode beforeView = json(getWith("/api/v1/annotation/works/" + workId, "p1"));
    String digest = beforeView.path("submissionDigest").asText();
    assertFalse(digest.isBlank(), "应暴露当前提交集合摘要");

    MvcResult frozen = freeze(workId, "pa", "k-fz-go", fullFreezeBody(digest));
    String frozenRaw = raw(frozen);
    assertEquals(200, frozen.getResponse().getStatus(), frozenRaw);
    JsonNode fb = json(frozen);
    String pRev = fb.path("pRev").asText();
    assertTrue(pRev.startsWith("pRev-"), "pRev 应来自命题域真实冻结结果：" + frozenRaw);
    assertEquals("PENDING_RELATION_ANNOTATION", fb.path("state").asText());
    assertEquals(1, fb.path("pRevSequence").asInt());
    assertEquals("dec_seed", fb.path("decisionId").asText());
    assertFalse(fb.path("frozenAt").asText().isBlank());

    assertEquals(pRev, work.activePRev, "平台活跃 pRev 应等于命题域返回结果");
    assertEquals(1, work.pRevSequence);
    assertTrue(work.pRevHistory.contains(pRev));
    assertEquals("PENDING_RELATION_ANNOTATION", work.state);

    // 冻结快照随事务落入绑定：elements/decision 来源可追溯
    assertEquals(2, binding.revision, "命题域修订应推进一次");
    assertEquals(1, binding.versions.size());
    var version = binding.versions.get(0);
    assertEquals(pRev, version.pRev());
    assertEquals("ACTIVE", version.status());
    assertEquals(1, version.sequence());
    assertEquals("dec_seed", version.decisionId());
    assertEquals(3, version.elements().size(), "冻结快照应保存 3 个要素");
    assertEquals(List.of("d_prop_p1", "d_prop_p2"), version.sourceSubmissionIds());
    assertEquals(List.of("p1", "p2"), version.participantIds());

    // 回读：activePRev 与历史可读
    JsonNode view = json(getWith("/api/v1/annotation/works/" + workId, "r1"));
    assertEquals(pRev, view.path("activePRev").asText());
    assertTrue(view.path("pRevHistory").toString().contains(pRev));

    // 同键同摘要重放：返回原回执，不再调用冻结、不重复写版本/回执/审计/迁移
    PlatformStore.Snapshot afterFreeze = store.snapshot();
    int audits = store.auditEvents().size();
    int transitions = store.transitions().size();
    MvcResult replay = freeze(workId, "pa", "k-fz-go", fullFreezeBody(digest));
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(frozenRaw.trim(), raw(replay).trim(), "重放应返回原冻结回执");
    assertEquals(afterFreeze, store.snapshot(), "重放不得重复写版本/回执/审计/迁移");
    assertEquals(audits, store.auditEvents().size());
    assertEquals(transitions, store.transitions().size());
  }

  @Test
  void freezeRejectionsMapDomainCodesAndLeaveEverythingUntouched() throws Exception {
    String workId = createAndPublish("k-fzr");
    moveToPropositionAdjudication(workId);
    String digest = digestOf(workId, "p1");
    PlatformStore.Snapshot before = store.snapshot();

    // FZ-10（硬门禁，v1.12）：省略提交集合摘要不得由平台补当前摘要 → 422 INVALID_OPERAND
    MvcResult missingDigest =
        freeze(workId, "pa", "k-missing-digest", "{\"confirm\":true,\"noIssueAcknowledged\":true}");
    assertEquals(422, missingDigest.getResponse().getStatus(), raw(missingDigest));
    assertEquals("INVALID_OPERAND", json(missingDigest).path("error").path("code").asText());
    assertTrue(raw(missingDigest).contains("提交集合摘要"));
    assertEquals(before, store.snapshot(), "缺失摘要不得产生任何写入");

    // FZ-10：submissionDigest=null → 422 INVALID_OPERAND，零写入
    MvcResult nullDigest =
        freeze(
            workId,
            "pa",
            "k-null-digest",
            "{\"confirm\":true,\"submissionDigest\":null,\"noIssueAcknowledged\":true}");
    assertEquals(422, nullDigest.getResponse().getStatus(), raw(nullDigest));
    assertEquals("INVALID_OPERAND", json(nullDigest).path("error").path("code").asText());
    assertTrue(raw(nullDigest).contains("提交集合摘要"));
    assertEquals(before, store.snapshot(), "null 摘要不得产生任何写入");

    // FZ-11：未完成二次确认（携带有效摘要后才到达二次确认校验）
    MvcResult unconfirmed =
        freeze(
            workId,
            "pa",
            "k-unconfirmed",
            "{\"confirm\":false,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(422, unconfirmed.getResponse().getStatus(), raw(unconfirmed));
    assertEquals("VALIDATION_FAILED", json(unconfirmed).path("error").path("code").asText());
    assertTrue(raw(unconfirmed).contains("二次确认"));
    assertEquals(before, store.snapshot(), "被拒冻结不得改工作项/绑定/回执/审计/迁移");
    assertEquals("PENDING_PROPOSITION_ADJUDICATION", store.work(workId).state);
    assertNull(store.work(workId).activePRev);

    // FZ-10：提交集合摘要与当前集合不一致 → 409 BASE_CHANGED
    MvcResult stale =
        freeze(
            workId,
            "pa",
            "k-stale",
            "{\"confirm\":true,\"submissionDigest\":\"stale-digest\",\"noIssueAcknowledged\":true}");
    assertEquals(409, stale.getResponse().getStatus(), raw(stale));
    assertEquals("BASE_CHANGED", json(stale).path("error").path("code").asText());
    assertTrue(raw(stale).contains("提交集合摘要"));
    assertEquals(before, store.snapshot(), "摘要不符不得产生任何写入");

    // FZ-09：裁定理由与已保存依据不一致
    MvcResult mismatch =
        freeze(
            workId,
            "pa",
            "k-mismatch",
            "{\"confirm\":true,\"submissionDigest\":\""
                + digest
                + "\",\"noIssueAcknowledged\":true,\"reason\":\"另一套理由\"}");
    assertEquals(422, mismatch.getResponse().getStatus(), raw(mismatch));
    assertEquals("VALIDATION_FAILED", json(mismatch).path("error").path("code").asText());
    assertTrue(raw(mismatch).contains("裁定理由"));
    assertEquals(before, store.snapshot(), "裁定依据不一致不得产生任何写入");

    // FZ-12：全文无 IS 但未显式确认（省略 / false）→ 422 VALIDATION_FAILED，不得以默认值替代
    MvcResult ackOmitted =
        freeze(
            workId,
            "pa",
            "k-ack-omitted",
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(422, ackOmitted.getResponse().getStatus(), raw(ackOmitted));
    assertEquals("VALIDATION_FAILED", json(ackOmitted).path("error").path("code").asText());
    assertTrue(raw(ackOmitted).contains("显式确认"));
    assertEquals(before, store.snapshot(), "未显式确认无 IS 不得产生任何写入");

    MvcResult ackFalse =
        freeze(
            workId,
            "pa",
            "k-ack-false",
            "{\"confirm\":true,\"submissionDigest\":\""
                + digest
                + "\",\"noIssueAcknowledged\":false}");
    assertEquals(422, ackFalse.getResponse().getStatus(), raw(ackFalse));
    assertEquals("VALIDATION_FAILED", json(ackFalse).path("error").path("code").asText());
    assertTrue(raw(ackFalse).contains("显式确认"));
    assertEquals(before, store.snapshot(), "noIssueAcknowledged=false 不得替代 true");

    // 修正载荷后（同键 k-unconfirmed 此前被拒不写回执）可成功冻结
    MvcResult ok = freeze(workId, "pa", "k-unconfirmed", fullFreezeBody(digest));
    assertEquals(200, ok.getResponse().getStatus(), raw(ok));
    assertTrue(json(ok).path("pRev").asText().startsWith("pRev-"));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);

    // 成功回执已写入：同键异摘要 → 409 KEY_REUSED，不改状态、不重写任何记录
    PlatformStore.Snapshot afterOk = store.snapshot();
    MvcResult reused =
        freeze(
            workId,
            "pa",
            "k-unconfirmed",
            "{\"confirm\":false,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(409, reused.getResponse().getStatus(), raw(reused));
    assertEquals("KEY_REUSED", json(reused).path("error").path("code").asText());
    assertEquals(afterOk, store.snapshot());
  }

  @Test
  void freezeWithoutIssueAcknowledgmentSucceedsWhenDraftContainsIssueFocus() throws Exception {
    String workId = createAndPublish("k-is");
    moveToPropositionAdjudication(workId);
    PropositionBinding binding = store.propositionBinding(workId);
    // 有 IS 的命题集：p1(IS 争议焦点) + p2(SF) + p3(SM)，覆盖全部切割单元
    String text = PropositionTestSupport.TEXT;
    binding.draft =
        new java.util.ArrayList<>(
            List.of(
                new cn.edu.nju.legalargument.proposition.PropositionElement(
                    "p1",
                    1,
                    0,
                    4,
                    "IS",
                    cn.edu.nju.legalargument.proposition.PropositionWorkspace.hash(
                        text.substring(0, 4)),
                    java.util.Set.of(),
                    List.of()),
                binding.draft.get(1),
                binding.draft.get(2)));
    String digest = digestOf(workId, "p1");
    // 有 IS 时无需 noIssueAcknowledged 显式确认（FZ-12 仅针对全文无 IS）
    MvcResult frozen =
        freeze(
            workId,
            "pa",
            "k-is-freeze",
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    String frozenRaw = raw(frozen);
    assertEquals(200, frozen.getResponse().getStatus(), frozenRaw);
    assertTrue(json(frozen).path("pRev").asText().startsWith("pRev-"));
    assertEquals("PENDING_RELATION_ANNOTATION", store.work(workId).state);
    var version = binding.versions.get(0);
    assertTrue(
        version.elements().stream().anyMatch(e -> "IS".equals(e.typeCode())),
        "冻结快照应包含 IS 要素");
  }

  @Test
  void addRelationValidatesAgainstFrozenSnapshotAndPersistsReadback() throws Exception {
    String workId = createAndPublish("k-rel");
    moveToPropositionAdjudication(workId);
    String relDigest = digestOf(workId, "p1");
    MvcResult frozen = freeze(workId, "pa", "k-rel-freeze", fullFreezeBody(relDigest));
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);

    Draft draft = new Draft("d_rel_flow", workId, "r1", "RELATION", "ANNOTATE_RELATION");
    draft.content = "seed";
    store.putDraft(draft);
    String relUrl = "/api/v1/annotation/works/" + workId + "/drafts/d_rel_flow/relations";
    String draftUrl = "/api/v1/annotation/works/" + workId + "/drafts/d_rel_flow";

    // 请求 pRev 与活跃基准不一致 → 409 BASE_CHANGED，零写入（草稿仍未首次绑定）
    MvcResult wrongBase =
        postJson(
            relUrl,
            "r1",
            "k-rel-wrong",
            draft.etag(),
            "{\"pRev\":\"P-OLD\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(409, wrongBase.getResponse().getStatus(), raw(wrongBase));
    assertEquals("BASE_CHANGED", json(wrongBase).path("error").path("code").asText());
    assertNull(draft.boundPRev, "被拒请求不得完成首次绑定");
    assertEquals(1, draft.revision);
    assertEquals(0, draft.relations.size());
    assertEquals(0, draft.graphRevision);

    // 合法 S(p1, p2)：通过 RelationValidator，写入内容/表达式/修订/图版本
    String sBody =
        "{\"pRev\":\"" + pRev + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}";
    MvcResult added = postJson(relUrl, "r1", "k-rel-s", draft.etag(), sBody);
    String addedRaw = raw(added);
    assertEquals(200, added.getResponse().getStatus(), addedRaw);
    JsonNode ab = json(added);
    assertEquals("R-01", ab.path("relationId").asText());
    assertEquals("S(p1, p2)", ab.path("expression").asText());
    assertEquals(2, ab.path("draftRevision").asInt());
    assertEquals(1, ab.path("graphRevision").asInt());
    assertTrue(ab.path("graphDirty").asBoolean());
    assertEquals(pRev, ab.path("boundPRev").asText());
    assertEquals(0, ab.path("warnings").size());
    assertEquals(2, ab.path("operands").size());

    assertEquals(1, draft.relations.size());
    StoredRelation saved = draft.relations.get(0);
    assertEquals("S(p1, p2)", saved.expression);
    assertEquals(pRev, saved.pRev);
    assertEquals(pRev, draft.boundPRev, "首次成功写入应由服务端绑定当前活跃 pRev");
    assertEquals(1, draft.graphRevision);
    assertTrue(draft.graphDirty);
    assertEquals(2, draft.revision);

    // 回读（所有者）：新增关系与表达式可见
    MvcResult read = getWith(draftUrl, "r1");
    String readRaw = raw(read);
    assertEquals(200, read.getResponse().getStatus(), readRaw);
    JsonNode rb = json(read);
    assertEquals(pRev, rb.path("boundPRev").asText());
    assertEquals(1, rb.path("graphRevision").asInt());
    assertTrue(rb.path("graphDirty").asBoolean());
    assertEquals(1, rb.path("relations").size());
    assertEquals("R-01", rb.path("relations").get(0).path("relationId").asText());
    assertEquals("S(p1, p2)", rb.path("relations").get(0).path("expression").asText());
    assertEquals("SOURCE", rb.path("relations").get(0).path("operands").get(0).path("role").asText());
    assertEquals("p2", rb.path("relations").get(0).path("operands").get(1).path("id").asText());

    // 同轮其他标注员读取他人草稿 → 404 NOT_VISIBLE，不泄露存在性
    MvcResult otherRead = getWith(draftUrl, "r2");
    assertEquals(404, otherRead.getResponse().getStatus(), raw(otherRead));
    assertEquals("NOT_VISIBLE", json(otherRead).path("error").path("code").asText());
    assertFalse(raw(otherRead).contains("d_rel_flow"));

    // 幂等重放：原回执，不重复新增/递增修订/图版本/回执
    PlatformStore.Snapshot afterFirstAdd = store.snapshot();
    MvcResult replay = postJson(relUrl, "r1", "k-rel-s", "\"2\"", sBody);
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(addedRaw.trim(), raw(replay).trim(), "重放应返回原成功回执");
    assertEquals(afterFirstAdd, store.snapshot(), "重放不得重复新增关系或递增修订/图版本");
    assertEquals(1, draft.relations.size());
    assertEquals(1, draft.graphRevision);

    // 非法端点 p_missing → 422 INVALID_OPERAND 定位操作数，零写入
    PlatformStore.Snapshot beforeBad = store.snapshot();
    MvcResult badOperand =
        postJson(
            relUrl,
            "r1",
            "k-rel-bad",
            "\"2\"",
            "{\"pRev\":\"" + pRev + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p_missing\"}]}");
    assertEquals(422, badOperand.getResponse().getStatus(), raw(badOperand));
    assertEquals("INVALID_OPERAND", json(badOperand).path("error").path("code").asText());
    assertTrue(raw(badOperand).contains("p_missing"), "details 应定位操作数 id：" + raw(badOperand));
    assertEquals(beforeBad, store.snapshot(), "非法端点不得改关系内容/修订/图版本/回执/审计");
    assertEquals(1, draft.relations.size());
    assertEquals(1, draft.graphRevision);
    assertEquals(2, draft.revision);

    // 重复同型 S(p1,p2) → 422 VALIDATION_FAILED 零写入
    MvcResult duplicate = postJson(relUrl, "r1", "k-rel-dup", "\"2\"", sBody);
    assertEquals(422, duplicate.getResponse().getStatus(), raw(duplicate));
    assertEquals("VALIDATION_FAILED", json(duplicate).path("error").path("code").asText());
    assertTrue(raw(duplicate).contains("同类型关系重复"));
    assertEquals(beforeBad, store.snapshot());

    // S/A 冲突未决：未给例外理由 → 422；附 exceptionReason 后保存
    String aBody =
        "{\"pRev\":\""
            + pRev
            + "\",\"kind\":\"A\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}";
    MvcResult conflict = postJson(relUrl, "r1", "k-rel-a1", "\"2\"", aBody);
    assertEquals(422, conflict.getResponse().getStatus(), raw(conflict));
    assertEquals("VALIDATION_FAILED", json(conflict).path("error").path("code").asText());
    assertTrue(raw(conflict).contains("二选一"));
    assertEquals(beforeBad, store.snapshot());

    MvcResult aWithReason =
        postJson(
            relUrl,
            "r1",
            "k-rel-a2",
            "\"2\"",
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"A\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}],\"exceptionReason\":\"端点在特别程序中作例外处理\"}");
    assertEquals(200, aWithReason.getResponse().getStatus(), raw(aWithReason));
    JsonNode arb = json(aWithReason);
    assertEquals("R-02", arb.path("relationId").asText());
    assertEquals("A(p1, p2)", arb.path("expression").asText());
    assertEquals("端点在特别程序中作例外处理", arb.path("exceptionReason").asText());
    assertEquals(3, draft.revision);
    assertEquals(2, draft.graphRevision);
    assertEquals(2, draft.relations.size());

    // 跨类型反对（SF→SM）触发需确认告警：缺 confirmationReason → 422 零写入；附理由后保存并回告警
    PlatformStore.Snapshot beforeWarn = store.snapshot();
    String crossBody =
        "{\"pRev\":\""
            + pRev
            + "\",\"kind\":\"A\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p3\"}]}";
    MvcResult warnBlocked = postJson(relUrl, "r1", "k-rel-w1", "\"3\"", crossBody);
    assertEquals(422, warnBlocked.getResponse().getStatus(), raw(warnBlocked));
    assertEquals("VALIDATION_FAILED", json(warnBlocked).path("error").path("code").asText());
    assertTrue(raw(warnBlocked).contains("确认理由"));
    assertTrue(raw(warnBlocked).contains("confirmationReason"));
    assertEquals(beforeWarn, store.snapshot(), "需确认未确认不得写入");

    MvcResult warnSaved =
        postJson(
            relUrl,
            "r1",
            "k-rel-w2",
            "\"3\"",
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"A\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p3\"}],\"confirmationReason\":\"跨类型反对经人工从严确认\"}");
    assertEquals(200, warnSaved.getResponse().getStatus(), raw(warnSaved));
    JsonNode wb = json(warnSaved);
    assertEquals("R-03", wb.path("relationId").asText());
    assertEquals("A(p2, p3)", wb.path("expression").asText());
    assertEquals(1, wb.path("warnings").size());
    assertEquals("CROSS_TYPE_ATTACK", wb.path("warnings").get(0).path("code").asText());
    assertEquals("跨类型反对经人工从严确认", wb.path("confirmationReason").asText());
    assertEquals(3, draft.relations.size());
    assertEquals(4, draft.revision);
    assertEquals(3, draft.graphRevision);

    // J 成员简写：请求顺序 [p2, p1] 校验通过后按显示序号升序重排、自 1 重编号保存并回显（v1.12）
    MvcResult jResult =
        postJson(
            relUrl,
            "r1",
            "k-rel-j",
            draft.etag(),
            "{\"pRev\":\"" + pRev + "\",\"kind\":\"J\",\"members\":[\"p2\",\"p1\"]}");
    assertEquals(200, jResult.getResponse().getStatus(), raw(jResult));
    JsonNode jb = json(jResult);
    assertEquals("R-04", jb.path("relationId").asText());
    assertEquals("J(p1, p2)", jb.path("expression").asText(), "J 成员表达式应按显示序号升序");
    assertEquals("p1", jb.path("operands").get(0).path("id").asText(), "J/I 成功后操作数按显示序号升序存储");
    assertEquals(1, jb.path("operands").get(0).path("ordinal").asInt());
    assertEquals("p2", jb.path("operands").get(1).path("id").asText());
    assertEquals(2, jb.path("operands").get(1).path("ordinal").asInt());
    assertEquals("p1", draft.relations.get(3).operands.get(0).id(), "草稿内持久化顺序应与回显一致");
    assertEquals(1, draft.relations.get(3).operands.get(0).ordinal());
    assertEquals(4, draft.relations.size());
    assertEquals(5, draft.revision);
    assertEquals(4, draft.graphRevision);

    // 回读全部四条关系与表达式
    JsonNode finalDraft = json(getWith(draftUrl, "r1"));
    assertEquals(4, finalDraft.path("relations").size());
    assertEquals("S(p1, p2)", finalDraft.path("relations").get(0).path("expression").asText());
    assertEquals("J(p1, p2)", finalDraft.path("relations").get(3).path("expression").asText());
    assertEquals(
        "p1", finalDraft.path("relations").get(3).path("operands").get(0).path("id").asText());
    assertEquals(
        1, finalDraft.path("relations").get(3).path("operands").get(0).path("ordinal").asInt());
    assertEquals(4, finalDraft.path("graphRevision").asInt());
    assertTrue(finalDraft.path("graphDirty").asBoolean());
  }

  @Test
  void addRelationWithoutActiveFrozenSnapshotIsRejectedWithoutFallback() throws Exception {
    String workId = createAndPublish("k-miss");
    WorkItem work = store.work(workId);
    // 活跃指针指向 P-04，但命题绑定只有（默认无）历史，不存在对应 ACTIVE 快照
    work.state = "PENDING_RELATION_ANNOTATION";
    work.activePRev = "P-04";
    Draft draft = new Draft("d_rel_miss", workId, "r1", "RELATION", "ANNOTATE_RELATION");
    draft.boundPRev = "P-04";
    draft.revision = 1;
    store.putDraft(draft);
    PlatformStore.Snapshot before = store.snapshot();
    MvcResult result =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_rel_miss/relations",
            "r1",
            "k-miss-1",
            draft.etag(),
            "{\"pRev\":\"P-04\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(409, result.getResponse().getStatus(), raw(result));
    assertEquals("BASE_CHANGED", json(result).path("error").path("code").asText());
    assertTrue(raw(result).contains("冻结命题快照"));
    assertEquals(before, store.snapshot(), "缺失冻结快照不得回退其他版本或产生任何写入");
    assertEquals(0, draft.relations.size());
    assertEquals(1, draft.revision);
    assertEquals(0, draft.graphRevision);
    assertFalse(draft.graphDirty);
  }
}
