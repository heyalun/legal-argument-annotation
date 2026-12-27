package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 输入域面向平台联调的纯 Java 门面接口（对齐 {@code contracts/input/} v1.4 与 {@code contracts/platform/} v1.18）。
 *
 * <p>设计目标：
 * <ul>
 *   <li>供平台侧（{@code features/platform/}）在 HTTP 路由、鉴权、幂等与事务外壳内直接调用，无 Spring / HTTP / SQL 依赖；
 *   <li>覆盖指南导入与绑定、三类文书导入与固定、个人切割草稿与提交、切割一致性校验（及平台 {@code CutContext} 1:1 投影）、
 *       颗粒度争议升级（P-06）与统一切割版生成全链路；
 *   <li>所有拒绝场景严格映射至平台冻结错误码，且保证零副作用（不写入、不改变既有状态）。
 * </ul>
 */
public interface InputPlatformFacade {

  long MAX_GUIDE_SIZE_BYTES = 20L * 1024L * 1024L;
  int MAX_DOCUMENTS_PER_BATCH = 50;
  int MAX_PAGES_PER_DOCUMENT = 50;

  // ==================== 通用结果外壳 ====================

  /** 门面统一返回外壳：成功携带不可变结果数据，失败携带与平台一致的 HTTP 状态、唯一错误码及明细（零副作用）。 */
  record FacadeResult<T>(
      boolean ok,
      int httpStatus,
      String errorCode,
      String message,
      List<InputOutcome.Detail> details,
      T data,
      Map<String, Object> attributes) {

    public static <T> FacadeResult<T> success(T data) {
      return new FacadeResult<>(true, 200, null, null, List.of(), data, Map.of());
    }

    public static <T> FacadeResult<T> success(T data, Map<String, Object> attributes) {
      return new FacadeResult<>(
          true, 200, null, null, List.of(), data, attributes == null ? Map.of() : Map.copyOf(attributes));
    }

    public static <T> FacadeResult<T> failure(
        int httpStatus,
        String errorCode,
        String message,
        List<InputOutcome.Detail> details,
        Map<String, Object> attributes) {
      return new FacadeResult<>(
          false,
          httpStatus,
          errorCode,
          message,
          details == null ? List.of() : List.copyOf(details),
          null,
          attributes == null ? Map.of() : Map.copyOf(attributes));
    }
  }

  // ==================== 1. 指南导入与确认绑定 ====================

  enum GuideStatus {
    PENDING_CONFIRM,
    BOUND,
    SUPERSEDED
  }

  enum DuplicatePolicy {
    REJECT_OR_PROMPT,
    SAVE_AS_NEW,
    OVERWRITE,
    USE_EXISTING,
    SKIP
  }

  record GuideImportRequest(
      GuideParser.ExtractionMode extractionMode,
      String fileFormat,
      long sizeBytes,
      String coverText,
      String headerText,
      String fileName,
      String bodyText,
      String manualVersionOverride,
      String manualElementTypesSection,
      String manualRelationTypesSection,
      String manualDiagramSymbolsSection,
      List<GuideParser.CalibrationEntry> calibrationList,
      DuplicatePolicy duplicatePolicy,
      String operatorId,
      Instant importedAt) {}

  record GuideRecord(
      String gRev,
      String versionNumber,
      String title,
      GuideStatus status,
      String importedAtUtc,
      String boundAtUtc,
      String boundBy,
      String fileFingerprint,
      String fileFormat,
      GuideParser.ExtractionMode extractionMode,
      Map<String, String> sections,
      List<GuideParser.ValidationReportItem> reportItems,
      List<GuideParser.CalibrationEntry> calibrationList,
      boolean bindingBlocked,
      boolean autoRewriteGuide) {}

  /** 导入指南（PARSED / TEMPLATE_PASTE / MANUAL），执行格式/体积/三章节/编码冲突/同号覆盖分层校验。 */
  FacadeResult<GuideRecord> importGuide(GuideImportRequest request);

  /** 人工确认绑定指南版本（PENDING_CONFIRM → BOUND；供平台 T01 发布校验引用）。 */
  FacadeResult<GuideRecord> confirmBindGuide(String gRev, String operatorId, Instant confirmedAt);

  /** 按 gRev 查询指南版本记录。 */
  Optional<GuideRecord> findGuide(String gRev);

