package cn.edu.nju.legalargument.platform.teaching;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AnswerRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AssignmentRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ComparisonParameters;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeElement;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeQuestion;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeRelation;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.db.PlatformDatabaseBootstrap;
import cn.edu.nju.legalargument.platform.db.TeachingComparisonRepository;
import cn.edu.nju.legalargument.platform.db.TeachingComparisonRepository.FeedbackRow;
import cn.edu.nju.legalargument.platform.db.TeachingComparisonRepository.JobRow;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import cn.edu.nju.legalargument.proposition.ConsistencyCalculator;
import cn.edu.nju.legalargument.proposition.ConsistencyReportAssembler;
import cn.edu.nju.legalargument.proposition.PropositionComparison;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.RelationComparison;
import cn.edu.nju.legalargument.proposition.TeachingComparison;
import cn.edu.nju.legalargument.proposition.TeachingFeedback;
import cn.edu.nju.legalargument.proposition.TeachingLearningSummary;
import cn.edu.nju.legalargument.relationrender.CrossVersionRelations;
import cn.edu.nju.legalargument.relationrender.RelationBatch;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 教学 F12/F13 平台装配：把 F10/F11 已锁定的标准与作答交给命题/关系核心计算，
 * 保存不可变报告版本并在只读路由前提供可见性与门禁所需的数据。
 */
@Service
public class PlatformTeachingComparisonService {

  public static final String ALGORITHM = "TEACHING_CONSISTENCY";

  public enum ReportStatus { PENDING, RUNNING, SUCCEEDED, FAILED }

  public record ReportIdentity(String attemptId, String questionId, String standardSetId, String sRev,
      String algorithm, String algorithmVersion, String paramsDigest) {}

  public record VersionedReport(TeachingComparison.Report report, String paramsDigest, boolean current) {}

  public record ReportHistory(String currentParamsDigest, ReportStatus currentStatus,
      List<VersionedReport> reports) {}

  private record StoredReport(TeachingComparison.Report report, ReportIdentity identity,
      ReportStatus status, String failureReason, String fingerprint) {}

  private record FeedbackEntry(String reportId, List<TeachingFeedback.Explanation> explanations,
      String publishedAt) {}

  private final TeachingPracticeFacade practice;
  private final Clock clock;
  private final TeachingComparison comparison;
  private final TeachingLearningSummary summary = new TeachingLearningSummary();
  private final Map<ReportIdentity, StoredReport> reports = new LinkedHashMap<>();
  private final Map<String, FeedbackEntry> feedback = new LinkedHashMap<>();
  private final TeachingComparisonRepository repository;
  private final ObjectMapper mapper;

  @Autowired
  public PlatformTeachingComparisonService(
      TeachingPracticeFacade practice, PlatformDatabaseBootstrap bootstrap) {
    this(practice, Clock.systemUTC(), bootstrap);
  }

  public PlatformTeachingComparisonService(TeachingPracticeFacade practice) {
    this(practice, Clock.systemUTC());
  }

  public PlatformTeachingComparisonService(TeachingPracticeFacade practice, Clock clock) {
    this(practice, clock, (TeachingComparisonRepository) null);
  }

  public PlatformTeachingComparisonService(
      TeachingPracticeFacade practice, Clock clock, PlatformDatabaseBootstrap bootstrap) {
    this(practice, clock, repositoryFor(bootstrap));
  }

  public PlatformTeachingComparisonService(
      TeachingPracticeFacade practice,
      Clock clock,
      TeachingComparisonRepository.ConnectionProvider connections) {
    this(practice, clock, new TeachingComparisonRepository(Objects.requireNonNull(connections)));
  }

  public PlatformTeachingComparisonService(
      TeachingPracticeFacade practice, Clock clock, TeachingComparisonRepository repository) {
    this.practice = Objects.requireNonNull(practice);
    this.clock = Objects.requireNonNull(clock);
    this.comparison = new TeachingComparison(clock);
    this.repository = repository;
    this.mapper =
        JsonMapper.builder()
            .findAndAddModules()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .build();
    restore();
  }

  private static TeachingComparisonRepository repositoryFor(PlatformDatabaseBootstrap bootstrap) {
    if (bootstrap == null
        || !bootstrap.connected()
        || !IsolationGuard.TEACHING.equals(bootstrap.side())) {
      return null;
    }
    return new TeachingComparisonRepository(bootstrap::openConnection);
  }

