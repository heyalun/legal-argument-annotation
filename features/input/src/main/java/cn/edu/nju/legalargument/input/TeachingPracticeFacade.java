package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 教学侧 F10（练习发布与标准标注）与 F11（学生领取、独立作答与提交锁定）纯 Java 门面。
 *
 * <p>设计对齐：
 * <ul>
 *   <li>严格遵守两库与模块隔离（ISO-01~06）：无 Spring / HTTP / SQL / platform 依赖，仅复用
 *       {@link TextInterval} 与输入域 15 码唯一标签字典（{@link LabelDictionary}）；
 *   <li>标识沿用教学库 {@code V1__teaching_core.sql}：{@code standardSetId} 对应 {@code standard_set.set_rev}、
 *       {@code sRev} 对应 {@code standard.s_rev}、{@code releaseId} 对应 {@code release_batch.l_id}、
 *       {@code assignmentId} 对应 {@code assignment.d_id}、{@code attemptId} 对应 {@code attempt.a_id}；
 *   <li>坐标固定为 {@code REASONING_LOCAL}（裁判理由局部 UTF-16 半开区间 {@code [start16, end16)}），
 *       每条要素携带真实 64 位小写 SHA-256 {@code quoteHash}，与 F9 / F12 / F13 完全对齐。
 * </ul>
 */
public interface TeachingPracticeFacade {

  String COORDINATE_BASIS_REASONING_LOCAL = "REASONING_LOCAL";

  // ==================== 要素、关系与题目快照 ====================

  record PracticeElement(
      String elementId,
      int displayNo,
      int start16,
      int end16,
      String typeCode,
      String quoteHash,
      String quote,
      String reason) {}

  record PracticeOperand(String role, String kind, String id, int ordinal) {}

  record PracticeRelation(
      String relationId,
      String kind,
      int seq,
      String expression,
      List<PracticeOperand> operands) {}

  record PracticeQuestion(
      String questionId,
      String title,
      String docId,
      String dRev,
      String gRev,
      String prompt,
      TextInterval reasoningRange,
      String reasoningText,
      String contentHash) {}

  // ==================== F10：标准集与练习发布 ====================

  record StandardEntry(
      String sRev,
      String questionId,
      String contentHash,
      List<PracticeElement> elements,
      List<PracticeRelation> relations) {}

  record StandardSetRecord(
      String standardSetId,
      String classId,
      String title,
      String gRev,
      String coordinateBasis,
      boolean published,
      String publishedAt,
      String publishedBy,
      String createdBy,
      String createdAt,
      int revision,
      List<StandardEntry> standards) {

    public String etag() {
      return "\"" + revision + "\"";
    }
  }

  record CreateStandardSetRequest(
      String standardSetId,
      String classId,
      String title,
      String gRev,
      boolean publishImmediately,
      String createdBy,
      Instant createdAt,
      List<StandardEntryInput> standards) {}

  record StandardEntryInput(
      String sRev,
      String questionId,
      String reasoningText,
      List<ElementInput> elements,
      List<RelationInput> relations) {}

  record ElementInput(
      String elementId,
      int displayNo,
      int start16,
      int end16,
      String typeCode,
      String quoteHash,
      String reason) {}

  record RelationInput(
      String relationId,
      String kind,
      int seq,
      String expression,
      List<PracticeOperand> operands) {}