  /** Internal source for the bound revision. Never expose the import request or operator. */
  record GuideText(String coverText, String headerText, String bodyText) {}

  default Optional<GuideText> boundGuideText(String gRev) {
    return Optional.empty();
  }

  /** 列出已登记的全部指南版本（只读）。 */
  List<GuideRecord> listGuides();

  // ==================== 2. 文书导入、定位、固定与边界调整 ====================

  record DocumentImportRequest(
      String docId,
      String dRev,
      DocumentExtractor.DocumentType documentType,
      String fileFormat,
      boolean hasTextLayer,
      int batchFileCount,
      int pageCount,
      String fullText,
      TextInterval manualRangeOverride,
      DocumentExtractor.DocumentMetadata metadata,
      DuplicatePolicy duplicatePolicy,
      Instant importedAt) {}

  record DocumentImportView(
      DocumentExtractor.DocumentRevision revision,
      DocumentExtractor.LocateResult locateResult,
      DocumentExtractor.DedupDecision dedupDecision,
      boolean reusedExisting) {}

  /** 导入单份文书并执行格式/页数/批上限/自动或人工区间定位/caseNo 校验/去重与固定（产出初始 U 单元）。 */
  FacadeResult<DocumentImportView> importDocument(DocumentImportRequest request);

  /** 调整已固定文书的裁判理由边界，生成新 dRev 并留痕（BR-EX-04 / FR-F1-10）。 */
  FacadeResult<DocumentExtractor.DocumentRevision> adjustDocumentBoundary(
      String docId,
      String previousDRev,
      String newDRev,
      TextInterval newRange,
      String changeReason,
      Instant adjustedAt);

  /** 按复合键 (docId, dRev) 查询已固定文书版本。 */
  Optional<DocumentExtractor.DocumentRevision> findDocument(String docId, String dRev);

  /** 列出已固定文书版本的完整原文（供平台/下游同轴坐标切片与 EX-A5 校验）。 */
  Optional<String> findDocumentFullText(String docId, String dRev);

  /** 列出全部已固定文书版本（只读）。 */
  List<DocumentExtractor.DocumentRevision> listDocuments();

  // ==================== 3. 个人切割草稿、编辑与提交 ====================

  record InitPersonalCutRequest(
      String cRev,
      String workId,
      String docId,
      String dRev,
      String gRev,
      String ownerId) {}

  record CutMutationView(
      CutRevisionEditor.CutRevision revision,
      List<CutRevisionEditor.CutWarning> warnings) {}

  /** 基于已固定文书的初始 U 单元初始化个人切割草稿（对接平台 T01 生成的 PENDING_CUT 工作项）。 */
  FacadeResult<CutMutationView> initPersonalCut(InitPersonalCutRequest request);

  /** 拆分个人切割草稿的指定单元（FR-F3-02）。 */
  FacadeResult<CutMutationView> splitCut(String cRev, int ordinal, int splitOffset16);

  /** 合并个人切割草稿的连续单元（FR-F3-02）。 */
  FacadeResult<CutMutationView> mergeCut(String cRev, int fromOrdinal, int toOrdinal, String reason);

  /** 调整相邻两单元的分界点（R-CUT-06）。 */
  FacadeResult<CutMutationView> adjustCutBoundary(
      String cRev, int leftOrdinal, int newBoundary16, String reason);

  /** 为超长/过短或跨段单元补充保留理由（FR-F3-04 / R-CUT-08）。 */
  FacadeResult<CutMutationView> attachCutReason(
      String cRev, int ordinal, CutRevisionEditor.ReasonCode reasonCode, String reason);

  /** 提交个人切割版（提交后只读；若在首轮失败后重切补交则自动标记 recutPerformed=true）。 */
  FacadeResult<CutMutationView> submitPersonalCut(String cRev, Instant submittedAt);

  /** 按 cRev 查询切割版本。 */
  Optional<CutRevisionEditor.CutRevision> findCutRevision(String cRev);

  /** 查询工作项下的全部切割版本（只读）。 */
  List<CutRevisionEditor.CutRevision> listWorkCuts(String workId);

  // ==================== 4. 切割一致性校验与平台 CutContext 投影 ====================