  public synchronized void reset() {
    reports.clear();
    feedback.clear();
    restore();
  }

  /** FR-F12-06：标准公开后，为全部已锁定且题目属于该标准集的作答生成现行报告。 */
  public synchronized void onStandardPublished(StandardSetRecord standardSet) {
    if (standardSet == null || !standardSet.published()) {
      return;
    }
    for (PracticeReleaseRecord release : practice.listReleasesByClass(standardSet.classId())) {
      if (!Objects.equals(release.standardSetId(), standardSet.standardSetId())) {
        continue;
      }
      for (AssignmentRecord assignment : practice.listAssignmentsByRelease(release.releaseId())) {
        for (AttemptRecord attempt : practice.listAttemptsByAssignment(assignment.assignmentId())) {
          if (!isSubmitted(attempt)) {
            continue;
          }
          generateForReleasedAttempt(attempt, release, standardSet, release.comparisonParameters());
        }
      }
    }
  }

  /** 学生提交锁定后按发布时计量参数生成报告；标准未公开时暂不生成，待公开触发。 */
  public synchronized void onAttemptSubmitted(AttemptRecord attempt) {
    if (attempt == null || !isSubmitted(attempt)) {
      return;
    }
    PracticeReleaseRecord release = practice.findRelease(attempt.releaseId()).orElse(null);
    if (release == null || release.standardSetId() == null) {
      return;
    }
    StandardSetRecord set = practice.findStandardSet(release.standardSetId()).orElse(null);
    if (set == null || !set.published()) {
      return;
    }
    generateForReleasedAttempt(attempt, release, set, release.comparisonParameters());
  }

  private void generateForReleasedAttempt(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, ComparisonParameters parameters) {
    for (StandardEntry entry : set.standards()) {
      if (!attempt.answers().containsKey(entry.questionId())
          || question(release, entry.questionId()) == null) {
        continue;
      }
      generateSafely(attempt, release, set, entry, parameters);
    }
  }

  private void generateSafely(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, StandardEntry entry, ComparisonParameters parameters) {
    try {
      generateReport(attempt, release, set, entry, parameters);
    } catch (RuntimeException ignored) {
      // 单个作答/题目的比对失败已记录为 FAILED，不阻断其他作答或 F10/F11 写命令。
    }
  }

  /**
   * 生成或幂等复用某作答在指定标准版与参数下的不可变报告。
   * 同参数同输入复用；参数变化形成新版本，旧版本仍保留可回读。
   */
  public synchronized TeachingComparison.Report generateReport(AttemptRecord attempt,
      PracticeReleaseRecord release, StandardSetRecord set, StandardEntry entry,
      ComparisonParameters parameters) {
    Objects.requireNonNull(attempt, "attempt");
    Objects.requireNonNull(release, "release");
    Objects.requireNonNull(set, "set");
    Objects.requireNonNull(entry, "entry");
    PracticeQuestion question = question(release, entry.questionId());
    if (question == null) {
      throw new IllegalArgumentException("题目不属于发布练习：" + entry.questionId());
    }
    AnswerRecord answer = attempt.answers().get(entry.questionId());
    if (answer == null) {
      throw new IllegalArgumentException("作答缺少题目：" + entry.questionId());
    }
    ComparisonParameters effective = parameters == null ? release.comparisonParameters() : parameters;
    String paramsDigest = paramsDigest(effective);
    ReportIdentity identity = new ReportIdentity(attempt.attemptId(), entry.questionId(),
        set.standardSetId(), entry.sRev(), ALGORITHM, ConsistencyCalculator.ALGORITHM_VERSION,
        paramsDigest);
    String fingerprint = fingerprint(question, entry, answer, effective);
    StoredReport existing = reports.get(identity);
    if (existing != null && existing.status() == ReportStatus.SUCCEEDED
        && fingerprint.equals(existing.fingerprint())) {
      return existing.report();
    }
    StoredReport running = new StoredReport(null, identity, ReportStatus.RUNNING, null, fingerprint);
    reports.put(identity, running);
    persistReport(running);
    TeachingComparison.Report report;
    try {
      report = compute(attempt, release, set, entry, question, answer,
          effective, paramsDigest, identity);
    } catch (RuntimeException ex) {
      String reason = ex.getMessage() == null || ex.getMessage().isBlank()
          ? ex.getClass().getSimpleName() : ex.getMessage();
      StoredReport failed = new StoredReport(null, identity, ReportStatus.FAILED, reason, fingerprint);
      reports.put(identity, failed);
      persistReport(failed);
      throw ex;
    }
    StoredReport succeeded = new StoredReport(report, identity, ReportStatus.SUCCEEDED, null, fingerprint);
    // 先提交正文与成功状态，再暴露给查询，避免数据库回滚后内存仍显示成功。
    persistReport(succeeded);
    reports.put(identity, succeeded);
    return report;
  }

