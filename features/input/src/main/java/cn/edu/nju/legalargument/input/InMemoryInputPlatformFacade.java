package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * {@link InputPlatformFacade} 的纯 Java 内存参考实现。
 *
 * <p>严格遵守模块边界（ISO-05/06）：仅依赖 {@code java.*} 与 {@code argument-core}，无 Spring / HTTP / SQL 依赖。
 * 平台侧可直接将本实现（或后续数据库适配器）注入控制器完成 {@code POST /guides/import}、
 * {@code POST /documents/import} 与 {@code PENDING_CUT → CUT_VERIFYING → CUT_ALIGNING → PENDING_ELEMENT_ANNOTATION}
 * 全链路联调。
 */
public final class InMemoryInputPlatformFacade implements InputPlatformFacade {

  private static final Set<String> GUIDE_FORMATS = Set.of("PDF", "DOCX", "MD");
  private static final Set<String> DOCUMENT_FORMATS = Set.of("PDF", "DOCX", "TXT");

  private final Map<String, GuideText> guideTexts = new LinkedHashMap<>();

  @Override
  public synchronized Optional<GuideText> boundGuideText(String gRev) {
    GuideRecord guide = guidesByRev.get(gRev);
    return guide != null && guide.status() == GuideStatus.BOUND
        ? Optional.ofNullable(guideTexts.get(gRev)) : Optional.empty();
  }

  private final Map<String, GuideRecord> guidesByRev = new LinkedHashMap<>();
  private final Map<String, GuideRecord> guidesByVersion = new LinkedHashMap<>();

  private final Map<String, DocumentExtractor.DocumentRevision> docsByKey = new LinkedHashMap<>();
  private final Map<String, String> docFullTextsByKey = new LinkedHashMap<>();

  private final Map<String, CutRevisionEditor.CutRevision> cutsByRev = new LinkedHashMap<>();
  private final Map<String, String> cutDocKeyByRev = new LinkedHashMap<>();
  private final Map<String, WorkCutState> workCutStates = new LinkedHashMap<>();

  // ==================== 1. 指南导入与确认绑定 ====================

