package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InMemoryTeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ComparisonParameters;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateReleaseRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateStandardSetRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ElementInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.QuestionInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.RelationInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SaveAnswerRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntryInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SubmitAttemptRequest;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.TeachingComparison;
import cn.edu.nju.legalargument.proposition.TeachingFeedback;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.ReportHistory;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.ReportStatus;
import cn.edu.nju.legalargument.platform.PlatformApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/** 教学比对报告/作业状态/差异讲解在真实 PostgreSQL 上跨服务实例恢复与幂等复用回归。 */
class TeachingComparisonPersistenceTest {

  private static final String REASONING =
      "本案争议焦点为被告是否应支付报酬。原告提交欠条，被告尚欠劳务报酬一万元。";
  private static final Instant NOW = Instant.parse("2026-12-25T00:00:00Z");
  private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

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
  void recreateTeachingDatabase() throws Exception {
    try (Connection admin = postgres.getPostgresDatabase().getConnection();
        Statement st = admin.createStatement()) {
      st.execute("DROP DATABASE IF EXISTS la_teaching WITH (FORCE)");
      st.execute("CREATE DATABASE la_teaching");
    }
    try (Connection teaching = connect()) {
      MigrationRunner.migrate("TEACHING", teaching);
    }
  }

  private static Connection connect() throws SQLException {
    return postgres.getDatabase("postgres", "la_teaching").getConnection();
  }

  private static TeachingComparisonRepository repository() {
    return new TeachingComparisonRepository(TeachingComparisonPersistenceTest::connect);
  }

  private static String queryString(String sql) throws SQLException {
    try (Connection c = connect();
        Statement st = c.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      assertTrue(rs.next(), "查询应有结果：" + sql);
      return rs.getString(1);
    }
  }

