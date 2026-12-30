package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * 输入域平台 HTTP 路由（PlatformInputController）集成测试：
 * 覆盖指南导入/绑定、文书导入/查询、认证/权限/幂等/同轮隔离（R-ROLE-06）、
 * 个人切割编辑与提交、T02 一致性校验、统一切割版确认，以及与既有 cut-verify-pass 衔接建 PropositionBinding。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformInputControllerTest {

  private static final String SAMPLE_GUIDE_BODY =
      """
      §4 要素类型体系
      非命题要素：Non-O 其他非命题、Non-F 事实陈述、Non-C 案件背景、Non-P 诉讼请求、Non-E 证据陈述、Non-M 程序性说明。
      命题要素：IS 争议焦点、MC 最终结论、SC 中间结论、GM-L 法律规定、GM-E 一般经验、SM-F 案件事实、SM-C 合同及合同解释、SM-R 裁判规则、SM-P 当事人主张。

      §5 命题间关系类型
      支持 S、反驳 A、联合支持 J、涵摄 M、相互独立 I。

      §6 图示规则
      命题用圆角矩形表示，S 实线箭头、A 虚线箭头、J 汇总节点、M 双线箭头、I 虚线无向连线。
      """;

  private static final String SAMPLE_JUDGMENT_TEXT =
      """
      某市某区人民法院
      民事判决书
      (2026)苏0106民初9801号
      原告甲某与被告乙某劳务合同纠纷一案，本院于2026年3月1日立案后，依法适用简易程序公开开庭进行了审理。
      本院认为，原告甲某接受被告乙某指派提供劳务，双方之间形成事实上的劳务合同关系。被告乙某未按约支付劳务报酬，构成违约。原告要求被告支付拖欠劳务费的诉讼请求，事实清楚、证据充分，本院予以支持。
      综上所述，依照《中华人民共和国民法典》第五百零九条之规定，判决如下：
      被告乙某于本判决生效之日起十日内向原告甲某支付劳务费12000元。
      """;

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
    putActor("outsider", "PROPOSITION_ANNOTATOR");
  }

  private void putActor(String id, String... roles) {
    store.putActor(new Actor(id, new LinkedHashSet<>(List.of(roles)), null));
  }

  @Test
  void guideImportAuthIdempotencyConfirmAndBlockingValidation() throws Exception {
    String ver = "v9." + Math.abs(UUID.randomUUID().hashCode() % 10000);
    String payload =
        mapper.writeValueAsString(
            Map.of(
                "extractionMode", "PARSED",
                "fileFormat", "MD",
                "fileName", "guide_" + ver + ".md",
                "coverText", "中文裁判文书法律论证标注指南 " + ver,
                "bodyText", SAMPLE_GUIDE_BODY));

    // 1. 未认证 401
    MvcResult unauth =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("Idempotency-Key", "k-unauth-" + ver)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
            .andReturn();
    assertEquals(401, unauth.getResponse().getStatus());

    // 2. 非 TASK_CREATOR 403
    MvcResult denied =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "k-deny-" + ver)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
            .andReturn();
    assertEquals(403, denied.getResponse().getStatus());
    assertEquals("SCOPE_DENIED", json(denied).path("error").path("code").asText());

    // 3. 缺 Idempotency-Key 400
    MvcResult noKey =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "creator")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
            .andReturn();
    assertEquals(400, noKey.getResponse().getStatus());

    // 4. 含非法编码 GM-C 阻断 422 INVALID_OPERAND
    String badPayload =
        mapper.writeValueAsString(
            Map.of(
                "extractionMode", "PARSED",
                "fileFormat", "MD",
                "fileName", "guide_bad_" + ver + ".md",
                "coverText", "指南 " + ver,
                "bodyText", SAMPLE_GUIDE_BODY.replace("SM-C 合同及合同解释", "GM-C 合同及合同解释")));
    MvcResult bad =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "k-bad-" + ver)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(badPayload))
            .andReturn();
    assertEquals(422, bad.getResponse().getStatus());
    assertEquals("INVALID_OPERAND", json(bad).path("error").path("code").asText());

    // 5. 正常导入 + 同键重放
    String idemKey = "k-guide-" + ver;
    MvcResult ok1 =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", idemKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
            .andReturn();
    assertEquals(200, ok1.getResponse().getStatus());
    JsonNode ok1Json = json(ok1);
    String gRev = ok1Json.path("gRev").asText();
    assertEquals("PENDING_CONFIRM", ok1Json.path("status").asText());

    MvcResult replay =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", idemKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(payload))
            .andReturn();
    assertEquals(200, replay.getResponse().getStatus());
    assertEquals(gRev, json(replay).path("gRev").asText());

    // 6. 确认绑定 PENDING_CONFIRM -> BOUND
    MvcResult confirm =
        mvc.perform(
                post("/api/v1/annotation/guides/{gRev}/confirm", gRev)
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "k-confirm-" + ver)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, confirm.getResponse().getStatus());
    assertEquals("BOUND", json(confirm).path("status").asText());

    // 7. GET 列表与详情可读
    MvcResult detail =
        mvc.perform(
                get("/api/v1/annotation/guides/{gRev}", gRev).header("X-Actor-Id", "p1"))
            .andReturn();
    assertEquals(200, detail.getResponse().getStatus());
    assertEquals("BOUND", json(detail).path("status").asText());
  }

  @Test
  void multipartDocumentImportAndNegativeFormatCase() throws Exception {
    String suffix = String.valueOf(Math.abs(UUID.randomUUID().hashCode() % 100000));
    String uniqueText = SAMPLE_JUDGMENT_TEXT.replace("9801", suffix);
    String caseNo = "(2026)苏0106民初" + suffix + "号";

    // 不支持的格式 422 FORMAT_UNSUPPORTED
    MockMultipartFile badFile =
        new MockMultipartFile(
            "file", "bad.jpg", "image/jpeg", uniqueText.getBytes(StandardCharsets.UTF_8));
    MvcResult bad =
        mvc.perform(
                multipart("/api/v1/annotation/documents/import")
                    .file(badFile)
                    .param("documentType", "ORDINARY_JUDGMENT")
                    .param("caseNo", caseNo)
                    .param("court", "某市某区人民法院")
                    .param("trialLevel", "一审")
                    .param("judgmentDate", "2026-03-18")
                    .param("causeOfAction", "劳务合同纠纷")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "k-doc-bad-" + suffix))
            .andReturn();
    assertEquals(422, bad.getResponse().getStatus());
    assertEquals("FORMAT_UNSUPPORTED", json(bad).path("error").path("code").asText());

    // 合法 TXT multipart 导入
    MockMultipartFile txtFile =
        new MockMultipartFile(
            "file",
            "judgment_" + suffix + ".txt",
            "text/plain",
            uniqueText.getBytes(StandardCharsets.UTF_8));
    MvcResult ok =
        mvc.perform(
                multipart("/api/v1/annotation/documents/import")
                    .file(txtFile)
                    .param("docId", "doc_mp_" + suffix)
                    .param("dRev", "dRev_mp_" + suffix)
                    .param("documentType", "ORDINARY_JUDGMENT")
                    .param("caseNo", caseNo)
                    .param("court", "某市某区人民法院")
                    .param("trialLevel", "一审")
                    .param("judgmentDate", "2026-03-18")
                    .param("causeOfAction", "劳务合同纠纷")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "k-doc-ok-" + suffix))
            .andReturn();
    assertEquals(200, ok.getResponse().getStatus());
    JsonNode okJson = json(ok);
    assertEquals("doc_mp_" + suffix, okJson.path("docId").asText());
    assertEquals("dRev_mp_" + suffix, okJson.path("dRev").asText());

    // 回读文书详情含 reasoningText
    MvcResult getDoc =
        mvc.perform(
                get("/api/v1/annotation/documents/{docId}/{dRev}", "doc_mp_" + suffix, "dRev_mp_" + suffix)
                    .header("X-Actor-Id", "p1"))
            .andReturn();
    assertEquals(200, getDoc.getResponse().getStatus());
    assertTrue(json(getDoc).path("reasoningText").asText().contains("原告甲某接受被告乙某指派提供劳务"));
  }

  @Test
  void endToEndCutWorkflowConnectsToPlatformCutVerifyPassAndPropositionBinding() throws Exception {
    String suffix = String.valueOf(Math.abs(UUID.randomUUID().hashCode() % 100000));
    String ver = "v8." + suffix;
    String docId = "doc_e2e_" + suffix;
    String dRev = "dRev_e2e_" + suffix;
    String uniqueText = SAMPLE_JUDGMENT_TEXT.replace("9801", suffix);
    String caseNo = "(2026)苏0106民初" + suffix + "号";

    // 1. 导入并绑定指南
    MvcResult gRes =
        mvc.perform(
                post("/api/v1/annotation/guides/import")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "e2e-g-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of(
                                "extractionMode", "PARSED",
                                "fileFormat", "MD",
                                "fileName", "guide_" + ver + ".md",
                                "coverText", "标注指南 " + ver,
                                "bodyText", SAMPLE_GUIDE_BODY))))
            .andReturn();
    assertEquals(200, gRes.getResponse().getStatus());
    String gRev = json(gRes).path("gRev").asText();

    MvcResult gConfirm =
        mvc.perform(
                post("/api/v1/annotation/guides/{gRev}/confirm", gRev)
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "e2e-gc-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, gConfirm.getResponse().getStatus());

    // 2. 导入文书
    MvcResult dRes =
        mvc.perform(
                post("/api/v1/annotation/documents/import")
                    .header("X-Actor-Id", "creator")
                    .header("Idempotency-Key", "e2e-d-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of(
                                "docId", docId,
                                "dRev", dRev,
                                "documentType", "ORDINARY_JUDGMENT",
                                "fullText", uniqueText,
                                "caseNo", caseNo,
                                "metadata",
                                    Map.of(
                                        "court", "某市某区人民法院",
                                        "trialLevel", "一审",
                                        "judgmentDate", "2026-03-18",
                                        "causeOfAction", "劳务合同纠纷")))))
            .andReturn();
    assertEquals(200, dRes.getResponse().getStatus());

    // 3. 构造一个已由 T01 发布的 PENDING_CUT 工作项
    String workId = "w_cut_e2e_" + suffix;
    WorkItem work = new WorkItem(workId, "PENDING_CUT");
    work.taskId = "t_cut_e2e_" + suffix;
    work.docId = docId;
    work.dRev = dRev;
    work.gRev = gRev;
    work.assigned("TASK_CREATOR").add("creator");
    work.assigned("PROPOSITION_ANNOTATOR").addAll(List.of("p1", "p2"));
    work.assigned("PROPOSITION_ADJUDICATOR").add("pa");
    work.assigned("RELATION_ANNOTATOR").addAll(List.of("r1", "r2"));
    work.assigned("RELATION_ADJUDICATOR").add("ra");
    store.putWork(work);

    // 非本工作项成员不可见 404
    MvcResult outsiderGet =
        mvc.perform(get("/api/v1/annotation/works/{w}/cuts", workId).header("X-Actor-Id", "outsider"))
            .andReturn();
    assertEquals(404, outsiderGet.getResponse().getStatus());

    // 4. p1、p2 各自初始化个人切割草稿；切割写接口强制 If-Match
    String workEtag = store.work(workId).etag();
    long revisionBefore = store.work(workId).revision;
    MvcResult initNoIfMatch =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/init", workId)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-init-no-if-match-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(428, initNoIfMatch.getResponse().getStatus());
    assertEquals(
        "PRECONDITION_REQUIRED", json(initNoIfMatch).path("error").path("code").asText());
    assertEquals(revisionBefore, store.work(workId).revision);

    MvcResult initStale =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/init", workId)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-init-stale-" + suffix)
                    .header("If-Match", "\"999\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(412, initStale.getResponse().getStatus());
    assertEquals("REV_CONFLICT", json(initStale).path("error").path("code").asText());
    assertEquals(revisionBefore, store.work(workId).revision);

    MvcResult p1Init =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/init", workId)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-init-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, p1Init.getResponse().getStatus());
    String etagAfterP1Init = json(p1Init).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterP1Init);
    assertFalse(etagAfterP1Init.equals(workEtag));
    workEtag = etagAfterP1Init;
    JsonNode p1Cut = json(p1Init).path("cutRevision");
    String p1CRev = p1Cut.path("cRev").asText();
    assertTrue(p1Cut.path("units").size() >= 2);

    // 个人切割编辑/提交路由缺失 If-Match 一律 428 PRECONDITION_REQUIRED 且零写入
    for (String cutAction : List.of("split", "merge", "boundary", "reason", "submit")) {
      MvcResult noIfMatch =
          mvc.perform(
                  post("/api/v1/annotation/works/{w}/cuts/{cRev}/" + cutAction, workId, p1CRev)
                      .header("X-Actor-Id", "p1")
                      .header("Idempotency-Key", "e2e-p1-" + cutAction + "-no-if-match-" + suffix)
                      .contentType(MediaType.APPLICATION_JSON)
                      .content("{}"))
              .andReturn();
      assertEquals(428, noIfMatch.getResponse().getStatus(), cutAction);
      assertEquals(
          "PRECONDITION_REQUIRED",
          json(noIfMatch).path("error").path("code").asText(),
          cutAction);
      assertEquals(workEtag, store.work(workId).etag(), cutAction);
    }

    // R-ROLE-06：p2 看不到 p1 的未提交草稿，也无法修改 p1 的 cRev（404）
    MvcResult p2ListBefore =
        mvc.perform(get("/api/v1/annotation/works/{w}/cuts", workId).header("X-Actor-Id", "p2"))
            .andReturn();
    assertEquals(200, p2ListBefore.getResponse().getStatus());
    assertEquals(0, json(p2ListBefore).path("cuts").size());
    assertTrue(json(p2ListBefore).path("documentLoaded").asBoolean());
    assertTrue(json(p2ListBefore).path("reasoningText").asText().contains("原告甲某接受被告乙某指派提供劳务"));

    MvcResult p2TouchP1 =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/submit", workId, p1CRev)
                    .header("X-Actor-Id", "p2")
                    .header("Idempotency-Key", "e2e-p2-steal-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(404, p2TouchP1.getResponse().getStatus());

    MvcResult p2Init =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/init", workId)
                    .header("X-Actor-Id", "p2")
                    .header("Idempotency-Key", "e2e-p2-init-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, p2Init.getResponse().getStatus());
    String etagAfterP2Init = json(p2Init).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterP2Init);
    assertFalse(etagAfterP2Init.equals(workEtag));
    workEtag = etagAfterP2Init;
    String p2CRev = json(p2Init).path("cutRevision").path("cRev").asText();

    // p1 做一次拆分再合并回来，确保编辑接口工作正常
    int u1Start = p1Cut.path("units").get(0).path("interval").path("start16").asInt();
    int u1End = p1Cut.path("units").get(0).path("interval").path("end16").asInt();
    int mid = u1Start + (u1End - u1Start) / 2;
    MvcResult p1Split =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/split", workId, p1CRev)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-split-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(Map.of("ordinal", 1, "splitOffset16", mid))))
            .andReturn();
    assertEquals(200, p1Split.getResponse().getStatus());
    assertEquals(p1Cut.path("units").size() + 1, json(p1Split).path("cutRevision").path("units").size());
    String etagBeforeMerge = workEtag;
    String etagAfterSplit = json(p1Split).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterSplit);
    assertFalse(etagAfterSplit.equals(etagBeforeMerge));
    workEtag = etagAfterSplit;

    String mergeBody =
        mapper.writeValueAsString(
            Map.of("fromOrdinal", 1, "toOrdinal", 2, "reason", "还原相邻单元"));
    // 旧 ETag 412 REV_CONFLICT 且零写入
    MvcResult staleMerge =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/merge", workId, p1CRev)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-merge-stale-" + suffix)
                    .header("If-Match", etagBeforeMerge)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mergeBody))
            .andReturn();
    assertEquals(412, staleMerge.getResponse().getStatus());
    assertEquals("REV_CONFLICT", json(staleMerge).path("error").path("code").asText());
    assertEquals(workEtag, store.work(workId).etag());
    assertTrue(
        store.auditEvents().stream()
            .noneMatch(e -> "CUT_MERGE".equals(e.action()) && workId.equals(e.objectId())));

    MvcResult p1Merge =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/merge", workId, p1CRev)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-merge-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(mergeBody))
            .andReturn();
    assertEquals(200, p1Merge.getResponse().getStatus());
    assertEquals(p1Cut.path("units").size(), json(p1Merge).path("cutRevision").path("units").size());
    String etagAfterMerge = json(p1Merge).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterMerge);
    assertFalse(etagAfterMerge.equals(workEtag));
    workEtag = etagAfterMerge;
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(e -> "CUT_SPLIT".equals(e.action()) && workId.equals(e.objectId())));
    assertTrue(
        store.auditEvents().stream()
            .anyMatch(e -> "CUT_MERGE".equals(e.action()) && workId.equals(e.objectId())));

    // 5. p1 和 p2 提交个人切割版
    MvcResult p1Sub =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/submit", workId, p1CRev)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-p1-sub-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, p1Sub.getResponse().getStatus());
    assertTrue(json(p1Sub).path("cutRevision").path("submitted").asBoolean());
    String etagAfterP1Sub = json(p1Sub).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterP1Sub);
    assertFalse(etagAfterP1Sub.equals(workEtag));
    workEtag = etagAfterP1Sub;

    // T02 守卫：尚有有效命题标注员未提交时不得发起校验（409 STAGE_CLOSED，零写入）
    MvcResult missingSubmit =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/verify", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-verify-missing-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(409, missingSubmit.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(missingSubmit).path("error").path("code").asText());
    assertEquals("PENDING_CUT", store.work(workId).state);
    assertTrue(store.transitions().isEmpty());

    MvcResult p2Sub =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/{cRev}/submit", workId, p2CRev)
                    .header("X-Actor-Id", "p2")
                    .header("Idempotency-Key", "e2e-p2-sub-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, p2Sub.getResponse().getStatus());
    String etagAfterP2Sub = json(p2Sub).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterP2Sub);
    assertFalse(etagAfterP2Sub.equals(workEtag));
    workEtag = etagAfterP2Sub;

    MvcResult verifyNoIfMatch =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/verify", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-verify-no-if-match-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(428, verifyNoIfMatch.getResponse().getStatus());
    assertEquals(
        "PRECONDITION_REQUIRED", json(verifyNoIfMatch).path("error").path("code").asText());
    assertEquals("PENDING_CUT", store.work(workId).state);
    assertTrue(store.transitions().isEmpty());

    // 6. pa 发起 T02 切割一致性校验（PENDING_CUT -> CUT_VERIFYING）
    MvcResult verifyRes =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/verify", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-verify-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of("toleranceChars", 2, "diffThreshold", 0.10))))
            .andReturn();
    assertEquals(200, verifyRes.getResponse().getStatus());
    JsonNode verifyJson = json(verifyRes);
    assertEquals("CUT_VERIFYING", verifyJson.path("state").asText());
    assertEquals("PASS_DIFF_RATE", verifyJson.path("snapshot").path("recommendedRoute").asText());
    String etagAfterVerify = verifyJson.path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterVerify);
    assertFalse(etagAfterVerify.equals(workEtag));
    workEtag = etagAfterVerify;
    assertEquals("START_CUT_VERIFY", store.transitions().get(0).action());
    assertEquals("PENDING_CUT", store.transitions().get(0).fromState());
    assertEquals("CUT_VERIFYING", store.transitions().get(0).toState());
    assertTrue(
        store.notifications().stream()
            .noneMatch(n -> "STAGE_ADVANCED".equals(n.kind())),
        "T02 不属于 STAGE_ADVANCED 通知触发迁移（仅 T03~T09）");

    // T02 亦支持从 CUT_ALIGNING 重新发起校验并迁回 CUT_VERIFYING
    store.work(workId).state = "CUT_ALIGNING";
    MvcResult realignVerify =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/verify", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-verify-realign-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of(
                                "reportId", "rep_realign_" + suffix,
                                "toleranceChars", 2,
                                "diffThreshold", 0.10))))
            .andReturn();
    assertEquals(200, realignVerify.getResponse().getStatus());
    assertEquals("CUT_VERIFYING", json(realignVerify).path("state").asText());
    String etagAfterRealign = json(realignVerify).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterRealign);
    assertFalse(etagAfterRealign.equals(workEtag));
    workEtag = etagAfterRealign;
    assertTrue(
        store.transitions().stream()
            .anyMatch(
                t ->
                    "T02".equals(t.transitionId())
                        && "START_CUT_VERIFY".equals(t.action())
                        && "CUT_ALIGNING".equals(t.fromState())
                        && "CUT_VERIFYING".equals(t.toState())));

    // 一致性通过但尚未生成统一版时，不可提前推进到没有分句的标注工作台。
    MvcResult prematurePass =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cut-verify-pass", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-pass-before-unified-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(409, prematurePass.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(prematurePass).path("error").path("code").asText());
    assertEquals("CUT_VERIFYING", store.work(workId).state);
    assertEquals(workEtag, store.work(workId).etag());

    MvcResult unifiedNoIfMatch =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/unified", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-unified-no-if-match-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(428, unifiedNoIfMatch.getResponse().getStatus());
    assertEquals(
        "PRECONDITION_REQUIRED", json(unifiedNoIfMatch).path("error").path("code").asText());
    assertEquals(workEtag, store.work(workId).etag());

    // 7. pa 生成统一切割版
    MvcResult unifiedRes =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/unified", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-unified-" + suffix)
                    .header("If-Match", workEtag)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        mapper.writeValueAsString(
                            Map.of(
                                "baseCutCRev", p1CRev,
                                "sourceCRevs", List.of(p1CRev, p2CRev),
                                "principlesApplied", List.of("语义完整优先"),
                                "mode", "NORMAL_PASS"))))
            .andReturn();
    assertEquals(200, unifiedRes.getResponse().getStatus());
    String etagAfterUnified = json(unifiedRes).path("etag").asText();
    assertEquals(store.work(workId).etag(), etagAfterUnified);
    assertFalse(etagAfterUnified.equals(workEtag));
    String unifiedCRev = json(unifiedRes).path("unifiedCut").path("cRev").asText();
    assertFalse(unifiedCRev.isBlank());

    // 8. 衔接甲现有的 POST /works/{w}/cut-verify-pass -> 自动进入 PENDING_ELEMENT_ANNOTATION 并建 PropositionBinding
    MvcResult passRes =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cut-verify-pass", workId)
                    .header("X-Actor-Id", "pa")
                    .header("Idempotency-Key", "e2e-pass-" + suffix)
                    .header("If-Match", etagAfterUnified)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(200, passRes.getResponse().getStatus());
    assertEquals("PENDING_ELEMENT_ANNOTATION", json(passRes).path("state").asText());
    assertEquals(unifiedCRev, store.work(workId).unifiedCutVersion);
    assertNotNull(store.propositionBinding(workId));
    assertEquals(unifiedCRev, store.propositionBinding(workId).cRev);

    // 9. 放行后切割阶段关闭（409 STAGE_CLOSED）
    MvcResult lateInit =
        mvc.perform(
                post("/api/v1/annotation/works/{w}/cuts/init", workId)
                    .header("X-Actor-Id", "p1")
                    .header("Idempotency-Key", "e2e-late-" + suffix)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{}"))
            .andReturn();
    assertEquals(409, lateInit.getResponse().getStatus());
    assertEquals("STAGE_CLOSED", json(lateInit).path("error").path("code").asText());
  }

  private JsonNode json(MvcResult result) throws Exception {
    return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
  }
}
