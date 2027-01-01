package cn.edu.nju.legalargument.platform;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.db.PlatformStateCodec;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
class PlatformDiscussionTest {
  private static final String PREFIX = "/api/v1/annotation";
  private static final String BOARD = PREFIX + "/tasks/t/discussions";
  private static final String SOURCE = PREFIX + "/tasks/t/discussion-source/";
  private static final String COUNTS = PREFIX + "/discussion-counts";
  private static final String BODY = "甲方。😀甲方。";
  private static final String ANN = "PROPOSITION_ANNOTATOR";
  private static final String ADJ = "PROPOSITION_ADJUDICATOR";
  @Autowired MockMvc mvc;
  @Autowired PlatformStore store;
  @Autowired ObjectMapper mapper;
  Task task;
  WorkItem work;

  @BeforeEach
  void prepare() {
    store.reset();
    task = new Task("t");
    task.name = "讨论验证";
    task.createdBy = "owner";
    task.status = "PUBLISHED";
    store.putTask(task);
    work = doc("w", "ann", "judge");
    doc("other", "otherAnn", "otherJudge");
    actor("owner", "TASK_CREATOR");
    actor("visitor", "STUDENT");
    actor("second", ANN);
    work.assigned(ANN).add("second");
    actor("rel", "RELATION_ANNOTATOR");
    work.assigned("RELATION_ANNOTATOR").add("rel");
    actor("radj", "RELATION_ADJUDICATOR");
    work.assigned("RELATION_ADJUDICATOR").add("radj");
  }

  private void actor(String id, String... roles) {
    store.putActor(new Actor(id, Set.of(roles), null));
  }

  private WorkItem doc(String id, String annotator, String judge) {
    actor(annotator, ANN);
    actor(judge, ADJ);
    var w = new WorkItem(id, "PENDING_ELEMENT_ANNOTATION");
    w.taskId = "t";
    w.docId = "doc_" + id;
    w.unifiedCutVersion = "cut1";
    w.assigned(ANN).add(annotator);
    w.assigned(ADJ).add(judge);
    task.documents.add(new TaskConfigCodec.Doc(w.docId, w.dRev, "合同纠纷 " + id, "编号 " + id));
    task.workIds.add(w.id);
    store.putWork(w);
    store.putPropositionBinding(new PropositionBinding(w.id, "t", w.docId, w.dRev, w.gRev, w.unifiedCutVersion,
        BODY, List.of(new TextInterval(0, 3), new TextInterval(3, 8)), Set.of("SF")));
    return w;
  }

  private JsonNode request(String who, MockHttpServletRequestBuilder req, int status) throws Exception {
    if (who != null) req.header("X-Actor-Id", who);
    var result = mvc.perform(req).andReturn().getResponse();
    String json = result.getContentAsString(StandardCharsets.UTF_8);
    assertEquals(status, result.getStatus(), json);
    return mapper.readTree(json);
  }

  private JsonNode read(String who, String path) throws Exception {
    return request(who, get(path), 200);
  }