  @Test
  void reportsJobsAndFeedbackSurviveServiceRecreationOnSameTeachingDatabase() throws Exception {
    InMemoryTeachingPracticeFacade practice = new InMemoryTeachingPracticeFacade();
    StandardSetRecord set = createStandard(practice, "set_p", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease(practice, "rel_p", "set_p", defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = submit(practice, "rel_p", "s1", List.of("IS", "SF", "SF"),
        standardRelation("S"));

    PlatformTeachingComparisonService first =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    TeachingComparison.Report currentReport =
        first.generateReport(attempt, release, set, entry, defaults);
    ComparisonParameters changed = new ComparisonParameters(new BigDecimal("0.70"),
        new BigDecimal("0.30"), 0.50, 2, List.of("element", "relation"));
    TeachingComparison.Report historicalReport =
        first.generateReport(attempt, release, set, entry, changed);
    assertNotEquals(currentReport.overview().reportId(), historicalReport.overview().reportId());
    assertEquals(currentReport.overview().reportId(),
        first.generateReport(attempt, release, set, entry, defaults).overview().reportId());
    assertEquals("2", queryString("SELECT count(*) FROM comparison"));
    assertEquals("2", queryString("SELECT count(*) FROM comparison_job"));

    TeachingComparison.ElementRow diffRow =
        currentReport.elements().stream()
            .filter(row -> !row.differences().isEmpty())
            .findFirst()
            .orElseThrow();
    TeachingFeedback.Annotation annotation =
        new TeachingFeedback.Annotation(
            new TextInterval(0, 2),
            new TeachingFeedback.GuideCitation("§1.1", new TextInterval(0, 2)),
            "kp_1",
            "复习要点",
            false);
    first.publishFeedback(
        attempt,
        release,
        set,
        entry,
        new TeachingFeedback.GuideCopy("gRev-v1.2", REASONING),
        List.of(new TeachingFeedback.Note(diffRow, null, annotation)));

    PlatformTeachingComparisonService second =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    ReportHistory restored = second.history(attempt, release, set, entry);
    assertEquals(PlatformTeachingComparisonService.paramsDigest(defaults),
        restored.currentParamsDigest());
    assertEquals(ReportStatus.SUCCEEDED, restored.currentStatus());
    assertEquals(2, restored.reports().size());
    assertTrue(restored.reports().stream().anyMatch(row ->
        row.current() && currentReport.overview().reportId().equals(row.report().overview().reportId())));
    assertTrue(restored.reports().stream().anyMatch(row ->
        !row.current()
            && historicalReport.overview().reportId().equals(row.report().overview().reportId())));

    // 重启后同参数同输入仍幂等复用，不追加报告行
    assertEquals(currentReport.overview().reportId(),
        second.generateReport(attempt, release, set, entry, defaults).overview().reportId());
    assertEquals("2", queryString("SELECT count(*) FROM comparison"));
    assertEquals("2", queryString("SELECT count(*) FROM comparison_job"));

    List<TeachingFeedback.Explanation> restoredFeedback =
        second.publishedFeedback(attempt, release, set, entry).orElseThrow();
    assertEquals(1, restoredFeedback.size());
    assertEquals("本案", restoredFeedback.getFirst().criterionText());
    assertEquals("§1.1", restoredFeedback.getFirst().guideLocator());
  }

  @Test
  void failedReportStateSurvivesServiceRecreation() throws Exception {
    InMemoryTeachingPracticeFacade practice = new InMemoryTeachingPracticeFacade();
    StandardSetRecord set = createStandard(practice, "set_pf", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease(practice, "rel_pf", "set_pf", defaults);
    StandardEntry entry = set.standards().getFirst();
    List<RelationInput> invalid =
        List.of(
            new RelationInput("r_1", "S", 1, null, List.of(
                new PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))),
            new RelationInput("r_2", "S", 2, null, List.of(
                new PracticeOperand("SOURCE", "PROPOSITION", "p_1", 1),
                new PracticeOperand("TARGET", "PROPOSITION", "p_2", 2))),
            new RelationInput("r_3", "J", 3, null, List.of(
                new PracticeOperand("MEMBER", "RELATION", "r_1", 1),
                new PracticeOperand("MEMBER", "RELATION", "r_2", 2))));
    AttemptRecord attempt = submit(practice, "rel_pf", "s1", List.of("SF", "SF", "SM"), invalid);

    PlatformTeachingComparisonService first =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    assertThrows(PropositionViolation.class,
        () -> first.generateReport(attempt, release, set, entry, defaults));
    assertEquals("1", queryString("SELECT count(*) FROM comparison_job WHERE status = 'FAILED'"));
    assertEquals("0", queryString("SELECT count(*) FROM comparison"));

    PlatformTeachingComparisonService second =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    ReportHistory restored = second.history(attempt, release, set, entry);
    assertEquals(ReportStatus.FAILED, restored.currentStatus());
    assertTrue(restored.reports().isEmpty());
  }

  @Test
  void successPersistsReportAndJobAtomicallyAndInterruptedRunningJobCanRetry() throws Exception {
    InMemoryTeachingPracticeFacade practice = new InMemoryTeachingPracticeFacade();
    StandardSetRecord set = createStandard(practice, "set_tx", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease(practice, "rel_tx", "set_tx", defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = submit(practice, "rel_tx", "s1", List.of("IS", "SF", "SM"),
        standardRelation("S"));

    exec(
        "CREATE OR REPLACE FUNCTION fail_success_job() RETURNS trigger AS $$ "
            + "BEGIN IF NEW.status = 'SUCCEEDED' THEN "
            + "RAISE EXCEPTION 'injected success failure'; END IF; RETURN NEW; END; "
            + "$$ LANGUAGE plpgsql; "
            + "CREATE TRIGGER fail_success_job_trg BEFORE INSERT OR UPDATE ON comparison_job "
            + "FOR EACH ROW EXECUTE FUNCTION fail_success_job();");

    PlatformTeachingComparisonService first =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    assertThrows(IllegalStateException.class,
        () -> first.generateReport(attempt, release, set, entry, defaults));
    assertEquals("0", queryString("SELECT count(*) FROM comparison"));
    assertEquals("1", queryString(
        "SELECT count(*) FROM comparison_job WHERE status = 'RUNNING'"));

    exec("DROP TRIGGER fail_success_job_trg ON comparison_job; "
        + "DROP FUNCTION fail_success_job();");

    PlatformTeachingComparisonService second =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    ReportHistory restored = second.history(attempt, release, set, entry);
    assertEquals(ReportStatus.FAILED, restored.currentStatus());
    assertTrue(restored.reports().isEmpty());
    assertEquals("1", queryString(
        "SELECT count(*) FROM comparison_job WHERE status = 'FAILED'"));

    TeachingComparison.Report retried =
        second.generateReport(attempt, release, set, entry, defaults);
    assertEquals("1", queryString("SELECT count(*) FROM comparison"));
    assertEquals("1", queryString(
        "SELECT count(*) FROM comparison_job WHERE status = 'SUCCEEDED'"));
    assertEquals(ReportStatus.SUCCEEDED,
        second.history(attempt, release, set, entry).currentStatus());
    assertEquals(retried.overview().reportId(),
        second.history(attempt, release, set, entry).reports().getFirst().report().overview().reportId());
  }

  @Test
  void restoreReconcilesCommittedReportWithInterruptedJobState() throws Exception {
    InMemoryTeachingPracticeFacade practice = new InMemoryTeachingPracticeFacade();
    StandardSetRecord set = createStandard(practice, "set_rec", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease(practice, "rel_rec", "set_rec", defaults);
    StandardEntry entry = set.standards().getFirst();
    AttemptRecord attempt = submit(practice, "rel_rec", "s1", List.of("IS", "SF", "SM"),
        standardRelation("S"));

    PlatformTeachingComparisonService first =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    TeachingComparison.Report report =
        first.generateReport(attempt, release, set, entry, defaults);
    exec("UPDATE comparison_job SET status = 'RUNNING', failure_reason = NULL");

    PlatformTeachingComparisonService second =
        new PlatformTeachingComparisonService(practice, CLOCK, repository());
    ReportHistory restored = second.history(attempt, release, set, entry);
    assertEquals(ReportStatus.SUCCEEDED, restored.currentStatus());
    assertEquals(1, restored.reports().size());
    assertEquals(report.overview().reportId(),
        restored.reports().getFirst().report().overview().reportId());
    assertEquals("SUCCEEDED", queryString("SELECT status FROM comparison_job"));
  }

  @Test
  void practiceStateRestoresExactRecordsIdsRevisionsAndSequence() throws Exception {
    InMemoryTeachingPracticeFacade original = new InMemoryTeachingPracticeFacade();
    StandardSetRecord set = createStandard(original, "set_state", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    PracticeReleaseRecord release = createRelease(original, "rel_state", "set_state", defaults);
    AttemptRecord attempt = submit(original, "rel_state", "s1", List.of("IS", "SF", "SM"),
        standardRelation("S"));
    var claim = original.claimAssignment("rel_state", "s2", NOW);
    assertTrue(claim.ok(), claim.message());

    TeachingPracticeStatePersistence writer =
        new TeachingPracticeStatePersistence(
            original, new TeachingPracticeStateRepository(TeachingComparisonPersistenceTest::connect));
    assertTrue(writer.active());
    writer.persist();

    InMemoryTeachingPracticeFacade restored = new InMemoryTeachingPracticeFacade();
    TeachingPracticeStatePersistence reader =
        new TeachingPracticeStatePersistence(
            restored, new TeachingPracticeStateRepository(TeachingComparisonPersistenceTest::connect));
    assertEquals(set, restored.findStandardSet("set_state").orElseThrow());
    assertEquals(release, restored.findRelease("rel_state").orElseThrow());
    assertEquals(attempt, restored.findAttempt(attempt.attemptId()).orElseThrow());
    assertEquals(claim.data(), restored.findAssignment(claim.data().assignmentId()).orElseThrow());
    assertEquals(original.exportState(), restored.exportState());
    var next = restored.claimAssignment("rel_state", "s3", NOW);
    assertTrue(next.ok(), next.message());
    assertEquals("asgn_5", next.data().assignmentId());
  }

  @Test
  void concurrentPracticeStateSavesDoNotOverwriteNewerState() throws Exception {
    InMemoryTeachingPracticeFacade original = new InMemoryTeachingPracticeFacade();
    createStandard(original, "set_conc", true);
    ComparisonParameters defaults = ComparisonParameters.defaults();
    createRelease(original, "rel_conc", "set_conc", defaults);
    AttemptRecord first = submit(original, "rel_conc", "s1", List.of("IS", "SF", "SM"),
        standardRelation("S"));

    CountDownLatch firstOpenEntered = new CountDownLatch(1);
    CountDownLatch releaseFirst = new CountDownLatch(1);
    CountDownLatch secondOpenEntered = new CountDownLatch(1);
    java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean();
    java.util.concurrent.atomic.AtomicInteger opens = new java.util.concurrent.atomic.AtomicInteger();
    TeachingPracticeStateRepository repository = new TeachingPracticeStateRepository(() -> {
      if (armed.get()) {
        int n = opens.incrementAndGet();
        if (n == 1) {
          firstOpenEntered.countDown();
          try {
            if (!releaseFirst.await(5, java.util.concurrent.TimeUnit.SECONDS)) {
              throw new SQLException("等待释放首次保存超时");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("首次保存被中断", e);
          }
        } else if (n == 2) {
          secondOpenEntered.countDown();
        }
      }
      return connect();
    });
    TeachingPracticeStatePersistence writer =
        new TeachingPracticeStatePersistence(original, repository);
    armed.set(true);

    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(2);
    AttemptRecord second;
    try {
      var firstSave = pool.submit(writer::persist);
      assertTrue(firstOpenEntered.await(5, java.util.concurrent.TimeUnit.SECONDS));
      // 首次快照只含 s1；随后 s2 提交并触发第二次保存，再放行首次写库。
      second = submit(original, "rel_conc", "s2", List.of("IS", "SF", "SM"),
          standardRelation("S"));
      var secondSave = pool.submit(writer::persist);
      secondOpenEntered.await(500, java.util.concurrent.TimeUnit.MILLISECONDS);
      releaseFirst.countDown();
      firstSave.get(5, java.util.concurrent.TimeUnit.SECONDS);
      secondSave.get(5, java.util.concurrent.TimeUnit.SECONDS);
    } finally {
      releaseFirst.countDown();
      pool.shutdownNow();
    }

    InMemoryTeachingPracticeFacade restored = new InMemoryTeachingPracticeFacade();
    new TeachingPracticeStatePersistence(
        restored, new TeachingPracticeStateRepository(TeachingComparisonPersistenceTest::connect));
    assertTrue(restored.findAttempt(first.attemptId()).isPresent());
    assertTrue(restored.findAttempt(second.attemptId()).isPresent());
    assertEquals(original.exportState(), restored.exportState());
  }

  @Test
  void fullNewApplicationInstanceRestoresAuthorizedReportFromSameTeachingDatabase()
      throws Exception {
    String dbUrl = postgres.getJdbcUrl("postgres", "la_teaching");
    HttpClient client = HttpClient.newHttpClient();
    ObjectMapper json = JsonMapper.builder().findAndAddModules().build();
    String attemptId;
    String reportId;

    try (ConfigurableApplicationContext first = startTeachingInstance(dbUrl)) {
      String base = baseUrl(first);
      PlatformStore store = first.getBean(PlatformStore.class);
      store.putActor(new Actor("u_teacher_a", new LinkedHashSet<>(List.of("TEACHER")), null));
      store.putActor(
          new Actor("u_student_a1", new LinkedHashSet<>(List.of("STUDENT")), "CLASS_A"));
      store.putClassGroup(new ClassGroup("CLASS_A", "法学一班", "u_teacher_a"));
      store.putClassMember(new ClassMember("CLASS_A", "u_student_a1", true));

      HttpResponse<String> std =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/standard-sets",
              Map.of("X-Actor-Id", "u_teacher_a", "Idempotency-Key", "k-restart-std"),
              json.writeValueAsString(standardBody("set_restart", true)));
      assertEquals(200, std.statusCode(), std.body());

      HttpResponse<String> rel =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/releases",
              Map.of("X-Actor-Id", "u_teacher_a", "Idempotency-Key", "k-restart-rel"),
              json.writeValueAsString(releaseBody("rel_restart", "set_restart")));
      assertEquals(200, rel.statusCode(), rel.body());

      HttpResponse<String> claim =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/releases/rel_restart/assignments/claim",
              Map.of("X-Actor-Id", "u_student_a1", "Idempotency-Key", "k-restart-claim"),
              null);
      assertEquals(200, claim.statusCode(), claim.body());
      String assignmentId = json.readTree(claim.body()).path("assignmentId").asText();

      HttpResponse<String> open =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/assignments/" + assignmentId + "/attempts",
              Map.of("X-Actor-Id", "u_student_a1", "Idempotency-Key", "k-restart-open"),
              null);
      assertEquals(200, open.statusCode(), open.body());
      JsonNode opened = json.readTree(open.body());
      attemptId = opened.path("attemptId").asText();
      String draftEtag = opened.path("etag").asText();

      HttpResponse<String> saved =
          http(
              client,
              "PUT",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1",
              Map.of(
                  "X-Actor-Id", "u_student_a1",
                  "If-Match", draftEtag,
                  "Idempotency-Key", "k-restart-save"),
              json.writeValueAsString(answerBody("SM")));
      assertEquals(200, saved.statusCode(), saved.body());
      String savedEtag = json.readTree(saved.body()).path("etag").asText();

      HttpResponse<String> submitted =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/attempts/" + attemptId + "/submit",
              Map.of(
                  "X-Actor-Id", "u_student_a1",
                  "If-Match", savedEtag,
                  "Idempotency-Key", "k-restart-submit"),
              null);
      assertEquals(200, submitted.statusCode(), submitted.body());

      HttpResponse<String> reports =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_a1"),
              null);
      assertEquals(200, reports.statusCode(), reports.body());
      JsonNode beforeRestart = json.readTree(reports.body());
      assertEquals("SUCCEEDED", beforeRestart.path("status").asText());
      assertEquals(1, beforeRestart.path("total").asInt());
      reportId =
          beforeRestart.path("reports").get(0).path("overview").path("reportId").asText();
      assertTrue(!reportId.isBlank());
    }

    try (ConfigurableApplicationContext second = startTeachingInstance(dbUrl)) {
      String base = baseUrl(second);
      HttpResponse<String> reports =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_a1"),
              null);
      assertEquals(200, reports.statusCode(), reports.body());
      JsonNode afterRestart = json.readTree(reports.body());
      assertEquals("SUCCEEDED", afterRestart.path("status").asText());
      assertEquals(1, afterRestart.path("total").asInt());
      assertEquals(
          reportId,
          afterRestart.path("reports").get(0).path("overview").path("reportId").asText());

      HttpResponse<String> attempt =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId,
              Map.of("X-Actor-Id", "u_student_a1"),
              null);
      assertEquals(200, attempt.statusCode(), attempt.body());
      assertEquals(attemptId, json.readTree(attempt.body()).path("attemptId").asText());
    }
  }

  private static ConfigurableApplicationContext startTeachingInstance(String dbUrl) {
    return new SpringApplicationBuilder(PlatformApplication.class)
        .web(WebApplicationType.SERVLET)
        .run(
            "--server.port=0",
            "--la.deployment.side=TEACHING",
            "--TEACHING_DB_URL=" + dbUrl,
            "--TEACHING_DB_USER=postgres",
            "--TEACHING_DB_PASSWORD=postgres");
  }

  private static String baseUrl(ConfigurableApplicationContext context) {
    int port = ((ServletWebServerApplicationContext) context).getWebServer().getPort();
    return "http://127.0.0.1:" + port;
  }

  private static HttpResponse<String> http(
      HttpClient client,
      String method,
      String url,
      Map<String, String> headers,
      String body)
      throws Exception {
    HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url));
    headers.forEach(request::header);
    if (body == null) {
      request.method(method, HttpRequest.BodyPublishers.noBody());
    } else {
      request.header("Content-Type", "application/json");
      request.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    }
    return client.send(request.build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
  }

  private static Map<String, Object> standardBody(String setId, boolean publishImmediately) {
    return Map.of(
        "standardSetId", setId,
        "classId", "CLASS_A",
        "title", "劳务合同标准标注",
        "gRev", "gRev-v1.2",
        "publishImmediately", publishImmediately,
        "standards",
            List.of(
                Map.of(
                    "sRev", "sRev_01",
                    "questionId", "q_1",
                    "reasoningText", REASONING,
                    "elements",
                        List.of(
                            Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
                            Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
                            Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", "SM")),
                    "relations",
                        List.of(
                            Map.of(
                                "relationId", "r_1",
                                "kind", "S",
                                "seq", 1,
                                "operands",
                                    List.of(
                                        Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                                        Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2)))))));
  }

  private static Map<String, Object> releaseBody(String releaseId, String standardSetId) {
    return Map.of(
        "releaseId", releaseId,
        "classId", "CLASS_A",
        "title", "第一周劳务合同论证练习",
        "gRev", "gRev-v1.2",
        "standardSetId", standardSetId,
        "maxAttempts", 1,
        "questions",
            List.of(
                Map.of(
                    "questionId", "q_1",
                    "title", "案例一：劳务报酬",
                    "docId", "doc_demo_01",
                    "dRev", "dRev-demo-01",
                    "prompt", "请标注争议焦点、事实、规范及支持关系",
                    "reasoningRange", Map.of("start16", 100, "end16", 100 + REASONING.length()),
                    "reasoningText", REASONING)));
  }

  private static Map<String, Object> answerBody(String thirdType) {
    return Map.of(
        "elements",
            List.of(
                Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 17, "typeCode", "IS"),
                Map.of("elementId", "p_2", "displayNo", 2, "start16", 17, "end16", 24, "typeCode", "SF"),
                Map.of("elementId", "p_3", "displayNo", 3, "start16", 24, "end16", 36, "typeCode", thirdType)),
        "relations",
            List.of(
                Map.of(
                    "relationId", "r_1",
                    "kind", "S",
                    "seq", 1,
                    "operands",
                        List.of(
                            Map.of("role", "SOURCE", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                            Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2)))));
  }

  private static void exec(String sql) throws SQLException {
    try (Connection connection = connect();
        Statement st = connection.createStatement()) {
      st.execute(sql);
    }
  }

  private static StandardSetRecord createStandard(InMemoryTeachingPracticeFacade practice,
      String setId, boolean published) {
    var result = practice.createStandardSet(new CreateStandardSetRequest(
        setId, "CLASS_A", "标准集", "gRev-v1.2", published, "u_teacher", NOW,
        List.of(new StandardEntryInput("sRev_01", "q_1", REASONING,
            List.of(
                new ElementInput("p_1", 1, 0, 17, "IS", null, null),
                new ElementInput("p_2", 2, 17, 24, "SF", null, null),
                new ElementInput("p_3", 3, 24, 36, "SM", null, null)),
            standardRelation("S")))));
    assertTrue(result.ok(), result.message());
    return result.data();
  }

  private static PracticeReleaseRecord createRelease(InMemoryTeachingPracticeFacade practice,
      String releaseId, String setId, ComparisonParameters parameters) {
    var result = practice.createRelease(new CreateReleaseRequest(
        releaseId, "CLASS_A", "练习", null, "gRev-v1.2", setId, "v1", "SINGLE", 1,
        "ELEMENTS_AND_RELATIONS", null, List.of("s1", "s2", "s3"),
        List.of(new QuestionInput("q_1", "题目一", "doc_1", "dRev_1", "gRev-v1.2", "提示",
            new TextInterval(100, 100 + REASONING.length()), REASONING)),
        "u_teacher", NOW, parameters));
    assertTrue(result.ok(), result.message());
    return result.data();
  }

  private static List<RelationInput> standardRelation(String kind) {
    return List.of(new RelationInput("r_1", kind, 1, null, List.of(
        new PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
        new PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))));
  }

  private static List<ElementInput> elements(List<String> types) {
    int[][] ranges = {{0, 17}, {17, 24}, {24, 36}};
    List<ElementInput> out = new ArrayList<>();
    for (int i = 0; i < types.size(); i++) {
      out.add(new ElementInput("p_" + (i + 1), i + 1, ranges[i][0], ranges[i][1],
          types.get(i), null, null));
    }
    return out;
  }

  private static AttemptRecord submit(InMemoryTeachingPracticeFacade practice, String releaseId,
      String studentId, List<String> answerTypes, List<RelationInput> relations) {
    var claim = practice.claimAssignment(releaseId, studentId, NOW);
    assertTrue(claim.ok(), claim.message());
    var open = practice.openOrGetDraftAttempt(claim.data().assignmentId(), studentId, NOW);
    assertTrue(open.ok(), open.message());
    AttemptRecord draft = open.data();
    var saved = practice.saveAnswer(new SaveAnswerRequest(draft.attemptId(), "q_1", studentId,
        draft.etag(), elements(answerTypes), relations, NOW.plusSeconds(1)));
    assertTrue(saved.ok(), saved.message());
    var submitted = practice.submitAttempt(new SubmitAttemptRequest(draft.attemptId(), studentId,
        saved.data().etag(), NOW.plusSeconds(2)));
    assertTrue(submitted.ok(), submitted.message());
    return submitted.data();
  }
}