  private TeachingComparison.Report compute(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, StandardEntry entry, PracticeQuestion question, AnswerRecord answer,
      ComparisonParameters parameters, String paramsDigest, ReportIdentity identity) {
    TeachingComparison.ReasoningBasis basis = new TeachingComparison.ReasoningBasis(
        question.questionId(), question.docId(), question.dRev(), question.gRev(),
        question.reasoningRange(), question.reasoningText());
    TeachingComparison.Snapshot standard = new TeachingComparison.Snapshot(basis,
        toPropositionElements(entry.elements(), "standard"));
    TeachingComparison.Snapshot submitted = new TeachingComparison.Snapshot(basis,
        toPropositionElements(answer.elements(), "answer"));
    ConsistencyCalculator.Weights weights =
        new ConsistencyCalculator.Weights(parameters.elementWeight(), parameters.relationWeight());
    PropositionComparison.Parameters comparisonParameters = new PropositionComparison.Parameters(
        parameters.alignmentScoreThreshold(), parameters.boundaryToleranceChars(), 0.30);
    String reportId = reportId(identity);
    String answerId = identity.attemptId() + ":" + identity.questionId();
    ConsistencyReportAssembler.Identity reportIdentity = new ConsistencyReportAssembler.Identity(
        reportId, set.standardSetId(), entry.sRev(), answerId, attempt.attemptId());
    boolean compareRelations = !"ELEMENTS_ONLY".equalsIgnoreCase(release.annotationScope());
    return comparison.compare(reportIdentity, standard, submitted, comparisonParameters, weights,
        alignment -> compareRelations
            ? alignRelations(question, entry.elements(), entry.relations(), answer.elements(),
                answer.relations(), alignment)
            : new TeachingComparison.AlignedRelations(List.of(), List.of(), List.of()));
  }

  private TeachingComparison.AlignedRelations alignRelations(PracticeQuestion question,
      List<PracticeElement> standardElements, List<PracticeRelation> standardRelations,
      List<PracticeElement> answerElements, List<PracticeRelation> answerRelations,
      PropositionComparison.RelationAlignment alignment) {
    RelationValidator.Scope scope =
        new RelationValidator.Scope(question.docId(), question.dRev());
    RelationBatch.Version left = relationVersion("STANDARD", scope, standardElements,
        standardRelations);
    RelationBatch.Version right = relationVersion("ANSWER", scope, answerElements,
        answerRelations);
    CrossVersionRelations.Inspection inspection = CrossVersionRelations.inspect(left, right,
        alignment.leftKeys(), alignment.rightKeys(), alignment.commonDisplayNos());
    if (!inspection.failures().isEmpty()) {
      String reason = inspection.failures().getFirst().reason();
      throw new PropositionViolation("VALIDATION_FAILED", "关系结构无法参与教学比对：" + reason,
          List.of(new PropositionViolation.Detail("relations", question.questionId(), reason,
              "F6 合法关系结构")));
    }
    CrossVersionRelations.Data data = inspection.ready();
    List<TeachingComparison.ExcludedRelation> excluded = new ArrayList<>();
    for (CrossVersionRelations.Exclusion row : data.excluded()) {
      TeachingComparison.Side side = "STANDARD".equals(row.versionId())
          ? TeachingComparison.Side.STANDARD : TeachingComparison.Side.ANSWER;
      excluded.add(new TeachingComparison.ExcludedRelation(side, row.source().relationId(),
          row.source().expression(), row.reason(), row.unmatchedIds(), row.childIds()));
    }
    return new TeachingComparison.AlignedRelations(parsed(data.left()), parsed(data.right()),
        excluded);
  }

