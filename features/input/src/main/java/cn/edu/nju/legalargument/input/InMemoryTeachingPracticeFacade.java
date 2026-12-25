package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InputPlatformFacade.FacadeResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@link TeachingPracticeFacade} 的线程安全内存参考实现。
 *
 * <p>严格执行：
 * <ul>
 *   <li>15 码闭集校验（禁用 {@code GM-C} 与废弃 {@code Non}，非命题 6 类禁止作为关系端点）；
 *   <li>UTF-16 理由局部半开区间与真实 64 位小写 SHA-256 {@code quoteHash} 校验；
 *   <li>学生作答提交后永久锁定（{@code 409 STAGE_CLOSED} 零副作用）；
 *   <li>{@code If-Match} 并发版本控制（缺省 {@code 428 PRECONDITION_REQUIRED}，失配 {@code 412 REV_CONFLICT}）；
 *   <li>所有拒绝路径零副作用（不写入、不推进修订号）。
 * </ul>
 */
public final class InMemoryTeachingPracticeFacade implements TeachingPracticeFacade {

  private static final Set<String> VALID_RELATION_KINDS = Set.of("S", "A", "J", "M", "I");
  private static final Set<String> VALID_OPERAND_ROLES = Set.of("SOURCE", "TARGET", "MEMBER");
  private static final Set<String> VALID_OPERAND_KINDS = Set.of("PROPOSITION", "RELATION");
  private static final Set<String> VALID_ANNOTATION_SCOPES =
      Set.of("ELEMENTS_ONLY", "ELEMENTS_AND_RELATIONS");
  private static final Set<String> VALID_ATTEMPT_POLICIES =
      Set.of("SINGLE", "MULTI_BEST", "MULTI_LATEST");

  private final Map<String, StandardSetRecord> standardSets = new ConcurrentHashMap<>();
  private final Map<String, PracticeReleaseRecord> releases = new ConcurrentHashMap<>();
  private final Map<String, AssignmentRecord> assignments = new ConcurrentHashMap<>();
  private final Map<String, String> assignmentByReleaseStudent = new ConcurrentHashMap<>();
  private final Map<String, AttemptRecord> attempts = new ConcurrentHashMap<>();
  private final AtomicLong seq = new AtomicLong();

  @Override
  public synchronized FacadeResult<StandardSetRecord> createStandardSet(
      CreateStandardSetRequest request) {
    if (request == null) {
      return fail(422, "INVALID_OPERAND", "标准集请求体不能为空", "body", "StandardSetRequest");
    }
    if (isBlank(request.classId())) {
      return fail(422, "INVALID_OPERAND", "classId 必填且不能为空白", "classId", "non-blank string");
    }
    if (isBlank(request.title())) {
      return fail(422, "INVALID_OPERAND", "标准集标题必填", "title", "non-blank string");
    }
    String gRev = isBlank(request.gRev()) ? "gRev-v1.2" : request.gRev().trim();
    String setId =
        isBlank(request.standardSetId())
            ? "set_" + seq.incrementAndGet()
            : request.standardSetId().trim();
    if (standardSets.containsKey(setId)) {
      return fail(409, "REV_CONFLICT", "standardSetId 已存在，请另建新版本（只增不覆盖）", "standardSetId", "unique");
    }
    if (request.standards() == null || request.standards().isEmpty()) {
      return fail(422, "VALIDATION_FAILED", "标准集至少包含一道题目的标准标注", "standards", "non-empty list");
    }

    List<StandardEntry> builtStandards = new ArrayList<>();
    Set<String> seenQuestions = new LinkedHashSet<>();
    for (int i = 0; i < request.standards().size(); i++) {
      StandardEntryInput in = request.standards().get(i);
      if (in == null || isBlank(in.questionId())) {
        return fail(422, "INVALID_OPERAND", "题目编号 questionId 必填", "standards[" + i + "].questionId", "non-blank");
      }
      String qId = in.questionId().trim();
      if (!seenQuestions.add(qId)) {
        return fail(422, "VALIDATION_FAILED", "同一标准集内题目编号重复：" + qId, "standards[" + i + "].questionId", "unique");
      }
      if (isBlank(in.reasoningText())) {
        return fail(422, "INVALID_OPERAND", "标准标注须绑定非空裁判理由文本", "standards[" + i + "].reasoningText", "non-blank");
      }
      String sRev = isBlank(in.sRev()) ? "sRev_" + seq.incrementAndGet() : in.sRev().trim();
      FacadeResult<ValidatedAnnotation> validated =
          validateAnnotation(in.reasoningText(), in.elements(), in.relations(), "standards[" + i + "]");
      if (!validated.ok()) {
        return FacadeResult.failure(
            validated.httpStatus(), validated.errorCode(), validated.message(), validated.details(), Map.of());
      }
      String contentHash = sha256Hex(in.reasoningText());
      builtStandards.add(
          new StandardEntry(
              sRev,
              qId,
              contentHash,
              validated.data().elements(),
              validated.data().relations()));
    }

    String now = (request.createdAt() != null ? request.createdAt() : Instant.now()).toString();
    String creator = isBlank(request.createdBy()) ? "system" : request.createdBy().trim();
    StandardSetRecord record =
        new StandardSetRecord(
            setId,
            request.classId().trim(),
            request.title().trim(),
            gRev,
            COORDINATE_BASIS_REASONING_LOCAL,
            request.publishImmediately(),
            request.publishImmediately() ? now : null,
            request.publishImmediately() ? creator : null,
            creator,
            now,
            1,
            List.copyOf(builtStandards));
    standardSets.put(setId, record);
    return FacadeResult.success(record);
  }