  /** F12/F13 计量参数（发布版本快照；只追加可选字段，缺省值见契约 comparisonParameters）。 */
  record ComparisonParameters(
      BigDecimal elementWeight,
      BigDecimal relationWeight,
      double alignmentScoreThreshold,
      int boundaryToleranceChars,
      List<String> countingGranularity) {
    public static final BigDecimal DEFAULT_ELEMENT_WEIGHT = new BigDecimal("0.60");
    public static final BigDecimal DEFAULT_RELATION_WEIGHT = new BigDecimal("0.40");
    public static final double DEFAULT_ALIGNMENT_SCORE_THRESHOLD = 0.50;
    public static final int DEFAULT_BOUNDARY_TOLERANCE_CHARS = 2;
    public static final List<String> DEFAULT_COUNTING_GRANULARITY =
        List.of("element", "relation");

    public ComparisonParameters {
      elementWeight = elementWeight == null ? DEFAULT_ELEMENT_WEIGHT : elementWeight;
      relationWeight = relationWeight == null ? DEFAULT_RELATION_WEIGHT : relationWeight;
      countingGranularity =
          countingGranularity == null
              ? DEFAULT_COUNTING_GRANULARITY
              : List.copyOf(countingGranularity);
    }

    public static ComparisonParameters defaults() {
      return new ComparisonParameters(
          DEFAULT_ELEMENT_WEIGHT,
          DEFAULT_RELATION_WEIGHT,
          DEFAULT_ALIGNMENT_SCORE_THRESHOLD,
          DEFAULT_BOUNDARY_TOLERANCE_CHARS,
          DEFAULT_COUNTING_GRANULARITY);
    }
  }

  record PracticeReleaseRecord(
      String releaseId,
      String classId,
      String title,
      String tRev,
      String gRev,
      String standardSetId,
      String attemptPolicyVersion,
      String attemptPolicy,
      int maxAttempts,
      String annotationScope,
      String deadlineAt,
      String coordinateBasis,
      boolean audienceSnapshotFixed,
      List<String> audienceStudentIds,
      List<PracticeQuestion> questions,
      String createdBy,
      String publishedAt,
      int revision,
      ComparisonParameters comparisonParameters) {

    public PracticeReleaseRecord {
      comparisonParameters =
          comparisonParameters == null ? ComparisonParameters.defaults() : comparisonParameters;
    }

    public PracticeReleaseRecord(
        String releaseId,
        String classId,
        String title,
        String tRev,
        String gRev,
        String standardSetId,
        String attemptPolicyVersion,
        String attemptPolicy,
        int maxAttempts,
        String annotationScope,
        String deadlineAt,
        String coordinateBasis,
        boolean audienceSnapshotFixed,
        List<String> audienceStudentIds,
        List<PracticeQuestion> questions,
        String createdBy,
        String publishedAt,
        int revision) {
      this(
          releaseId,
          classId,
          title,
          tRev,
          gRev,
          standardSetId,
          attemptPolicyVersion,
          attemptPolicy,
          maxAttempts,
          annotationScope,
          deadlineAt,
          coordinateBasis,
          audienceSnapshotFixed,
          audienceStudentIds,
          questions,
          createdBy,
          publishedAt,
          revision,
          ComparisonParameters.defaults());
    }

    public String etag() {
      return "\"" + revision + "\"";
    }

    /** 判断指定学生是否允许领取/查看本练习布置：有固定受众快照时仅快照内成员允许；历史无快照数据走兼容放行。 */
    public boolean allowsStudent(String studentId) {
      if (!audienceSnapshotFixed) {
        return true;
      }
      return studentId != null
          && audienceStudentIds != null
          && audienceStudentIds.contains(studentId.trim());
    }
  }

  record CreateReleaseRequest(
      String releaseId,
      String classId,
      String title,
      String tRev,
      String gRev,
      String standardSetId,
      String attemptPolicyVersion,
      String attemptPolicy,
      int maxAttempts,
      String annotationScope,
      String deadlineAt,
      List<String> audienceStudentIds,
      List<QuestionInput> questions,
      String createdBy,
      Instant publishedAt,
      ComparisonParameters comparisonParameters) {

    public CreateReleaseRequest {
      comparisonParameters =
          comparisonParameters == null ? ComparisonParameters.defaults() : comparisonParameters;
    }

    public CreateReleaseRequest(
        String releaseId,
        String classId,
        String title,
        String tRev,
        String gRev,
        String standardSetId,
        String attemptPolicyVersion,
        String attemptPolicy,
        int maxAttempts,
        String annotationScope,
        String deadlineAt,
        List<String> audienceStudentIds,
        List<QuestionInput> questions,
        String createdBy,
        Instant publishedAt) {
      this(
          releaseId,
          classId,
          title,
          tRev,
          gRev,
          standardSetId,
          attemptPolicyVersion,
          attemptPolicy,
          maxAttempts,
          annotationScope,
          deadlineAt,
          audienceStudentIds,
          questions,
          createdBy,
          publishedAt,
          ComparisonParameters.defaults());
    }
  }