  private static RelationBatch.Version relationVersion(String versionId,
      RelationValidator.Scope scope, List<PracticeElement> elements,
      List<PracticeRelation> relations) {
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    for (PracticeElement element : elements) {
      propositions.add(new RelationValidator.Proposition(element.elementId(), scope,
          element.typeCode(), element.displayNo()));
    }
    List<RelationBatch.Source> rows = new ArrayList<>();
    for (PracticeRelation relation : relations) {
      RelationValidator.RelationKind kind = RelationValidator.RelationKind.valueOf(relation.kind());
      List<RelationValidator.Operand> operands = new ArrayList<>();
      for (PracticeOperand operand : relation.operands()) {
        operands.add(new RelationValidator.Operand(
            RelationValidator.Role.valueOf(operand.role()),
            RelationValidator.OperandKind.valueOf(operand.kind()),
            operand.id(), operand.ordinal()));
      }
      RelationValidator.Relation model = new RelationValidator.Relation(
          relation.relationId(), scope, kind, List.copyOf(operands), null);
      rows.add(new RelationBatch.Source(relation.relationId(), relation.expression(), model, null));
    }
    return new RelationBatch.Version(versionId, scope, List.copyOf(propositions),
        List.copyOf(rows));
  }

  private static List<RelationComparison.ParsedRelation> parsed(List<RelationBatch.Located> located) {
    List<RelationComparison.ParsedRelation> out = new ArrayList<>();
    for (RelationBatch.Located row : located) {
      var signature = row.signature();
      out.add(new RelationComparison.ParsedRelation(row.source().relationId(),
          row.source().expression(), new RelationComparison.Signature(signature.type(), signature.operands()),
          null));
    }
    return List.copyOf(out);
  }

  private static List<PropositionElement> toPropositionElements(List<PracticeElement> elements,
      String side) {
    List<PropositionElement> out = new ArrayList<>();
    for (PracticeElement element : elements) {
      out.add(new PropositionElement(element.elementId(), element.displayNo(), element.start16(),
          element.end16(), element.typeCode(), element.quoteHash(), Set.of(), List.of(side)));
    }
    return List.copyOf(out);
  }

  /** 读取当前参数下的历史报告列表；GET 只读，不触发生成或任何状态变化。 */
  public synchronized ReportHistory history(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, StandardEntry entry) {
    ComparisonParameters parameters = release.comparisonParameters();
    String currentDigest = paramsDigest(parameters);
    ReportIdentity current = identity(attempt.attemptId(), entry.questionId(), set.standardSetId(),
        entry.sRev(), currentDigest);
    StoredReport currentStored = reports.get(current);
    ReportStatus status = currentStored == null ? ReportStatus.PENDING : currentStored.status();
    List<VersionedReport> versions = new ArrayList<>();
    for (StoredReport stored : reports.values()) {
      if (stored.status() != ReportStatus.SUCCEEDED || stored.report() == null
          || !sameVersionPrefix(stored.identity(), attempt.attemptId(), entry.questionId(),
              set.standardSetId(), entry.sRev())) {
        continue;
      }
      versions.add(new VersionedReport(stored.report(), stored.identity().paramsDigest(),
          currentDigest.equals(stored.identity().paramsDigest())));
    }
    return new ReportHistory(currentDigest, status, List.copyOf(versions));
  }

  public synchronized ReportStatus status(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, StandardEntry entry) {
    ReportIdentity current = identity(attempt.attemptId(), entry.questionId(), set.standardSetId(),
        entry.sRev(), paramsDigest(release.comparisonParameters()));
    StoredReport stored = reports.get(current);
    return stored == null ? ReportStatus.PENDING : stored.status();
  }

  public synchronized Optional<List<TeachingFeedback.Explanation>> publishedFeedback(
      AttemptRecord attempt, PracticeReleaseRecord release, StandardSetRecord set, StandardEntry entry) {
    ReportIdentity current = identity(attempt.attemptId(), entry.questionId(), set.standardSetId(),
        entry.sRev(), paramsDigest(release.comparisonParameters()));
    StoredReport stored = reports.get(current);
    if (stored == null || stored.status() != ReportStatus.SUCCEEDED || stored.report() == null) {
      return Optional.empty();
    }
    FeedbackEntry published = feedback.get(feedbackKey(attempt.attemptId(), entry.questionId(),
        stored.report().overview().reportId()));
    return published == null ? Optional.empty() : Optional.of(published.explanations());
  }