  @Override
  public synchronized FacadeResult<StandardSetRecord> publishStandardSet(
      String standardSetId, String operatorId, String expectedIfMatch, Instant publishedAt) {
    StandardSetRecord existing = standardSetId == null ? null : standardSets.get(standardSetId);
    if (existing == null) {
      return fail(404, "NOT_VISIBLE", "标准集不存在或不可见", "standardSetId", "existing");
    }
    FacadeResult<Void> etagCheck = checkIfMatch(expectedIfMatch, existing.etag(), existing.revision());
    if (!etagCheck.ok()) {
      return FacadeResult.failure(
          etagCheck.httpStatus(), etagCheck.errorCode(), etagCheck.message(), etagCheck.details(), Map.of());
    }
    if (existing.published()) {
      return fail(409, "STAGE_CLOSED", "该标准集已公开，无需重复公开", "published", "false");
    }
    String now = (publishedAt != null ? publishedAt : Instant.now()).toString();
    StandardSetRecord updated =
        new StandardSetRecord(
            existing.standardSetId(),
            existing.classId(),
            existing.title(),
            existing.gRev(),
            existing.coordinateBasis(),
            true,
            now,
            isBlank(operatorId) ? existing.createdBy() : operatorId.trim(),
            existing.createdBy(),
            existing.createdAt(),
            existing.revision() + 1,
            existing.standards());
    standardSets.put(existing.standardSetId(), updated);
    return FacadeResult.success(updated);
  }

  @Override
  public Optional<StandardSetRecord> findStandardSet(String standardSetId) {
    return Optional.ofNullable(standardSetId == null ? null : standardSets.get(standardSetId));
  }

  @Override
  public List<StandardSetRecord> listStandardSetsByClass(String classId) {
    if (isBlank(classId)) {
      return List.of();
    }
    return standardSets.values().stream()
        .filter(s -> Objects.equals(s.classId(), classId))
        .sorted(Comparator.comparing(StandardSetRecord::createdAt).thenComparing(StandardSetRecord::standardSetId))
        .toList();
  }

