package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.Notification;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 平台域契约测试：逐条执行 contracts/platform/negative-cases.json（v1.15 共 73 条，含 NC-17~19 切割放行、
 * NC-20~22 回退三步链、NC-23/24 提交推进、NC-25 同人去重、NC-26~28 草稿可见性/只读、NC-29 重新冻结新 pRev、
 * NC-30~32 旧 pRev 关系草稿绑定基准被拒、NC-33 新基准草稿正向推进、NC-34~40 任务配置草稿与发布 T01
 * （缺项 422、非配置者 403、兼任未确认 422、已发布再发布 409、阈值越界 422、发布生成每案工作项、同键重放）、
 * NC-41/42 冻结前关系轮补齐、NC-43 切点容差超大整数不截断、NC-44 未注册人员发布配置、NC-45 双关系裁定者、
 * NC-46~49 人员变更路由权限/已开始只增不减/无效人员/兼任未确认、NC-50~52 命题域真实冻结拒绝
 * （FZ-10 摘要不符 409 BASE_CHANGED、FZ-09 裁定依据不一致 422、FZ-11 未二次确认 422）、
 * NC-53 合法新增关系 S(p1,p2) 持久化内容/表达式/图版本并回读、NC-54 非法端点 422 INVALID_OPERAND 零写入、
 * NC-55/56 冻结省略/null 提交集合摘要 → 422 INVALID_OPERAND（FZ-10，不得补默认值）、
 * NC-57/58 全文无 IS 未显式确认（省略/false）→ 422 VALIDATION_FAILED（FZ-12）、
 * NC-59/60 角色被撤销后读取原工作项 → 404 NOT_VISIBLE（有效分配可见性，不泄露存在性）、
 * NC-61 裁定阶段同人补交 → 置 PENDING_RECHECK 且不重复计数/不写自环、NC-62 冻结清除命题轮子标记、
 * NC-63 定稿清除已结束子标记（FINALIZED subFlags 为空）、NC-64~69 归档/历史版本清单/审计导出、NC-70~73 v1.15 通知 kind 非法 422 / 发布 TASK_ASSIGNED / T03 STAGE_ADVANCED / UNARCHIVE_TASK 审计完整、
 * NC-74 未持 AUDIT_READ 导出审计 403 SCOPE_DENIED、NC-75 可见标注员历史清单附带审计仅本人事件、NC-76 持 AUDIT_READ 筛选审计列表返回全部匹配事件；
 * v1.17：NC-77 定稿省略提交集合摘要 422 INVALID_OPERAND、NC-78 摘要过期 409 BASE_CHANGED、NC-79 未显式 confirm 422 VALIDATION_FAILED、
 * NC-80 定稿前结构完整性校验未通过（悬空操作数 FN-05）422 VALIDATION_FAILED 定位且零副作用、NC-81 合法权威关系集定稿成功写 rRev/T08/FINALIZE 审计）。
 * v1.26：NC-87 权威草稿缺失却有 ADOPT 采纳项 422、NC-88 采纳签名未命中权威草稿 422、NC-89 零关系仅 REDRAW 未显式 noRelationConfirmed 422、
 * NC-90 同 pRev 下认定记录关联报告已过期（非 current）422 要求重新比对复核。
 *
 * <p>期望值全部从契约 JSON 读取（HTTP 状态、唯一错误码、固定文案、mustReport 必报项、
 * 状态保持/推进、无持久化副作用、重放不重复写入、争议放行留痕），实现不得反向改测试迁就代码。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformNegativeCasesTest {

  private static final String CASES_RESOURCE = "contracts/platform/negative-cases.json";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private PlatformKernel kernel;
  @Autowired private ObjectMapper mapper;

  private JsonNode cases;

  @BeforeEach
  void loadContract() throws Exception {
    store.reset();
    try (var in = new ClassPathResource(CASES_RESOURCE).getInputStream()) {
      cases = mapper.readTree(in).path("cases");
    }
  }

  @TestFactory
  Stream<DynamicTest> platformNegativeCases() {
    List<DynamicTest> tests = new ArrayList<>();
    assertEquals(90, cases.size(), "contracts/platform/negative-cases.json 应含 90 条用例（v1.26）");
    for (JsonNode c : cases) {
      String id = c.path("id").asText();
      String title = c.path("title").asText();
      tests.add(DynamicTest.dynamicTest(id + " " + title, () -> runCase(c)));
    }
    return tests.stream();
  }

  private void runCase(JsonNode c) throws Exception {
    ContractCaseSupport.Prepared p = ContractCaseSupport.prepare(c, store, mapper, kernel);
    MvcResult result = mvc.perform(p.request()).andReturn();
    int status = result.getResponse().getStatus();
    String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    JsonNode body = raw.isBlank() ? mapper.nullNode() : mapper.readTree(raw);
    JsonNode expect = c.path("expect");
    String kind = c.path("kind").asText();

    switch (kind) {
      case "REPLAY" -> assertReplay(c, p, status, body, raw);
      case "POSITIVE" -> assertPositive(c, p, expect, status, body, raw);
      case "DEDUPE" -> assertDedupe(c, p, expect, status, body, raw);
      case "REFREEZE" -> assertRefreeze(c, p, expect, status, body, raw);
      case "RELATION_ADVANCE" -> assertRelationAdvance(c, p, expect, status, body, raw);
      case "PUBLISH_TASK" -> assertPublishTask(c, p, expect, status, body, raw);
      case "PUBLISH_REPLAY" -> assertPublishReplay(p, status, raw);
      case "FREEZE" -> assertFreeze(p, expect, status, body, raw);
      case "RELATION_ADD" -> assertRelationAdd(c, p, expect, status, body, raw);
      case "RECHECK_RESUBMIT" -> assertRecheckResubmit(c, p, expect, status, body, raw);
      case "FINALIZE_FLAGS" -> assertFinalizeFlags(p, expect, status, body, raw);
      case "FINALIZE_STRUCTURE" -> assertFinalizeStructure(p, expect, status, body, raw);
      case "FINALIZE_RELATION" -> assertFinalizeRelation(p, expect, status, body, raw);
      case "ARCHIVE_TASK" -> assertArchiveTask(c, p, expect, status, body, raw);
      case "NOTIFY_PUBLISH" -> assertNotifyPublish(c, p, expect, status, body, raw);
      case "NOTIFY_STAGE" -> assertNotifyStage(c, p, expect, status, body, raw);
      case "ARCHIVE_AUDIT" -> assertArchiveAudit(c, p, expect, status, body, raw);
      case "HISTORY_SCOPED" -> assertHistoryScoped(c, p, expect, status, body, raw);
      case "AUDIT_READ" -> assertAuditRead(c, p, expect, status, body, raw);
      default -> assertNegative(c, p, expect, status, body, raw);
    }
  }

  /** NC-39：配置齐备（命题轮 2+1、关系轮暂缺）发布：每案生成 PENDING_CUT 工作项、阶段一锁定、T01 与审计。 */
  private void assertPublishTask(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("taskStatusAfter").asText(), body.path("taskStatus").asText(), raw);
    assertEquals(expect.path("configLocked").asBoolean(), body.path("configLocked").asBoolean(), raw);
    assertEquals(expect.path("transition").asText(), body.path("transition").asText(), raw);
    JsonNode works = body.path("works");
    assertEquals(expect.path("worksCreated").asInt(), works.size(), "每份选入文书生成一个工作项：" + raw);
    JsonNode states = expect.path("workStates");
    for (int i = 0; i < works.size(); i++) {
      assertEquals(
          states.path(i).asText(),
          works.path(i).path("state").asText(),
          "新生成工作项状态应为待切割：" + works.path(i));
      assertFalse(works.path(i).path("workId").asText().isBlank(), "应返回稳定 workId：" + raw);
    }

    Task task = store.task(p.taskId());
    assertNotNull(task, "任务应存在");
    assertEquals(expect.path("taskStatusAfter").asText(), task.status, "任务应置 PUBLISHED");
    assertTrue(task.configLocked, "发布后阶段一配置应锁定");
    assertNotNull(task.publishedAt, "发布应记录 publishedAt");
    assertFalse(task.publishedAt.isBlank(), "publishedAt 应为 UTC ISO-8601 时间");
    assertEquals(
        p.before().works().size() + expect.path("worksCreated").asInt(),
        store.works().size(),
        "应仅为选入文书各生成一个工作项");
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals(expect.path("transition").asText())
                        && "PENDING_CUT".equals(t.toState())
                        && t.fromState() == null),
        "应写入 T01 状态迁移记录（from=null → PENDING_CUT）");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals(expect.path("audit").asText())
                        && e.objectId().equals(p.taskId())
                        && e.actor().equals(ContractCaseSupport.ACTOR_ID)),
        "应写入 PUBLISH_TASK 审计事件");
  }

  /** NC-42：关系轮人员补齐后冻结成功——生成新 pRev、写 T06 与 FREEZE 审计、关系轮提交计数清零。 */
  private void assertFreeze(
      ContractCaseSupport.Prepared p, JsonNode expect, int status, JsonNode body, String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    String pRev = body.path("pRev").asText();
    assertFalse(pRev.isBlank(), "应生成新的稳定 pRev：" + raw);
    assertEquals(expect.path("pRevSequence").asInt(), body.path("pRevSequence").asInt(), raw);

    WorkItem work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state);
    assertEquals(pRev, work.activePRev, "活跃 pRev 应指向新版本");
    assertEquals(expect.path("pRevSequence").asInt(), work.pRevSequence, "冻结序号应递增");
    assertEquals(0, work.submittedRelation, "新 pRev 上关系轮提交计数应清零");
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals(expect.path("transition").asText())
                        && t.toState().equals(expect.path("stateAfter").asText())),
        "应写入 T06 状态迁移记录");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals(expect.path("audit").asText())
                        && e.objectId().equals(p.workId())),
        "应写入 FREEZE_PROPOSITION 强制审计");
    if (expect.has("subFlags")) {
      // v1.13（issue #15 意见 4 / NC-62）：冻结成功进入关系轮后清除已结束的命题轮子标记
      assertEquals(expect.get("subFlags").size(), body.path("subFlags").size(), "冻结响应 subFlags 应与新状态一致：" + raw);
      assertEquals(expect.get("subFlags").size(), work.subFlags.size(), "冻结成功后不得保留命题轮已结束子标记：" + work.subFlags);
      for (JsonNode f : expect.get("subFlags")) {
        assertTrue(work.subFlags.contains(f.asText()), "新状态适用的子标记应保留：" + f.asText());
      }
    }
  }

  /** NC-61（v1.13 / issue #15 意见 3）：裁定阶段同人补交置 PENDING_RECHECK，不重复计数、不写自环迁移。 */
  private void assertRecheckResubmit(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(expect.path("submitted").asInt(), body.path("submitted").asInt(), "同人补交不得重复计数：" + raw);
    assertEquals(expect.path("required").asInt(), body.path("required").asInt(), raw);
    for (JsonNode f : expect.path("subFlags")) {
      assertTrue(
          body.path("subFlags").toString().contains("\"" + f.asText() + "\""),
          "响应应含子标记 " + f.asText() + "：" + raw);
    }

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "裁定阶段补交不得改变主状态");
    assertEquals(expect.path("submitted").asInt(), work.submittedProposition, "提交人数不得重复累计");
    for (JsonNode f : expect.path("subFlags")) {
      assertTrue(work.subFlags.contains(f.asText()), "工作项应置子标记 " + f.asText() + "：" + work.subFlags);
    }
    String noTransition = expect.path("noTransition").asText();
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.transitionId().equals(noTransition)),
        "裁定阶段补交不得写入 " + noTransition);
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.fromState() != null && t.fromState().equals(t.toState())),
        "状态迁移不得自环：" + store.transitions());
    String draftId = c.path("when").path("body").path("draftId").asText();
    Draft draft = store.draft(draftId);
    assertNotNull(draft, "补交草稿应存在");
    assertTrue(draft.submitted, "补交草稿应标记已提交（保留提交历史）：" + draftId);
    assertTrue(work.propositionSubmissionDrafts.contains(draftId), "提交草稿历史应保留新草稿：" + work.propositionSubmissionDrafts);
  }

  /** NC-63（v1.13 / issue #15 意见 4）：定稿（T08 → FINALIZED）清除已结束轮次子标记，FINALIZED 不保留子标记。 */
  private void assertFinalizeFlags(
      ContractCaseSupport.Prepared p, JsonNode expect, int status, JsonNode body, String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(expect.path("rRev").asText(), body.path("rRev").asText(), raw);
    assertEquals(expect.path("subFlags").size(), body.path("subFlags").size(), "定稿响应 subFlags 应为空：" + raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals("FINALIZED", work.state, "定稿后主状态应为 FINALIZED");
    assertEquals(expect.path("rRev").asText(), work.rRev, "定稿应写入 rRev");
    assertTrue(work.subFlags.isEmpty(), "FINALIZED 不得保留已结束轮次子标记：" + work.subFlags);
    String transition = expect.path("transition").asText();
    assertTrue(
        store.transitions().stream()
            .anyMatch(t -> t.transitionId().equals(transition) && "FINALIZED".equals(t.toState())),
        "应写入 " + transition + " 状态变更版本记录");
    if (expect.has("manualConfirmationRequired")) {
      assertEquals(
          expect.path("manualConfirmationRequired").asBoolean(),
          body.path("manualConfirmationRequired").asBoolean(),
          "零关系定稿应标记 manualConfirmationRequired：" + raw);
      assertEquals(0, body.path("relationCount").asInt(), "无权威关系定稿草稿时权威关系集为空：" + raw);
      assertEquals(0, body.path("warnings").size(), "零关系无告警：" + raw);
    }
  }

  /** NC-80（v1.17 / FR-F7-08）：权威关系集结构完整性校验未通过 → 422 VALIDATION_FAILED 逐项定位且零副作用。 */
  private void assertFinalizeStructure(
      ContractCaseSupport.Prepared p, JsonNode expect, int status, JsonNode body, String raw) {
    assertNegative(null, p, expect, status, body, raw);
    assertDetailsContain(expect, body, raw);
    assertEquals(
        expect.path("stateAfter").asText(),
        store.work(p.workId()).state,
        "结构校验失败不得改变主状态");
    assertNull(store.work(p.workId()).rRev, "结构校验失败不得签发 rRev");
  }

  /** NC-81（v1.17 / FR-F7-08）：合法权威关系集通过结构校验并定稿（rRev、T08、FINALIZE 审计）。 */
  private void assertFinalizeRelation(
      ContractCaseSupport.Prepared p, JsonNode expect, int status, JsonNode body, String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(expect.path("rRev").asText(), body.path("rRev").asText(), raw);
    assertEquals(expect.path("subFlags").size(), body.path("subFlags").size(), "定稿响应 subFlags 应为空：" + raw);
    assertEquals(expect.path("relationCount").asInt(), body.path("relationCount").asInt(), "应回显权威关系条数：" + raw);
    assertEquals(
        expect.path("manualConfirmationRequired").asBoolean(),
        body.path("manualConfirmationRequired").asBoolean(),
        "非零关系定稿 manualConfirmationRequired 应为 false：" + raw);
    assertEquals(expect.path("warnings").asInt(), body.path("warnings").size(), "应回显非阻断告警数量：" + raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "定稿后主状态应为 FINALIZED");
    assertEquals(expect.path("rRev").asText(), work.rRev, "定稿应写入 rRev");
    assertTrue(work.subFlags.isEmpty(), "FINALIZED 不得保留已结束轮次子标记：" + work.subFlags);
    String transition = expect.path("transition").asText();
    assertTrue(
        store.transitions().stream()
            .anyMatch(t -> t.transitionId().equals(transition) && "FINALIZED".equals(t.toState())),
        "应写入 " + transition + " 状态变更版本记录");
    String auditAction = expect.path("audit").asText();
    String auditCategory = expect.path("auditCategory").asText("FINALIZE");
    String relationCount = String.valueOf(expect.path("relationCount").asInt());
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals(auditAction)
                        && e.objectId().equals(p.workId())
                        && e.category().equals(auditCategory)
                        && e.detail() != null
                        && e.detail().contains("权威关系 " + relationCount + " 条")),
        "应写入 FINALIZE 强制审计并记录权威关系条数：" + store.auditEvents());
  }

  private void assertDetailsContain(JsonNode expect, JsonNode body, String raw) {
    if (!expect.has("detailsContain")) {
      return;
    }
    String details = body.path("error").path("details").toString();
    for (JsonNode token : expect.get("detailsContain")) {
      assertTrue(
          details.contains(token.asText()),
          "错误 details 应包含「" + token.asText() + "」：" + details + " / " + raw);
    }
  }

  /** NC-40：发布同键同摘要重放返回原成功回执，不重复生成工作项、T01 迁移或审计。 */
  private void assertPublishReplay(
      ContractCaseSupport.Prepared p, int status, String raw) {
    assertEquals(200, status, "重放应返回原成功状态：" + raw);
    assertEquals(p.seededResponseJson(), raw.trim(), "重放应原样返回既有成功回执");
    assertEquals(p.before(), store.snapshot(), "重放不得重复生成工作项、迁移、审计或回执");
  }

  /** NC-53：合法新增关系 → 持久化内容/表达式/修订/图版本，回读可见，同键同摘要重放无副作用。 */
  private void assertRelationAdd(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw)
      throws Exception {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    String relationId = body.path("relationId").asText();
    assertEquals(expect.path("relationId").asText(), relationId, raw);
    assertEquals(expect.path("expression").asText(), body.path("expression").asText(), raw);
    assertEquals(expect.path("draftRevision").asInt(), body.path("draftRevision").asInt(), raw);
    assertEquals(expect.path("graphRevision").asInt(), body.path("graphRevision").asInt(), raw);
    assertEquals(expect.path("graphDirty").asBoolean(), body.path("graphDirty").asBoolean(), raw);
    assertEquals(expect.path("warnings").size(), body.path("warnings").size(), raw);
    assertEquals(2, body.path("operands").size(), "应回显两个操作数：" + raw);

    Draft draft = store.draft(p.draftId());
    assertNotNull(draft, "关系草稿应存在");
    assertEquals(1, draft.relations.size(), "应持久化一条关系内容");
    assertEquals("S", draft.relations.get(0).kind);
    assertEquals(body.path("expression").asText(), draft.relations.get(0).expression, "表达式应持久化");
    assertEquals(expect.path("graphRevision").asInt(), draft.graphRevision);
    assertTrue(draft.graphDirty, "写入成功后图示应标记待刷新（P-01）");
    String pRev = c.path("given").path("activePRev").asText();
    assertEquals(pRev, draft.boundPRev, "新草稿首次写入应由服务端绑定当前活跃 pRev");
    assertEquals(pRev, draft.relations.get(0).pRev);

    // 回读：仅所有者可见，能读到新增关系与表达式
    MvcResult read =
        mvc.perform(
                get("/api/v1/annotation/works/" + p.workId() + "/drafts/" + p.draftId())
                    .header("X-Actor-Id", ContractCaseSupport.ACTOR_ID))
            .andReturn();
    String readRaw = read.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertEquals(200, read.getResponse().getStatus(), readRaw);
    JsonNode readBody = mapper.readTree(readRaw);
    assertEquals(expect.path("draftRevision").asInt(), readBody.path("revision").asInt(), readRaw);
    assertEquals(expect.path("graphRevision").asInt(), readBody.path("graphRevision").asInt(), readRaw);
    assertTrue(readBody.path("graphDirty").asBoolean(), readRaw);
    assertEquals(1, readBody.path("relations").size(), readRaw);
    assertEquals(relationId, readBody.path("relations").get(0).path("relationId").asText(), readRaw);
    assertEquals(
        expect.path("expression").asText(),
        readBody.path("relations").get(0).path("expression").asText(),
        readRaw);

    // 幂等重放：同键同摘要返回原回执，不重复新增、不递增修订/图版本、不写审计/回执
    PlatformStore.Snapshot afterFirst = store.snapshot();
    MvcResult replay = mvc.perform(p.request()).andReturn();
    String replayRaw = replay.getResponse().getContentAsString(StandardCharsets.UTF_8);
    assertEquals(200, replay.getResponse().getStatus(), replayRaw);
    assertEquals(raw.trim(), replayRaw.trim(), "重放应原样返回既有成功回执");
    assertEquals(afterFirst, store.snapshot(), "重放不得重复新增关系、递增修订或写审计/回执");
  }

  /** NC-33：新 pRev 上新草稿绑定当前基准，提交成功并达到全员齐备后才推进 T07（与 NC-30/31 配对）。 */
  private void assertRelationAdvance(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(expect.path("submitted").asInt(), body.path("submitted").asInt(), raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "全部有效关系标注员提交后应推进");
    assertEquals(expect.path("submitted").asInt(), work.submittedRelation, "本轮提交人数");
    String transition = expect.path("transition").asText();
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.transitionId().equals(transition)
                        && t.toState().equals(expect.path("stateAfter").asText())),
        "应写入 " + transition + " 状态变更版本记录");
    JsonNode given = c.path("given");
    String priorDraft = given.path("priorRelationSubmissionDraft").asText();
    String newDraft = c.path("when").path("body").path("draftId").asText();
    assertTrue(
        work.relationSubmissionHistory.contains(priorDraft)
            && work.relationSubmissionHistory.contains(newDraft),
        "新轮提交历史应包含旧轮已提交草稿与新草稿：" + work.relationSubmissionHistory);
    assertTrue(store.draft(newDraft).submitted, "新基准草稿应标记已提交");
  }

  /** NC-25：同一标注员另一份草稿提交后仍计 1/2，AUTO 不得提前推进；提交草稿历史保留。 */
  private void assertDedupe(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(
        expect.path("submitted").asInt(), body.path("submitted").asInt(), "提交人数须按有效标注员去重：" + raw);
    assertEquals(expect.path("required").asInt(), body.path("required").asInt(), raw);
    assertFalse(body.path("submissionId").asText().isBlank(), "应生成新的提交回执：" + raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "AUTO 不得因同人补交提前推进");
    assertEquals(expect.path("submitted").asInt(), work.submittedProposition, "提交人数不得重复累计");
    String noTransition = expect.path("noTransition").asText();
    assertFalse(
        store.transitions().stream().anyMatch(t -> t.action().equals(noTransition)),
        "不得写入推进迁移：" + noTransition);
    for (JsonNode draft : expect.path("submissionHistoryIncludes")) {
      assertTrue(
          work.propositionSubmissionDrafts.contains(draft.asText()),
          "提交草稿历史应保留：" + draft.asText() + "，实际 " + work.propositionSubmissionDrafts);
    }
    String draftId = c.path("when").path("body").path("draftId").asText();
    var draft = store.draft(draftId);
    assertNotNull(draft, "草稿应存在");
    assertTrue(draft.submitted, "补交草稿应标记为已提交（历史保留）：" + draftId);
  }

  /** NC-29：T09 解冻后重新冻结必须生成新 pRev（sequence 递增），旧 pRev 保留历史。 */
  private void assertRefreeze(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    String newPRev = body.path("pRev").asText();
    assertFalse(newPRev.isBlank(), "应返回新 pRev：" + raw);
    assertFalse(
        expect.path("pRevNot").asText().equals(newPRev),
        "重新冻结不得复用被归档的旧 pRev：" + newPRev);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state);
    assertEquals(newPRev, work.activePRev, "活跃 pRev 应指向新版本");
    assertEquals(expect.path("pRevSequence").asInt(), work.pRevSequence, "冻结序号应递增");
    assertEquals(
        expect.path("archivedRetained").asText(),
        work.archivedPRev,
        "T09 归档的旧 pRev 应保留为历史");
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t -> t.transitionId().equals("T06") && t.toState().equals(expect.path("stateAfter").asText())),
        "应写入 T06 状态变更版本记录");
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(e -> e.action().equals("FREEZE_PROPOSITION") && e.objectId().equals(p.workId())),
        "应写入 FREEZE 强制审计");
  }

  /** NC-14：同键同摘要重放返回原成功回执，不重复写业务记录、审计与回执（步骤 3 先于门禁/版本）。 */
  private void assertReplay(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(200, status, "重放应返回原成功状态：" + raw);
    assertEquals(p.seededResponseJson(), raw.trim(), "重放应原样返回既有成功回执");
    assertEquals(7, body.path("revision").asInt(), raw);
    assertEquals("w_2026_001", body.path("workId").asText(), raw);
    assertEquals("P-03", body.path("pRev").asText(), raw);
    assertEquals(p.before(), store.snapshot(), "重放不得产生新的业务记录、版本、审计或回执");
  }

  /** NC-19：满足升级门槛并确认基准切割后走 PASS_PROPORTION_DISPUTE 放行，且统一版与依据可追溯。 */
  private void assertPositive(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("route").asText(), body.path("route").asText(), raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "主状态应推进到待要素标注");

    JsonNode g = c.path("given");
    String benchmark = g.path("adjudicatorBenchmarkCut").asText();
    assertEquals(benchmark, work.unifiedCutVersion, "基准切割即统一切割版");
    assertEquals(benchmark, work.disputeBenchmarkCut, "应保存争议基准切割");
    assertEquals(ContractCaseSupport.ACTOR_ID, work.disputeDecidedBy, "应记录确认基准的命题裁定者");
    assertNotNull(work.disputeEscalationReason, "应记录争议升级原因");
    assertFalse(work.disputeEscalationReason.isBlank(), "争议升级原因不得为空");
    assertEquals(g.path("verifyRounds").asInt(), work.verifyRounds, "应记录校验轮次");
    for (JsonNode r : g.path("independentReports")) {
      assertTrue(
          work.disputeReports.contains(r.asText()),
          "应记录各轮独立校验报告：" + r.asText());
    }

    boolean hasTransition =
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.action().equals("CUT_VERIFY_PASS")
                        && t.toState().equals("PENDING_ELEMENT_ANNOTATION")
                        && t.fromState().equals("CUT_ALIGNING"));
    assertTrue(hasTransition, "应写入 T03 状态变更版本记录");
    boolean hasAudit =
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals("CUT_VERIFY_PASS")
                        && e.objectId().equals(p.workId())
                        && e.actor().equals(ContractCaseSupport.ACTOR_ID));
    assertTrue(hasAudit, "应写入强制审计事件");
  }

  /** NC-66（v1.14 / FR-F16-09）：按任务归档成功——只读封存，不改工作项与版本记录，写 ARCHIVE_TASK 审计。 */
  private void assertArchiveTask(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertTrue(body.path("archived").asBoolean(), "响应 archived 应为 true：" + raw);
    assertFalse(body.path("archivedAt").asText().isBlank(), "响应应含归档时刻：" + raw);
    Task task = store.task(p.taskId());
    assertNotNull(task, "任务应存在");
    assertTrue(task.archived, "任务应置 archived=true");
    assertFalse(task.archivedAt == null || task.archivedAt.isBlank(), "应记录 archivedAt");
    assertEquals(ContractCaseSupport.ACTOR_ID, task.archivedBy, "应记录归档操作者");
    assertEquals(expect.path("taskStatusAfter").asText(), task.status, "任务状态保持 PUBLISHED");
    assertEquals(2, task.revision, "归档成功应递增任务修订号");
    for (JsonNode tw : c.path("given").path("taskWorks")) {
      WorkItem w = store.work(tw.path("workId").asText());
      assertNotNull(w, "发布生成的工作项应存在");
      assertEquals(tw.path("state").asText(), w.state, "归档不得改变工作项主状态");
      assertTrue(w.pRevHistory.isEmpty(), "归档不得写入版本记录");
      assertEquals(0, w.submittedProposition, "归档不得改变工作项提交计数");
    }
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    "ARCHIVE_TASK".equals(e.action())
                        && p.taskId().equals(e.objectId())
                        && ContractCaseSupport.ACTOR_ID.equals(e.actor())
                        && "OTHER".equals(e.category())
                        && String.valueOf(e.after()).contains("archived=true")),
        "应写 ARCHIVE_TASK 审计（category=OTHER，after 含 archived=true）：" + store.auditEvents());
    // v1.15（issue #24）：before/after 两侧完整、未归档侧显式 null，可直接复算
    AuditEvent ev =
        store.auditEvents().stream()
            .filter(
                e -> "ARCHIVE_TASK".equals(e.action()) && p.taskId().equals(e.objectId()))
            .reduce((a, b) -> b)
            .orElseThrow();
    JsonNode before = mapper.valueToTree(ev.before());
    JsonNode after = mapper.valueToTree(ev.after());
    assertFalse(before.path("archived").asBoolean(), "before.archived=false：" + before);
    assertTrue(before.has("archivedAt") && before.path("archivedAt").isNull(), "before.archivedAt 显式 null：" + before);
    assertTrue(before.has("archivedBy") && before.path("archivedBy").isNull(), "before.archivedBy 显式 null：" + before);
    assertTrue(after.path("archived").asBoolean(), "after.archived=true：" + after);
    assertFalse(after.path("archivedAt").asText().isBlank(), "after.archivedAt 非空：" + after);
    assertEquals(ContractCaseSupport.ACTOR_ID, after.path("archivedBy").asText(), "after.archivedBy=操作者：" + after);
  }

  /** NC-71（v1.15 / FR-F16-05）：发布任务向全部有效被分配者各写 1 条 TASK_ASSIGNED 通知。 */
  private void assertNotifyPublish(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("taskStatusAfter").asText(), body.path("taskStatus").asText(), raw);
    assertEquals(expect.path("transition").asText(), body.path("transition").asText(), raw);
    java.util.Set<String> expected = new java.util.LinkedHashSet<>();
    for (JsonNode r : expect.path("notificationRecipients")) {
      expected.add(r.asText());
    }
    // @TestFactory 动态用例共享同一内存 store（@BeforeEach 仅在工厂前执行一次）：只取本用例新增的通知
    List<Notification> list =
        store.notifications().subList(p.before().notifications().size(), store.notifications().size());
    java.util.Set<String> actual = new java.util.LinkedHashSet<>();
    for (Notification n : list) {
      assertEquals(expect.path("notificationKind").asText(), n.kind(), "通知类型：" + n);
      assertEquals(p.taskId(), n.taskId(), "通知任务：" + n);
      assertNull(n.workId(), "任务级通知 workId 应为 null：" + n);
      assertEquals("T01", n.transitionId(), "任务分配通知 transitionId=T01：" + n);
      assertTrue(actual.add(n.recipientId()), "同一接收人不应重复收到通知：" + n);
    }
    assertEquals(expected, actual, "有效被分配者各 1 条通知：" + list);
    assertEquals(expected.size(), list.size(), "通知总数：" + list);
  }

  /** NC-72（v1.15 / FR-F16-05、FR-F15-11）：状态迁移成功向目标状态受影响的有效角色写 STAGE_ADVANCED。 */
  private void assertNotifyStage(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);
    assertEquals(expect.path("stateAfter").asText(), store.work(p.workId()).state);
    java.util.Set<String> expected = new java.util.LinkedHashSet<>();
    for (JsonNode r : expect.path("notificationRecipients")) {
      expected.add(r.asText());
    }
    String workTaskId = store.work(p.workId()).taskId;
    List<Notification> list =
        store.notifications().subList(p.before().notifications().size(), store.notifications().size());
    java.util.Set<String> actual = new java.util.LinkedHashSet<>();
    for (Notification n : list) {
      assertEquals(expect.path("notificationKind").asText(), n.kind(), "通知类型：" + n);
      assertEquals(expect.path("notificationTransition").asText(), n.transitionId(), "通知迁移：" + n);
      assertEquals(p.workId(), n.workId(), "工作项级通知 workId：" + n);
      assertEquals(workTaskId, n.taskId(), "通知任务：" + n);
      assertTrue(actual.add(n.recipientId()), "同一接收人不应重复收到通知：" + n);
    }
    assertEquals(expected, actual, "目标状态受影响有效角色各 1 条：" + list);
    assertEquals(expected.size(), list.size(), "通知总数：" + list);
  }

  /** NC-73（v1.15 / issue #24）：UNARCHIVE_TASK 审计 before/after 两侧完整、显式 null。 */
  private void assertArchiveAudit(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("taskStatusAfter").asText(), body.path("taskStatus").asText(), raw);
    assertEquals(expect.path("archived").asBoolean(), body.path("archived").asBoolean(), raw);
    Task task = store.task(p.taskId());
    assertNotNull(task, "任务应存在");
    assertFalse(task.archived, "恢复后 archived=false");
    assertNull(task.archivedAt, "恢复后 archivedAt 清空");
    assertNull(task.archivedBy, "恢复后 archivedBy 清空");
    AuditEvent ev =
        store.auditEvents().stream()
            .filter(
                e ->
                    expect.path("auditAction").asText().equals(e.action())
                        && p.taskId().equals(e.objectId()))
            .reduce((a, b) -> b)
            .orElse(null);
    assertNotNull(ev, "应写 UNARCHIVE_TASK 审计");
    assertEquals("OTHER", ev.category(), "审计类别 OTHER");
    JsonNode before = mapper.valueToTree(ev.before());
    JsonNode after = mapper.valueToTree(ev.after());
    assertEquals(expect.path("beforeArchived").asBoolean(), before.path("archived").asBoolean(), "before.archived：" + before);
    assertTrue(before.has("archivedAt") && !before.path("archivedAt").isNull(), "before 应含原 archivedAt：" + before);
    assertEquals(expect.path("beforeArchivedBy").asText(), before.path("archivedBy").asText(), "before.archivedBy：" + before);
    assertEquals(expect.path("afterArchived").asBoolean(), after.path("archived").asBoolean(), "after.archived：" + after);
    assertTrue(after.has("archivedAt") && after.path("archivedAt").isNull(), "after.archivedAt 显式 null：" + after);
    assertTrue(after.has("archivedBy") && after.path("archivedBy").isNull(), "after.archivedBy 显式 null：" + after);
  }

  /** NC-75（v1.16 / issue #24 第 2 项）：历史清单附带审计按范围裁剪，未持 AUDIT_READ 仅见本人操作事件。 */
  private void assertHistoryScoped(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("workId").asText(), body.path("workId").asText(), raw);
    JsonNode audits = body.path("auditEvents");
    List<String> ids = new ArrayList<>();
    for (JsonNode a : audits) {
      ids.add(a.path("id").asText());
      assertEquals(
          expect.path("allAuditActors").asText(),
          a.path("actor").asText(),
          "未持 AUDIT_READ 的历史清单只能含本人操作事件：" + a);
    }
    for (JsonNode want : expect.path("auditIdsPresent")) {
      assertTrue(ids.contains(want.asText()), "应含本人预置事件 " + want.asText() + "：" + ids);
    }
    for (JsonNode notWant : expect.path("auditIdsAbsent")) {
      assertFalse(ids.contains(notWant.asText()), "不得含他人预置事件 " + notWant.asText() + "：" + ids);
      assertFalse(raw.contains(notWant.asText()), "响应不得泄露他人事件 " + notWant.asText());
    }
    assertEquals(p.before(), store.snapshot(), "历史清单只读不得有副作用");
  }

  /** NC-76（v1.16 / issue #24 第 2 项）：持系统权限 AUDIT_READ 的运维主体筛选审计列表返回全部匹配事件。 */
  private void assertAuditRead(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    JsonNode events = body.path("events");
    assertEquals(events.size(), body.path("total").asInt(), raw);
    List<String> ids = new ArrayList<>();
    for (JsonNode e : events) {
      ids.add(e.path("id").asText());
      assertEquals(
          expect.path("objectId").asText(),
          e.path("objectId").asText(),
          "筛选 objectId 应仅返回该对象事件：" + e);
    }
    for (JsonNode want : expect.path("auditIdsPresent")) {
      assertTrue(ids.contains(want.asText()), "持 AUDIT_READ 应返回预置事件 " + want.asText() + "：" + ids);
    }
    for (JsonNode notWant : expect.path("auditIdsAbsent")) {
      assertFalse(ids.contains(notWant.asText()), "不应返回其他对象事件 " + notWant.asText() + "：" + ids);
    }
    assertEquals(p.before(), store.snapshot(), "审计查询只读零副作用");
  }

  private void assertNegative(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(
        expect.path("errorCode").asText(),
        body.path("error").path("code").asText(),
        "错误码应为唯一契约错误码：" + raw);
    assertTrue(body.path("error").has("correlationId"), "错误外壳应含 correlationId：" + raw);

    if (expect.has("message")) {
      assertEquals(
          expect.get("message").asText(),
          body.path("error").path("message").asText(),
          "同一原因同一句文案（IF-UI-05）：" + raw);
    }

    if (expect.has("mustReport")) {
      String combined =
          body.path("error").path("message").asText()
              + " "
              + body.path("error").path("details").toString();
      for (JsonNode token : expect.get("mustReport")) {
        assertTrue(
            combined.contains(token.asText()),
            "拒绝消息应报告「" + token.asText() + "」（FR-F15-09）：" + raw);
      }
    }

    if (expect.has("stateAfter")) {
      assertEquals(
          expect.get("stateAfter").asText(),
          store.work(p.workId()).state,
          "被拒后主状态应保持：" + raw);
    }

    if (expect.has("taskStatusAfter") && p.taskId() != null) {
      Task task = store.task(p.taskId());
      assertNotNull(task, "任务应存在");
      assertEquals(
          expect.get("taskStatusAfter").asText(),
          task.status,
          "被拒后任务状态应保持：" + raw);
    }

    if (expect.has("worksCreated")) {
      assertEquals(
          p.before().works().size() + expect.get("worksCreated").asInt(),
          store.works().size(),
          "被拒后不得生成工作项：" + raw);
    }

    if (expect.has("persisted") && !expect.get("persisted").asBoolean()) {
      assertEquals(p.before(), store.snapshot(), "被拒绝的请求不得产生任何持久化副作用");
    }

    assertDetailsContain(expect, body, raw);

    if (expect.path("mustNotLeakExistence").asBoolean(false)) {
      assertFalse(
          raw.contains(p.targetId()),
          "错误响应不得泄露对象是否存在（不得出现目标 ID）：" + raw);
      if (p.draftId() != null) {
        assertFalse(
            raw.contains(p.draftId()), "错误响应不得泄露草稿 ID 是否存在：" + raw);
      }
    }
  }
}