  @Override
  public synchronized FacadeResult<GuideRecord> importGuide(GuideImportRequest req) {
    if (req == null) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "指南导入请求不能为空",
          List.of(new InputOutcome.Detail("request", null, "请求不能为空", "GuideImportRequest")),
          Map.of());
    }

    GuideParser.ExtractionMode mode =
        req.extractionMode() == null ? GuideParser.ExtractionMode.PARSED : req.extractionMode();

    if (mode == GuideParser.ExtractionMode.PARSED) {
      if (req.sizeBytes() > MAX_GUIDE_SIZE_BYTES) {
        return FacadeResult.failure(
            413,
            "FILE_TOO_LARGE",
            "指南文件体积超过 20MB 上限（SR-F1-01）",
            List.of(new InputOutcome.Detail("sizeBytes", null, "文件超过 20MB 上限", "<= 20971520")),
            Map.of("maxBytes", MAX_GUIDE_SIZE_BYTES));
      }
      String fmt = normalizeUpper(req.fileFormat());
      if (!GUIDE_FORMATS.contains(fmt)) {
        return FacadeResult.failure(
            422,
            "FORMAT_UNSUPPORTED",
            "不支持的指南文件格式：" + req.fileFormat(),
            List.of(new InputOutcome.Detail("fileFormat", null, "指南格式不受支持", "PDF | DOCX | MD")),
            Map.of("supported", List.of("PDF", "DOCX", "MD")));
      }
    }

    Instant importedAt = req.importedAt() == null ? Instant.now() : req.importedAt();
    GuideParser.GuideRevisionDraft draft =
        switch (mode) {
          case PARSED ->
              GuideParser.parseText(
                  req.coverText(),
                  req.headerText(),
                  req.fileName(),
                  req.bodyText(),
                  normalizeUpper(req.fileFormat()),
                  req.manualVersionOverride(),
                  importedAt);
          case TEMPLATE_PASTE ->
              GuideParser.fromTemplatePaste(
                  req.coverText(),
                  req.bodyText(),
                  req.manualVersionOverride(),
                  req.calibrationList(),
                  importedAt);
          case MANUAL ->
              GuideParser.fromManualEntry(
                  req.coverText(),
                  req.manualVersionOverride(),
                  req.manualElementTypesSection(),
                  req.manualRelationTypesSection(),
                  req.manualDiagramSymbolsSection(),
                  req.calibrationList(),
                  importedAt);
        };

    // 阻断项校验：缺版本号 / 缺必需章节 / 语义冲突（如 GM-C）
    if (draft.bindingBlocked()) {
      List<InputOutcome.Detail> details = new ArrayList<>();
      for (GuideParser.ValidationReportItem item : draft.reportItems()) {
        if (item.blocking()) {
          details.add(
              new InputOutcome.Detail(
                  item.location(), item.code(), item.message(), item.suggestedFix()));
        }
      }
      boolean semanticInvalid =
          draft.reportItems().stream()
              .anyMatch(
                  i ->
                      i.blocking()
                          && i.category() == GuideParser.ReportCategory.SEMANTIC_CONFLICT);
      String errorCode = semanticInvalid ? "INVALID_OPERAND" : "VALIDATION_FAILED";
      return FacadeResult.failure(
          422,
          errorCode,
          "指南解析校验未通过，已阻断绑定（零写入）",
          details,
          Map.of("reportItems", draft.reportItems(), "autoRewriteGuide", false));
    }

    // 同版本号覆盖分层守卫（NC-IN-07 未绑定 422 / NC-IN-18 已绑定 409）
    DuplicatePolicy policy =
        req.duplicatePolicy() == null ? DuplicatePolicy.REJECT_OR_PROMPT : req.duplicatePolicy();
    GuideRecord existing = guidesByVersion.get(draft.versionNumber());
    String targetGRev = draft.gRev();
    if (existing != null) {
      if (existing.status() == GuideStatus.BOUND) {
        if (policy == DuplicatePolicy.OVERWRITE) {
          return FacadeResult.failure(
              409,
              "STAGE_CLOSED",
              "已绑定指南版本不可同号覆盖（NC-IN-18），请另存为新版本",
              List.of(
                  new InputOutcome.Detail(
                      "versionNumber",
                      existing.gRev(),
                      "已绑定（已投入任务/已固定）的指南版本禁止同号覆盖",
                      "另存为新版本")),
              Map.of(
                  "existingVersionKept",
                  true,
                  "mustOffer",
                  List.of("另存为新版本")));
        }
        if (policy != DuplicatePolicy.SAVE_AS_NEW) {
          return FacadeResult.failure(
              409,
              "STAGE_CLOSED",
              "同版本号指南已绑定，须显式另存为新版本",
              List.of(
                  new InputOutcome.Detail(
                      "versionNumber", existing.gRev(), "版本号冲突且既有版本已绑定", "SAVE_AS_NEW")),
              Map.of("existingVersionKept", true, "mustOffer", List.of("另存为新版本")));
        }
        targetGRev = nextUniqueGuideRev(draft.gRev());
      } else {
        // 未绑定版本同号冲突（NC-IN-07）
        if (policy == DuplicatePolicy.REJECT_OR_PROMPT) {
          return FacadeResult.failure(
              422,
              "VALIDATION_FAILED",
              "存在同版本号待确认指南，请选择另存为新版本或显式覆盖（NC-IN-07）",
              List.of(
                  new InputOutcome.Detail(
                      "versionNumber",
                      existing.gRev(),
                      "未绑定指南版本号重复，默认另存为新版本",
                      "SAVE_AS_NEW | OVERWRITE")),
              Map.of(
                  "existingVersionKept",
                  true,
                  "defaultAction",
                  "SAVE_AS_NEW",
                  "mustOffer",
                  List.of("另存为新版本（默认）", "覆盖")));
        }
        if (policy == DuplicatePolicy.SAVE_AS_NEW) {
          targetGRev = nextUniqueGuideRev(draft.gRev());
        }
        // OVERWRITE 未绑定版本允许替换原 gRev
      }
    }

    GuideRecord record =
        new GuideRecord(
            targetGRev,
            draft.versionNumber(),
            draft.title(),
            GuideStatus.PENDING_CONFIRM,
            draft.importedAtUtc(),
            null,
            null,
            draft.fileFingerprint(),
            draft.fileFormat(),
            draft.extractionMode(),
            draft.sections(),
            draft.reportItems(),
            draft.calibrationList(),
            false,
            false);

    guideTexts.put(targetGRev, new GuideText(req.coverText(), req.headerText(), req.bodyText()));
    guidesByRev.put(targetGRev, record);
    if (existing == null || policy == DuplicatePolicy.OVERWRITE) {
      guidesByVersion.put(record.versionNumber(), record);
    }

    boolean hasCodeConflict =
        draft.reportItems().stream()
            .anyMatch(i -> i.category() == GuideParser.ReportCategory.CODE_CONFLICT);
    return FacadeResult.success(
        record,
        Map.of(
            "bindingState",
            "PENDING_CONFIRM",
            "hasCodeConflict",
            hasCodeConflict,
            "autoRewriteGuide",
            false));
  }

  @Override
  public synchronized FacadeResult<GuideRecord> confirmBindGuide(
      String gRev, String operatorId, Instant confirmedAt) {
    if (isBlank(gRev)) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "gRev 不能为空",
          List.of(new InputOutcome.Detail("gRev", null, "指南版本 ID 必填", "非空字符串")),
          Map.of());
    }
    GuideRecord existing = guidesByRev.get(gRev);
    if (existing == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "指南版本不存在：" + gRev,
          List.of(new InputOutcome.Detail("gRev", gRev, "未找到指南版本", "已导入的 gRev")),
          Map.of());
    }
    if (existing.status() == GuideStatus.BOUND) {
      return FacadeResult.success(existing, Map.of("alreadyBound", true));
    }
    if (existing.status() == GuideStatus.SUPERSEDED) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "已替代的历史指南版本不可重新绑定",
          List.of(new InputOutcome.Detail("status", gRev, "历史版本只读", "PENDING_CONFIRM")),
          Map.of());
    }

    Instant boundAt = confirmedAt == null ? Instant.now() : confirmedAt;
    GuideRecord bound =
        new GuideRecord(
            existing.gRev(),
            existing.versionNumber(),
            existing.title(),
            GuideStatus.BOUND,
            existing.importedAtUtc(),
            boundAt.toString(),
            isBlank(operatorId) ? "system" : operatorId,
            existing.fileFingerprint(),
            existing.fileFormat(),
            existing.extractionMode(),
            existing.sections(),
            existing.reportItems(),
            existing.calibrationList(),
            false,
            false);
    guidesByRev.put(gRev, bound);
    guidesByVersion.put(bound.versionNumber(), bound);
    return FacadeResult.success(bound, Map.of("status", "BOUND"));
  }

  @Override
  public synchronized Optional<GuideRecord> findGuide(String gRev) {
    return Optional.ofNullable(guidesByRev.get(gRev));
  }

  @Override
  public synchronized List<GuideRecord> listGuides() {
    return List.copyOf(guidesByRev.values());
  }

  // ==================== 2. 文书导入、定位、固定与边界调整 ====================

  @Override
  public synchronized FacadeResult<DocumentImportView> importDocument(DocumentImportRequest req) {
    if (req == null || req.documentType() == null) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "文书导入请求与文书类型不能为空",
          List.of(new InputOutcome.Detail("documentType", null, "文书类型必填", "ORDINARY_JUDGMENT | GUIDANCE_CASE | REFERENCE_CASE")),
          Map.of());
    }

    String fmt = normalizeUpper(req.fileFormat());
    if (!DOCUMENT_FORMATS.contains(fmt)) {
      return FacadeResult.failure(
          422,
          "FORMAT_UNSUPPORTED",
          "不支持的文书格式：" + req.fileFormat(),
          List.of(new InputOutcome.Detail("fileFormat", null, "文书格式不受支持", "PDF | DOCX | TXT")),
          Map.of());
    }
    if ("PDF".equals(fmt) && !req.hasTextLayer()) {
      return FacadeResult.failure(
          422,
          "FORMAT_UNSUPPORTED",
          "扫描件 PDF 不含文本层，暂不支持导入（NC-IN-09）",
          List.of(new InputOutcome.Detail("hasTextLayer", null, "PDF 必须包含可提取文本层", "true")),
          Map.of());
    }
    if (req.batchFileCount() < 1 || req.batchFileCount() > MAX_DOCUMENTS_PER_BATCH) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "单批文书导入数量须在 1~50 份之间（PR-07 / NC-IN-10）",
          List.of(new InputOutcome.Detail("batchFileCount", null, "批量文件数越界", "1..50")),
          Map.of());
    }
    if (req.pageCount() < 1 || req.pageCount() > MAX_PAGES_PER_DOCUMENT) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "单份文书页数超过 50 页上限（PR-07）",
          List.of(new InputOutcome.Detail("pageCount", null, "页数越界", "1..50")),
          Map.of());
    }
    if (req.fullText() == null || req.fullText().isBlank()) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "文书原文为空，请检查文件内容或改用粘贴原文",
          List.of(new InputOutcome.Detail("fullText", null, "原文不能为空", "非空 UTF-8 文本")),
          Map.of("candidateKept", true));
    }

    // 1. 元数据与 caseNo 业务主键校验（I-04）
    InputOutcome metaCheck = DocumentExtractor.validateMetadata(req.metadata());
    if (metaCheck.httpStatus() != 200) {
      return FacadeResult.failure(
          metaCheck.httpStatus(),
          metaCheck.errorCode(),
          "文书元数据或 caseNo 校验未通过，候选已保留",
          metaCheck.details(),
          metaCheck.attributes());
    }

    // 2. 自动定位或使用人工框选区间
    DocumentExtractor.LocateResult locate =
        DocumentExtractor.locateReasoningRange(req.documentType(), req.fullText());
    TextInterval confirmedRange = req.manualRangeOverride();
    if (confirmedRange == null) {
      if (locate.status() != DocumentExtractor.LocateStatus.LOCATED) {
        return FacadeResult.failure(
            422,
            "VALIDATION_FAILED",
            locate.message(),
            List.of(
                new InputOutcome.Detail(
                    "reasoningRange", null, locate.message(), "请通过 manualRangeOverride 提供人工框选区间")),
            Map.of(
                "locateStatus",
                locate.status().name(),
                "candidates",
                locate.candidates(),
                "candidateKept",
                true));
      }
      confirmedRange = locate.candidates().get(0).interval();
    } else {
      if (confirmedRange.length16() <= 0 || confirmedRange.end16() > req.fullText().length()) {
        return FacadeResult.failure(
            422,
            "INVALID_OPERAND",
            "人工框选的裁判理由区间越界或为空（NC-IN-11）",
            List.of(
                new InputOutcome.Detail(
                    "manualRangeOverride",
                    null,
                    "区间必须满足 0 <= start16 < end16 <= fullText.length()",
                    "[0, " + req.fullText().length() + ")")),
            Map.of("candidateKept", true));
      }
      if (isSurrogateSplit(req.fullText(), confirmedRange.start16())
          || isSurrogateSplit(req.fullText(), confirmedRange.end16())) {
        return FacadeResult.failure(
            422,
            "INVALID_OPERAND",
            "区间坐标不得截断 UTF-16 代理对",
            List.of(new InputOutcome.Detail("manualRangeOverride", null, "截断 UTF-16 代理对", "合法字符边界")),
            Map.of("candidateKept", true));
      }
    }

    // 3. 按 caseNoPolicy 执行去重检查（跨类型不去重；同类型同 caseNo 区分同内容与不同内容）
    String contentHash = GuideParser.sha256Hex(req.fullText());
    DocumentExtractor.DedupDecision dedup =
        DocumentExtractor.checkDuplicate(
            req.documentType(),
            req.metadata().caseNo(),
            contentHash,
            List.copyOf(docsByKey.values()));

    DuplicatePolicy policy =
        req.duplicatePolicy() == null ? DuplicatePolicy.REJECT_OR_PROMPT : req.duplicatePolicy();

    if (dedup.outcome() == DocumentExtractor.DedupOutcome.SAME_CONTENT_DUPLICATE) {
      if (policy == DuplicatePolicy.USE_EXISTING || policy == DuplicatePolicy.SKIP) {
        DocumentExtractor.DocumentRevision existingRev =
            docsByKey.get(docKey(dedup.existingDocId(), dedup.existingDRev()));
        return FacadeResult.success(
            new DocumentImportView(existingRev, locate, dedup, true),
            Map.of("dedupOutcome", dedup.outcome().name(), "reusedExisting", true));
      }
      if (policy == DuplicatePolicy.REJECT_OR_PROMPT) {
        return FacadeResult.failure(
            409,
            "STAGE_CLOSED",
            "同类型同案号且内容一致的文书已存在，可选用已有版本或跳过",
            List.of(
                new InputOutcome.Detail(
                    "caseNo", dedup.existingDocId(), "同内容重复文书", "USE_EXISTING | SKIP")),
            Map.of(
                "dedupOutcome",
                dedup.outcome().name(),
                "existingDocId",
                dedup.existingDocId(),
                "existingDRev",
                dedup.existingDRev(),
                "mustOffer",
                dedup.mustOffer(),
                "defaultAction",
                dedup.defaultAction()));
      }
    } else if (dedup.outcome() == DocumentExtractor.DedupOutcome.DIFFERENT_CONTENT_DUPLICATE
        && policy == DuplicatePolicy.REJECT_OR_PROMPT) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "同类型同案号但内容不同，默认另存为新版本（caseNoPolicy）",
          List.of(
              new InputOutcome.Detail(
                  "caseNo",
                  dedup.existingDocId(),
                  "不同内容重复文书，请确认跳过/覆盖/另存为新版本",
                  "SAVE_AS_NEW | SKIP | OVERWRITE")),
          Map.of(
              "dedupOutcome",
              dedup.outcome().name(),
              "existingDocId",
              dedup.existingDocId(),
              "existingDRev",
              dedup.existingDRev(),
              "mustOffer",
              dedup.mustOffer(),
              "defaultAction",
              dedup.defaultAction()));
    }

    String docId = isBlank(req.docId()) ? "doc_" + (docsByKey.size() + 1) : req.docId().trim();
    String dRev = isBlank(req.dRev()) ? "dRev-" + (docsByKey.size() + 1) : req.dRev().trim();
    if (docsByKey.containsKey(docKey(docId, dRev)) && policy != DuplicatePolicy.OVERWRITE) {
      dRev = nextUniqueDRev(docId, dRev);
    }

    DocumentExtractor.DocumentRevision fixed =
        DocumentExtractor.confirmAndFix(
            docId,
            dRev,
            req.fullText(),
            confirmedRange,
            req.metadata(),
            req.importedAt() == null ? Instant.now() : req.importedAt(),
            null);

    String key = docKey(fixed.docId(), fixed.dRev());
    docsByKey.put(key, fixed);
    docFullTextsByKey.put(key, req.fullText());

    return FacadeResult.success(
        new DocumentImportView(fixed, locate, dedup, false),
        Map.of("dedupOutcome", dedup.outcome().name(), "initialUnitCount", fixed.initialUnits().size()));
  }

  @Override
  public synchronized FacadeResult<DocumentExtractor.DocumentRevision> adjustDocumentBoundary(
      String docId,
      String previousDRev,
      String newDRev,
      TextInterval newRange,
      String changeReason,
      Instant adjustedAt) {
    String oldKey = docKey(docId, previousDRev);
    DocumentExtractor.DocumentRevision previous = docsByKey.get(oldKey);
    String fullText = docFullTextsByKey.get(oldKey);
    if (previous == null || fullText == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "文书版本不存在：" + docId + "/" + previousDRev,
          List.of(new InputOutcome.Detail("dRev", previousDRev, "未找到文书版本", "已固定 dRev")),
          Map.of());
    }
    if (isBlank(changeReason)) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "边界调整必须留痕记录原因（BR-EX-04）",
          List.of(new InputOutcome.Detail("changeReason", previousDRev, "变更原因必填", "非空字符串")),
          Map.of());
    }
    if (newRange == null || newRange.length16() <= 0 || newRange.end16() > fullText.length()) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "新裁判理由区间越界或为空",
          List.of(new InputOutcome.Detail("newRange", previousDRev, "区间越界", "[0, " + fullText.length() + ")")),
          Map.of());
    }
    if (isSurrogateSplit(fullText, newRange.start16())
        || isSurrogateSplit(fullText, newRange.end16())) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "新区间坐标不得截断 UTF-16 代理对",
          List.of(new InputOutcome.Detail("newRange", previousDRev, "截断 UTF-16 代理对", "合法边界")),
          Map.of());
    }
    String targetDRev = isBlank(newDRev) ? nextUniqueDRev(docId, previousDRev) : newDRev.trim();
    DocumentExtractor.DocumentRevision updated =
        DocumentExtractor.adjustBoundary(
            previous, targetDRev, fullText, newRange, changeReason, adjustedAt);
    String newKey = docKey(updated.docId(), updated.dRev());
    docsByKey.put(newKey, updated);
    docFullTextsByKey.put(newKey, fullText);
    return FacadeResult.success(updated, Map.of("previousDRev", previousDRev, "newDRev", updated.dRev()));
  }

  @Override
  public synchronized Optional<DocumentExtractor.DocumentRevision> findDocument(
      String docId, String dRev) {
    return Optional.ofNullable(docsByKey.get(docKey(docId, dRev)));
  }

  @Override
  public synchronized Optional<String> findDocumentFullText(String docId, String dRev) {
    return Optional.ofNullable(docFullTextsByKey.get(docKey(docId, dRev)));
  }

  @Override
  public synchronized List<DocumentExtractor.DocumentRevision> listDocuments() {
    return List.copyOf(docsByKey.values());
  }

  // ==================== 3. 个人切割草稿、编辑与提交 ====================

  @Override
  public synchronized FacadeResult<CutMutationView> initPersonalCut(InitPersonalCutRequest req) {
    if (req == null
        || isBlank(req.cRev())
        || isBlank(req.workId())
        || isBlank(req.docId())
        || isBlank(req.dRev())
        || isBlank(req.gRev())
        || isBlank(req.ownerId())) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "初始化个人切割草稿缺少必填标识（cRev/workId/docId/dRev/gRev/ownerId）",
          List.of(new InputOutcome.Detail("request", null, "关键标识不得为空", "完整 InitPersonalCutRequest")),
          Map.of());
    }
    if (cutsByRev.containsKey(req.cRev())) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "切割版本已存在：" + req.cRev(),
          List.of(new InputOutcome.Detail("cRev", req.cRev(), "cRev 不可重复创建", "新 cRev")),
          Map.of());
    }
    String key = docKey(req.docId(), req.dRev());
    DocumentExtractor.DocumentRevision doc = docsByKey.get(key);
    if (doc == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "未找到已固定文书版本：" + req.docId() + "/" + req.dRev(),
          List.of(new InputOutcome.Detail("dRev", req.dRev(), "文书版本不存在", "已固定 dRev")),
          Map.of());
    }

    CutRevisionEditor.CutRevision draft =
        CutRevisionEditor.createPersonalDraft(
            req.cRev().trim(),
            req.workId().trim(),
            doc.dRev(),
            req.gRev().trim(),
            req.ownerId().trim(),
            doc.reasoningInterval(),
            doc.initialUnits());

    cutsByRev.put(draft.cRev(), draft);
    cutDocKeyByRev.put(draft.cRev(), key);
    workCutStates
        .computeIfAbsent(draft.workId(), WorkCutState::new)
        .allCRevs
        .add(draft.cRev());

    return FacadeResult.success(
        new CutMutationView(draft, CutRevisionEditor.inspectWarnings(draft)));
  }

  @Override
  public synchronized FacadeResult<CutMutationView> splitCut(
      String cRev, int ordinal, int splitOffset16) {
    return mutateCut(
        cRev, (rev, fullText) -> CutRevisionEditor.split(rev, fullText, ordinal, splitOffset16));
  }

  @Override
  public synchronized FacadeResult<CutMutationView> mergeCut(
      String cRev, int fromOrdinal, int toOrdinal, String reason) {
    return mutateCut(
        cRev, (rev, fullText) -> CutRevisionEditor.merge(rev, fullText, fromOrdinal, toOrdinal, reason));
  }

  @Override
  public synchronized FacadeResult<CutMutationView> adjustCutBoundary(
      String cRev, int leftOrdinal, int newBoundary16, String reason) {
    return mutateCut(
        cRev,
        (rev, fullText) ->
            CutRevisionEditor.adjustBoundary(rev, fullText, leftOrdinal, newBoundary16, reason));
  }

  @Override
  public synchronized FacadeResult<CutMutationView> attachCutReason(
      String cRev, int ordinal, CutRevisionEditor.ReasonCode reasonCode, String reason) {
    return mutateCut(
        cRev, (rev, fullText) -> CutRevisionEditor.attachReason(rev, ordinal, reasonCode, reason));
  }

  @Override
  public synchronized FacadeResult<CutMutationView> submitPersonalCut(
      String cRev, Instant submittedAt) {
    CutRevisionEditor.CutRevision existing = cutsByRev.get(cRev);
    if (existing == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "切割版本不存在：" + cRev,
          List.of(new InputOutcome.Detail("cRev", cRev, "未找到切割版本", "已有 cRev")),
          Map.of());
    }
    if (existing.submitted()) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "该切割版本已提交，只读不可重复提交（请新建切割版本重切）",
          List.of(new InputOutcome.Detail("cRev", cRev, "已提交切割版只读", "未提交草稿")),
          Map.of());
    }

    CutRevisionEditor.CutRevision submitted =
        CutRevisionEditor.submitPersonal(existing, submittedAt == null ? Instant.now() : submittedAt);
    cutsByRev.put(cRev, submitted);

    WorkCutState ws = workCutStates.computeIfAbsent(submitted.workId(), WorkCutState::new);
    // 若该工作项已有过失败校验轮次，再提交新的个人切割版视为「已尝试重切」（P-06 recutPerformed）
    if (!ws.independentOverThresholdReportIds.isEmpty()) {
      ws.recutPerformed = true;
    }
    ws.latestSubmittedCRevByOwner.put(submitted.ownerId(), submitted.cRev());
    ws.submittedHistory.add(submitted.cRev());

    return FacadeResult.success(
        new CutMutationView(submitted, CutRevisionEditor.inspectWarnings(submitted)),
        Map.of("recutPerformed", ws.recutPerformed, "submittedOwners", ws.latestSubmittedCRevByOwner.size()));
  }

  @Override
  public synchronized Optional<CutRevisionEditor.CutRevision> findCutRevision(String cRev) {
    return Optional.ofNullable(cutsByRev.get(cRev));
  }

  @Override
  public synchronized List<CutRevisionEditor.CutRevision> listWorkCuts(String workId) {
    WorkCutState ws = workCutStates.get(workId);
    if (ws == null) {
      return List.of();
    }
    List<CutRevisionEditor.CutRevision> out = new ArrayList<>();
    for (String cRev : ws.allCRevs) {
      CutRevisionEditor.CutRevision rev = cutsByRev.get(cRev);
      if (rev != null) {
        out.add(rev);
      }
    }
    return List.copyOf(out);
  }

  // ==================== 4. 切割一致性校验与平台 CutContext 投影 ====================

  @Override
  public synchronized FacadeResult<CutVerificationSnapshot> verifyCutConsistency(
      VerifyCutRequest req) {
    if (req == null || isBlank(req.workId()) || isBlank(req.reportId())) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "workId 与 reportId 不能为空",
          List.of(new InputOutcome.Detail("request", null, "必填参数缺失", "workId + reportId")),
          Map.of());
    }
    if (req.toleranceChars() < 0 || req.toleranceChars() > 10) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "容差必须位于 [0, 10] 代码单元",
          List.of(new InputOutcome.Detail("toleranceChars", req.workId(), "容差越界", "0..10")),
          Map.of());
    }
    if (!Double.isFinite(req.diffThreshold())
        || req.diffThreshold() < 0.05
        || req.diffThreshold() > 0.30) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "切割差异率阈值必须位于 [0.05, 0.30]",
          List.of(new InputOutcome.Detail("diffThreshold", req.workId(), "阈值越界", "0.05..0.30")),
          Map.of());
    }

    WorkCutState ws = workCutStates.get(req.workId());
    if (ws == null || ws.latestSubmittedCRevByOwner.isEmpty()) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "当前工作项尚无已提交的个人切割结果，无法发起一致性校验",
          List.of(new InputOutcome.Detail("workId", req.workId(), "缺少已提交切割结果", ">= 1 份合法切割")),
          Map.of());
    }

    // 同一 reportId 幂等重放：直接返回既有快照，不重复累计轮次（platform v1.3 / P-06）
    CutVerificationSnapshot cached = ws.reportSnapshotsById.get(req.reportId().trim());
    if (cached != null) {
      return FacadeResult.success(cached, Map.of("idempotentReplay", true));
    }

    List<CutRevisionEditor.CutRevision> activeSubmissions =
        ws.latestSubmittedCRevByOwner.values().stream()
            .map(cutsByRev::get)
            .filter(r -> r != null)
            .sorted(Comparator.comparing(CutRevisionEditor.CutRevision::ownerId))
            .toList();

    int cutCount = activeSubmissions.size();
    CutConsistencyEvaluator.CutReport report;
    RecommendedRoute route;
    Integer medianDenominator;

    if (cutCount == 1) {
      List<Integer> cuts = activeSubmissions.get(0).internalCutOffsets();
      report =
          CutConsistencyEvaluator.evaluateSingle(
              req.reportId().trim(), cuts, req.diffThreshold());
      medianDenominator = (int) Math.round(report.medianBoundaryCount());
      route =
          report.outcome() == CutConsistencyEvaluator.Outcome.PASS
              ? RecommendedRoute.PASS_SINGLE_RESULT
              : RecommendedRoute.FAIL_T04;
    } else {
      // 两份直接 evaluatePair；三份及以上取两两比较中差异率最严格的一对（先判 m=0 失败）
      report = evaluateMulti(req.reportId().trim(), activeSubmissions, req.toleranceChars(), req.diffThreshold());
      medianDenominator =
          report.medianBoundaryCount() == 0.0
              ? 0
              : (int) Math.round(report.medianBoundaryCount());
      route =
          report.outcome() == CutConsistencyEvaluator.Outcome.PASS
              ? RecommendedRoute.PASS_DIFF_RATE
              : RecommendedRoute.FAIL_T04;
    }

    // 仅独立、有效且 m > 0 的超阈值报告计入 P-06 争议升级轮次（m=0 报告绝不计入）
    if (report.isValidOverThresholdRound()) {
      ws.independentOverThresholdReportIds.add(report.reportId());
    }

    CutVerificationSnapshot snapshot =
        buildSnapshot(ws, cutCount, medianDenominator, req.diffThreshold(), report, route);
    ws.latestSnapshot = snapshot;
    ws.reportSnapshotsById.put(report.reportId(), snapshot);

    return FacadeResult.success(
        snapshot,
        Map.of(
            "recommendedRoute",
            snapshot.recommendedRoute().name(),
            "verifyRounds",
            snapshot.verifyRounds()));
  }

  @Override
  public synchronized Optional<CutVerificationSnapshot> getCutVerificationSnapshot(String workId) {
    WorkCutState ws = workCutStates.get(workId);
    return ws == null ? Optional.empty() : Optional.ofNullable(ws.latestSnapshot);
  }

  // ==================== 5. 统一切割版与颗粒度争议升级 ====================

  @Override
  public synchronized FacadeResult<UnifiedCutView> buildUnifiedCut(BuildUnifiedCutRequest req) {
    if (req == null
        || isBlank(req.cRev())
        || isBlank(req.workId())
        || isBlank(req.adjudicatorId())
        || isBlank(req.baseCutCRev())
        || req.mode() == null) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "生成统一切割版缺少必填参数（cRev/workId/adjudicatorId/baseCutCRev/mode）",
          List.of(new InputOutcome.Detail("request", null, "必填参数缺失", "BuildUnifiedCutRequest")),
          Map.of());
    }
    if (cutsByRev.containsKey(req.cRev())) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "统一切割版标识已存在：" + req.cRev(),
          List.of(new InputOutcome.Detail("cRev", req.cRev(), "cRev 已存在", "新 cRev")),
          Map.of());
    }
    if (req.principlesApplied() == null || req.principlesApplied().isEmpty()) {
      return FacadeResult.failure(
          422,
          "VALIDATION_FAILED",
          "统一切割版必须记录四项原则应用依据（R-CUT-11）",
          List.of(new InputOutcome.Detail("principlesApplied", req.workId(), "依据不能为空", "至少 1 条原则说明")),
          Map.of());
    }

    CutRevisionEditor.CutRevision baseCut = cutsByRev.get(req.baseCutCRev());
    if (baseCut == null || !req.workId().equals(baseCut.workId())) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "基准来源切割版不存在或不属于该工作项：" + req.baseCutCRev(),
          List.of(new InputOutcome.Detail("baseCutCRev", req.baseCutCRev(), "来源切割版无效", "同工作项已有 cRev")),
          Map.of());
    }

    WorkCutState ws = workCutStates.computeIfAbsent(req.workId(), WorkCutState::new);

    // 按 mode 严格执行 P-06 门禁（防止未升级争议借统一版绕过差异率门禁，platform NC-17 / NC-19）
    if (req.mode() == UnifiedCutMode.NORMAL_PASS) {
      if (ws.latestSnapshot == null
          || ws.latestSnapshot.outcome() != CutConsistencyEvaluator.Outcome.PASS) {
        return FacadeResult.failure(
            409,
            "STAGE_CLOSED",
            "当前工作项尚未通过常规切割校验，不得按常规路径放行（NC-17）；如需对齐请改用 ALIGNMENT_ONLY 或满足门槛后走 DISPUTE_BENCHMARK",
            List.of(
                new InputOutcome.Detail(
                    "mode",
                    req.workId(),
                    "常规切割校验未通过",
                    "先重切通过，或满足 P-06 后走 DISPUTE_BENCHMARK")),
            Map.of("verifyRounds", ws.independentOverThresholdReportIds.size()));
      }
    } else if (req.mode() == UnifiedCutMode.DISPUTE_BENCHMARK) {
      if (isBlank(req.disputeReason())) {
        return FacadeResult.failure(
            422,
            "VALIDATION_FAILED",
            "正式升级颗粒度争议必须填写升级原因（FR-F3-10 / P-06）",
            List.of(new InputOutcome.Detail("disputeReason", req.workId(), "升级原因必填", "非空说明")),
            Map.of());
      }
      boolean ready =
          CutConsistencyEvaluator.canEscalateProportionDispute(
              ws.independentOverThresholdReportIds.stream()
                  .map(id -> ws.reportSnapshotsById.get(id).latestReport())
                  .toList(),
              ws.recutPerformed);
      if (!ready) {
        return FacadeResult.failure(
            409,
            "STAGE_CLOSED",
            "不满足颗粒度争议升级门槛：须至少 2 轮独立有效（m>0）超阈值校验报告且已尝试重切（P-06 / NC-17）",
            List.of(
                new InputOutcome.Detail(
                    "proportionDispute",
                    req.workId(),
                    "当前有效超阈值轮次="
                        + ws.independentOverThresholdReportIds.size()
                        + "，recutPerformed="
                        + ws.recutPerformed,
                    "verifyRounds >= 2 且 recutPerformed = true")),
            Map.of(
                "verifyRounds",
                ws.independentOverThresholdReportIds.size(),
                "recutPerformed",
                ws.recutPerformed));
      }
    }

    List<String> sources =
        (req.sourceCRevs() == null || req.sourceCRevs().isEmpty())
            ? List.copyOf(ws.latestSubmittedCRevByOwner.values())
            : List.copyOf(req.sourceCRevs());

    CutRevisionEditor.CutRevision unified =
        CutRevisionEditor.buildUnified(
            req.cRev().trim(),
            req.workId().trim(),
            baseCut.dRev(),
            baseCut.gRev(),
            req.adjudicatorId().trim(),
            baseCut.reasoningBounds(),
            baseCut.units(),
            sources,
            req.principlesApplied(),
            req.createdAt() == null ? Instant.now() : req.createdAt());

    cutsByRev.put(unified.cRev(), unified);
    cutDocKeyByRev.put(unified.cRev(), cutDocKeyByRev.get(baseCut.cRev()));
    ws.allCRevs.add(unified.cRev());

    if (req.mode() == UnifiedCutMode.ALIGNMENT_ONLY) {
      ws.adjudicatorUnifiedCut = unified.cRev();
      // 不置 proportionDisputeRaised，不把 recommendedRoute 改为放行（NC-17）
    } else if (req.mode() == UnifiedCutMode.DISPUTE_BENCHMARK) {
      ws.proportionDisputeRaised = true;
      ws.disputeReason = req.disputeReason().trim();
      ws.adjudicatorBenchmarkCut = unified.cRev();
      ws.confirmedUnifiedCutCRev = unified.cRev();
    } else {
      ws.confirmedUnifiedCutCRev = unified.cRev();
    }

    CutVerificationSnapshot updatedSnapshot = refreshSnapshotAfterUnified(ws);
    ws.latestSnapshot = updatedSnapshot;

    return FacadeResult.success(
        new UnifiedCutView(unified, updatedSnapshot),
        Map.of(
            "mode",
            req.mode().name(),
            "recommendedRoute",
            updatedSnapshot == null ? "NONE" : updatedSnapshot.recommendedRoute().name()));
  }

  @Override
  public synchronized Optional<CutRevisionEditor.CutRevision> findUnifiedCut(String workId) {
    WorkCutState ws = workCutStates.get(workId);
    if (ws == null || ws.confirmedUnifiedCutCRev == null) {
      return Optional.empty();
    }
    return Optional.ofNullable(cutsByRev.get(ws.confirmedUnifiedCutCRev));
  }

  @Override
  public synchronized FacadeResult<PropositionBindingCutPayload> exportUnifiedCutForBinding(
      String workId) {
    if (isBlank(workId)) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          "workId 不能为空",
          List.of(new InputOutcome.Detail("workId", null, "工作项 ID 必填", "非空字符串")),
          Map.of());
    }
    WorkCutState ws = workCutStates.get(workId);
    if (ws == null || ws.confirmedUnifiedCutCRev == null) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "工作项尚未确认统一切割版，无法构建命题绑定载荷",
          List.of(new InputOutcome.Detail("workId", workId, "缺少已确认统一切割版", "先通过切割校验或争议基准确认")),
          Map.of());
    }
    CutRevisionEditor.CutRevision unified = cutsByRev.get(ws.confirmedUnifiedCutCRev);
    String dKey = cutDocKeyByRev.get(unified.cRev());
    DocumentExtractor.DocumentRevision doc = dKey == null ? null : docsByKey.get(dKey);
    String fullText = dKey == null ? null : docFullTextsByKey.get(dKey);
    if (doc == null || fullText == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "未找到统一切割版关联的文书原文：" + unified.dRev(),
          List.of(new InputOutcome.Detail("dRev", unified.dRev(), "关联文书原文缺失", "已固定文书版本")),
          Map.of());
    }

    TextInterval reasoningRange = doc.reasoningInterval();
    String reasoningText = fullText.substring(reasoningRange.start16(), reasoningRange.end16());
    List<CutRevisionEditor.CutUnit> localUnits =
        CutRevisionEditor.localizeToReasoning(
            unified, reasoningRange, reasoningText, CutRevisionEditor.CoordinateBasis.DOCUMENT_ABSOLUTE);

    PropositionBindingCutPayload payload =
        new PropositionBindingCutPayload(
            workId,
            doc.docId(),
            doc.dRev(),
            unified.gRev(),
            unified.cRev(),
            doc.contentHash(),
            reasoningRange,
            reasoningText,
            CutRevisionEditor.CoordinateBasis.REASONING_LOCAL,
            localUnits);
    return FacadeResult.success(
        payload,
        Map.of(
            "coordinateBasis",
            CutRevisionEditor.CoordinateBasis.REASONING_LOCAL.name(),
            "unitCount",
            localUnits.size()));
  }

  // ==================== 内部辅助 ====================

  @FunctionalInterface
  private interface CutMutator {
    CutRevisionEditor.CutRevision apply(CutRevisionEditor.CutRevision current, String fullText);
  }

  private FacadeResult<CutMutationView> mutateCut(String cRev, CutMutator mutator) {
    CutRevisionEditor.CutRevision existing = cutsByRev.get(cRev);
    if (existing == null) {
      return FacadeResult.failure(
          404,
          "NOT_VISIBLE",
          "切割版本不存在：" + cRev,
          List.of(new InputOutcome.Detail("cRev", cRev, "未找到切割版本", "已有 cRev")),
          Map.of());
    }
    if (existing.submitted()) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          "已提交切割版只读，不得再修改，请新建切割版本",
          List.of(new InputOutcome.Detail("cRev", cRev, "已提交切割版只读", "未提交草稿")),
          Map.of());
    }
    String fullText = docFullTextsByKey.get(cutDocKeyByRev.get(cRev));
    try {
      CutRevisionEditor.CutRevision updated = mutator.apply(existing, fullText);
      cutsByRev.put(cRev, updated);
      return FacadeResult.success(
          new CutMutationView(updated, CutRevisionEditor.inspectWarnings(updated)));
    } catch (IllegalArgumentException ex) {
      return FacadeResult.failure(
          422,
          "INVALID_OPERAND",
          ex.getMessage(),
          List.of(new InputOutcome.Detail("cRev", cRev, ex.getMessage(), "合法切分/合并/边界参数")),
          Map.of());
    } catch (IllegalStateException ex) {
      return FacadeResult.failure(
          409,
          "STAGE_CLOSED",
          ex.getMessage(),
          List.of(new InputOutcome.Detail("cRev", cRev, ex.getMessage(), "可编辑状态")),
          Map.of());
    }
  }

  private static CutConsistencyEvaluator.CutReport evaluateMulti(
      String reportId,
      List<CutRevisionEditor.CutRevision> submissions,
      int toleranceChars,
      double threshold) {
    CutConsistencyEvaluator.CutReport worst = null;
    for (int i = 0; i < submissions.size(); i++) {
      for (int j = i + 1; j < submissions.size(); j++) {
        CutConsistencyEvaluator.CutReport candidate =
            CutConsistencyEvaluator.evaluatePair(
                reportId,
                submissions.get(i).internalCutOffsets(),
                submissions.get(j).internalCutOffsets(),
                toleranceChars,
                threshold);
        if (candidate.medianBoundaryCount() == 0.0) {
          return candidate;
        }
        if (worst == null
            || (candidate.diffRate() != null
                && (worst.diffRate() == null || candidate.diffRate() > worst.diffRate()))) {
          worst = candidate;
        }
      }
    }
    return worst;
  }

  private static CutVerificationSnapshot buildSnapshot(
      WorkCutState ws,
      int cutCount,
      Integer medianDenominator,
      double threshold,
      CutConsistencyEvaluator.CutReport report,
      RecommendedRoute route) {
    return new CutVerificationSnapshot(
        ws.workId,
        cutCount,
        medianDenominator,
        report.diffRate(),
        report.guideConsistency(),
        threshold,
        report.outcome(),
        route,
        ws.independentOverThresholdReportIds.size(),
        ws.recutPerformed,
        ws.proportionDisputeRaised,
        ws.disputeReason,
        List.copyOf(ws.independentOverThresholdReportIds),
        ws.adjudicatorUnifiedCut,
        ws.adjudicatorBenchmarkCut,
        report);
  }

  private static CutVerificationSnapshot refreshSnapshotAfterUnified(WorkCutState ws) {
    if (ws.latestSnapshot == null) {
      return null;
    }
    CutVerificationSnapshot prev = ws.latestSnapshot;
    RecommendedRoute nextRoute =
        ws.proportionDisputeRaised && ws.adjudicatorBenchmarkCut != null
            ? RecommendedRoute.PASS_PROPORTION_DISPUTE
            : prev.recommendedRoute();
    return new CutVerificationSnapshot(
        ws.workId,
        prev.cutCount(),
        prev.medianDenominator(),
        prev.diffRate(),
        prev.guideConsistency(),
        prev.threshold(),
        prev.outcome(),
        nextRoute,
        ws.independentOverThresholdReportIds.size(),
        ws.recutPerformed,
        ws.proportionDisputeRaised,
        ws.disputeReason,
        List.copyOf(ws.independentOverThresholdReportIds),
        ws.adjudicatorUnifiedCut,
        ws.adjudicatorBenchmarkCut,
        prev.latestReport());
  }

  private String nextUniqueGuideRev(String baseGRev) {
    int seq = 2;
    while (guidesByRev.containsKey(baseGRev + "-r" + seq)) {
      seq++;
    }
    return baseGRev + "-r" + seq;
  }

  private String nextUniqueDRev(String docId, String baseDRev) {
    int seq = 2;
    while (docsByKey.containsKey(docKey(docId, baseDRev + "-r" + seq))) {
      seq++;
    }
    return baseDRev + "-r" + seq;
  }

  private static String docKey(String docId, String dRev) {
    return docId + "::" + dRev;
  }

  private static String normalizeUpper(String s) {
    return s == null ? "" : s.trim().toUpperCase(Locale.ROOT);
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  private static boolean isSurrogateSplit(String text, int offset16) {
    return offset16 > 0
        && offset16 < text.length()
        && Character.isHighSurrogate(text.charAt(offset16 - 1))
        && Character.isLowSurrogate(text.charAt(offset16));
  }

  public static final class WorkCutState {
    private WorkCutState() { this(null); }
    final String workId;
    final List<String> allCRevs = new ArrayList<>();
    final Map<String, String> latestSubmittedCRevByOwner = new LinkedHashMap<>();
    final List<String> submittedHistory = new ArrayList<>();
    final Set<String> independentOverThresholdReportIds = new LinkedHashSet<>();
    final Map<String, CutVerificationSnapshot> reportSnapshotsById = new LinkedHashMap<>();
    boolean recutPerformed;
    boolean proportionDisputeRaised;
    String disputeReason;
    String adjudicatorUnifiedCut;
    String adjudicatorBenchmarkCut;
    String confirmedUnifiedCutCRev;
    CutVerificationSnapshot latestSnapshot;

    WorkCutState(String workId) {
      this.workId = workId;
    }
  }

  /** 单机教学演示的完整快照，仅用于同一实例的序列化与恢复。 */
  public record LocalState(
      Map<String,GuideText> guideTexts, Map<String,GuideRecord> guidesByRev,
      Map<String,GuideRecord> guidesByVersion,
      Map<String,DocumentExtractor.DocumentRevision> docsByKey,
      Map<String,String> docFullTextsByKey,
      Map<String,CutRevisionEditor.CutRevision> cutsByRev,
      Map<String,String> cutDocKeyByRev, Map<String,WorkCutState> workCutStates) {}

  public synchronized LocalState localState() {
    return new LocalState(
        new LinkedHashMap<>(guideTexts), new LinkedHashMap<>(guidesByRev),
        new LinkedHashMap<>(guidesByVersion), new LinkedHashMap<>(docsByKey),
        new LinkedHashMap<>(docFullTextsByKey), new LinkedHashMap<>(cutsByRev),
        new LinkedHashMap<>(cutDocKeyByRev), new LinkedHashMap<>(workCutStates));
  }
  public synchronized void loadLocal(LocalState s) {
    if(!s.docsByKey.keySet().equals(s.docFullTextsByKey.keySet()) ||
       !s.cutsByRev.keySet().equals(s.cutDocKeyByRev.keySet()) ||
       !s.docsByKey.keySet().containsAll(s.cutDocKeyByRev.values()))
      throw new IllegalStateException("Missing document or cut data");
    guideTexts.clear(); guideTexts.putAll(s.guideTexts);
    guidesByRev.clear(); guidesByRev.putAll(s.guidesByRev);
    guidesByVersion.clear(); guidesByVersion.putAll(s.guidesByVersion);
    docsByKey.clear(); docsByKey.putAll(s.docsByKey);
    docFullTextsByKey.clear(); docFullTextsByKey.putAll(s.docFullTextsByKey);
    cutsByRev.clear(); cutsByRev.putAll(s.cutsByRev);
    cutDocKeyByRev.clear(); cutDocKeyByRev.putAll(s.cutDocKeyByRev);
    workCutStates.clear(); workCutStates.putAll(s.workCutStates);
  }

}