  @Override
  public synchronized FacadeResult<PracticeReleaseRecord> createRelease(CreateReleaseRequest request) {
    if (request == null) {
      return fail(422, "INVALID_OPERAND", "发布练习请求体不能为空", "body", "CreateReleaseRequest");
    }
    if (isBlank(request.classId())) {
      return fail(422, "INVALID_OPERAND", "classId 必填", "classId", "non-blank string");
    }
    if (isBlank(request.title())) {
      return fail(422, "INVALID_OPERAND", "练习标题 title 必填", "title", "non-blank string");
    }
    String classId = request.classId().trim();
    String releaseId =
        isBlank(request.releaseId()) ? "rel_" + seq.incrementAndGet() : request.releaseId().trim();
    if (releases.containsKey(releaseId)) {
      return fail(409, "REV_CONFLICT", "releaseId 已存在", "releaseId", "unique");
    }
    String gRev = isBlank(request.gRev()) ? "gRev-v1.2" : request.gRev().trim();
    String tRev = isBlank(request.tRev()) ? "tRev_" + seq.incrementAndGet() : request.tRev().trim();
    String policy =
        isBlank(request.attemptPolicyVersion()) ? "v1" : request.attemptPolicyVersion().trim();
    int maxAttempts = request.maxAttempts() <= 0 ? 1 : request.maxAttempts();
    if (maxAttempts > 10) {
      return fail(422, "INVALID_OPERAND", "maxAttempts 须在 1..10 之间", "maxAttempts", "1..10");
    }
    String attemptPolicy =
        isBlank(request.attemptPolicy())
            ? (maxAttempts == 1 ? "SINGLE" : "MULTI_BEST")
            : request.attemptPolicy().trim().toUpperCase(Locale.ROOT);
    if (!VALID_ATTEMPT_POLICIES.contains(attemptPolicy)) {
      return fail(
          422,
          "INVALID_OPERAND",
          "attemptPolicy 仅支持 SINGLE / MULTI_BEST / MULTI_LATEST",
          "attemptPolicy",
          "SINGLE|MULTI_BEST|MULTI_LATEST");
    }
    String annotationScope =
        isBlank(request.annotationScope())
            ? "ELEMENTS_AND_RELATIONS"
            : request.annotationScope().trim().toUpperCase(Locale.ROOT);
    if (!VALID_ANNOTATION_SCOPES.contains(annotationScope)) {
      return fail(
          422,
          "INVALID_OPERAND",
          "annotationScope 仅支持 ELEMENTS_ONLY / ELEMENTS_AND_RELATIONS",
          "annotationScope",
          "ELEMENTS_ONLY|ELEMENTS_AND_RELATIONS");
    }
    String deadlineAt = null;
    if (!isBlank(request.deadlineAt())) {
      try {
        Instant parsed = Instant.parse(request.deadlineAt().trim());
        deadlineAt = parsed.toString();
      } catch (Exception ex) {
        return fail(
            422,
            "INVALID_OPERAND",
            "deadlineAt 须为合法 UTC ISO-8601 时间（Z 结尾）",
            "deadlineAt",
            "UTC ISO-8601 Z");
      }
    }
    ComparisonParameters comparisonParameters =
        request.comparisonParameters() == null
            ? ComparisonParameters.defaults()
            : request.comparisonParameters();
    FacadeResult<Void> parameterCheck = validateComparisonParameters(comparisonParameters);
    if (!parameterCheck.ok()) {
      return FacadeResult.failure(
          parameterCheck.httpStatus(),
          parameterCheck.errorCode(),
          parameterCheck.message(),
          parameterCheck.details(),
          Map.of());
    }

    String standardSetId = isBlank(request.standardSetId()) ? null : request.standardSetId().trim();
    StandardSetRecord boundSet = null;
    if (standardSetId != null) {
      boundSet = standardSets.get(standardSetId);
      if (boundSet == null || !Objects.equals(boundSet.classId(), classId)) {
        return fail(
            422,
            "VALIDATION_FAILED",
            "绑定的 standardSetId 不存在或不属于目标班级",
            "standardSetId",
            classId);
      }
    }

    if (request.questions() == null || request.questions().isEmpty()) {
      return fail(422, "VALIDATION_FAILED", "发布练习至少包含一道题目", "questions", "non-empty list");
    }
    List<PracticeQuestion> builtQuestions = new ArrayList<>();
    Set<String> seenQ = new LinkedHashSet<>();
    for (int i = 0; i < request.questions().size(); i++) {
      QuestionInput qi = request.questions().get(i);
      if (qi == null || isBlank(qi.questionId())) {
        return fail(422, "INVALID_OPERAND", "题目编号 questionId 必填", "questions[" + i + "].questionId", "non-blank");
      }
      String qId = qi.questionId().trim();
      if (!seenQ.add(qId)) {
        return fail(422, "VALIDATION_FAILED", "练习内题目编号重复：" + qId, "questions[" + i + "].questionId", "unique");
      }
      if (isBlank(qi.reasoningText())) {
        return fail(422, "INVALID_OPERAND", "题目裁判理由文本不能为空", "questions[" + i + "].reasoningText", "non-blank");
      }
      String text = qi.reasoningText();
      TextInterval range =
          qi.reasoningRange() != null ? qi.reasoningRange() : new TextInterval(0, text.length());
      if (range.start16() < 0
          || range.end16() <= range.start16()
          || (range.end16() - range.start16()) != text.length()) {
        return fail(
            422,
            "INVALID_OPERAND",
            "reasoningRange 长度("
                + (range.end16() - range.start16())
                + ")必须等于局部裁判理由 UTF-16 长度("
                + text.length()
                + ")",
            "questions[" + i + "].reasoningRange",
            "length == " + text.length());
      }
      builtQuestions.add(
          new PracticeQuestion(
              qId,
              isBlank(qi.title()) ? qId : qi.title().trim(),
              isBlank(qi.docId()) ? "doc_" + qId : qi.docId().trim(),
              isBlank(qi.dRev()) ? "dRev-1" : qi.dRev().trim(),
              isBlank(qi.gRev()) ? gRev : qi.gRev().trim(),
              qi.prompt() == null ? "" : qi.prompt().trim(),
              range,
              text,
              sha256Hex(text)));
    }

    if (boundSet != null) {
      if (!Objects.equals(boundSet.gRev(), gRev)) {
        return fail(
            422,
            "VALIDATION_FAILED",
            "绑定的标准集指南版本(" + boundSet.gRev() + ")与练习指南版本(" + gRev + ")不一致",
            "gRev",
            boundSet.gRev());
      }
      Map<String, StandardEntry> stdByQ = new LinkedHashMap<>();
      for (StandardEntry se : boundSet.standards()) {
        stdByQ.put(se.questionId(), se);
      }
      for (int i = 0; i < builtQuestions.size(); i++) {
        PracticeQuestion q = builtQuestions.get(i);
        if (!Objects.equals(q.gRev(), boundSet.gRev())) {
          return fail(
              422,
              "VALIDATION_FAILED",
              "题目 " + q.questionId() + " 指南版本(" + q.gRev() + ")与标准集(" + boundSet.gRev() + ")不一致",
              "questions[" + i + "].gRev",
              boundSet.gRev());
        }
        StandardEntry se = stdByQ.get(q.questionId());
        if (se == null) {
          return fail(
              422,
              "VALIDATION_FAILED",
              "绑定的标准集缺少题目标准：" + q.questionId(),
              "standardSetId",
              q.questionId());
        }
        if (!Objects.equals(se.contentHash(), q.contentHash())) {
          return fail(
              422,
              "VALIDATION_FAILED",
              "题目 " + q.questionId() + " 裁判理由原文摘要与标准标注不一致，无法可靠对齐（F12）",
              "questions[" + i + "].contentHash",
              se.contentHash());
        }
      }
    }

    boolean audienceSnapshotFixed = request.audienceStudentIds() != null;
    List<String> audience = new ArrayList<>();
    if (audienceSnapshotFixed) {
      Set<String> dedup = new LinkedHashSet<>();
      for (String sid : request.audienceStudentIds()) {
        if (!isBlank(sid)) {
          dedup.add(sid.trim());
        }
      }
      audience.addAll(dedup);
    }

    String now = (request.publishedAt() != null ? request.publishedAt() : Instant.now()).toString();
    PracticeReleaseRecord release =
        new PracticeReleaseRecord(
            releaseId,
            classId,
            request.title().trim(),
            tRev,
            gRev,
            standardSetId,
            policy,
            attemptPolicy,
            maxAttempts,
            annotationScope,
            deadlineAt,
            COORDINATE_BASIS_REASONING_LOCAL,
            audienceSnapshotFixed,
            List.copyOf(audience),
            List.copyOf(builtQuestions),
            isBlank(request.createdBy()) ? "system" : request.createdBy().trim(),
            now,
            1,
            comparisonParameters);
    releases.put(releaseId, release);
    return FacadeResult.success(release);
  }