  /** 平台内部发布已校验的差异讲解（正式评价写 API 尚未开设，仅供受控装配与测试调用）。 */
  public synchronized List<TeachingFeedback.Explanation> publishFeedback(AttemptRecord attempt,
      PracticeReleaseRecord release, StandardSetRecord set, StandardEntry entry,
      TeachingFeedback.GuideCopy guide, List<TeachingFeedback.Note> notes) {
    TeachingComparison.Report report = generateReport(attempt, release, set, entry,
        release.comparisonParameters());
    PracticeQuestion question = question(release, entry.questionId());
    TeachingComparison.ReasoningBasis basis = new TeachingComparison.ReasoningBasis(
        question.questionId(), question.docId(), question.dRev(), question.gRev(),
        question.reasoningRange(), question.reasoningText());
    List<TeachingFeedback.Explanation> explanations = new TeachingFeedback()
        .assemble(report, basis, guide, notes == null ? List.of() : notes);
    String key = feedbackKey(attempt.attemptId(), entry.questionId(), report.overview().reportId());
    FeedbackEntry stored = new FeedbackEntry(report.overview().reportId(), explanations,
        clock.instant().toString());
    feedback.put(key, stored);
    persistFeedback(attempt.attemptId(), entry.questionId(), stored);
    return explanations;
  }

  public synchronized List<TeachingFeedback.Explanation> publishFeedback(String attemptId,
      String questionId, TeachingFeedback.GuideCopy guide, List<TeachingFeedback.Note> notes) {
    AttemptRecord attempt = practice.findAttempt(attemptId)
        .orElseThrow(() -> new IllegalArgumentException("作答不存在：" + attemptId));
    PracticeReleaseRecord release = practice.findRelease(attempt.releaseId())
        .orElseThrow(() -> new IllegalArgumentException("练习不存在：" + attempt.releaseId()));
    StandardSetRecord set = release.standardSetId() == null ? null
        : practice.findStandardSet(release.standardSetId()).orElse(null);
    StandardEntry entry = set == null ? null : entry(set, questionId);
    if (entry == null) {
      throw new IllegalArgumentException("标准项不存在：" + questionId);
    }
    return publishFeedback(attempt, release, set, entry, guide, notes);
  }

  /** FR-F13-10/11/15：按发布时固定受众与现行计量口径汇总班级学情。 */
  public synchronized TeachingLearningSummary.Summary learningSummary(PracticeReleaseRecord release,
      StandardEntry entry) {
    ComparisonParameters parameters = release.comparisonParameters();
    ConsistencyCalculator.Weights weights =
        new ConsistencyCalculator.Weights(parameters.elementWeight(), parameters.relationWeight());
    Set<String> dims = new LinkedHashSet<>();
    dims.add("element");
    if (!"ELEMENTS_ONLY".equalsIgnoreCase(release.annotationScope())) {
      dims.add("relation");
    }
    TeachingLearningSummary.Cohort cohort = new TeachingLearningSummary.Cohort(entry.questionId(),
        Objects.requireNonNull(release.standardSetId()), entry.sRev(),
        ConsistencyCalculator.ALGORITHM_VERSION, weights, parameters.alignmentScoreThreshold(),
        parameters.boundaryToleranceChars(), dims);
    TeachingLearningSummary.AttemptPolicy policy =
        TeachingLearningSummary.AttemptPolicy.valueOf(release.attemptPolicy());
    Set<String> learners = new LinkedHashSet<>();
    if (release.audienceSnapshotFixed()) {
      if (release.audienceStudentIds() != null) {
        learners.addAll(release.audienceStudentIds());
      }
    } else {
      if (release.audienceStudentIds() != null) {
        learners.addAll(release.audienceStudentIds());
      }
      for (AssignmentRecord assignment : practice.listAssignmentsByRelease(release.releaseId())) {
        learners.add(assignment.studentId());
      }
    }
    List<TeachingLearningSummary.Assignment> assignments = new ArrayList<>();
    for (String learnerId : learners) {
      AssignmentRecord assignment = practice.findAssignmentByReleaseAndStudent(
          release.releaseId(), learnerId).orElse(null);
      List<TeachingLearningSummary.Attempt> submissions = new ArrayList<>();
      if (assignment != null) {
        List<AttemptRecord> locked = practice.listAttemptsByAssignment(assignment.assignmentId())
            .stream().filter(PlatformTeachingComparisonService::isSubmitted)
            .sorted(Comparator.comparingInt(AttemptRecord::ordinal)).toList();
        String currentDigest = paramsDigest(parameters);
        for (AttemptRecord attempt : locked) {
          ReportIdentity current = identity(attempt.attemptId(), entry.questionId(),
              release.standardSetId(), entry.sRev(), currentDigest);
          StoredReport currentStored = reports.get(current);
          // 与 history 统一口径：缺少现行身份记录即排队中（PENDING），不得提前选优；
          // 仅当前身份的终态成功报告可进入学情汇总，终态失败/成功都不回退到旧参数版本。
          boolean inProgress = currentStored == null
              || currentStored.status() == ReportStatus.PENDING
              || currentStored.status() == ReportStatus.RUNNING;
          List<TeachingComparison.Report> attemptReports =
              currentStored != null
                  && currentStored.status() == ReportStatus.SUCCEEDED
                  && currentStored.report() != null
              ? List.of(currentStored.report())
              : List.of();
          submissions.add(new TeachingLearningSummary.Attempt(attempt.attemptId(),
              attempt.ordinal(), attemptReports, inProgress));
        }
      }
      assignments.add(new TeachingLearningSummary.Assignment(learnerId, submissions));
    }
    return summary.summarize(cohort, policy, assignments);
  }

