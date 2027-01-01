package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.FinalSnapshot;
import cn.edu.nju.legalargument.platform.kernel.Notification;
import cn.edu.nju.legalargument.platform.kernel.PersonnelChange;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskConfigCodec;
import cn.edu.nju.legalargument.platform.kernel.TransitionRecord;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import cn.edu.nju.legalargument.platform.web.PlatformStatePersistenceFilter;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import jakarta.servlet.FilterChain;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** PlatformStore 运行态在真实 PostgreSQL 16 上的 JSONB 落库、恢复与写请求落库验证。 */
class PlatformStatePersistenceTest {

  private static EmbeddedPostgres postgres;

  @BeforeAll
  static void startPostgres() throws Exception {
    postgres = EmbeddedPostgres.builder().setRegisterShutdownHook(false).start();
  }

  @AfterAll
  static void stopPostgres() throws Exception {
    if (postgres != null) {
      postgres.close();
    }
  }

  @BeforeEach
  void recreateFormalDatabase() throws Exception {
    try (Connection admin = postgres.getPostgresDatabase().getConnection();
        Statement st = admin.createStatement()) {
      st.execute("DROP DATABASE IF EXISTS la_formal WITH (FORCE)");
      st.execute("CREATE DATABASE la_formal");
    }
    try (Connection formal = connect();
        Statement st = formal.createStatement()) {
      MigrationRunner.migrate("FORMAL", formal);
    }
  }

  private static Connection connect() throws Exception {
    return postgres.getDatabase("postgres", "la_formal").getConnection();
  }