  @Override
  public Optional<PracticeReleaseRecord> findRelease(String releaseId) {
    return Optional.ofNullable(releaseId == null ? null : releases.get(releaseId));
  }

  @Override
  public List<PracticeReleaseRecord> listReleasesByClass(String classId) {
    if (isBlank(classId)) {
      return List.of();
    }
    return releases.values().stream()
        .filter(r -> Objects.equals(r.classId(), classId))
        .sorted(Comparator.comparing(PracticeReleaseRecord::publishedAt).thenComparing(PracticeReleaseRecord::releaseId))
        .toList();
  }

  @Override
  public synchronized FacadeResult<AssignmentRecord> claimAssignment(
      String releaseId, String studentId, Instant assignedAt) {
    PracticeReleaseRecord release = releaseId == null ? null : releases.get(releaseId);
    if (release == null) {
      return fail(404, "NOT_VISIBLE", "练习不存在或不可见", "releaseId", "existing");
    }
    if (isBlank(studentId)) {
      return fail(401, "UNAUTHENTICATED", "学生身份未认证", "studentId", "authenticated");
    }
    if (!release.allowsStudent(studentId)) {
      return fail(
          403,
          "SCOPE_DENIED",
          "当前学生不在本次练习的发布受众名单内，不可领取作答",
          "audienceStudentIds",
          "in release audience");
    }
    Instant effectiveNow = assignedAt != null ? assignedAt : Instant.now();
    if (isPastDeadline(release, effectiveNow)) {
      return fail(409, "STAGE_CLOSED", "练习已过截止时间，不可再领取或作答（FR-F11-01）", "deadlineAt", "future");
    }
    String key = releaseId + "|" + studentId.trim();
    String existingId = assignmentByReleaseStudent.get(key);
    if (existingId != null) {
      return FacadeResult.success(assignments.get(existingId));
    }
    String dId = "asgn_" + seq.incrementAndGet();
    String now = effectiveNow.toString();
    AssignmentRecord record =
        new AssignmentRecord(dId, releaseId, release.classId(), studentId.trim(), true, now);
    assignments.put(dId, record);
    assignmentByReleaseStudent.put(key, dId);
    return FacadeResult.success(record);
  }

  @Override
  public Optional<AssignmentRecord> findAssignment(String assignmentId) {
    return Optional.ofNullable(assignmentId == null ? null : assignments.get(assignmentId));
  }

  @Override
  public Optional<AssignmentRecord> findAssignmentByReleaseAndStudent(
      String releaseId, String studentId) {
    if (isBlank(releaseId) || isBlank(studentId)) {
      return Optional.empty();
    }
    String id = assignmentByReleaseStudent.get(releaseId + "|" + studentId.trim());
    return Optional.ofNullable(id == null ? null : assignments.get(id));
  }

  @Override
  public List<AssignmentRecord> listAssignmentsByRelease(String releaseId) {
    if (isBlank(releaseId)) {
      return List.of();
    }
    return assignments.values().stream()
        .filter(a -> Objects.equals(a.releaseId(), releaseId))
        .sorted(Comparator.comparing(AssignmentRecord::assignedAt).thenComparing(AssignmentRecord::assignmentId))
        .toList();
  }

  @Override
  public synchronized FacadeResult<AttemptRecord> openOrGetDraftAttempt(
      String assignmentId, String studentId, Instant createdAt) {
    AssignmentRecord assignment = assignmentId == null ? null : assignments.get(assignmentId);
    if (assignment == null || !Objects.equals(assignment.studentId(), studentId)) {
      return fail(404, "NOT_VISIBLE", "本人布置不存在或不可见", "assignmentId", "owned");
    }
    PracticeReleaseRecord release = releases.get(assignment.releaseId());
    if (release == null) {
      return fail(404, "NOT_VISIBLE", "练习不存在", "releaseId", "existing");
    }
    Instant effectiveNow = createdAt != null ? createdAt : Instant.now();
    if (isPastDeadline(release, effectiveNow)) {
      return fail(409, "STAGE_CLOSED", "练习已过截止时间，不可再新建作答草稿（FR-F11-01）", "deadlineAt", "future");
    }
    List<AttemptRecord> existingAttempts = listAttemptsByAssignment(assignmentId);
    for (AttemptRecord a : existingAttempts) {
      if (a.draft()) {
        return FacadeResult.success(a);
      }
    }
    if (existingAttempts.size() >= release.maxAttempts()) {
      return fail(
          409,
          "STAGE_CLOSED",
          "已达到该练习最大作答次数上限（" + release.maxAttempts() + " 次），无法再新建草稿",
          "maxAttempts",
          String.valueOf(release.maxAttempts()));
    }
    String aId = "att_" + seq.incrementAndGet();
    String now = (createdAt != null ? createdAt : Instant.now()).toString();
    AttemptRecord created =
        new AttemptRecord(
            aId,
            assignmentId,
            assignment.releaseId(),
            assignment.classId(),
            assignment.studentId(),
            existingAttempts.size() + 1,
            true,
            now,
            null,
            1,
            Map.of());
    attempts.put(aId, created);
    return FacadeResult.success(created);
  }