  private JsonNode postAs(String who, String path, Object payload, String etag, String key, int status)
      throws Exception {
    var req = post(path).contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(payload));
    if (key != null) req.header("Idempotency-Key", key);
    if (etag != null) req.header("If-Match", etag);
    return request(who, req, status);
  }

  private JsonNode send(String who, String path, Object payload, String etag, int status) throws Exception {
    return postAs(who, path, payload, etag, UUID.randomUUID().toString(), status);
  }

  private Map<String, Object> topic(String kind) {
    return Map.of("kind", kind, "workId", "w", "title", "如何认定？", "text", "请结合本句讨论。");
  }

  private void collected() {
    work.state = "PENDING_PROPOSITION_ADJUDICATION";
    work.propositionSubmitters.addAll(List.of("ann", "second"));
  }

  @Test
  void privateFeedbackAndNoticeDoNotOpenAnIndependentRound() throws Exception {
    request(null, get(BOARD), 401);
    request("visitor", get(BOARD), 404);
    request("ann", get(SOURCE + "other"), 404);
    var notice = Map.of("kind", "NOTICE", "text", "统一安排");
    send("ann", BOARD, notice, task.etag(), 403);
    send("owner", BOARD, notice, task.etag(), 200);
    assertTrue(read("otherAnn", BOARD).toString().contains("统一安排"));
    assertTrue(read("ann", BOARD).at("/works/0/canStart").isNull());
    assertEquals(1, read("ann", BOARD).path("works").size());
    send("ann", BOARD, topic("PROPOSITION"), work.etag(), 403);
    send("judge", BOARD, topic("PROPOSITION"), work.etag(), 403);
    send("ann", BOARD, Map.of("kind", "FEEDBACK", "workId", "w", "reason", "ACCESS", "text", "答案"),
        work.etag(), 422);
    send("ann", BOARD, Map.of("kind", "FEEDBACK", "workId", "other", "reason", "ACCESS"), work.etag(), 404);
    var feedback = Map.of("kind", "FEEDBACK", "workId", "w", "reason", "ACCESS");
    String id = send("ann", BOARD, feedback, work.etag(), 200).path("topicId").asText();
    assertEquals(1, read("owner", COUNTS).path("t").asInt());
    for (String who : List.of("second", "judge", "rel", "otherAnn")) {
      assertFalse(read(who, BOARD).toString().contains(id));
      assertFalse(read(who, COUNTS).has("t"));
    }
    String path = BOARD + "/" + id;
    send("owner", path + "/replies", Map.of("text", "内容"), "\"1\"", 403);
    send("owner", path + "/resolve", Map.of("text", "答案"), "\"1\"", 422);
    send("owner", path + "/resolve", Map.of(), "\"1\"", 200);
    assertEquals("RESOLVED", read("ann", BOARD).at("/topics/0/status").asText());
    assertFalse(read("owner", COUNTS).has("t"));
    actor("owner", "TASK_CREATOR", ANN);
    work.assigned(ANN).add("owner");
    send("owner", BOARD, notice, task.etag(), 403);
  }

  @Test
  void originalQuoteReplyAcceptanceAndSnapshotRecovery() throws Exception {
    var codec = new PlatformStateCodec(mapper);
    String legacy = codec.encode(store.exportState());
    assertFalse(legacy.contains("discussions"));
    collected();
    JsonNode source = read("judge", SOURCE + "w");
    assertEquals(BODY, source.path("text").asText());
    assertEquals(2, source.path("units").size());
    var payload = new java.util.LinkedHashMap<>(topic("PROPOSITION"));
    payload.put("quote", Map.of("start16", 5, "end16", 8, "dRev", work.dRev));
    JsonNode receipt = postAs("judge", BOARD, payload, work.etag(), "retry", 200);
    assertEquals(receipt, postAs("judge", BOARD, payload, work.etag(), "retry", 200));
    JsonNode view = read("ann", BOARD).at("/topics/0");
    assertEquals("甲方。", view.at("/topic/quote/text").asText());
    assertEquals(5, view.at("/topic/quote/start16").asInt());
    assertTrue(view.path("canReply").asBoolean());
    String path = BOARD + "/" + receipt.path("topicId").asText();
    send("ann", path + "/replies", Map.of("text", "参考原文第二处"), "\"1\"", 200);
    send("ann", path + "/replies", Map.of("text", "过时"), "\"1\"", 412);
    send("ann", path + "/resolve", Map.of("text", "结论"), "\"2\"", 403);
    send("judge", path + "/resolve", Map.of("acceptedReplyId", "unknown"), "\"2\"", 422);
    var reply = read("judge", BOARD).at("/topics/0/topic/replies/0");
    send("judge", path + "/resolve", Map.of("acceptedReplyId", reply.path("id").asText()), "\"2\"", 200);
    send("second", path + "/replies", Map.of("text", "结束后回复"), "\"3\"", 409);
    assertEquals(1, task.revision);
    assertEquals(1, work.revision);
    assertEquals(3, store.auditEvents().size());
    assertFalse(store.auditEvents().toString().contains("参考原文第二处"));
    assertFalse(mapper.writeValueAsString(task).contains("discussions"));
    String saved = codec.encode(store.exportState());
    store.reset();
    store.restoreState(codec.decode(saved));
    JsonNode back = read("ann", BOARD).at("/topics/0");
    assertEquals("RESOLVED", back.path("status").asText());
    assertEquals(reply.path("id"), back.at("/topic/acceptedReplyId"));
    assertEquals(reply, back.at("/topic/replies/0"));
    assertEquals(view.at("/topic/quote"), back.at("/topic/quote"));
    assertEquals(receipt, postAs("judge", BOARD, payload, work.etag(), "retry", 200));
    store.restoreState(codec.decode(legacy));
    assertTrue(read("ann", BOARD).path("topics").isEmpty());
  }

  @Test
  void rejectsStaleOrInventedQuotesWithoutSideEffects() throws Exception {
    collected();
    var before = store.snapshot();
    var payload = new java.util.LinkedHashMap<>(topic("PROPOSITION"));
    for (var range : List.of(List.of(-1, 3), List.of(3, 4), List.of(4, 5), List.of(8, 8), List.of(5, 9))) {
      payload.put("quote", Map.of("dRev", work.dRev, "start16", range.get(0), "end16", range.get(1)));
      send("judge", BOARD, payload, work.etag(), 422);
    }
    payload.put("quote", Map.of("dRev", "old", "start16", 0, "end16", 3));
    send("judge", BOARD, payload, work.etag(), 409);
    payload.put("quote", Map.of("dRev", work.dRev, "start16", 0, "end16", 3, "text", "伪造"));
    send("judge", BOARD, payload, work.etag(), 422);
    send("judge", BOARD, payload, null, 428);
    assertEquals(before, store.snapshot());
  }

  @Test
  void draftNoticeStaysPrivateAndReassignmentCutsOffRetries() throws Exception {
    task.status = "DRAFT";
    task.proposition = new TaskConfigCodec.Round(List.of("ann"), "judge", false);
    var notice = Map.of("kind", "NOTICE", "text", "发布后请先核对文书。");
    send("owner", BOARD, notice, task.etag(), 200);
    request("ann", get(BOARD), 404);
    assertFalse(read("ann", COUNTS).has("t"));
    task.status = "PUBLISHED";
    assertEquals("NOTICE", read("ann", BOARD).at("/topics/0/status").asText());
    work.state = "CUT_ALIGNING";
    postAs("ann", BOARD, topic("CUT"), work.etag(), "cut-start", 200);
    work.cut.verifyRounds++;
    assertEquals("CLOSED", read("ann", BOARD).at("/topics/0/status").asText());
    store.work("other").assigned(ANN).add("ann");
    work.assigned(ANN).remove("ann");
    postAs("ann", BOARD, topic("CUT"), work.etag(), "cut-start", 404);
    assertEquals(1, read("ann", BOARD).path("topics").size());
  }

  @Test
  void roundVisibilityCountsRevocationAndArchive() throws Exception {
    work.state = "CUT_ALIGNING";
    send("ann", BOARD, topic("CUT"), work.etag(), 200);
    assertEquals(1, read("second", COUNTS).path("t").asInt());
    assertTrue(read("rel", BOARD).path("topics").isEmpty());
    work.state = "PENDING_PROPOSITION_ADJUDICATION";
    work.propositionSubmitters.add("ann");
    send("judge", BOARD, topic("PROPOSITION"), work.etag(), 403);
    collected();
    send("ann", BOARD, topic("PROPOSITION"), work.etag(), 403);
    var id = send("judge", BOARD, topic("PROPOSITION"), work.etag(), 200).path("topicId").asText();
    assertEquals(1, read("second", COUNTS).path("t").asInt());
    assertEquals("CLOSED", read("ann", BOARD).at("/topics/1/status").asText());
    work.propositionSubmitters.remove("ann");
    assertFalse(read("second", BOARD).toString().contains(id));
    collected();
    store.work("other").assigned(ANN).add("ann");
    work.assigned(ANN).remove("ann");
    assertTrue(read("ann", BOARD).path("topics").isEmpty());
    request("ann", get(SOURCE + "w"), 404);
    send("ann", BOARD + "/" + id + "/replies", Map.of("text", "无权"), "\"1\"", 404);
    assertFalse(read("ann", COUNTS).has("t"));
    work.state = "PENDING_RELATION_ADJUDICATION";
    work.activePRev = "pv1";
    send("radj", BOARD, topic("RELATION"), work.etag(), 403);
    work.relationSubmitters.add("rel");
    send("radj", BOARD, topic("RELATION"), work.etag(), 200);
    assertEquals(1, read("rel", BOARD).path("topics").size());
    assertFalse(read("second", BOARD).toString().contains("关系裁定者"));
    work.activePRev = "pv2";
    assertTrue(read("rel", BOARD).path("topics").isEmpty());
    work.state = "FINALIZED";
    work.finalId = "f";
    send("rel", BOARD, topic("REVIEW"), work.etag(), 200);
    task.archived = true;
    assertFalse(read("rel", COUNTS).has("t"));
    assertFalse(read("rel", BOARD).at("/topics/0/canReply").asBoolean());
    send("rel", BOARD, topic("REVIEW"), work.etag(), 409);
  }
}