  private static PlatformStateRepository repository() {
    return new PlatformStateRepository(
        "FORMAL",
        () -> {
          try {
            return connect();
          } catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
  }

  private static PlatformStateCodec codec() {
    ObjectMapper mapper = JsonMapper.builder().findAndAddModules().build();
    return new PlatformStateCodec(mapper);
  }

  private static PlatformStore seededStore() {
    PlatformStore store = new PlatformStore();
    store.putActor(
        new Actor(
            "u_ann1",
            new LinkedHashSet<>(List.of("PROPOSITION_ANNOTATOR")),
            null,
            Set.of()));

    Task task = new Task("t_1");
    task.name = "运行态任务";
    task.guideRevisionId = "G-01";
    task.documents = new ArrayList<>(List.of(new TaskConfigCodec.Doc("doc_1", "D-01", "文书", "案号")));
    task.proposition =
        new TaskConfigCodec.Round(List.of("u_ann1"), "u_adj", true);
    task.relation =
        new TaskConfigCodec.Round(List.of("u_rel1"), "u_rel_adj", false);
    task.workIds = new ArrayList<>(List.of("w_1"));
    task.createdBy = "u_creator";
    store.putTask(task);

    WorkItem work = new WorkItem("w_1", "PENDING_ELEMENT_ANNOTATION");
    work.taskId = "t_1";
    work.docId = "doc_1";
    work.dRev = "D-01";
    work.gRev = "G-01";
    work.unifiedCutVersion = "c_1";
    work.assignments.put("PROPOSITION_ANNOTATOR", new LinkedHashSet<>(List.of("u_ann1")));
    work.cut.cutCount = 3;
    work.cut.medianDenominator = 2;
    work.cut.independentReports.add("rpt_1");
    work.personnelChanges.add(
        new PersonnelChange(
            "pc_1",
            "t_1",
            "w_1",
            "PROPOSITION",
            List.of("u_ann0"),
            List.of("u_ann1"),
            "u_adj0",
            "u_adj",
            false,
            true,
            "u_creator",
            "2026-12-23T00:00:00Z",
            "补员"));
    work.subFlags.add("ADJUDICATION_DRAFT");
    work.propositionSubmitters.add("u_ann1");
    work.propositionSubmissionDrafts.add("d_1");
    store.putWork(work);

    Draft draft =
        new Draft(
            "d_1",
            "w_1",
            "u_ann1",
            "PROPOSITION",
            "ANNOTATE_PROPOSITION");
    draft.submitted = true;
    draft.submissionId = "sub_1";
    draft.revision = 2;
    draft.formalContext = true;
    draft.relations.add(
        new StoredRelation(
            "rel_1",
            "S",
            "p_1",
            List.of(new StoredRelation.Operand("SOURCE", "ELEMENT", "e_1", 1)),
            "S(p_1, p_2)",
            List.of(new StoredRelation.Warning("WARN", "提示")),
            null,
            "确认",
            1));
    store.putDraft(draft);

    PropositionElement element =
        new PropositionElement(
            "e_1",
            1,
            0,
            4,
            "SF",
            "a".repeat(64),
            Set.of("ADOPTED"),
            List.of("sub_1"));
    PropositionBinding binding =
        new PropositionBinding(
            "w_1",
            "t_1",
            "doc_1",
            "D-01",
            "G-01",
            "c_1",
            "正文内容",
            List.of(new TextInterval(0, 4)),
            Set.of("SF", "SM-C"));
    binding.draft = new ArrayList<>(List.of(element));
    binding.personalDrafts.put(
        "u_ann1",
        new PropositionWorkspace.PersonalDraft("d_1", "u_ann1", 2, List.of(element), true));
    binding.submissions.add(
        new PropositionWorkspace.Submission(
            "sub_1",
            "w_1",
            "PROPOSITION",
            "u_ann1",
            "2026-12-23T00:00:00Z",
            "D-01",
            "G-01",
            "2",
            List.of(element)));
    binding.decisionDraft =
        new PropositionWorkspace.DecisionDraft("dec_1", "统一裁定", List.of("指南 §4.2"));
    PropositionWorkspace.FreezePayload payload =
        new PropositionWorkspace.FreezePayload(true, "digest", "冻结理由", List.of("指南 §5"));
    PropositionWorkspace.FreezeResult freezeResult =
        new PropositionWorkspace.FreezeResult("w_1", "p_1", "PENDING_RELATION_ANNOTATION", 3);
    PropositionWorkspace.FrozenVersion frozen =
        new PropositionWorkspace.FrozenVersion(
            "p_1",
            "w_1",
            "t_1",
            "D-01",
            "G-01",
            "c_1",
            1,
            "ACTIVE",
            "2026-12-23T00:00:00Z",
            "u_adj",
            List.of("u_ann1"),
            List.of("sub_1"),
            "dec_1",
            "冻结理由",
            List.of("指南 §5"),
            List.of(element),
            Map.of("SF", 1),
            0.0,
            "1.0");
    binding.versions = new ArrayList<>(List.of(frozen));
    binding.receipts =
        new ArrayList<>(
            List.of(new PropositionWorkspace.FreezeReceipt("u_adj", "idem-1", payload, freezeResult)));
    binding.revision = 4;
    store.putPropositionBinding(binding);

    ReopenRequest reopen =
        new ReopenRequest(
            "reopen_1",
            "w_1",
            "u_rel_adj",
            "需回退",
            "w_1",
            "p_1",
            "影响预览",
            7);
    reopen.status = "APPROVED";
    reopen.approvedBy = "u_creator";
    store.putReopenRequest(reopen);

    store.putReceipt(
        new Receipt(
            "u_ann1",
            "SAVE_DRAFT",
            "d_1",
            "idem-1",
            "hash",
            200,
            "{\"ok\":true}",
            "d_1",
            2));
    store.appendAudit(
        new AuditEvent(
            "aud_1",
            "u_ann1",
            "SAVE_DRAFT",
            "d_1",
            "保存草稿",
            "2026-12-23T00:00:00Z",
            "OTHER",
            Map.of("revision", 1),
            Map.of("revision", 2)));
    store.appendTransition(
        new TransitionRecord(
            "T05", "ALL_PROPOSITION_SUBMISSIONS_IN", "PENDING_ELEMENT_ANNOTATION",
            "PENDING_PROPOSITION_ADJUDICATION", "u_ann1", "auto"));
    store.appendNotification(
        new Notification(
            "n_1", "u_ann1", "STAGE_ADVANCED", "t_1", "w_1", "T05", "阶段推进",
            "2026-12-23T00:00:00Z"));
    store.putFinalSnapshot(
        new FinalSnapshot(
            "final_1",
            "w_1",
            "t_1",
            "doc_1",
            "p_1",
            "r_1",
            "G-01",
            "D-01",
            "c_1",
            "2026-12-23T00:00:00Z",
            "u_rel_adj",
            "digest",
            1,
            false,
            List.of(Map.of("code", "WARN")),
            List.of("u_ann1"),
            List.of("sub_1"),
            "d_1",
            List.of(draft.relations.get(0))));
    store.putCompareReport(
        new CompareReport(
            "report_1",
            "w_1",
            "t_1",
            "doc_1",
            "PROPOSITION",
            "D-01",
            "G-01",
            "c_1",
            "p_1",
            "compare-v1",
            "digest",
            "2026-12-23T00:00:00Z",
            "u_adj",
            Map.of("versions", List.of(Map.of("ownerId", "u_ann1")))));
    store.putAdjudicationRecord(
        new AdjudicationRecord(
            "adj_1",
            "w_1",
            "PROPOSITION",
            "u_adj",
            2,
            "report_1",
            "digest",
            List.of(
                new AdjudicationRecord.Item(
                    "item_1",
                    new AdjudicationRecord.Target(
                        "ELEMENT", "LABEL_DIFF", "e_1", null, null, List.of(), List.of("u_ann1")),
                    "ADOPT_ANNOTATOR",
                    "sub_1",
                    "u_ann1",
                    List.of("指南 §4.2"),
                    "采纳",
                    "u_adj",
                    "2026-12-23T00:00:00Z")),
            List.of(
                new AdjudicationRecord.Issue(
                    "issue_1",
                    "标签疑难",
                    "描述",
                    new AdjudicationRecord.Target(
                        "ELEMENT", "LABEL_DIFF", "e_1", null, null, List.of(), List.of("u_ann1")),
                    "OPEN",
                    null,
                    List.of("指南 §4.2"),
                    "u_adj",
                    "2026-12-23T00:00:00Z",
                    "2026-12-23T00:00:00Z",
                    null,
                    null)),
            "2026-12-23T00:00:00Z"));
    ExportJob job =
        new ExportJob(
            "exp_1",
            "w_1",
            "t_1",
            "u_creator",
            "FORMAL",
            "JSON",
            "FORMAL",
            "G-01",
            "p_1",
            "r_1",
            "final_1",
            "2026-12-23T00:00:00Z",
            false,
            "完成");
    job.files.add(
        new ExportJob.FilePart("part-1", "a.json", "application/json", new byte[] {1, 2, 3}, "hash"));
    store.putExportJob(job);
    store.nextId("seq");
    return store;
  }

  @Test
  void storeStateRoundTripsThroughPostgresJsonSnapshot() throws Exception {
    PlatformStore original = seededStore();
    PlatformStateCodec codec = codec();
    PlatformStatePersistence writer =
        new PlatformStatePersistence(original, codec, repository());
    writer.persist();
    writer.persist();

    PlatformStore restored = new PlatformStore();
    PlatformStatePersistence reader =
        new PlatformStatePersistence(restored, codec, repository());
    assertTrue(reader.active());
    assertEquals(original.snapshot(), restored.snapshot());
    assertEquals("正文内容", restored.propositionBinding("w_1").text);
    assertEquals(1, restored.propositionBinding("w_1").personalDrafts.size());
    assertEquals(1, restored.propositionBinding("w_1").submissions.size());
    assertTrue(restored.draft("d_1").formalContext);
    assertEquals(2, restored.draft("d_1").revision);
    assertEquals("u_rel_adj", restored.finalSnapshot("final_1").finalizedBy);
    assertEquals(1, restored.exportJob("exp_1").files.size());
    assertEquals(1, restored.auditEvents().size());
    assertEquals("report_1", restored.compareReport("report_1").reportId);

    try (Connection connection = connect();
        Statement st = connection.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT revision FROM platform_store_state WHERE side = 'FORMAL'")) {
      assertTrue(rs.next());
      assertEquals(2L, rs.getLong(1));
    }
  }

  @Test
  void taskDiscussionSurvivesPostgresRestartAndKeepsTaskRevision() throws Exception {
    var codec = codec();
    var original = seededStore();
    var fixture = codec.encodeNode(original.exportState());
    var task = (com.fasterxml.jackson.databind.node.ObjectNode) fixture.at("/tasks/t_1");
    task.putArray("discussions").addObject()
        .put("id", "topic_1").put("kind", "PROPOSITION").put("workId", "w_1")
        .put("title", "核对引文").put("roundRef", "c1/0")
        .putObject("quote").put("start16", 0).put("end16", 2).put("text", "正文").put("dRev", "D-01");
    var topic = (com.fasterxml.jackson.databind.node.ObjectNode) task.at("/discussions/0");
    topic.putObject("first").put("id", "msg_1").put("author", "u_adj").put("role", "命题裁定者")
        .put("text", "请核对这段原文。").put("at", "2026-12-01T00:00:00Z");
    topic.putArray("replies");
    original.restoreState(codec.decodeNode(fixture));
    new PlatformStatePersistence(original, codec, repository()).persist();
    var restarted = new PlatformStore();
    new PlatformStatePersistence(restarted, codec, repository());
    assertEquals(original.task("t_1").revision, restarted.task("t_1").revision);
    var recovered = codec.encodeNode(restarted.exportState()).at("/tasks/t_1/discussions/0");
    assertEquals("正文", recovered.at("/quote/text").asText());
    assertEquals("请核对这段原文。", recovered.at("/first/text").asText());
  }

  @Test
  void persistenceFilterPersistsSuccessfulMutationsOnly() throws Exception {
    PlatformStore store = new PlatformStore();
    PlatformStateCodec codec = codec();
    PlatformStatePersistence persistence =
        new PlatformStatePersistence(store, codec, repository());
    PlatformStatePersistenceFilter filter = new PlatformStatePersistenceFilter(persistence);

    MockHttpServletRequest post = new MockHttpServletRequest("POST", "/api/v1/annotation/tasks");
    MockHttpServletResponse ok = new MockHttpServletResponse();
    FilterChain mutate =
        (request, response) -> {
          store.putActor(new Actor("u_new", Set.of("PROPOSITION_ANNOTATOR"), null));
          ((MockHttpServletResponse) response).setStatus(200);
        };
    filter.doFilter(post, ok, mutate);
    assertTrue(repository().load().contains("u_new"));

    MockHttpServletRequest failingPut =
        new MockHttpServletRequest("PUT", "/api/v1/annotation/works/w_1/drafts/d_1");
    MockHttpServletResponse denied = new MockHttpServletResponse();
    FilterChain rejectWithMutation =
        (request, response) -> {
          store.putActor(new Actor("u_rejected", Set.of("PROPOSITION_ANNOTATOR"), null));
          ((MockHttpServletResponse) response).setStatus(409);
        };
    filter.doFilter(failingPut, denied, rejectWithMutation);
    String persisted = repository().load();
    assertTrue(persisted.contains("u_new"));
    assertTrue(!persisted.contains("u_rejected"));

    MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/v1/annotation/works/w_1");
    MockHttpServletResponse read = new MockHttpServletResponse();
    FilterChain readOnly =
        (request, response) -> {
          store.putActor(new Actor("u_get", Set.of("PROPOSITION_ANNOTATOR"), null));
          ((MockHttpServletResponse) response).setStatus(200);
        };
    filter.doFilter(get, read, readOnly);
    assertTrue(!repository().load().contains("u_get"));
  }
}
