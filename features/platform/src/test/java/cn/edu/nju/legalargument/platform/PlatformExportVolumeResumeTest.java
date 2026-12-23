package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportBridge;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * F8 整任务导出分卷与中断恢复（issue #45 / EX-A4 / IF-CM-03 / 设计 §8.5.2、§8.6.2）：
 * 超阈值按文书完整分卷并附每卷清单、中断后复用有效卷且仅重建缺失/损坏卷、单件超预算支持 HTTP Range。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformExportVolumeResumeTest {

  private static final String BUDGET_PROP = "la.export.volume-max-bytes";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  @BeforeEach
  void seed() {
    System.clearProperty(BUDGET_PROP);
    store.reset();
    putActor("creator", "TASK_CREATOR");
    putActor("p1", "PROPOSITION_ANNOTATOR");
    putActor("p2", "PROPOSITION_ANNOTATOR");
    putActor("pa", "PROPOSITION_ADJUDICATOR");
    putActor("r1", "RELATION_ANNOTATOR");
    putActor("r2", "RELATION_ANNOTATOR");
    putActor("ra", "RELATION_ADJUDICATOR");
    putActor("outsider", "RELATION_ADJUDICATOR");
  }

  @AfterEach
  void cleanup() {
    System.clearProperty(BUDGET_PROP);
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
    MockHttpServletRequestBuilder req = post(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return mvc.perform(req.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private MvcResult putJson(String url, String actor, String key, String etag, String body)
      throws Exception {
    MockHttpServletRequestBuilder req = put(url).header("X-Actor-Id", actor);
    if (key != null) {
      req = req.header("Idempotency-Key", key);
    }
    if (etag != null) {
      req = req.header("If-Match", etag);
    }
    return mvc.perform(req.contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
  }

  private JsonNode getJson(String url, String actor) throws Exception {
    MvcResult r = mvc.perform(get(url).header("X-Actor-Id", actor)).andReturn();
    assertEquals(200, r.getResponse().getStatus(), raw(r));
    return json(r);
  }

  private MvcResult getReq(String url, String actor) throws Exception {
    return getReq(url, actor, null);
  }

  private MvcResult getReq(String url, String actor, String range) throws Exception {
    MockHttpServletRequestBuilder req = get(url);
    if (actor != null) {
      req = req.header("X-Actor-Id", actor);
    }
    if (range != null) {
      req = req.header("Range", range);
    }
    return mvc.perform(req).andReturn();
  }

  private void publishTask(String keyPrefix, int docCount) throws Exception {
    StringBuilder docs = new StringBuilder();
    for (int i = 1; i <= docCount; i++) {
      if (i > 1) {
        docs.append(',');
      }
      docs.append("{\"docId\":\"doc_00")
          .append(i)
          .append("\",\"dRev\":\"D-01\",\"title\":\"文书")
          .append(i)
          .append("\",\"caseNo\":\"(2023)苏0106民初18909号\"}");
    }
    String taskBody =
        "{"
            + "\"name\":\"分卷导出任务\","
            + "\"guideRevisionId\":\"G-01\","
            + "\"documents\":[" + docs + "],"
            + "\"diffThreshold\":0.10,"
            + "\"cutToleranceChars\":2,"
            + "\"advanceMode\":\"AUTO\","
            + "\"rounds\":{"
            + "\"proposition\":{\"annotatorIds\":[\"p1\",\"p2\"],\"adjudicatorId\":\"pa\"},"
            + "\"relation\":{\"annotatorIds\":[\"r1\",\"r2\"],\"adjudicatorId\":\"ra\"}}}";
    MvcResult created =
        postJson("/api/v1/annotation/tasks", "creator", keyPrefix + "-create", null, taskBody);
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
  }

  private void draft(
      String draftId, String workId, String owner, String kind, String operation, String pRev) {
    Draft d = new Draft(draftId, workId, owner, kind, operation);
    d.content = "seed";
    if (pRev != null) {
      d.boundPRev = pRev;
    }
    if ("RELATION".equals(kind)) {
      PropositionTestSupport.markGraphReviewed(d);
    }
    store.putDraft(d);
  }

  private MvcResult submit(String workId, String actor, String key, String draftId) throws Exception {
    return postJson(
        "/api/v1/annotation/works/" + workId + "/submissions",
        actor,
        key,
        store.draft(draftId).etag(),
        PropositionTestSupport.submissionBody(store.draft(draftId)));
  }

  private String relationDigest(String workId, String actor) throws Exception {
    return getJson("/api/v1/annotation/works/" + workId, actor)
        .path("relationSubmissionDigest")
        .asText();
  }

  private void finalizeWork(String workId, String keyPrefix) throws Exception {
    WorkItem w = store.work(workId);
    w.state = "CUT_VERIFYING";
    MvcResult cut =
        postJson(
            "/api/v1/annotation/works/" + workId + "/cut-verify-pass",
            "pa",
            keyPrefix + "-cut",
            w.etag(),
            "{}");
    assertEquals(200, cut.getResponse().getStatus(), raw(cut));
    draft("d_prop_" + workId + "_p1", workId, "p1", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    draft("d_prop_" + workId + "_p2", workId, "p2", "PROPOSITION", "ANNOTATE_PROPOSITION", null);
    assertEquals(
        200, submit(workId, "p1", keyPrefix + "-sp1", "d_prop_" + workId + "_p1").getResponse().getStatus());
    assertEquals(
        200, submit(workId, "p2", keyPrefix + "-sp2", "d_prop_" + workId + "_p2").getResponse().getStatus());
    String propDigest =
        getJson("/api/v1/annotation/works/" + workId, "pa").path("submissionDigest").asText();
    MvcResult frozen =
        postJson(
            "/api/v1/annotation/works/" + workId + "/freeze",
            "pa",
            keyPrefix + "-freeze",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\""
                + propDigest
                + "\",\"noIssueAcknowledged\":true}");
    assertEquals(200, frozen.getResponse().getStatus(), raw(frozen));
    String pRev = store.work(workId).activePRev;
    assertNotNull(pRev);
    draft("d_rel_" + workId + "_r1", workId, "r1", "RELATION", "ANNOTATE_RELATION", pRev);
    draft("d_rel_" + workId + "_r2", workId, "r2", "RELATION", "ANNOTATE_RELATION", pRev);
    assertEquals(
        200, submit(workId, "r1", keyPrefix + "-sr1", "d_rel_" + workId + "_r1").getResponse().getStatus());
    assertEquals(
        200, submit(workId, "r2", keyPrefix + "-sr2", "d_rel_" + workId + "_r2").getResponse().getStatus());
    draft("d_adjud_" + workId, workId, "ra", "RELATION", "ADJUDICATE_RELATION", null);
    MvcResult saved =
        putJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_" + workId,
            "ra",
            keyPrefix + "-adj-save",
            store.draft("d_adjud_" + workId).etag(),
            "{\"note\":\"最终关系选择\"}");
    assertEquals(200, saved.getResponse().getStatus(), raw(saved));
    MvcResult rel =
        postJson(
            "/api/v1/annotation/works/" + workId + "/drafts/d_adjud_" + workId + "/relations",
            "ra",
            keyPrefix + "-adj-rel",
            store.draft("d_adjud_" + workId).etag(),
            "{\"pRev\":\""
                + pRev
                + "\",\"kind\":\"S\",\"operands\":[{\"role\":\"SOURCE\",\"kind\":\"PROPOSITION\",\"id\":\"p1\"},{\"role\":\"TARGET\",\"kind\":\"PROPOSITION\",\"id\":\"p2\"}]}");
    assertEquals(200, rel.getResponse().getStatus(), raw(rel));
    String digest = relationDigest(workId, "ra");
    MvcResult finalized =
        postJson(
            "/api/v1/annotation/works/" + workId + "/finalize",
            "ra",
            keyPrefix + "-finalize",
            store.work(workId).etag(),
            "{\"confirm\":true,\"submissionDigest\":\"" + digest + "\"}");
    assertEquals(200, finalized.getResponse().getStatus(), raw(finalized));
    assertEquals("FINALIZED", store.work(workId).state);
  }

  /** 发布并定稿 docCount 份文书，返回 taskId 与全部工作项 ID。 */
  private String finalizedTask(String keyPrefix, int docCount) throws Exception {
    publishTask(keyPrefix, docCount);
    String firstWorkId = null;
    Task task = null;
    for (Map.Entry<String, Task> e : store.tasks().entrySet()) {
      if (e.getValue().workIds.size() == docCount) {
        task = e.getValue();
        break;
      }
    }
    assertNotNull(task, "应找到已发布任务");
    for (String workId : task.workIds) {
      if (firstWorkId == null) {
        firstWorkId = workId;
      }
      PropositionTestSupport.attach(store, store.work(workId));
      finalizeWork(workId, keyPrefix + "-" + workId);
    }
    assertNotNull(firstWorkId);
    return firstWorkId;
  }

  private MvcResult exportWholeTask(String workId, String key) throws Exception {
    return postJson(
        "/api/v1/annotation/exports",
        "creator",
        key,
        null,
        "{\"workId\":\""
            + workId
            + "\",\"format\":\"JSON\",\"contentItem\":\"RELATION_DATA\",\"range\":\"WHOLE_TASK\"}");
  }

  private record VolumeView(
      String part,
      String filename,
      String responseSha,
      int sizeBytes,
      byte[] bytes,
      JsonNode manifest,
      Map<String, byte[]> entries) {}

  private VolumeView readVolume(String jobId, JsonNode fileEntry) throws Exception {
    String part = fileEntry.path("part").asText();
    MvcResult dl = getReq("/api/v1/annotation/exports/" + jobId + "/files/" + part, "creator");
    assertEquals(200, dl.getResponse().getStatus(), raw(dl));
    byte[] bytes = dl.getResponse().getContentAsByteArray();
    Map<String, byte[]> entries = new LinkedHashMap<>();
    JsonNode manifest = null;
    try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
      ZipEntry e;
      while ((e = zip.getNextEntry()) != null) {
        byte[] content = zip.readAllBytes();
        if ("manifest.json".equals(e.getName())) {
          manifest = mapper.readTree(content);
        } else {
          entries.put(e.getName(), content);
        }
      }
    }
    assertNotNull(manifest, "每卷 ZIP 应含 manifest.json");
    return new VolumeView(
        part,
        fileEntry.path("filename").asText(),
        fileEntry.path("sha256").asText(),
        fileEntry.path("sizeBytes").asInt(),
        bytes,
        manifest,
        entries);
  }

  @Test
  void wholeTaskExportSplitsByDocumentWithVerifiableManifests() throws Exception {
    String workId = finalizedTask("exp-vol", 3);
    Task task = store.task(store.work(workId).taskId);
    assertEquals(3, task.workIds.size());
    // 单卷容量远小于整包，强制跨卷；同时保证单份文书可独立成卷
    System.setProperty(BUDGET_PROP, "500");

    MvcResult res = exportWholeTask(workId, "exp-vol-key");
    assertEquals(200, res.getResponse().getStatus(), raw(res));
    JsonNode job = json(res);
    String jobId = job.path("jobId").asText();
    assertEquals("WHOLE_TASK", job.path("range").asText());
    int volumeCount = job.path("volumeCount").asInt();
    assertEquals(3, volumeCount, "三份文书应按小阈值分成三卷：" + raw(res));
    assertEquals(volumeCount, job.path("files").size());

    Set<String> allWorkIds = new LinkedHashSet<>(task.workIds);
    Set<String> seenWorkIds = new LinkedHashSet<>();
    List<String> seenCaseFiles = new ArrayList<>();
    for (int i = 0; i < volumeCount; i++) {
      JsonNode fileEntry = job.path("files").get(i);
      assertEquals(String.valueOf(i + 1), fileEntry.path("part").asText());
      String filename = fileEntry.path("filename").asText();
      assertTrue(filename.endsWith("_vol-" + (i + 1) + ".zip"), filename);
      VolumeView v = readVolume(jobId, fileEntry);
      assertEquals(ExportBridge.sha256Hex(v.bytes()), v.responseSha());
      assertEquals(v.bytes().length, v.sizeBytes());
      assertEquals(i + 1, v.manifest().path("volume").asInt());
      assertEquals(volumeCount, v.manifest().path("volumeCount").asInt());
      assertEquals("WHOLE_TASK", v.manifest().path("range").asText());
      assertEquals(1, v.manifest().path("files").size(), "每卷清单应列出归属文书");
      JsonNode meta = v.manifest().path("files").get(0);
      String entryWorkId = meta.path("workId").asText();
      assertTrue(seenWorkIds.add(entryWorkId), "文书不得跨卷重复：" + entryWorkId);
      WorkItem w = store.work(entryWorkId);
      assertEquals(w.gRev, meta.path("gRev").asText());
      assertEquals(w.activePRev, meta.path("pRev").asText());
      assertEquals(w.rRev, meta.path("rRev").asText());
      assertEquals(w.finalId, meta.path("finalId").asText());
      assertFalse(meta.path("sha256").asText().isBlank());
      String entryName = meta.path("filename").asText();
      byte[] inner = v.entries().get(entryName);
      assertNotNull(inner, "卷内应含清单列出的文书文件：" + entryName);
      assertEquals(meta.path("sha256").asText(), ExportBridge.sha256Hex(inner));
      assertEquals(meta.path("sizeBytes").asInt(), inner.length);
      JsonNode innerJson = mapper.readTree(inner);
      assertEquals(w.finalId, innerJson.path("finalId").asText());
      String caseFile = meta.path("caseNo").asText() + "|" + entryName;
      assertFalse(seenCaseFiles.contains(caseFile), "文件名与案号不得重复");
      seenCaseFiles.add(caseFile);
      assertTrue(v.bytes().length > 0);
    }
    assertEquals(allWorkIds, seenWorkIds, "分卷清单应不重不漏覆盖全部已定稿文书");
    assertEquals(3, seenCaseFiles.size());

    // 整任务导出响应带卷数；下载各卷均为 zip
    assertTrue(job.path("files").get(0).path("filename").asText().endsWith(".zip"));
  }

  @Test
  void resumeReusesValidVolumesAndRebuildsOnlyCorruptOrMissingVolume() throws Exception {
    String workId = finalizedTask("exp-resume", 3);
    System.setProperty(BUDGET_PROP, "500");
    String body =
        "{\"workId\":\""
            + workId
            + "\",\"format\":\"JSON\",\"contentItem\":\"RELATION_DATA\",\"range\":\"WHOLE_TASK\"}";
    MvcResult first = exportWholeTask(workId, "exp-resume-key");
    assertEquals(200, first.getResponse().getStatus(), raw(first));
    JsonNode job = json(first);
    String jobId = job.path("jobId").asText();
    assertEquals(3, job.path("files").size(), raw(first));
    JsonNode originalFiles = job.path("files").deepCopy();
    ExportJob stored = store.exportJob(jobId);
    ExportJob.FilePart validPart = stored.file("3");
    assertNotNull(validPart);

    // 模拟中断：卷 2 缺失，卷 1 损坏（内容被改动但清单哈希保持原值）
    ExportJob.FilePart corrupted = stored.file("1");
    byte[] bad = Arrays.copyOf(corrupted.content(), corrupted.content().length);
    bad[0] = (byte) (bad[0] ^ 0xFF);
    stored.files.removeIf(f -> f.part().equals("1") || f.part().equals("2"));
    stored.files.add(0, new ExportJob.FilePart("1", corrupted.filename(), corrupted.contentType(), bad, corrupted.sha256()));
    int auditsBefore = store.auditEvents().size();

    MvcResult resumed = exportWholeTask(workId, "exp-resume-key");
    assertEquals(200, resumed.getResponse().getStatus(), raw(resumed));
    JsonNode resumedJson = json(resumed);
    assertEquals(jobId, resumedJson.path("jobId").asText(), "恢复必须使用同一作业号");
    assertTrue(resumedJson.path("resumed").asBoolean(), raw(resumed));
    assertEquals(1, resumedJson.path("reusedParts").asInt(), "卷 3 已完成应复用");
    assertEquals(2, resumedJson.path("rebuiltParts").size());
    assertTrue(resumedJson.path("rebuiltParts").toString().contains("\"1\""));
    assertTrue(resumedJson.path("rebuiltParts").toString().contains("\"2\""));
    assertEquals(originalFiles, resumedJson.path("files"), "重建后卷文件、哈希与文件名应与原作业一致");
    assertEquals(auditsBefore + 1, store.auditEvents().size(), "恢复重建写 1 条 EXPORT 审计");
    var audit = store.auditEvents().get(store.auditEvents().size() - 1);
    assertEquals("EXPORT", audit.action());
    assertEquals(jobId, ((Map<?, ?>) audit.after()).get("jobId"));
    assertTrue(((Map<?, ?>) audit.after()).containsKey("rebuiltParts"));

    ExportJob repaired = store.exportJob(jobId);
    assertTrue(repaired.file("3") == validPart, "已完成且哈希一致的卷应原样复用，不得重新生成");
    assertEquals(3, repaired.files.size());

    // 再次中断：仅缺失卷 2 时只重建该卷，卷 1/3 复用
    repaired.files.removeIf(f -> f.part().equals("2"));
    int auditsBeforeSingle = store.auditEvents().size();
    MvcResult singleRebuild = exportWholeTask(workId, "exp-resume-key");
    assertEquals(200, singleRebuild.getResponse().getStatus(), raw(singleRebuild));
    JsonNode singleJson = json(singleRebuild);
    assertEquals(jobId, singleJson.path("jobId").asText());
    assertTrue(singleJson.path("resumed").asBoolean(), raw(singleRebuild));
    assertEquals(2, singleJson.path("reusedParts").asInt(), "卷 1/3 已完成应复用");
    assertEquals(
        List.of("2"),
        mapper.convertValue(
            singleJson.path("rebuiltParts"),
            mapper.getTypeFactory().constructCollectionType(List.class, String.class)),
        "仅缺失卷 2 应被重建");
    assertEquals(originalFiles, singleJson.path("files"), "单卷重建后与原作业一致");
    assertEquals(auditsBeforeSingle + 1, store.auditEvents().size(), "单卷重建写 1 条 EXPORT 审计");
    ExportJob singleRepaired = store.exportJob(jobId);
    assertTrue(singleRepaired.file("1") == repaired.file("1"), "卷 1 应原样复用");
    assertTrue(singleRepaired.file("3") == repaired.file("3"), "卷 3 应原样复用");

    // 全部有效后再次同键重放：不重建、不新增审计
    int auditAfterResume = store.auditEvents().size();
    MvcResult replay = exportWholeTask(workId, "exp-resume-key");
    assertEquals(200, replay.getResponse().getStatus(), raw(replay));
    assertEquals(jobId, json(replay).path("jobId").asText());
    assertEquals(originalFiles, json(replay).path("files"));
    assertEquals(auditAfterResume, store.auditEvents().size(), "无重建的幂等重放不得重复写审计");

    // 权限复验：非导出角色下载 403；撤销导出角色后同键重试不再可见且不写审计/不改卷
    MvcResult scoped = getReq("/api/v1/annotation/exports/" + jobId + "/files/1", "p1");
    assertEquals(403, scoped.getResponse().getStatus(), raw(scoped));
    assertEquals("SCOPE_DENIED", json(scoped).path("error").path("code").asText());
    putActor("creator", "PROPOSITION_ANNOTATOR");
    int auditsBeforeDenied = store.auditEvents().size();
    MvcResult denied = exportWholeTask(workId, "exp-resume-key");
    assertEquals(404, denied.getResponse().getStatus(), raw(denied));
    assertEquals("NOT_VISIBLE", json(denied).path("error").path("code").asText());
    assertEquals(auditsBeforeDenied, store.auditEvents().size());
    ExportJob afterDenied = store.exportJob(jobId);
    assertEquals(3, afterDenied.files.size(), "被拒恢复不得改动已有卷");
    for (int i = 0; i < originalFiles.size(); i++) {
      JsonNode expected = originalFiles.get(i);
      ExportJob.FilePart actual = afterDenied.file(expected.path("part").asText());
      assertNotNull(actual);
      assertEquals(expected.path("filename").asText(), actual.filename());
      assertEquals(expected.path("sha256").asText(), actual.sha256());
      assertEquals(expected.path("sha256").asText(), ExportBridge.sha256Hex(actual.content()));
    }
    putActor("creator", "TASK_CREATOR");
  }

  @Test
  void volumeBoundaryAcceptsExactlyLimitAndSplitsOneByteOver() throws Exception {
    String workId = finalizedTask("exp-boundary", 2);
    System.setProperty(BUDGET_PROP, String.valueOf(ExportBridge.DEFAULT_VOLUME_MAX_BYTES));
    MvcResult baseline = exportWholeTask(workId, "exp-boundary-base");
    assertEquals(200, baseline.getResponse().getStatus(), raw(baseline));
    JsonNode baseJob = json(baseline);
    assertEquals(1, baseJob.path("volumeCount").asInt(), "默认预算下两份文书应合为单卷");
    assertEquals("1", baseJob.path("files").get(0).path("part").asText());
    assertTrue(baseJob.path("files").get(0).path("filename").asText().endsWith("_TASK.zip"));
    int exactSize = baseJob.path("files").get(0).path("sizeBytes").asInt();

    // 恰好等于上限：不拆卷。ZIP 经 deflate 压缩，导出时间变化可能使总字节 ±1 抖动，
    // 因此以「预算值 == 实际单卷字节数」自适应逼近并验证。
    int guess = exactSize;
    JsonNode exactJob = null;
    for (int attempt = 0; attempt < 30 && exactJob == null; attempt++) {
      System.setProperty(BUDGET_PROP, String.valueOf(guess));
      MvcResult exact = exportWholeTask(workId, "exp-boundary-exact-" + attempt);
      assertEquals(200, exact.getResponse().getStatus(), raw(exact));
      JsonNode candidate = json(exact);
      if (candidate.path("volumeCount").asInt() == 1) {
        int actual = candidate.path("files").get(0).path("sizeBytes").asInt();
        if (actual == guess) {
          exactJob = candidate;
        } else {
          guess = actual;
        }
      } else {
        guess += 4;
      }
    }
    assertNotNull(exactJob, "应验证恰好达到上限不分卷");
    int singleSize = exactJob.path("files").get(0).path("sizeBytes").asInt();
    assertEquals(System.getProperty(BUDGET_PROP), String.valueOf(singleSize));

    // 比当前整卷少 1 字节：必须按文书拆成两卷，且每卷均不超过预算
    JsonNode splitJob = null;
    int budget = singleSize - 1;
    for (int attempt = 0; attempt < 30 && splitJob == null; attempt++) {
      System.setProperty(BUDGET_PROP, String.valueOf(budget));
      MvcResult split = exportWholeTask(workId, "exp-boundary-split-" + attempt);
      assertEquals(200, split.getResponse().getStatus(), raw(split));
      JsonNode candidate = json(split);
      if (candidate.path("volumeCount").asInt() == 2) {
        splitJob = candidate;
      } else {
        budget = candidate.path("files").get(0).path("sizeBytes").asInt() - 1;
      }
    }
    assertNotNull(splitJob, "超过上限 1 字节须按文书分卷");
    int splitBudget = Integer.parseInt(System.getProperty(BUDGET_PROP));
    for (int i = 0; i < 2; i++) {
      JsonNode part = splitJob.path("files").get(i);
      assertTrue(part.path("filename").asText().endsWith("_vol-" + (i + 1) + ".zip"));
      assertTrue(
          part.path("sizeBytes").asInt() <= splitBudget,
          "每卷实际字节须不超过预算：" + part.path("sizeBytes").asInt());
      JsonNode manifest = readVolume(splitJob.path("jobId").asText(), part).manifest();
      assertEquals(1, manifest.path("files").size(), "两卷各归属一份文书");
    }
  }

  @Test
  void singleOversizeVolumeSupportsHttpRangeAndPermissionRecheck() throws Exception {
    String workId = finalizedTask("exp-range", 2);
    // 小于单份文书卷体积：每卷都是单件超预算独立输出，绑定清单并允许 Range 续传
    System.setProperty(BUDGET_PROP, "100");
    MvcResult res = exportWholeTask(workId, "exp-range-key");
    assertEquals(200, res.getResponse().getStatus(), raw(res));
    JsonNode job = json(res);
    String jobId = job.path("jobId").asText();
    assertEquals(2, job.path("files").size(), raw(res));
    JsonNode fileEntry = job.path("files").get(0);
    int total = fileEntry.path("sizeBytes").asInt();
    assertTrue(total > 100, "单件超预算仍允许独立成卷：" + total);
    String sha = fileEntry.path("sha256").asText();
    VolumeView v = readVolume(jobId, fileEntry);
    assertEquals(1, v.manifest().path("files").size(), "单件独立输出应绑定自身清单");
    JsonNode manifestMeta = v.manifest().path("files").get(0);
    String innerName = manifestMeta.path("filename").asText();
    assertNotNull(v.entries().get(innerName), "单件独立输出应包含归属文书产物");
    assertEquals(
        manifestMeta.path("sha256").asText(),
        ExportBridge.sha256Hex(v.entries().get(innerName)),
        "清单哈希应绑定卷内文书产物");
    assertEquals("1", fileEntry.path("part").asText());
    byte[] full = v.bytes();
    assertEquals(total, full.length);
    assertEquals(sha, ExportBridge.sha256Hex(full));

    String url = "/api/v1/annotation/exports/" + jobId + "/files/1";
    MvcResult head = getReq(url, "creator", "bytes=0-99");
    assertEquals(206, head.getResponse().getStatus(), raw(head));
    assertEquals("bytes 0-99/" + total, head.getResponse().getHeader("Content-Range"));
    assertEquals("bytes", head.getResponse().getHeader("Accept-Ranges"));
    assertEquals(sha, head.getResponse().getHeader("X-Export-File-Sha256"));
    assertArrayEquals(Arrays.copyOfRange(full, 0, 100), head.getResponse().getContentAsByteArray());

    MvcResult tail = getReq(url, "creator", "bytes=100-");
    assertEquals(206, tail.getResponse().getStatus(), raw(tail));
    assertEquals("bytes 100-" + (total - 1) + "/" + total, tail.getResponse().getHeader("Content-Range"));
    byte[] reassembled = new byte[total];
    System.arraycopy(head.getResponse().getContentAsByteArray(), 0, reassembled, 0, 100);
    byte[] tailBytes = tail.getResponse().getContentAsByteArray();
    System.arraycopy(tailBytes, 0, reassembled, 100, tailBytes.length);
    assertArrayEquals(full, reassembled, "Range 续传拼接应与整卷字节一致");
    assertEquals(sha, ExportBridge.sha256Hex(reassembled));

    MvcResult suffix = getReq(url, "creator", "bytes=-50");
    assertEquals(206, suffix.getResponse().getStatus(), raw(suffix));
    assertEquals("bytes " + (total - 50) + "-" + (total - 1) + "/" + total, suffix.getResponse().getHeader("Content-Range"));
    assertArrayEquals(Arrays.copyOfRange(full, total - 50, total), suffix.getResponse().getContentAsByteArray());

    MvcResult invalid = getReq(url, "creator", "bytes=" + total + "-");
    assertEquals(416, invalid.getResponse().getStatus(), raw(invalid));
    assertEquals("bytes */" + total, invalid.getResponse().getHeader("Content-Range"));

    MvcResult multiRange = getReq(url, "creator", "bytes=0-9,20-29");
    assertEquals(416, multiRange.getResponse().getStatus(), raw(multiRange));
    assertEquals("bytes */" + total, multiRange.getResponse().getHeader("Content-Range"));
    assertEquals("bytes", multiRange.getResponse().getHeader("Accept-Ranges"));

    // 权限复验：非导出角色 Range 下载 403 SCOPE_DENIED；撤销导出角色后不再可见
    MvcResult scoped = getReq(url, "p1", "bytes=0-9");
    assertEquals(403, scoped.getResponse().getStatus(), raw(scoped));
    assertEquals("SCOPE_DENIED", json(scoped).path("error").path("code").asText());
    putActor("creator", "PROPOSITION_ANNOTATOR");
    MvcResult denied = getReq(url, "creator", "bytes=0-9");
    assertEquals(404, denied.getResponse().getStatus(), raw(denied));
    assertEquals("NOT_VISIBLE", json(denied).path("error").path("code").asText());
    putActor("creator", "TASK_CREATOR");

    // 普通整卷下载仍返回 200 与相同哈希
    MvcResult whole = getReq(url, "creator");
    assertEquals(200, whole.getResponse().getStatus(), raw(whole));
    assertArrayEquals(full, whole.getResponse().getContentAsByteArray());
  }
}