  record QuestionInput(
      String questionId,
      String title,
      String docId,
      String dRev,
      String gRev,
      String prompt,
      TextInterval reasoningRange,
      String reasoningText) {}

  // ==================== F11：学生领取、作答草稿与提交锁定 ====================

  record AssignmentRecord(
      String assignmentId,
      String releaseId,
      String classId,
      String studentId,
      boolean active,
      String assignedAt) {}

  record AnswerRecord(
      String questionId,
      List<PracticeElement> elements,
      List<PracticeRelation> relations,
      String answerHash,
      String updatedAt) {}

  record AttemptRecord(
      String attemptId,
      String assignmentId,
      String releaseId,
      String classId,
      String studentId,
      int ordinal,
      boolean draft,
      String createdAt,
      String submittedAt,
      int revision,
      Map<String, AnswerRecord> answers) {

    public String etag() {
      return "\"" + revision + "\"";
    }
  }

  record SaveAnswerRequest(
      String attemptId,
      String questionId,
      String studentId,
      String expectedIfMatch,
      List<ElementInput> elements,
      List<RelationInput> relations,
      Instant updatedAt) {}

  record SubmitAttemptRequest(
      String attemptId,
      String studentId,
      String expectedIfMatch,
      Instant submittedAt) {}

  /** 教学练习运行态完整快照（用于教学库持久化与重启恢复，保留原 ID、修订号与序号）。 */
  record PracticeState(
      List<StandardSetRecord> standardSets,
      List<PracticeReleaseRecord> releases,
      List<AssignmentRecord> assignments,
      List<AttemptRecord> attempts,
      long sequence) {}

  // ==================== 门面操作 ====================

  InputPlatformFacade.FacadeResult<StandardSetRecord> createStandardSet(
      CreateStandardSetRequest request);

  InputPlatformFacade.FacadeResult<StandardSetRecord> publishStandardSet(
      String standardSetId, String operatorId, String expectedIfMatch, Instant publishedAt);

  Optional<StandardSetRecord> findStandardSet(String standardSetId);

  List<StandardSetRecord> listStandardSetsByClass(String classId);

  InputPlatformFacade.FacadeResult<PracticeReleaseRecord> createRelease(
      CreateReleaseRequest request);

  Optional<PracticeReleaseRecord> findRelease(String releaseId);

  List<PracticeReleaseRecord> listReleasesByClass(String classId);

  InputPlatformFacade.FacadeResult<AssignmentRecord> claimAssignment(
      String releaseId, String studentId, Instant assignedAt);

  Optional<AssignmentRecord> findAssignment(String assignmentId);

  Optional<AssignmentRecord> findAssignmentByReleaseAndStudent(String releaseId, String studentId);

  List<AssignmentRecord> listAssignmentsByRelease(String releaseId);

  InputPlatformFacade.FacadeResult<AttemptRecord> openOrGetDraftAttempt(
      String assignmentId, String studentId, Instant createdAt);

  InputPlatformFacade.FacadeResult<AttemptRecord> saveAnswer(SaveAnswerRequest request);

  InputPlatformFacade.FacadeResult<AttemptRecord> submitAttempt(SubmitAttemptRequest request);

  Optional<AttemptRecord> findAttempt(String attemptId);

  List<AttemptRecord> listAttemptsByAssignment(String assignmentId);

  /** 导出完整运行态快照，供平台写入教学库并在重启时无损恢复。 */
  PracticeState exportState();

  /** 从教学库快照整体恢复运行态（启动时调用；保留原 ID、修订号与序号）。 */
  void restoreState(PracticeState state);

  /** 清空内存态数据（仅用于测试隔离）。 */
  void reset();
}