  @Override
  public synchronized FacadeResult<AttemptRecord> saveAnswer(SaveAnswerRequest request) {
    if (request == null || isBlank(request.attemptId()) || isBlank(request.questionId())) {
      return fail(422, "INVALID_OPERAND", "attemptId 与 questionId 必填", "attemptId", "non-blank");
    }
    AttemptRecord existing = attempts.get(request.attemptId().trim());
    if (existing == null || !Objects.equals(existing.studentId(), request.studentId())) {
      return fail(404, "NOT_VISIBLE", "作答不存在或不属于当前学生", "attemptId", "owned");
    }
    if (!existing.draft() || existing.submittedAt() != null) {
      return fail(409, "STAGE_CLOSED", "该作答已提交锁定，禁止修改（F11 提交锁定）", "submittedAt", "null");
    }
    FacadeResult<Void> etagCheck =
        checkIfMatch(request.expectedIfMatch(), existing.etag(), existing.revision());
    if (!etagCheck.ok()) {
      return FacadeResult.failure(
          etagCheck.httpStatus(), etagCheck.errorCode(), etagCheck.message(), etagCheck.details(), Map.of());
    }
    PracticeReleaseRecord release = releases.get(existing.releaseId());
    if (release == null) {
      return fail(404, "NOT_VISIBLE", "练习不存在", "releaseId", "existing");
    }
    Instant effectiveNow = request.updatedAt() != null ? request.updatedAt() : Instant.now();
    if (isPastDeadline(release, effectiveNow)) {
      return fail(409, "STAGE_CLOSED", "练习已过截止时间，不可再保存草稿（FR-F11-01）", "deadlineAt", "future");
    }
    if ("ELEMENTS_ONLY".equals(release.annotationScope())
        && request.relations() != null
        && !request.relations().isEmpty()) {
      return fail(
          422,
          "VALIDATION_FAILED",
          "本练习标注范围为只标要素（ELEMENTS_ONLY），不允许提交关系标注（FR-F11-03）",
          "relations",
          "empty");
    }
    String qId = request.questionId().trim();
    PracticeQuestion question =
        release.questions().stream()
            .filter(q -> Objects.equals(q.questionId(), qId))
            .findFirst()
            .orElse(null);
    if (question == null) {
      return fail(422, "INVALID_OPERAND", "题目编号不属于本练习：" + qId, "questionId", "existing in release");
    }

    FacadeResult<ValidatedAnnotation> validated =
        validateAnnotation(question.reasoningText(), request.elements(), request.relations(), "answer");
    if (!validated.ok()) {
      return FacadeResult.failure(
          validated.httpStatus(), validated.errorCode(), validated.message(), validated.details(), Map.of());
    }

    String now = (request.updatedAt() != null ? request.updatedAt() : Instant.now()).toString();
    String answerHash = computeAnswerHash(qId, validated.data().elements(), validated.data().relations());
    AnswerRecord answer =
        new AnswerRecord(
            qId, validated.data().elements(), validated.data().relations(), answerHash, now);

    Map<String, AnswerRecord> nextAnswers = new LinkedHashMap<>(existing.answers());
    nextAnswers.put(qId, answer);
    AttemptRecord updated =
        new AttemptRecord(
            existing.attemptId(),
            existing.assignmentId(),
            existing.releaseId(),
            existing.classId(),
            existing.studentId(),
            existing.ordinal(),
            true,
            existing.createdAt(),
            null,
            existing.revision() + 1,
            Map.copyOf(nextAnswers));
    attempts.put(existing.attemptId(), updated);
    return FacadeResult.success(updated);
  }

