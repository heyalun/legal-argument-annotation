package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InMemoryTeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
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
import java.util.LinkedHashMap;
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

  @Test
  void fullF9ToF13HttpFlowSurvivesRestartAndRevocation() throws Exception {
    String dbUrl = postgres.getJdbcUrl("postgres", "la_teaching");
    HttpClient client = HttpClient.newHttpClient();
    ObjectMapper json = JsonMapper.builder().findAndAddModules().build();
    String attemptId;
    String reportId;
    String grantId;

    try (ConfigurableApplicationContext first = startTeachingInstance(dbUrl)) {
      String base = baseUrl(first);
      PlatformStore store = first.getBean(PlatformStore.class);
      store.putActor(new Actor("u_teacher_e2e", new LinkedHashSet<>(List.of("TEACHER")), null));
      store.putActor(
          new Actor("u_student_e2e1", new LinkedHashSet<>(List.of("STUDENT")), "CLASS_A"));
      store.putActor(
          new Actor("u_student_e2e2", new LinkedHashSet<>(List.of("STUDENT")), "CLASS_A"));
      store.putClassGroup(new ClassGroup("CLASS_A", "法学一班", "u_teacher_e2e"));
      store.putClassMember(new ClassMember("CLASS_A", "u_student_e2e1", true));
      store.putClassMember(new ClassMember("CLASS_A", "u_student_e2e2", true));

      HttpResponse<String> std =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/standard-sets",
              Map.of("X-Actor-Id", "u_teacher_e2e", "Idempotency-Key", "k-e2e-std"),
              json.writeValueAsString(f9StandardBody("set_e2e_full", false)));
      assertEquals(200, std.statusCode(), std.body());
      JsonNode stdJson = json.readTree(std.body());
      String stdEtag = stdJson.path("etag").asText();
      assertNotEquals("", stdEtag);

      Map<String, Object> publishBody =
          f9PublishBody("ex_e2e_01", "set_e2e_full", "sRev_e2e_01", "劳务合同学习示例");
      HttpResponse<String> published =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/learning-admin/examples",
              Map.of("X-Actor-Id", "u_teacher_e2e", "Idempotency-Key", "k-e2e-pub"),
              json.writeValueAsString(publishBody));
      assertEquals(200, published.statusCode(), published.body());
      assertEquals("no-store", published.headers().firstValue("Cache-Control").orElse(""));
      JsonNode publishedJson = json.readTree(published.body());
      assertEquals("R-01", publishedJson.path("rRev").asText());
      String svg = publishedJson.path("svg").asText();
      assertTrue(svg.contains("J(p1, p2)"), svg);
      assertTrue(svg.contains("M(J(p1, p2), p3)"), svg);
      assertTrue(svg.contains("S(M(J(p1, p2), p3), p4)"), svg);
      assertTrue(!svg.contains("rc_e2e"), svg);

      Map<String, Object> grantBody = new LinkedHashMap<>();
      grantBody.put("subject", "u_student_e2e1");
      grantBody.put("version", f9VersionMap("ex_e2e_01", "set_e2e_full", "sRev_e2e_01"));
      grantBody.put("classId", "CLASS_A");
      grantBody.put("reason", "课堂学习");
      HttpResponse<String> grant =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/learning-admin/grants",
              Map.of("X-Actor-Id", "u_teacher_e2e", "Idempotency-Key", "k-e2e-grant"),
              json.writeValueAsString(grantBody));
      assertEquals(200, grant.statusCode(), grant.body());
      JsonNode grantJson = json.readTree(grant.body());
      grantId = grantJson.path("grantId").asText();
      assertTrue(grantJson.path("active").asBoolean());

      HttpResponse<String> teacherExamples =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_teacher_e2e"),
              null);
      assertEquals(200, teacherExamples.statusCode(), teacherExamples.body());
      assertEquals(0, json.readTree(teacherExamples.body()).size());

      HttpResponse<String> entries =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/entries?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, entries.statusCode(), entries.body());
      assertEquals("no-store", entries.headers().firstValue("Cache-Control").orElse(""));
      assertTrue(json.readTree(entries.body()).path("entries").toString().contains("示例文书"));

      HttpResponse<String> examples =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, examples.statusCode(), examples.body());
      JsonNode exampleList = json.readTree(examples.body());
      assertEquals(1, exampleList.size());
      assertEquals("ex_e2e_01", exampleList.get(0).path("version").path("exampleId").asText());
      assertEquals(4, exampleList.get(0).path("count").asInt());

      HttpResponse<String> detail =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples/ex_e2e_01?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, detail.statusCode(), detail.body());
      JsonNode detailJson = json.readTree(detail.body());
      assertEquals(F9_REASONING, detailJson.path("reasoningText").asText());
      assertEquals("REASONING_LOCAL", detailJson.path("coordinateBasis").asText());
      assertEquals(4, detailJson.path("items").size());
      assertTrue(detailJson.path("svg").asText().contains("J(p1, p2)"));

      HttpResponse<String> search =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/search?gRev=gRev-v1.2&q=合同",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, search.statusCode(), search.body());
      JsonNode hits = json.readTree(search.body());
      assertEquals(1, hits.size());
      assertEquals(4, hits.get(0).path("count").asInt());

      HttpResponse<String> occ =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples/ex_e2e_01/occurrences?gRev=gRev-v1.2&typeCode=SF",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, occ.statusCode(), occ.body());
      JsonNode occItems = json.readTree(occ.body()).path("items");
      assertEquals(2, occItems.size());
      assertEquals("p_1", occItems.get(0).path("id").asText());
      assertEquals("p_2", occItems.get(1).path("id").asText());

      assertEquals(
          0,
          json.readTree(
                  http(
                          client,
                          "GET",
                          base + "/api/v1/teaching/learning/progress?gRev=gRev-v1.2",
                          Map.of("X-Actor-Id", "u_student_e2e1"),
                          null)
                      .body())
              .size());
      Map<String, Object> progressBody = new LinkedHashMap<>();
      progressBody.put("gRev", "gRev-v1.2");
      progressBody.put("entryKey", "示例文书");
      progressBody.put("version", f9VersionMap("ex_e2e_01", "set_e2e_full", "sRev_e2e_01"));
      progressBody.put("itemId", "p_1");
      HttpResponse<String> savedProgress =
          http(
              client,
              "PUT",
              base + "/api/v1/teaching/learning/progress",
              Map.of("X-Actor-Id", "u_student_e2e1", "Idempotency-Key", "k-e2e-progress"),
              json.writeValueAsString(progressBody));
      assertEquals(204, savedProgress.statusCode());
      assertEquals("no-store", savedProgress.headers().firstValue("Cache-Control").orElse(""));
      HttpResponse<String> progress =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/progress?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, progress.statusCode(), progress.body());
      assertEquals("p_1", json.readTree(progress.body()).get(0).path("itemId").asText());

      HttpResponse<String> rel =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/releases",
              Map.of("X-Actor-Id", "u_teacher_e2e", "Idempotency-Key", "k-e2e-rel"),
              json.writeValueAsString(f9ReleaseBody("rel_e2e_full", "set_e2e_full")));
      assertEquals(200, rel.statusCode(), rel.body());

      HttpResponse<String> legacyRelease =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/releases/rel_e2e_full",
              Map.of("X-Actor-Id", "u_teacher_e2e"),
              null);
      assertEquals(200, legacyRelease.statusCode(), legacyRelease.body());
      JsonNode releaseJson = json.readTree(legacyRelease.body());
      assertEquals("set_e2e_full", releaseJson.path("standardSetId").asText());
      assertEquals("sRev_e2e_01", releaseJson.path("sRevs").get(0).asText());
      assertTrue(!releaseJson.path("standardPublic").asBoolean());
      assertEquals(2, releaseJson.path("assignedCount").asInt());
      assertEquals("REASONING_LOCAL", releaseJson.path("coordinateBasis").asText());

      HttpResponse<String> assignments =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/releases/rel_e2e_full/assignments",
              Map.of("X-Actor-Id", "u_teacher_e2e"),
              null);
      assertEquals(200, assignments.statusCode(), assignments.body());
      assertEquals(2, json.readTree(assignments.body()).path("assignedCount").asInt());

      HttpResponse<String> claim =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/releases/rel_e2e_full/assignments/claim",
              Map.of("X-Actor-Id", "u_student_e2e1", "Idempotency-Key", "k-e2e-claim"),
              null);
      assertEquals(200, claim.statusCode(), claim.body());
      String assignmentId = json.readTree(claim.body()).path("assignmentId").asText();

      HttpResponse<String> claimAgain =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/releases/rel_e2e_full/assignments/claim",
              Map.of("X-Actor-Id", "u_student_e2e1", "Idempotency-Key", "k-e2e-claim"),
              null);
      assertEquals(200, claimAgain.statusCode(), claimAgain.body());
      assertEquals(assignmentId, json.readTree(claimAgain.body()).path("assignmentId").asText());

      HttpResponse<String> open =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/assignments/" + assignmentId + "/attempts",
              Map.of("X-Actor-Id", "u_student_e2e1", "Idempotency-Key", "k-e2e-open"),
              null);
      assertEquals(200, open.statusCode(), open.body());
      JsonNode opened = json.readTree(open.body());
      attemptId = opened.path("attemptId").asText();
      String draftEtag = opened.path("etag").asText();

      HttpResponse<String> answer =
          http(
              client,
              "PUT",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1",
              Map.of(
                  "X-Actor-Id", "u_student_e2e1",
                  "If-Match", draftEtag,
                  "Idempotency-Key", "k-e2e-answer"),
              json.writeValueAsString(f9AnswerBody()));
      assertEquals(200, answer.statusCode(), answer.body());
      String answerEtag = json.readTree(answer.body()).path("etag").asText();

      HttpResponse<String> submitted =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/attempts/" + attemptId + "/submit",
              Map.of(
                  "X-Actor-Id", "u_student_e2e1",
                  "If-Match", answerEtag,
                  "Idempotency-Key", "k-e2e-submit"),
              null);
      assertEquals(200, submitted.statusCode(), submitted.body());
      assertTrue(json.readTree(submitted.body()).path("locked").asBoolean());

      HttpResponse<String> lockedRewrite =
          http(
              client,
              "PUT",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1",
              Map.of(
                  "X-Actor-Id", "u_student_e2e1",
                  "If-Match", json.readTree(submitted.body()).path("etag").asText(),
                  "Idempotency-Key", "k-e2e-answer-locked"),
              json.writeValueAsString(f9AnswerBody()));
      assertEquals(409, lockedRewrite.statusCode(), lockedRewrite.body());
      assertEquals(
          "STAGE_CLOSED",
          json.readTree(lockedRewrite.body()).path("error").path("code").asText());

      HttpResponse<String> gateUnpublished =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(403, gateUnpublished.statusCode(), gateUnpublished.body());
      assertEquals(
          "SCOPE_DENIED",
          json.readTree(gateUnpublished.body()).path("error").path("code").asText());

      HttpResponse<String> publishStandard =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/standard-sets/set_e2e_full/publish",
              Map.of(
                  "X-Actor-Id", "u_teacher_e2e",
                  "If-Match", stdEtag,
                  "Idempotency-Key", "k-e2e-std-publish"),
              null);
      assertEquals(200, publishStandard.statusCode(), publishStandard.body());
      assertTrue(json.readTree(publishStandard.body()).path("published").asBoolean());

      HttpResponse<String> reports =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, reports.statusCode(), reports.body());
      JsonNode reportJson = json.readTree(reports.body());
      assertEquals("SUCCEEDED", reportJson.path("status").asText());
      assertEquals(1, reportJson.path("total").asInt());
      JsonNode firstReport = reportJson.path("reports").get(0);
      assertTrue(firstReport.path("current").asBoolean());
      reportId = firstReport.path("overview").path("reportId").asText();
      assertTrue(reportId.startsWith("trpt_"));
      assertTrue(firstReport.path("paramsDigest").asText().matches("[0-9a-f]{64}"));

      HttpResponse<String> noFeedback =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/feedback",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(403, noFeedback.statusCode(), noFeedback.body());
      assertEquals(
          "SCOPE_DENIED",
          json.readTree(noFeedback.body()).path("error").path("code").asText());
      assertTrue(!noFeedback.body().contains(reportId));

      TeachingPracticeFacade practice = first.getBean(TeachingPracticeFacade.class);
      PlatformTeachingComparisonService comparisons =
          first.getBean(PlatformTeachingComparisonService.class);
      PracticeReleaseRecord release = practice.findRelease("rel_e2e_full").orElseThrow();
      StandardSetRecord set = practice.findStandardSet("set_e2e_full").orElseThrow();
      StandardEntry entry = set.standards().getFirst();
      AttemptRecord attempt = practice.findAttempt(attemptId).orElseThrow();
      TeachingComparison.Report stored =
          comparisons.history(attempt, release, set, entry).reports().getFirst().report();
      TeachingComparison.ElementRow diffRow =
          stored.elements().stream()
              .filter(row -> !row.differences().isEmpty())
              .findFirst()
              .orElseThrow();
      comparisons.publishFeedback(
          attempt,
          release,
          set,
          entry,
          new TeachingFeedback.GuideCopy("gRev-v1.2", F9_REASONING),
          List.of(
              new TeachingFeedback.Note(
                  diffRow,
                  null,
                  new TeachingFeedback.Annotation(
                      new TextInterval(0, 2),
                      new TeachingFeedback.GuideCitation("§1.1", new TextInterval(0, 2)),
                      "kp_1",
                      "复习要点",
                      false))));

      HttpResponse<String> feedback =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/feedback",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, feedback.statusCode(), feedback.body());
      JsonNode feedbackJson = json.readTree(feedback.body());
      assertEquals(1, feedbackJson.path("total").asInt());
      assertEquals(
          "kp_1",
          feedbackJson.path("explanations").get(0).path("knowledgePointId").asText());
      assertEquals(
          "§1.1",
          feedbackJson.path("explanations").get(0).path("guideLocator").asText());

      HttpResponse<String> summary =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/releases/rel_e2e_full/questions/q_1/learning-summary",
              Map.of("X-Actor-Id", "u_teacher_e2e"),
              null);
      assertEquals(200, summary.statusCode(), summary.body());
      JsonNode summaryJson = json.readTree(summary.body());
      assertEquals(2, summaryJson.path("assigned").asInt());
      assertEquals(1, summaryJson.path("submitted").asInt());
      assertEquals(1, summaryJson.path("reported").asInt());
      assertEquals(1, summaryJson.path("comparable").asInt());
      assertEquals(
          "TYPE_DIFF",
          summaryJson.path("elementDifferences").get(0).path("difference").asText());
    }

    try (ConfigurableApplicationContext second = startTeachingInstance(dbUrl)) {
      String base = baseUrl(second);
      HttpResponse<String> examples =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, examples.statusCode(), examples.body());
      assertEquals(1, json.readTree(examples.body()).size());

      HttpResponse<String> detail =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples/ex_e2e_01?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, detail.statusCode(), detail.body());
      assertEquals(4, json.readTree(detail.body()).path("items").size());
      assertEquals("no-store", detail.headers().firstValue("Cache-Control").orElse(""));

      HttpResponse<String> progress =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/progress?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, progress.statusCode(), progress.body());
      JsonNode restoredProgress = json.readTree(progress.body());
      assertEquals(1, restoredProgress.size());
      assertEquals("p_1", restoredProgress.get(0).path("itemId").asText());

      HttpResponse<String> reports =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, reports.statusCode(), reports.body());
      JsonNode restoredReports = json.readTree(reports.body());
      assertEquals(1, restoredReports.path("total").asInt());
      assertTrue(restoredReports.path("reports").get(0).path("current").asBoolean());
      assertEquals(
          reportId,
          restoredReports.path("reports").get(0).path("overview").path("reportId").asText());

      HttpResponse<String> feedback =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/feedback",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, feedback.statusCode(), feedback.body());
      assertEquals(1, json.readTree(feedback.body()).path("total").asInt());

      HttpResponse<String> summary =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/releases/rel_e2e_full/questions/q_1/learning-summary",
              Map.of("X-Actor-Id", "u_teacher_e2e"),
              null);
      assertEquals(200, summary.statusCode(), summary.body());
      JsonNode restoredSummary = json.readTree(summary.body());
      assertEquals(2, restoredSummary.path("assigned").asInt());
      assertEquals(1, restoredSummary.path("submitted").asInt());
      assertEquals(1, restoredSummary.path("reported").asInt());
      assertEquals(
          "TYPE_DIFF",
          restoredSummary.path("elementDifferences").get(0).path("difference").asText());

      HttpResponse<String> revoked =
          http(
              client,
              "POST",
              base + "/api/v1/teaching/learning-admin/grants/" + grantId + "/revoke",
              Map.of("X-Actor-Id", "u_teacher_e2e", "Idempotency-Key", "k-e2e-revoke"),
              json.writeValueAsString(Map.of("reason", "结课撤权")));
      assertEquals(200, revoked.statusCode(), revoked.body());
      JsonNode revokedJson = json.readTree(revoked.body());
      assertEquals(false, revokedJson.path("active").asBoolean());
      assertEquals(2, revokedJson.path("revision").asLong());

      HttpResponse<String> examplesAfter =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, examplesAfter.statusCode(), examplesAfter.body());
      assertEquals(0, json.readTree(examplesAfter.body()).size());

      HttpResponse<String> detailAfter =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/examples/ex_e2e_01?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(404, detailAfter.statusCode(), detailAfter.body());
      assertEquals(
          "NOT_VISIBLE",
          json.readTree(detailAfter.body()).path("error").path("code").asText());
      assertEquals("no-store", detailAfter.headers().firstValue("Cache-Control").orElse(""));

      HttpResponse<String> progressAfter =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/learning/progress?gRev=gRev-v1.2",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, progressAfter.statusCode(), progressAfter.body());
      assertEquals(0, json.readTree(progressAfter.body()).size());

      Map<String, Object> progressAfterBody = new LinkedHashMap<>();
      progressAfterBody.put("gRev", "gRev-v1.2");
      progressAfterBody.put("entryKey", "示例文书");
      progressAfterBody.put("version", f9VersionMap("ex_e2e_01", "set_e2e_full", "sRev_e2e_01"));
      progressAfterBody.put("itemId", "p_2");
      HttpResponse<String> progressWriteAfter =
          http(
              client,
              "PUT",
              base + "/api/v1/teaching/learning/progress",
              Map.of(
                  "X-Actor-Id", "u_student_e2e1",
                  "Idempotency-Key", "k-e2e-progress-revoked"),
              json.writeValueAsString(progressAfterBody));
      assertEquals(404, progressWriteAfter.statusCode(), progressWriteAfter.body());

      HttpResponse<String> reportsAfter =
          http(
              client,
              "GET",
              base + "/api/v1/teaching/attempts/" + attemptId + "/answers/q_1/comparison-reports",
              Map.of("X-Actor-Id", "u_student_e2e1"),
              null);
      assertEquals(200, reportsAfter.statusCode(), reportsAfter.body());
      assertEquals(
          reportId,
          json.readTree(reportsAfter.body())
              .path("reports")
              .get(0)
              .path("overview")
              .path("reportId")
              .asText());
    }
  }

  private static final String F9_REASONING = "合同成立。合同成立。应当付款。应当付款。";

  private static Map<String, Object> f9StandardBody(String setId, boolean publishImmediately) {
    return Map.of(
        "standardSetId", setId,
        "classId", "CLASS_A",
        "title", "劳务合同学习示例标准",
        "gRev", "gRev-v1.2",
        "publishImmediately", publishImmediately,
        "standards",
            List.of(
                Map.of(
                    "sRev", "sRev_e2e_01",
                    "questionId", "q_1",
                    "reasoningText", F9_REASONING,
                    "elements",
                        List.of(
                            Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 5, "typeCode", "SF"),
                            Map.of("elementId", "p_2", "displayNo", 2, "start16", 5, "end16", 10, "typeCode", "SF"),
                            Map.of("elementId", "p_3", "displayNo", 3, "start16", 10, "end16", 15, "typeCode", "GM-L"),
                            Map.of("elementId", "p_4", "displayNo", 4, "start16", 15, "end16", 20, "typeCode", "SM")),
                    "relations",
                        List.of(
                            Map.of(
                                "relationId", "rc_e2e_01",
                                "kind", "J",
                                "seq", 1,
                                "operands",
                                    List.of(
                                        Map.of("role", "MEMBER", "kind", "PROPOSITION", "id", "p_2", "ordinal", 1),
                                        Map.of("role", "MEMBER", "kind", "PROPOSITION", "id", "p_1", "ordinal", 2))),
                            Map.of(
                                "relationId", "rc_e2e_02",
                                "kind", "M",
                                "seq", 2,
                                "operands",
                                    List.of(
                                        Map.of("role", "SOURCE", "kind", "RELATION", "id", "rc_e2e_01", "ordinal", 1),
                                        Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))),
                            Map.of(
                                "relationId", "rc_e2e_03",
                                "kind", "S",
                                "seq", 3,
                                "operands",
                                    List.of(
                                        Map.of("role", "SOURCE", "kind", "RELATION", "id", "rc_e2e_02", "ordinal", 1),
                                        Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_4", "ordinal", 2)))))));
  }

  private static Map<String, Object> f9VersionMap(
      String exampleId, String standardSetId, String sRev) {
    Map<String, Object> version = new LinkedHashMap<>();
    version.put("exampleId", exampleId);
    version.put("standardSetId", standardSetId);
    version.put("sRev", sRev);
    version.put("docId", "doc_demo_01");
    version.put("dRev", "dRev-demo-01");
    version.put("gRev", "gRev-v1.2");
    version.put("cRev", "cRev-demo01-unified");
    version.put("pRev", "P-01");
    version.put("rRev", "R-01");
    return version;
  }

  private static Map<String, Object> f9PublishBody(
      String exampleId, String standardSetId, String sRev, String title) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("exampleId", exampleId);
    body.put("standardSetId", standardSetId);
    body.put("sRev", sRev);
    body.put("docId", "doc_demo_01");
    body.put("dRev", "dRev-demo-01");
    body.put("gRev", "gRev-v1.2");
    body.put("cRev", "cRev-demo01-unified");
    body.put("pRev", "P-01");
    body.put("reasoningText", F9_REASONING);
    body.put("reasoningRange", Map.of("start16", 100, "end16", 120));
    body.put("title", title);
    body.put("caseNo", "（2026）苏0106民初9001号");
    return body;
  }

  private static Map<String, Object> f9ReleaseBody(String releaseId, String setId) {
    return Map.of(
        "releaseId", releaseId,
        "classId", "CLASS_A",
        "title", "第一周劳务合同论证练习",
        "gRev", "gRev-v1.2",
        "standardSetId", setId,
        "maxAttempts", 1,
        "questions",
            List.of(
                Map.of(
                    "questionId", "q_1",
                    "title", "案例一：劳务报酬",
                    "docId", "doc_demo_01",
                    "dRev", "dRev-demo-01",
                    "prompt", "请标注争议焦点、事实、规范及支持关系",
                    "reasoningRange", Map.of("start16", 100, "end16", 120),
                    "reasoningText", F9_REASONING)));
  }

  private static Map<String, Object> f9AnswerBody() {
    return Map.of(
        "elements",
            List.of(
                Map.of("elementId", "p_1", "displayNo", 1, "start16", 0, "end16", 5, "typeCode", "SM"),
                Map.of("elementId", "p_2", "displayNo", 2, "start16", 5, "end16", 10, "typeCode", "SF"),
                Map.of("elementId", "p_3", "displayNo", 3, "start16", 10, "end16", 15, "typeCode", "GM-L"),
                Map.of("elementId", "p_4", "displayNo", 4, "start16", 15, "end16", 20, "typeCode", "SM")),
        "relations",
            List.of(
                Map.of(
                    "relationId", "r_1",
                    "kind", "J",
                    "seq", 1,
                    "operands",
                        List.of(
                            Map.of("role", "MEMBER", "kind", "PROPOSITION", "id", "p_1", "ordinal", 1),
                            Map.of("role", "MEMBER", "kind", "PROPOSITION", "id", "p_2", "ordinal", 2))),
                Map.of(
                    "relationId", "r_2",
                    "kind", "M",
                    "seq", 2,
                    "operands",
                        List.of(
                            Map.of("role", "SOURCE", "kind", "RELATION", "id", "r_1", "ordinal", 1),
                            Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_3", "ordinal", 2))),
                Map.of(
                    "relationId", "r_3",
                    "kind", "S",
                    "seq", 3,
                    "operands",
                        List.of(
                            Map.of("role", "SOURCE", "kind", "RELATION", "id", "r_2", "ordinal", 1),
                            Map.of("role", "TARGET", "kind", "PROPOSITION", "id", "p_4", "ordinal", 2)))));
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