  /** 对齐平台 states.json T03 三条放行路径与 T04 失败出口。 */
  enum RecommendedRoute {
    PASS_DIFF_RATE,
    PASS_SINGLE_RESULT,
    PASS_PROPORTION_DISPUTE,
    FAIL_T04
  }

  record VerifyCutRequest(
      String workId,
      String reportId,
      int toleranceChars,
      double diffThreshold) {}

  /**
   * 面向平台 {@code CutContext} 的 1:1 不可变快照投影。
   *
   * <p>平台在 T02→T03/T04 门禁判定时可直接按本快照回填 {@code CutContext}，无需在平台层重复计算差异率。
   */
  record CutVerificationSnapshot(
      String workId,
      int cutCount,
      Integer medianDenominator,
      Double diffRate,
      Double guideConsistency,
      double threshold,
      CutConsistencyEvaluator.Outcome outcome,
      RecommendedRoute recommendedRoute,
      int verifyRounds,
      boolean recutPerformed,
      boolean proportionDisputeRaised,
      String disputeReason,
      List<String> independentReportIds,
      String adjudicatorUnifiedCut,
      String adjudicatorBenchmarkCut,
      CutConsistencyEvaluator.CutReport latestReport) {}

  /** 对工作项当前各有效标注员最新提交的个人切割版执行一致性校验，产出平台 CutContext 投影。 */
  FacadeResult<CutVerificationSnapshot> verifyCutConsistency(VerifyCutRequest request);

  /** 查询工作项最新切割校验与争议升级快照。 */
  Optional<CutVerificationSnapshot> getCutVerificationSnapshot(String workId);

  // ==================== 5. 统一切割版与颗粒度争议升级 ====================

  /**
   * 统一切割版模式（严格区分一般统一版与争议基准切割，对齐 P-06 / platform NC-17 & NC-19）：
   * <ul>
   *   <li>{@code NORMAL_PASS}：常规校验通过（PASS_DIFF_RATE / PASS_SINGLE_RESULT）后确定统一切割版；
   *   <li>{@code ALIGNMENT_ONLY}：未升级争议时按四项原则定统一版（UNIFIED_BY_ADJUDICATOR），仅作对齐/重切基准，不得绕过差异率门禁；
   *   <li>{@code DISPUTE_BENCHMARK}：满足 P-06 门槛（≥2 轮独立有效 m>0 超阈值报告 + 已重切）正式升级颗粒度争议并确认基准切割（基准切割即统一切割版）。
   * </ul>
   */
  enum UnifiedCutMode {
    NORMAL_PASS,
    ALIGNMENT_ONLY,
    DISPUTE_BENCHMARK
  }

  record BuildUnifiedCutRequest(
      String cRev,
      String workId,
      String adjudicatorId,
      String baseCutCRev,
      List<String> sourceCRevs,
      List<String> principlesApplied,
      UnifiedCutMode mode,
      String disputeReason,
      Instant createdAt) {}

  record UnifiedCutView(
      CutRevisionEditor.CutRevision unifiedCut,
      CutVerificationSnapshot verificationSnapshot) {}

  /** 生成统一切割版（按 mode 强制校对 P-06 门槛，避免未升级争议绕过差异率放行）。 */
  FacadeResult<UnifiedCutView> buildUnifiedCut(BuildUnifiedCutRequest request);

  /** 查询工作项当前已确认的统一切割版（普通通过或正式争议基准）。 */
  Optional<CutRevisionEditor.CutRevision> findUnifiedCut(String workId);

  /**
   * 面向平台 {@code PropositionBinding} 绑定适配层的局部化切割投影（issue #62）。
   *
   * <p>保证 {@code cutUnits} 均已按 {@code reasoningRange.start16} 恰好转换一次至裁判理由局部 UTF-16 半开区间
   * {@code [0, reasoningText.length())}，并显式声明 {@code coordinateBasis = REASONING_LOCAL}。
   */
  record PropositionBindingCutPayload(
      String workId,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      String documentContentHash,
      TextInterval reasoningRange,
      String reasoningText,
      CutRevisionEditor.CoordinateBasis coordinateBasis,
      List<CutRevisionEditor.CutUnit> cutUnits) {}

  /** 导出工作项已确认统一切割版的理由局部坐标投影，供平台构建 {@code PropositionBinding}。 */
  FacadeResult<PropositionBindingCutPayload> exportUnifiedCutForBinding(String workId);
}