  @Override
  public synchronized FacadeResult<AttemptRecord> submitAttempt(SubmitAttemptRequest request) {
    if (request == null || isBlank(request.attemptId())) {
      return fail(422, "INVALID_OPERAND", "attemptId 必填", "attemptId", "non-blank");
    }
    AttemptRecord existing = attempts.get(request.attemptId().trim());
    if (existing == null || !Objects.equals(existing.studentId(), request.studentId())) {
      return fail(404, "NOT_VISIBLE", "作答不存在或不属于当前学生", "attemptId", "owned");
    }
    if (!existing.draft() || existing.submittedAt() != null) {
      return fail(409, "STAGE_CLOSED", "该作答已提交锁定，不能重复提交", "submittedAt", "null");
    }
    FacadeResult<Void> etagCheck =
        checkIfMatch(request.expectedIfMatch(), existing.etag(), existing.revision());
    if (!etagCheck.ok()) {
      return FacadeResult.failure(
          etagCheck.httpStatus(), etagCheck.errorCode(), etagCheck.message(), etagCheck.details(), Map.of());
    }
    PracticeReleaseRecord release = releases.get(existing.releaseId());
    if (release == null) {
      return fail(404, "NOT_VISIBLE", "练习不存在", "releaseId", "existing");
    }
    Instant effectiveNow = request.submittedAt() != null ? request.submittedAt() : Instant.now();
    if (isPastDeadline(release, effectiveNow)) {
      return fail(409, "STAGE_CLOSED", "练习已过截止时间，不可再提交作答（FR-F11-01）", "deadlineAt", "future");
    }
    for (PracticeQuestion q : release.questions()) {
      AnswerRecord ans = existing.answers().get(q.questionId());
      if (ans == null || ans.elements().isEmpty()) {
        return fail(
            422,
            "VALIDATION_FAILED",
            "题目 " + q.questionId() + " 尚未完成要素作答，无法提交",
            "answers." + q.questionId(),
            "non-empty elements");
      }
    }

    String now = (request.submittedAt() != null ? request.submittedAt() : Instant.now()).toString();
    AttemptRecord locked =
        new AttemptRecord(
            existing.attemptId(),
            existing.assignmentId(),
            existing.releaseId(),
            existing.classId(),
            existing.studentId(),
            existing.ordinal(),
            false,
            existing.createdAt(),
            now,
            existing.revision() + 1,
            existing.answers());
    attempts.put(existing.attemptId(), locked);
    return FacadeResult.success(locked);
  }

  @Override
  public Optional<AttemptRecord> findAttempt(String attemptId) {
    return Optional.ofNullable(attemptId == null ? null : attempts.get(attemptId));
  }

  @Override
  public List<AttemptRecord> listAttemptsByAssignment(String assignmentId) {
    if (isBlank(assignmentId)) {
      return List.of();
    }
    return attempts.values().stream()
        .filter(a -> Objects.equals(a.assignmentId(), assignmentId))
        .sorted(Comparator.comparingInt(AttemptRecord::ordinal))
        .toList();
  }

  @Override
  public synchronized PracticeState exportState() {
    return new PracticeState(
        standardSets.values().stream()
            .sorted(Comparator.comparing(StandardSetRecord::standardSetId))
            .toList(),
        releases.values().stream()
            .sorted(Comparator.comparing(PracticeReleaseRecord::releaseId))
            .toList(),
        assignments.values().stream()
            .sorted(Comparator.comparing(AssignmentRecord::assignmentId))
            .toList(),
        attempts.values().stream()
            .sorted(Comparator.comparing(AttemptRecord::attemptId))
            .toList(),
        seq.get());
  }

  @Override
  public synchronized void restoreState(PracticeState state) {
    Objects.requireNonNull(state, "state");
    Objects.requireNonNull(state.standardSets(), "state.standardSets");
    Objects.requireNonNull(state.releases(), "state.releases");
    Objects.requireNonNull(state.assignments(), "state.assignments");
    Objects.requireNonNull(state.attempts(), "state.attempts");
    standardSets.clear();
    releases.clear();
    assignments.clear();
    assignmentByReleaseStudent.clear();
    attempts.clear();
    for (StandardSetRecord record : state.standardSets()) {
      standardSets.put(record.standardSetId(), record);
    }
    for (PracticeReleaseRecord record : state.releases()) {
      releases.put(record.releaseId(), record);
    }
    for (AssignmentRecord record : state.assignments()) {
      assignments.put(record.assignmentId(), record);
      assignmentByReleaseStudent.put(
          record.releaseId() + "|" + record.studentId(), record.assignmentId());
    }
    for (AttemptRecord record : state.attempts()) {
      attempts.put(record.attemptId(), record);
    }
    seq.set(Math.max(0, state.sequence()));
  }

  @Override
  public synchronized void reset() {
    standardSets.clear();
    releases.clear();
    assignments.clear();
    assignmentByReleaseStudent.clear();
    attempts.clear();
    seq.set(0);
  }

  // ==================== 内部校验 ====================

  private static FacadeResult<Void> validateComparisonParameters(ComparisonParameters params) {
    if (params == null) {
      return fail(422, "INVALID_OPERAND", "comparisonParameters 不能为空", "comparisonParameters", "object");
    }
    var element = params.elementWeight();
    var relation = params.relationWeight();
    if (!inUnitRange(element) || !inUnitRange(relation)) {
      return fail(
          422,
          "INVALID_OPERAND",
          "comparisonParameters.weights 两项均须在 [0,1] 内",
          "comparisonParameters.weights",
          "[0,1]");
    }
    if (element.add(relation).compareTo(java.math.BigDecimal.ONE) != 0) {
      return fail(
          422,
          "INVALID_OPERAND",
          "comparisonParameters.weights 两项之和须为 1",
          "comparisonParameters.weights",
          "element + relation = 1");
    }
    if (!Double.isFinite(params.alignmentScoreThreshold())
        || params.alignmentScoreThreshold() <= 0
        || params.alignmentScoreThreshold() > 1) {
      return fail(
          422,
          "INVALID_OPERAND",
          "comparisonParameters.alignmentScoreThreshold 须在 (0,1] 内",
          "comparisonParameters.alignmentScoreThreshold",
          "(0,1]");
    }
    if (params.boundaryToleranceChars() < 0) {
      return fail(
          422,
          "INVALID_OPERAND",
          "comparisonParameters.boundaryToleranceChars 须为非负整数",
          "comparisonParameters.boundaryToleranceChars",
          ">= 0");
    }
    if (!ComparisonParameters.DEFAULT_COUNTING_GRANULARITY.equals(params.countingGranularity())) {
      return fail(
          422,
          "INVALID_OPERAND",
          "comparisonParameters.countingGranularity 仅沿用现行一致率规则 [element, relation]",
          "comparisonParameters.countingGranularity",
          "[\"element\",\"relation\"]");
    }
    return FacadeResult.success(null);
  }

