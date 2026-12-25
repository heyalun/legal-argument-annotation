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
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.ReportHistory;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService.ReportStatus;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
        "ELEMENTS_AND_RELATIONS", null, List.of("s1"),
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