  /** 可控测试钩子：把当前身份标记为待处理，用于验证学情 pending 语义；不产生报告。 */
  synchronized void markPending(AttemptRecord attempt, PracticeReleaseRecord release,
      StandardSetRecord set, StandardEntry entry) {
    ReportIdentity current = identity(attempt.attemptId(), entry.questionId(), set.standardSetId(),
        entry.sRev(), paramsDigest(release.comparisonParameters()));
    StoredReport pending = new StoredReport(null, current, ReportStatus.PENDING, null, null);
    reports.put(current, pending);
    persistReport(pending);
  }

  private void restore() {
    if (repository == null) {
      return;
    }
    try {
      for (JobRow row : repository.loadJobs()) {
        ReportIdentity identity = new ReportIdentity(row.attemptId(), row.questionId(),
            row.standardSetId(), row.sRev(), row.algorithm(), row.algorithmVersion(),
            row.paramsDigest());
        ReportStatus status = ReportStatus.valueOf(row.status());
        String failureReason = row.failureReason();
        TeachingComparison.Report report = null;
        boolean hasPayload = row.payload() != null && !row.payload().isBlank();
        if (hasPayload) {
          report = decodeReport(row.payload());
          if (status != ReportStatus.SUCCEEDED) {
            // 兼容中断的旧写入：报告正文已提交但作业状态未推进，恢复时对账补为成功。
            status = ReportStatus.SUCCEEDED;
            failureReason = null;
            repository.saveJob(row.attemptId(), row.questionId(), row.standardSetId(), row.sRev(),
                row.algorithm(), row.algorithmVersion(), row.paramsDigest(), row.reportId(),
                status.name(), null, row.fingerprint());
          }
        } else if (status == ReportStatus.SUCCEEDED) {
          throw new IllegalStateException("教学比对报告缺少已持久化正文：" + row.reportId());
        } else if (status == ReportStatus.RUNNING) {
          // 同步计算被重启中断且正文未提交：补偿为失败，避免查询永久停在 RUNNING。
          status = ReportStatus.FAILED;
          failureReason = "比对作业在服务重启前中断，可重新生成";
          repository.saveJob(row.attemptId(), row.questionId(), row.standardSetId(), row.sRev(),
              row.algorithm(), row.algorithmVersion(), row.paramsDigest(), row.reportId(),
              status.name(), failureReason, row.fingerprint());
        }
        reports.put(identity, new StoredReport(report, identity, status, failureReason,
            row.fingerprint()));
      }
      for (FeedbackRow row : repository.loadFeedback()) {
        FeedbackEntry entry = new FeedbackEntry(row.reportId(),
            decodeExplanations(row.explanations()), row.publishedAt());
        feedback.put(feedbackKey(row.attemptId(), row.questionId(), row.reportId()), entry);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("教学比对状态恢复失败：" + e.getMessage(), e);
    }
  }

  private void persistReport(StoredReport stored) {
    if (repository == null) {
      return;
    }
    ReportIdentity identity = stored.identity();
    String reportId = reportId(identity);
    try {
      if (stored.status() == ReportStatus.SUCCEEDED && stored.report() != null) {
        repository.saveSucceeded(reportId, identity.attemptId(), identity.standardSetId(),
            identity.questionId(), identity.sRev(), identity.algorithm(), identity.algorithmVersion(),
            identity.paramsDigest(), encodeParams(stored.report()), encodeReport(stored.report()),
            stored.fingerprint());
      } else {
        repository.saveJob(identity.attemptId(), identity.questionId(), identity.standardSetId(),
            identity.sRev(), identity.algorithm(), identity.algorithmVersion(),
            identity.paramsDigest(), reportId, stored.status().name(), stored.failureReason(),
            stored.fingerprint());
      }
    } catch (SQLException e) {
      throw new IllegalStateException("教学比对报告持久化失败：" + e.getMessage(), e);
    }
  }

  private void persistFeedback(String attemptId, String questionId, FeedbackEntry entry) {
    if (repository == null) {
      return;
    }
    try {
      repository.saveFeedback(attemptId, questionId, entry.reportId(),
          encodeExplanations(entry.explanations()), entry.publishedAt());
    } catch (SQLException e) {
      throw new IllegalStateException("教学差异讲解持久化失败：" + e.getMessage(), e);
    }
  }

  private String encodeReport(TeachingComparison.Report report) {
    try {
      return mapper.writeValueAsString(report);
    } catch (Exception e) {
      throw new IllegalStateException("教学比对报告序列化失败：" + e.getMessage(), e);
    }
  }

  private TeachingComparison.Report decodeReport(String json) {
    try {
      return mapper.readValue(json, TeachingComparison.Report.class);
    } catch (Exception e) {
      throw new IllegalStateException("教学比对报告反序列化失败：" + e.getMessage(), e);
    }
  }

  private String encodeParams(TeachingComparison.Report report) {
    var overview = report.overview();
    Map<String, Object> weights = new LinkedHashMap<>();
    weights.put("element", overview.weights().element());
    weights.put("relation", overview.weights().relation());
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("weights", weights);
    params.put("alignmentScoreThreshold", overview.alignmentScoreThreshold());
    params.put("boundaryToleranceChars", overview.boundaryToleranceChars());
    params.put("countingGranularity", overview.countingGranularity());
    try {
      return mapper.writeValueAsString(params);
    } catch (Exception e) {
      throw new IllegalStateException("教学比对参数序列化失败：" + e.getMessage(), e);
    }
  }

  private String encodeExplanations(List<TeachingFeedback.Explanation> explanations) {
    try {
      return mapper.writeValueAsString(explanations);
    } catch (Exception e) {
      throw new IllegalStateException("教学差异讲解序列化失败：" + e.getMessage(), e);
    }
  }

  private List<TeachingFeedback.Explanation> decodeExplanations(String json) {
    try {
      return mapper.readValue(json, new TypeReference<List<TeachingFeedback.Explanation>>() {});
    } catch (Exception e) {
      throw new IllegalStateException("教学差异讲解反序列化失败：" + e.getMessage(), e);
    }
  }

  /** 参数规范化 JSON 的 SHA-256；覆盖算法/版本/权重/阈值/容差/粒度，不含生成时间与报告 ID。 */
  public static String paramsDigest(ComparisonParameters parameters) {
    Objects.requireNonNull(parameters, "parameters");
    String granularity = parameters.countingGranularity() == null ? ""
        : parameters.countingGranularity().stream()
            .map(item -> "\"" + (item == null ? "" : item.replace("\\", "\\\\").replace("\"", "\\\""))
                + "\"")
            .collect(java.util.stream.Collectors.joining(",", "[", "]"));
    String canonical = "{\"algorithm\":\"" + ALGORITHM + "\","
        + "\"algorithmVersion\":\"" + ConsistencyCalculator.ALGORITHM_VERSION + "\","
        + "\"weights\":{\"element\":" + normalizeDecimal(parameters.elementWeight())
        + ",\"relation\":" + normalizeDecimal(parameters.relationWeight()) + "},"
        + "\"alignmentScoreThreshold\":" + Double.toString(parameters.alignmentScoreThreshold()) + ","
        + "\"boundaryToleranceChars\":" + parameters.boundaryToleranceChars() + ","
        + "\"countingGranularity\":" + granularity + "}";
    return sha256(canonical);
  }

  public static String reportId(ReportIdentity identity) {
    String raw = identity.attemptId() + "|" + identity.questionId() + "|"
        + identity.standardSetId() + "|" + identity.sRev() + "|" + identity.algorithm() + "|"
        + identity.algorithmVersion() + "|" + identity.paramsDigest();
    return "trpt_" + sha256(raw).substring(0, 24);
  }

  public static StandardEntry entry(StandardSetRecord set, String questionId) {
    if (set == null || questionId == null) {
      return null;
    }
    return set.standards().stream()
        .filter(item -> questionId.equals(item.questionId())).findFirst().orElse(null);
  }

  public static PracticeQuestion question(PracticeReleaseRecord release, String questionId) {
    if (release == null || questionId == null) {
      return null;
    }
    return release.questions().stream()
        .filter(item -> questionId.equals(item.questionId())).findFirst().orElse(null);
  }

  public static boolean isSubmitted(AttemptRecord attempt) {
    return attempt != null && !attempt.draft() && attempt.submittedAt() != null;
  }

  private static ReportIdentity identity(String attemptId, String questionId, String standardSetId,
      String sRev, String paramsDigest) {
    return new ReportIdentity(attemptId, questionId, standardSetId, sRev, ALGORITHM,
        ConsistencyCalculator.ALGORITHM_VERSION, paramsDigest);
  }

  private static boolean sameVersionPrefix(ReportIdentity identity, String attemptId,
      String questionId, String standardSetId, String sRev) {
    return Objects.equals(identity.attemptId(), attemptId)
        && Objects.equals(identity.questionId(), questionId)
        && Objects.equals(identity.standardSetId(), standardSetId)
        && Objects.equals(identity.sRev(), sRev)
        && ALGORITHM.equals(identity.algorithm())
        && ConsistencyCalculator.ALGORITHM_VERSION.equals(identity.algorithmVersion());
  }

  private static String feedbackKey(String attemptId, String questionId, String reportId) {
    return attemptId + "|" + questionId + "|" + reportId;
  }

  private static String fingerprint(PracticeQuestion question, StandardEntry entry,
      AnswerRecord answer, ComparisonParameters parameters) {
    StringBuilder sb = new StringBuilder();
    sb.append(question.questionId()).append('|').append(question.docId()).append('|')
        .append(question.dRev()).append('|').append(question.gRev()).append('|')
        .append(question.reasoningRange().start16()).append(':')
        .append(question.reasoningRange().end16()).append('|').append(question.contentHash())
        .append('|').append(entry.sRev()).append('|').append(paramsDigest(parameters)).append('|');
    appendElements(sb, entry.elements()).append('|');
    appendRelations(sb, entry.relations()).append('|');
    appendElements(sb, answer.elements()).append('|');
    appendRelations(sb, answer.relations());
    return sha256(sb.toString());
  }

  private static StringBuilder appendElements(StringBuilder sb, List<PracticeElement> elements) {
    for (PracticeElement e : elements) {
      sb.append(e.elementId()).append(':').append(e.displayNo()).append(':')
          .append(e.start16()).append(':').append(e.end16()).append(':')
          .append(e.typeCode()).append(':').append(e.quoteHash()).append(';');
    }
    return sb;
  }

  private static StringBuilder appendRelations(StringBuilder sb, List<PracticeRelation> relations) {
    for (PracticeRelation r : relations) {
      sb.append(r.relationId()).append(':').append(r.kind()).append(':')
          .append(r.expression()).append('[');
      for (PracticeOperand op : r.operands()) {
        sb.append(op.role()).append(',').append(op.kind()).append(',').append(op.id()).append(',')
            .append(op.ordinal()).append(';');
      }
      sb.append(']');
    }
    return sb;
  }

  private static String normalizeDecimal(BigDecimal value) {
    BigDecimal normalized = value.stripTrailingZeros();
    if (normalized.signum() == 0) {
      return "0";
    }
    return normalized.toPlainString();
  }

  public static String sha256(String value) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(bytes.length * 2);
      for (byte b : bytes) {
        hex.append(Character.forDigit((b >> 4) & 0xF, 16));
        hex.append(Character.forDigit(b & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("SHA-256 unavailable", ex);
    }
  }

  /** 单机教学演示的完整快照，仅用于同一实例的序列化与恢复。 */
  public record LocalState(List<StoredReport> reports, Map<String,FeedbackEntry> feedback) {}
  public synchronized LocalState localState() {
    return new LocalState(List.copyOf(reports.values()), Map.copyOf(feedback));
  }
  public synchronized void loadLocal(LocalState s) {
    reports.clear();
    for(var r : s.reports()) reports.put(r.identity(), r);
    feedback.clear(); feedback.putAll(s.feedback());
  }

}