  private static boolean inUnitRange(java.math.BigDecimal value) {
    return value != null
        && value.signum() >= 0
        && value.compareTo(java.math.BigDecimal.ONE) <= 0;
  }

  private record ValidatedAnnotation(
      List<PracticeElement> elements, List<PracticeRelation> relations) {}

  private FacadeResult<ValidatedAnnotation> validateAnnotation(
      String reasoningText,
      List<ElementInput> elementInputs,
      List<RelationInput> relationInputs,
      String prefix) {
    if (elementInputs == null || elementInputs.isEmpty()) {
      return fail(422, "VALIDATION_FAILED", "至少包含一条合法要素标注", prefix + ".elements", "non-empty list");
    }

    int textLen = reasoningText.length();
    List<PracticeElement> elements = new ArrayList<>();
    Map<String, PracticeElement> elementById = new LinkedHashMap<>();
    Set<Integer> seenDisplayNos = new LinkedHashSet<>();

    for (int i = 0; i < elementInputs.size(); i++) {
      ElementInput el = elementInputs.get(i);
      String fieldPrefix = prefix + ".elements[" + i + "]";
      if (el == null) {
        return fail(422, "INVALID_OPERAND", "要素项不能为空", fieldPrefix, "object");
      }
      String elementId = isBlank(el.elementId()) ? "p_" + (i + 1) : el.elementId().trim();
      if (elementById.containsKey(elementId)) {
        return fail(422, "INVALID_OPERAND", "重复的 elementId：" + elementId, fieldPrefix + ".elementId", "unique");
      }
      int displayNo = el.displayNo() > 0 ? el.displayNo() : (i + 1);
      if (!seenDisplayNos.add(displayNo)) {
        return fail(422, "INVALID_OPERAND", "重复的 displayNo：" + displayNo, fieldPrefix + ".displayNo", "unique");
      }
      if (el.start16() < 0 || el.end16() <= el.start16() || el.end16() > textLen) {
        return fail(
            422,
            "INVALID_OPERAND",
            "区间越界或为空：[" + el.start16() + ", " + el.end16() + ")，理由长度=" + textLen,
            fieldPrefix + ".start16",
            "[0, " + textLen + "]");
      }
      if (splitsSurrogatePair(reasoningText, el.start16())
          || splitsSurrogatePair(reasoningText, el.end16())) {
        return fail(422, "INVALID_OPERAND", "区间不得截断 UTF-16 代理对", fieldPrefix, "valid UTF-16 boundary");
      }
      String typeCode = el.typeCode() == null ? "" : el.typeCode().trim();
      if (!LabelDictionary.isValidCode(typeCode)) {
        String hint =
            "GM-C".equals(typeCode)
                ? "不存在编码 GM-C，合同及合同解释请使用 SM-C"
                : ("Non".equals(typeCode)
                    ? "旧称 Non 已废弃，请使用 Non-O"
                    : "不在唯一 15 码标签字典内：" + typeCode);
        return fail(422, "INVALID_OPERAND", hint, fieldPrefix + ".typeCode", "15-code closed set");
      }
      String quote = reasoningText.substring(el.start16(), el.end16());
      String expectedHash = sha256Hex(quote);
      if (!isBlank(el.quoteHash()) && !expectedHash.equals(el.quoteHash().trim())) {
        return fail(
            422,
            "VALIDATION_FAILED",
            "quoteHash 与理由原文切片 SHA-256 不一致",
            fieldPrefix + ".quoteHash",
            expectedHash);
      }
      PracticeElement built =
          new PracticeElement(
              elementId,
              displayNo,
              el.start16(),
              el.end16(),
              typeCode,
              expectedHash,
              quote,
              el.reason() == null ? null : el.reason().trim());
      elements.add(built);
      elementById.put(elementId, built);
    }

    List<PracticeRelation> relations = new ArrayList<>();
    Set<String> seenRelIds = new LinkedHashSet<>();
    if (relationInputs != null) {
      for (int i = 0; i < relationInputs.size(); i++) {
        RelationInput rel = relationInputs.get(i);
        String fieldPrefix = prefix + ".relations[" + i + "]";
        if (rel == null) {
          return fail(422, "INVALID_OPERAND", "关系项不能为空", fieldPrefix, "object");
        }
        String relId = isBlank(rel.relationId()) ? "r_" + (i + 1) : rel.relationId().trim();
        if (!seenRelIds.add(relId)) {
          return fail(422, "INVALID_OPERAND", "重复的 relationId：" + relId, fieldPrefix + ".relationId", "unique");
        }
        String kind = rel.kind() == null ? "" : rel.kind().trim().toUpperCase(Locale.ROOT);
        if (!VALID_RELATION_KINDS.contains(kind)) {
          return fail(422, "INVALID_OPERAND", "非法关系类型：" + kind, fieldPrefix + ".kind", "S|A|J|M|I");
        }
        List<PracticeOperand> ops = rel.operands() == null ? List.of() : rel.operands();
        if (ops.size() < 2) {
          return fail(422, "INVALID_OPERAND", "关系至少需要 2 个操作数", fieldPrefix + ".operands", ">=2");
        }
        List<PracticeOperand> normalizedOps = new ArrayList<>();
        for (int j = 0; j < ops.size(); j++) {
          PracticeOperand op = ops.get(j);
          String opPrefix = fieldPrefix + ".operands[" + j + "]";
          if (op == null
              || !VALID_OPERAND_ROLES.contains(op.role())
              || !VALID_OPERAND_KINDS.contains(op.kind())
              || isBlank(op.id())) {
            return fail(422, "INVALID_OPERAND", "操作数 role/kind/id 非法", opPrefix, "valid operand");
          }
          String targetId = op.id().trim();
          if ("PROPOSITION".equals(op.kind())) {
            PracticeElement target = elementById.get(targetId);
            if (target == null) {
              return fail(422, "INVALID_OPERAND", "引用的命题要素不存在：" + targetId, opPrefix + ".id", "existing elementId");
            }
            if (!LabelDictionary.isProposition(target.typeCode())) {
              return fail(
                  422,
                  "INVALID_OPERAND",
                  "非命题要素 " + target.typeCode() + " 禁止作为关系端点",
                  opPrefix + ".id",
                  "PROPOSITION typeCode");
            }
          } else {
            if (targetId.equals(relId) || !seenRelIds.contains(targetId)) {
              return fail(
                  422,
                  "INVALID_OPERAND",
                  "嵌套关系须引用先前已定义的内层关系且禁止自引用：" + targetId,
                  opPrefix + ".id",
                  "prior relationId");
            }
          }
          normalizedOps.add(
              new PracticeOperand(op.role(), op.kind(), targetId, op.ordinal() > 0 ? op.ordinal() : j + 1));
        }
        String expr =
            !isBlank(rel.expression())
                ? rel.expression().trim()
                : buildDefaultExpression(kind, normalizedOps, elementById);
        int seqNo = rel.seq() > 0 ? rel.seq() : (i + 1);
        relations.add(new PracticeRelation(relId, kind, seqNo, expr, List.copyOf(normalizedOps)));
      }
    }

    return FacadeResult.success(new ValidatedAnnotation(List.copyOf(elements), List.copyOf(relations)));
  }

  private static String buildDefaultExpression(
      String kind, List<PracticeOperand> ops, Map<String, PracticeElement> elementById) {
    List<String> parts = new ArrayList<>();
    for (PracticeOperand op : ops) {
      if ("PROPOSITION".equals(op.kind())) {
        PracticeElement el = elementById.get(op.id());
        parts.add(el != null ? "p" + el.displayNo() : op.id());
      } else {
        parts.add(op.id());
      }
    }
    return kind + "(" + String.join(", ", parts) + ")";
  }

  private static FacadeResult<Void> checkIfMatch(
      String expectedIfMatch, String actualEtag, int actualRevision) {
    if (isBlank(expectedIfMatch)) {
      return fail(428, "PRECONDITION_REQUIRED", "缺少 If-Match 请求头", "If-Match", actualEtag);
    }
    String trimmed = expectedIfMatch.trim();
    if ("*".equals(trimmed)
        || trimmed.equals(actualEtag)
        || trimmed.equals(String.valueOf(actualRevision))) {
      return FacadeResult.success(null);
    }
    return fail(
        412,
        "REV_CONFLICT",
        "版本冲突：期望 " + trimmed + "，当前 " + actualEtag,
        "If-Match",
        actualEtag);
  }

  private static String computeAnswerHash(
      String questionId, List<PracticeElement> elements, List<PracticeRelation> relations) {
    StringBuilder sb = new StringBuilder();
    sb.append(questionId).append('|');
    for (PracticeElement e : elements) {
      sb.append(e.elementId())
          .append(':')
          .append(e.start16())
          .append('-')
          .append(e.end16())
          .append(':')
          .append(e.typeCode())
          .append(':')
          .append(e.quoteHash())
          .append(';');
    }
    sb.append('|');
    for (PracticeRelation r : relations) {
      sb.append(r.relationId()).append(':').append(r.kind()).append(':').append(r.expression()).append(';');
    }
    return sha256Hex(sb.toString());
  }

  private static boolean splitsSurrogatePair(String text, int offset) {
    if (offset <= 0 || offset >= text.length()) {
      return false;
    }
    return Character.isHighSurrogate(text.charAt(offset - 1))
        && Character.isLowSurrogate(text.charAt(offset));
  }

  private static String sha256Hex(String text) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
      StringBuilder hex = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        hex.append(Character.forDigit((b >> 4) & 0xF, 16));
        hex.append(Character.forDigit(b & 0xF, 16));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }

  private static <T> FacadeResult<T> fail(
      int status, String code, String message, String field, String expected) {
    return FacadeResult.failure(
        status, code, message, List.of(new InputOutcome.Detail(field, null, message, expected)), Map.of());
  }

  private static boolean isPastDeadline(PracticeReleaseRecord release, Instant now) {
    if (release == null || isBlank(release.deadlineAt())) {
      return false;
    }
    return !now.isBefore(Instant.parse(release.deadlineAt()));
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
