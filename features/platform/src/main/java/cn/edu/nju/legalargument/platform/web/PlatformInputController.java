package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.CutRevisionEditor;
import cn.edu.nju.legalargument.input.DocumentExtractor;
import cn.edu.nju.legalargument.input.GuideParser;
import cn.edu.nju.legalargument.input.InputOutcome;
import cn.edu.nju.legalargument.input.InputPlatformFacade;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 输入域 HTTP 路由接入控制器（/api/v1/annotation）。
 *
 * <p>复用平台认证、工作项可见性（404 隔离）、幂等回执、角色权限矩阵、归档拦截与统一错误外壳，
 * 将指南导入/绑定、文书导入/查询以及个人切割/一致性校验（T02）/统一切割版接入 {@link InputPlatformFacade}，
 * 并在 T02 校验与统一切割版确认时同步投影至 {@link WorkItem#cut}，无缝衔接既有 {@code POST /works/{w}/cut-verify-pass}。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformInputController {

  private static final Set<String> CUT_EDITABLE_STATES =
      Set.of("PENDING_CUT", "CUT_VERIFYING", "CUT_ALIGNING");

  private final PlatformKernel kernel;
  private final InputPlatformFacade inputFacade;

  public PlatformInputController(PlatformKernel kernel, InputPlatformFacade inputFacade) {
    this.kernel = kernel;
    this.inputFacade = inputFacade;
  }

  // ==================== 1. 指南导入、确认绑定与查询 ====================

  @PostMapping(
      value = "/guides/import",
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<?> importGuideMultipart(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestParam(value = "file", required = false) MultipartFile file,
      @RequestParam(value = "extractionMode", required = false) String extractionModeRaw,
      @RequestParam(value = "fileFormat", required = false) String fileFormatRaw,
      @RequestParam(value = "coverText", required = false) String coverText,
      @RequestParam(value = "headerText", required = false) String headerText,
      @RequestParam(value = "fileName", required = false) String fileName,
      @RequestParam(value = "bodyText", required = false) String bodyText,
      @RequestParam(value = "manualVersionOverride", required = false) String manualVersionOverride,
      @RequestParam(value = "duplicatePolicy", required = false) String duplicatePolicyRaw,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String resolvedFileName =
        !isBlank(fileName)
            ? fileName
            : (file != null ? file.getOriginalFilename() : null);
    String resolvedBody = bodyText;
    long sizeBytes = 0L;
    if (file != null) {
      sizeBytes = file.getSize();
      if (isBlank(resolvedBody)) {
        resolvedBody = readUtf8(file, "file");
      }
    } else if (resolvedBody != null) {
      sizeBytes = resolvedBody.getBytes(StandardCharsets.UTF_8).length;
    }

    String digestSource =
        String.join(
            "|",
            nullToEmpty(extractionModeRaw),
            nullToEmpty(fileFormatRaw),
            nullToEmpty(resolvedFileName),
            nullToEmpty(coverText),
            nullToEmpty(headerText),
            nullToEmpty(manualVersionOverride),
            nullToEmpty(duplicatePolicyRaw),
            String.valueOf(sizeBytes),
            nullToEmpty(resolvedBody));
    String action = "IMPORT_GUIDE";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), digestSource);
    Receipt prior = kernel.checkIdempotency(actor, action, "guides", idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, "IMPORT_GUIDE");

    GuideParser.ExtractionMode mode =
        parseEnum(
            extractionModeRaw,
            GuideParser.ExtractionMode.class,
            GuideParser.ExtractionMode.PARSED,
            "extractionMode");
    InputPlatformFacade.DuplicatePolicy policy =
        parseEnum(
            duplicatePolicyRaw,
            InputPlatformFacade.DuplicatePolicy.class,
            InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
            "duplicatePolicy");
    String format = resolveFormat(fileFormatRaw, resolvedFileName, "MD");

    InputPlatformFacade.GuideImportRequest importReq =
        new InputPlatformFacade.GuideImportRequest(
            mode,
            format,
            sizeBytes,
            coverText,
            headerText,
            resolvedFileName,
            resolvedBody,
            manualVersionOverride,
            null,
            null,
            null,
            List.of(),
            policy,
            actor.id(),
            Instant.now());

    return finalizeGuideImport(actor, action, idemKey, requestHash, importReq);
  }

  @PostMapping(value = "/guides/import")
  public ResponseEntity<?> importGuideJson(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "IMPORT_GUIDE";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, "guides", idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, "IMPORT_GUIDE");
    JsonNode payload = kernel.validatePayload(rawBody);

    GuideParser.ExtractionMode mode =
        parseEnum(
            textOrNull(payload, "extractionMode"),
            GuideParser.ExtractionMode.class,
            GuideParser.ExtractionMode.PARSED,
            "extractionMode");
    InputPlatformFacade.DuplicatePolicy policy =
        parseEnum(
            textOrNull(payload, "duplicatePolicy"),
            InputPlatformFacade.DuplicatePolicy.class,
            InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
            "duplicatePolicy");

    String fileName = textOrNull(payload, "fileName");
    String format = resolveFormat(textOrNull(payload, "fileFormat"), fileName, "MD");
    String coverText = firstNonBlank(textOrNull(payload, "coverText"), textOrNull(payload, "title"));
    String headerText = textOrNull(payload, "headerText");
    String bodyText = textOrNull(payload, "bodyText");
    String manualVersionOverride =
        firstNonBlank(
            textOrNull(payload, "manualVersionOverride"), textOrNull(payload, "versionNumber"));
    String manualElements = textOrNull(payload, "manualElementTypesSection");
    String manualRelations = textOrNull(payload, "manualRelationTypesSection");
    String manualDiagrams = textOrNull(payload, "manualDiagramSymbolsSection");

    // 兼容仅提交 sections 对象的请求
    if (isBlank(bodyText)
        && mode != GuideParser.ExtractionMode.MANUAL
        && payload.has("sections")
        && payload.get("sections").isObject()) {
      JsonNode sections = payload.get("sections");
      String el = textOrNull(sections, "element_types");
      String rel = textOrNull(sections, "relation_types");
      String dia = textOrNull(sections, "diagram_symbols");
      StringBuilder sb = new StringBuilder();
      if (!isBlank(el)) {
        sb.append("§4 要素类型体系\n").append(el).append("\n");
      }
      if (!isBlank(rel)) {
        sb.append("§5 命题间关系类型\n").append(rel).append("\n");
      }
      if (!isBlank(dia)) {
        sb.append("§6 图示规则\n").append(dia).append("\n");
      }
      bodyText = sb.toString();
    }

    long sizeBytes =
        payload.hasNonNull("sizeBytes")
            ? payload.get("sizeBytes").asLong()
            : (bodyText == null ? 0L : bodyText.getBytes(StandardCharsets.UTF_8).length);

    InputPlatformFacade.GuideImportRequest importReq =
        new InputPlatformFacade.GuideImportRequest(
            mode,
            format,
            sizeBytes,
            coverText,
            headerText,
            fileName,
            bodyText,
            manualVersionOverride,
            manualElements,
            manualRelations,
            manualDiagrams,
            List.of(),
            policy,
            actor.id(),
            Instant.now());

    return finalizeGuideImport(actor, action, idemKey, requestHash, importReq);
  }

  private ResponseEntity<?> finalizeGuideImport(
      Actor actor,
      String action,
      String idemKey,
      String requestHash,
      InputPlatformFacade.GuideImportRequest importReq) {
    InputPlatformFacade.FacadeResult<InputPlatformFacade.GuideRecord> result =
        inputFacade.importGuide(importReq);
    InputPlatformFacade.GuideRecord record = unwrap(result);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("guide", record);
    resp.put("gRev", record.gRev());
    resp.put("versionNumber", record.versionNumber());
    resp.put("status", record.status().name());
    resp.put("attributes", result.attributes());

    kernel.recordAudit(actor, action, record.gRev(), "导入指南版本 " + record.gRev());
    kernel.recordSuccess(actor, action, "guides", idemKey, requestHash, 200, resp, 1L);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/guides/{gRev}/confirm")
  public ResponseEntity<?> confirmGuide(
      @PathVariable String gRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "CONFIRM_GUIDE";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, gRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, "IMPORT_GUIDE");

    InputPlatformFacade.FacadeResult<InputPlatformFacade.GuideRecord> result =
        inputFacade.confirmBindGuide(gRev, actor.id(), Instant.now());
    InputPlatformFacade.GuideRecord record = unwrap(result);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("guide", record);
    resp.put("gRev", record.gRev());
    resp.put("status", record.status().name());
    resp.put("boundAtUtc", record.boundAtUtc());
    resp.put("boundBy", record.boundBy());

    kernel.recordAudit(actor, action, record.gRev(), "确认绑定指南版本 " + record.gRev());
    kernel.recordSuccess(actor, action, gRev, idemKey, requestHash, 200, resp, 1L);
    return kernel.jsonOk(resp);
  }

  @GetMapping("/guides")
  public ResponseEntity<?> listGuides(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    kernel.authenticate(actorHeader);
    List<InputPlatformFacade.GuideRecord> guides = inputFacade.listGuides();
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("guides", guides);
    resp.put("total", guides.size());
    return kernel.jsonOk(resp);
  }

  @GetMapping("/guides/{gRev}")
  public ResponseEntity<?> getGuide(
      @PathVariable String gRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    kernel.authenticate(actorHeader);
    InputPlatformFacade.GuideRecord record =
        inputFacade.findGuide(gRev).orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    return kernel.jsonOk(record);
  }

  // ==================== 2. 文书导入与查询 ====================

  @PostMapping(
      value = "/documents/import",
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ResponseEntity<?> importDocumentMultipart(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestParam(value = "file", required = false) MultipartFile file,
      @RequestParam(value = "docId", required = false) String docId,
      @RequestParam(value = "dRev", required = false) String dRev,
      @RequestParam(value = "documentType", required = false) String documentTypeRaw,
      @RequestParam(value = "fileFormat", required = false) String fileFormatRaw,
      @RequestParam(value = "hasTextLayer", required = false, defaultValue = "true")
          boolean hasTextLayer,
      @RequestParam(value = "batchFileCount", required = false, defaultValue = "1")
          int batchFileCount,
      @RequestParam(value = "pageCount", required = false, defaultValue = "1") int pageCount,
      @RequestParam(value = "fullText", required = false) String fullText,
      @RequestParam(value = "start16", required = false) Integer start16,
      @RequestParam(value = "end16", required = false) Integer end16,
      @RequestParam(value = "caseNo", required = false) String caseNo,
      @RequestParam(value = "court", required = false) String court,
      @RequestParam(value = "trialLevel", required = false) String trialLevel,
      @RequestParam(value = "judgmentDate", required = false) String judgmentDate,
      @RequestParam(value = "causeOfAction", required = false) String causeOfAction,
      @RequestParam(value = "caseType", required = false) String caseType,
      @RequestParam(value = "caseName", required = false) String caseName,
      @RequestParam(value = "duplicatePolicy", required = false) String duplicatePolicyRaw,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String resolvedText = fullText;
    String originalName = file != null ? file.getOriginalFilename() : null;
    if (file != null && isBlank(resolvedText)) {
      resolvedText = readUtf8(file, "file");
    }
    String digestSource =
        String.join(
            "|",
            nullToEmpty(docId),
            nullToEmpty(dRev),
            nullToEmpty(documentTypeRaw),
            nullToEmpty(fileFormatRaw),
            nullToEmpty(originalName),
            String.valueOf(hasTextLayer),
            String.valueOf(batchFileCount),
            String.valueOf(pageCount),
            nullToEmpty(caseNo),
            String.valueOf(start16),
            String.valueOf(end16),
            nullToEmpty(duplicatePolicyRaw),
            nullToEmpty(resolvedText));
    String action = "IMPORT_DOCUMENT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), digestSource);
    Receipt prior = kernel.checkIdempotency(actor, action, "documents", idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, "IMPORT_DOCUMENT");

    DocumentExtractor.DocumentType docType =
        parseEnum(documentTypeRaw, DocumentExtractor.DocumentType.class, null, "documentType");
    InputPlatformFacade.DuplicatePolicy policy =
        parseEnum(
            duplicatePolicyRaw,
            InputPlatformFacade.DuplicatePolicy.class,
            InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
            "duplicatePolicy");
    String format = resolveFormat(fileFormatRaw, originalName, "TXT");
    TextInterval manualRange = buildInterval(start16, end16, "reasoningRange");
    DocumentExtractor.DocumentMetadata metadata =
        new DocumentExtractor.DocumentMetadata(
            docType,
            caseNo,
            court,
            trialLevel,
            judgmentDate,
            causeOfAction,
            caseType,
            caseName,
            Map.of());

    InputPlatformFacade.DocumentImportRequest importReq =
        new InputPlatformFacade.DocumentImportRequest(
            docId,
            dRev,
            docType,
            format,
            hasTextLayer,
            batchFileCount,
            pageCount,
            resolvedText,
            manualRange,
            metadata,
            policy,
            Instant.now());

    return finalizeDocumentImport(actor, action, idemKey, requestHash, importReq);
  }

  @PostMapping(value = "/documents/import")
  public ResponseEntity<?> importDocumentJson(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "IMPORT_DOCUMENT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, "documents", idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireRoleScope(actor, "IMPORT_DOCUMENT");
    JsonNode payload = kernel.validatePayload(rawBody);

    DocumentExtractor.DocumentType docType =
        parseEnum(
            textOrNull(payload, "documentType"),
            DocumentExtractor.DocumentType.class,
            null,
            "documentType");
    InputPlatformFacade.DuplicatePolicy policy =
        parseEnum(
            textOrNull(payload, "duplicatePolicy"),
            InputPlatformFacade.DuplicatePolicy.class,
            InputPlatformFacade.DuplicatePolicy.REJECT_OR_PROMPT,
            "duplicatePolicy");

    String fileName = textOrNull(payload, "fileName");
    String format = resolveFormat(textOrNull(payload, "fileFormat"), fileName, "TXT");
    boolean hasTextLayer =
        !payload.hasNonNull("hasTextLayer") || payload.get("hasTextLayer").asBoolean(true);
    int batchFileCount =
        payload.hasNonNull("batchFileCount") ? payload.get("batchFileCount").asInt(1) : 1;
    int pageCount = payload.hasNonNull("pageCount") ? payload.get("pageCount").asInt(1) : 1;
    String fullText = textOrNull(payload, "fullText");

    TextInterval manualRange =
        parseInterval(payload.get("manualRangeOverride"), "manualRangeOverride");
    if (manualRange == null && payload.hasNonNull("reasoningRange")) {
      manualRange = parseInterval(payload.get("reasoningRange"), "reasoningRange");
    }

    JsonNode metaNode = payload.has("metadata") && payload.get("metadata").isObject()
        ? payload.get("metadata")
        : null;
    String caseNo =
        firstNonBlank(
            metaNode == null ? null : textOrNull(metaNode, "caseNo"),
            textOrNull(payload, "caseNo"));
    DocumentExtractor.DocumentMetadata metadata =
        new DocumentExtractor.DocumentMetadata(
            docType,
            caseNo,
            metaNode == null ? textOrNull(payload, "court") : textOrNull(metaNode, "court"),
            metaNode == null
                ? textOrNull(payload, "trialLevel")
                : textOrNull(metaNode, "trialLevel"),
            metaNode == null
                ? textOrNull(payload, "judgmentDate")
                : textOrNull(metaNode, "judgmentDate"),
            metaNode == null
                ? textOrNull(payload, "causeOfAction")
                : textOrNull(metaNode, "causeOfAction"),
            metaNode == null ? textOrNull(payload, "caseType") : textOrNull(metaNode, "caseType"),
            metaNode == null ? textOrNull(payload, "caseName") : textOrNull(metaNode, "caseName"),
            Map.of());

    InputPlatformFacade.DocumentImportRequest importReq =
        new InputPlatformFacade.DocumentImportRequest(
            textOrNull(payload, "docId"),
            textOrNull(payload, "dRev"),
            docType,
            format,
            hasTextLayer,
            batchFileCount,
            pageCount,
            fullText,
            manualRange,
            metadata,
            policy,
            Instant.now());

    return finalizeDocumentImport(actor, action, idemKey, requestHash, importReq);
  }

  private ResponseEntity<?> finalizeDocumentImport(
      Actor actor,
      String action,
      String idemKey,
      String requestHash,
      InputPlatformFacade.DocumentImportRequest importReq) {
    InputPlatformFacade.FacadeResult<InputPlatformFacade.DocumentImportView> result =
        inputFacade.importDocument(importReq);
    InputPlatformFacade.DocumentImportView view = unwrap(result);

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("docId", view.revision().docId());
    resp.put("dRev", view.revision().dRev());
    resp.put("caseNo", view.revision().caseNo());
    resp.put("documentType", view.revision().documentType().name());
    resp.put("revision", view.revision());
    resp.put("locateResult", view.locateResult());
    resp.put("dedupDecision", view.dedupDecision());
    resp.put("reusedExisting", view.reusedExisting());
    resp.put("attributes", result.attributes());

    kernel.recordAudit(
        actor,
        action,
        view.revision().docId(),
        "导入并固定文书 " + view.revision().docId() + "/" + view.revision().dRev());
    kernel.recordSuccess(actor, action, "documents", idemKey, requestHash, 200, resp, 1L);
    return kernel.jsonOk(resp);
  }

  @GetMapping("/documents")
  public ResponseEntity<?> listDocuments(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    kernel.authenticate(actorHeader);
    List<DocumentExtractor.DocumentRevision> docs = inputFacade.listDocuments();
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("documents", docs);
    resp.put("total", docs.size());
    return kernel.jsonOk(resp);
  }

  @GetMapping("/documents/{docId}/{dRev}")
  public ResponseEntity<?> getDocument(
      @PathVariable String docId,
      @PathVariable String dRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    kernel.authenticate(actorHeader);
    DocumentExtractor.DocumentRevision revision =
        inputFacade
            .findDocument(docId, dRev)
            .orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    String fullText = inputFacade.findDocumentFullText(docId, dRev).orElse("");
    TextInterval range = revision.reasoningInterval();
    String reasoningText =
        range != null && range.end16() <= fullText.length()
            ? fullText.substring(range.start16(), range.end16())
            : "";

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("revision", revision);
    resp.put("fullText", fullText);
    resp.put("reasoningText", reasoningText);
    return kernel.jsonOk(resp);
  }

  // ==================== 3. 工作项切割读写、编辑、提交与 T02 校验 ====================

  @GetMapping("/works/{workId}/cuts")
  public ResponseEntity<?> getWorkCuts(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);

    boolean isAdjudicator = kernel.hasEffectiveOperation(actor, work, "ADJUDICATE_PROPOSITION");
    boolean canCut = kernel.hasEffectiveOperation(actor, work, "CUT");

    List<CutRevisionEditor.CutRevision> visibleCuts = new ArrayList<>();
    CutRevisionEditor.CutRevision myLatestCut = null;
    for (CutRevisionEditor.CutRevision rev : inputFacade.listWorkCuts(work.id)) {
      if (rev.purpose() == CutRevisionEditor.Purpose.UNIFIED) {
        visibleCuts.add(rev);
        continue;
      }
      if (actor.id().equals(rev.ownerId())) {
        visibleCuts.add(rev);
        myLatestCut = rev;
      } else if (isAdjudicator && rev.submitted()) {
        // R-ROLE-06：同轮标注员互不可见；命题裁定者仅可见他人已提交的切割版
        visibleCuts.add(rev);
      }
    }

    Optional<DocumentExtractor.DocumentRevision> docOpt =
        work.docId != null && work.dRev != null
            ? inputFacade.findDocument(work.docId, work.dRev)
            : Optional.empty();
    Optional<String> fullTextOpt =
        work.docId != null && work.dRev != null
            ? inputFacade.findDocumentFullText(work.docId, work.dRev)
            : Optional.empty();

    TextInterval reasoningInterval = docOpt.map(DocumentExtractor.DocumentRevision::reasoningInterval).orElse(null);
    String reasoningText = null;
    if (reasoningInterval != null && fullTextOpt.isPresent()) {
      String full = fullTextOpt.get();
      if (reasoningInterval.end16() <= full.length()) {
        reasoningText = full.substring(reasoningInterval.start16(), reasoningInterval.end16());
      }
    }

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("taskId", work.taskId);
    resp.put("docId", work.docId);
    resp.put("dRev", work.dRev);
    resp.put("gRev", work.gRev);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    resp.put("canCut", canCut);
    resp.put("canAdjudicate", isAdjudicator);
    resp.put("documentLoaded", docOpt.isPresent());
    resp.put("reasoningInterval", reasoningInterval);
    resp.put("reasoningText", reasoningText);
    resp.put("myLatestCut", myLatestCut);
    resp.put("cuts", visibleCuts);
    resp.put("unifiedCut", inputFacade.findUnifiedCut(work.id).orElse(null));
    resp.put("verificationSnapshot", inputFacade.getCutVerificationSnapshot(work.id).orElse(null));
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/init")
  public ResponseEntity<?> initPersonalCut(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_INIT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    String requestedCRev = payload == null ? null : textOrNull(payload, "cRev");
    String cRev = isBlank(requestedCRev) ? kernel.nextId("cRev") : requestedCRev.trim();

    InputPlatformFacade.FacadeResult<InputPlatformFacade.CutMutationView> result =
        inputFacade.initPersonalCut(
            new InputPlatformFacade.InitPersonalCutRequest(
                cRev, work.id, work.docId, work.dRev, work.gRev, actor.id()));
    InputPlatformFacade.CutMutationView view = unwrap(result);
    work.revision++;

    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(actor, action, work.id, "初始化个人切割草稿 " + view.revision().cRev());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/{cRev}/split")
  public ResponseEntity<?> splitCut(
      @PathVariable String workId,
      @PathVariable String cRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_SPLIT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, cRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireOwnedPersonalCut(actor, work, cRev);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    int ordinal = requireInt(payload, "ordinal", cRev);
    int splitOffset16 = requireInt(payload, "splitOffset16", cRev);

    InputPlatformFacade.CutMutationView view =
        unwrap(inputFacade.splitCut(cRev, ordinal, splitOffset16));
    work.revision++;
    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(
        actor,
        action,
        work.id,
        "拆分切割单元：cRev="
            + cRev
            + "，ordinal="
            + ordinal
            + "，splitOffset16="
            + splitOffset16);
    kernel.recordSuccess(actor, action, cRev, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/{cRev}/merge")
  public ResponseEntity<?> mergeCut(
      @PathVariable String workId,
      @PathVariable String cRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_MERGE";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, cRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireOwnedPersonalCut(actor, work, cRev);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    int fromOrdinal = requireInt(payload, "fromOrdinal", cRev);
    int toOrdinal = requireInt(payload, "toOrdinal", cRev);
    String reason = textOrNull(payload, "reason");

    InputPlatformFacade.CutMutationView view =
        unwrap(inputFacade.mergeCut(cRev, fromOrdinal, toOrdinal, reason));
    work.revision++;
    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(
        actor,
        action,
        work.id,
        "合并切割单元：cRev="
            + cRev
            + "，"
            + fromOrdinal
            + "→"
            + toOrdinal
            + (isBlank(reason) ? "" : "，理由：" + reason));
    kernel.recordSuccess(actor, action, cRev, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/{cRev}/boundary")
  public ResponseEntity<?> adjustCutBoundary(
      @PathVariable String workId,
      @PathVariable String cRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_BOUNDARY";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, cRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireOwnedPersonalCut(actor, work, cRev);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    int leftOrdinal = requireInt(payload, "leftOrdinal", cRev);
    int newBoundary16 = requireInt(payload, "newBoundary16", cRev);
    String reason = textOrNull(payload, "reason");

    InputPlatformFacade.CutMutationView view =
        unwrap(inputFacade.adjustCutBoundary(cRev, leftOrdinal, newBoundary16, reason));
    work.revision++;
    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(
        actor,
        action,
        work.id,
        "调整切割边界：cRev="
            + cRev
            + "，leftOrdinal="
            + leftOrdinal
            + "，newBoundary16="
            + newBoundary16
            + (isBlank(reason) ? "" : "，理由：" + reason));
    kernel.recordSuccess(actor, action, cRev, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/{cRev}/reason")
  public ResponseEntity<?> attachCutReason(
      @PathVariable String workId,
      @PathVariable String cRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_REASON";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, cRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireOwnedPersonalCut(actor, work, cRev);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    int ordinal = requireInt(payload, "ordinal", cRev);
    CutRevisionEditor.ReasonCode reasonCode =
        parseEnum(
            textOrNull(payload, "reasonCode"),
            CutRevisionEditor.ReasonCode.class,
            null,
            "reasonCode");
    String reason = textOrNull(payload, "reason");

    InputPlatformFacade.CutMutationView view =
        unwrap(inputFacade.attachCutReason(cRev, ordinal, reasonCode, reason));
    work.revision++;
    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(
        actor,
        action,
        work.id,
        "附加切割理由：cRev="
            + cRev
            + "，ordinal="
            + ordinal
            + (reasonCode == null ? "" : "，reasonCode=" + reasonCode.name())
            + (isBlank(reason) ? "" : "，理由：" + reason));
    kernel.recordSuccess(actor, action, cRev, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  @PostMapping("/works/{workId}/cuts/{cRev}/submit")
  public ResponseEntity<?> submitPersonalCut(
      @PathVariable String workId,
      @PathVariable String cRev,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "CUT_SUBMIT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, cRev, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "CUT");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireOwnedPersonalCut(actor, work, cRev);
    kernel.requireIfMatch(ifMatch, work.etag());

    InputPlatformFacade.CutMutationView view =
        unwrap(inputFacade.submitPersonalCut(cRev, Instant.now()));
    work.revision++;
    Map<String, Object> resp = cutMutationResponse(work, view);
    kernel.recordAudit(actor, action, work.id, "提交个人切割版 " + view.revision().cRev());
    kernel.recordSuccess(actor, action, cRev, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 发起切割一致性校验（T02）：要求全部有效命题标注员均已提交个人切割版，调用输入域评估差异率并投影回填
   * {@link WorkItem#cut}；处于 {@code PENDING_CUT} 或 {@code CUT_ALIGNING} 时按 T02（START_CUT_VERIFY）
   * 推进至 {@code CUT_VERIFYING}。T02 不在站内通知契约的 STAGE_ADVANCED 触发列表（仅 T03~T09），不写通知。
   */
  @PostMapping("/works/{workId}/cuts/verify")
  public ResponseEntity<?> verifyCutConsistency(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "START_CUT_VERIFY";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    requireEffectiveCutSubmissions(work);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    String reportId =
        payload != null && !isBlank(textOrNull(payload, "reportId"))
            ? textOrNull(payload, "reportId").trim()
            : kernel.nextId("rep");
    int toleranceChars =
        payload != null && payload.hasNonNull("toleranceChars")
            ? payload.get("toleranceChars").asInt(2)
            : 2;
    double diffThreshold =
        payload != null && payload.hasNonNull("diffThreshold")
            ? payload.get("diffThreshold").asDouble(0.10)
            : 0.10;

    InputPlatformFacade.CutVerificationSnapshot snapshot =
        unwrap(
            inputFacade.verifyCutConsistency(
                new InputPlatformFacade.VerifyCutRequest(
                    work.id, reportId, toleranceChars, diffThreshold)));

    syncCutContext(work, snapshot);
    String from = work.state;
    boolean entersVerify =
        "PENDING_CUT".equals(work.state) || "CUT_ALIGNING".equals(work.state);
    if (entersVerify) {
      work.state = "CUT_VERIFYING";
      work.revision++;
      kernel.recordTransition("T02", action, from, work.state, actor, "发起切割一致性校验");
    } else {
      work.revision++;
    }
    kernel.recordAudit(
        actor, action, work.id, "切割一致性校验完成：" + snapshot.recommendedRoute().name());

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    resp.put("snapshot", snapshot);
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  /**
   * 生成统一切割版 / 争议基准切割，并同步回填 {@link WorkItem#cut}，
   * 使后续 {@code POST /works/{w}/cut-verify-pass} 可直接放行并自动建立 {@code PropositionBinding}。
   */
  @PostMapping("/works/{workId}/cuts/unified")
  public ResponseEntity<?> buildUnifiedCut(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "BUILD_UNIFIED_CUT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
    kernel.requireNotArchived(work);
    requireCutEditableState(work);
    kernel.requireIfMatch(ifMatch, work.etag());

    JsonNode payload = kernel.validatePayload(rawBody);
    String cRev =
        payload != null && !isBlank(textOrNull(payload, "cRev"))
            ? textOrNull(payload, "cRev").trim()
            : kernel.nextId("cRev_unified");
    String baseCutCRev = payload == null ? null : textOrNull(payload, "baseCutCRev");
    List<String> sourceCRevs = stringList(payload, "sourceCRevs");
    List<String> principlesApplied = stringList(payload, "principlesApplied");
    InputPlatformFacade.UnifiedCutMode mode =
        parseEnum(
            payload == null ? null : textOrNull(payload, "mode"),
            InputPlatformFacade.UnifiedCutMode.class,
            InputPlatformFacade.UnifiedCutMode.NORMAL_PASS,
            "mode");
    String disputeReason = payload == null ? null : textOrNull(payload, "disputeReason");

    InputPlatformFacade.UnifiedCutView view =
        unwrap(
            inputFacade.buildUnifiedCut(
                new InputPlatformFacade.BuildUnifiedCutRequest(
                    cRev,
                    work.id,
                    actor.id(),
                    baseCutCRev,
                    sourceCRevs,
                    principlesApplied,
                    mode,
                    disputeReason,
                    Instant.now())));

    if (view.verificationSnapshot() != null) {
      syncCutContext(work, view.verificationSnapshot());
    }
    work.revision++;
    kernel.recordAudit(
        actor,
        action,
        work.id,
        "确认统一切割版 " + view.unifiedCut().cRev() + "（" + mode.name() + "）");

    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("state", work.state);
    resp.put("revision", work.revision);
    resp.put("etag", work.etag());
    resp.put("unifiedCut", view.unifiedCut());
    resp.put("verificationSnapshot", view.verificationSnapshot());
    kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
    return kernel.jsonOk(resp);
  }

  // ==================== 内部工具方法 ====================

  private void requireCutEditableState(WorkItem work) {
    if (!CUT_EDITABLE_STATES.contains(work.state)) {
      throw kernel.rejectStage(
          work, "工作项处于待切割、待切割校验或切割待对齐", "切割阶段已关闭，当前仅可只读查看");
    }
  }

  /**
   * T02 守卫：已归集本轮全部有效命题标注员的切割提交（有效分配 ∩ 已注册且持角色；有效集为空时拒绝）。
   * 被拒请求在调用输入域与修改工作项之前抛出，保持零副作用。
   */
  private void requireEffectiveCutSubmissions(WorkItem work) {
    Set<String> effective =
        kernel.effectiveAssigned(work, PlatformKernel.PROPOSITION_ANNOTATOR_ROLE);
    if (effective.isEmpty()) {
      throw kernel.rejectStage(
          work,
          "本轮尚无有效命题标注员分配，无法归集切割提交",
          "先配置本轮有效命题标注员并待其提交个人切割版");
    }
    Set<String> submitted = new LinkedHashSet<>();
    for (CutRevisionEditor.CutRevision rev : inputFacade.listWorkCuts(work.id)) {
      if (rev.purpose() == CutRevisionEditor.Purpose.PERSONAL
          && rev.submitted()
          && effective.contains(rev.ownerId())) {
        submitted.add(rev.ownerId());
      }
    }
    if (!submitted.containsAll(effective)) {
      List<String> missing = new ArrayList<>();
      for (String id : effective) {
        if (!submitted.contains(id)) {
          missing.add(id);
        }
      }
      throw kernel.rejectStage(
          work,
          "尚未归集全部有效命题标注员的切割提交（缺少：" + String.join("、", missing) + "）",
          "待全部有效命题标注员提交个人切割版后再发起 T02 校验");
    }
  }

  private CutRevisionEditor.CutRevision requireOwnedPersonalCut(
      Actor actor, WorkItem work, String cRev) {
    CutRevisionEditor.CutRevision rev =
        inputFacade.findCutRevision(cRev).orElseThrow(() -> new ApiException("NOT_VISIBLE"));
    if (!work.id.equals(rev.workId())
        || rev.purpose() != CutRevisionEditor.Purpose.PERSONAL
        || !actor.id().equals(rev.ownerId())) {
      throw new ApiException("NOT_VISIBLE");
    }
    return rev;
  }

  private static void syncCutContext(
      WorkItem work, InputPlatformFacade.CutVerificationSnapshot snap) {
    work.cut.cutCount = snap.cutCount();
    work.cut.medianDenominator = snap.medianDenominator();
    work.cut.diffRate = snap.diffRate() == null ? 0.0 : snap.diffRate();
    work.cut.threshold = snap.threshold();
    work.cut.verifyRounds = snap.verifyRounds();
    work.cut.recutPerformed = snap.recutPerformed();
    work.cut.proportionDisputeRaised = snap.proportionDisputeRaised();
    work.cut.independentReports =
        snap.independentReportIds() == null
            ? new ArrayList<>()
            : new ArrayList<>(snap.independentReportIds());
    work.cut.adjudicatorUnifiedCut = snap.adjudicatorUnifiedCut();
    work.cut.adjudicatorBenchmarkCut = snap.adjudicatorBenchmarkCut();
  }

  private static Map<String, Object> cutMutationResponse(
      WorkItem work, InputPlatformFacade.CutMutationView view) {
    Map<String, Object> resp = new LinkedHashMap<>();
    resp.put("workId", work.id);
    resp.put("state", work.state);
    resp.put("workRevision", work.revision);
    resp.put("etag", work.etag());
    resp.put("cutRevision", view.revision());
    resp.put("warnings", view.warnings());
    return resp;
  }

  private static <T> T unwrap(InputPlatformFacade.FacadeResult<T> result) {
    if (result.ok()) {
      return result.data();
    }
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (InputOutcome.Detail d : result.details()) {
      details.add(new ErrorResponse.Detail(d.field(), d.objectId(), d.reason(), d.expected()));
    }
    String code = isBlank(result.errorCode()) ? "VALIDATION_FAILED" : result.errorCode();
    throw new ApiException(code, details, result.message());
  }

  private static String readUtf8(MultipartFile file, String field) {
    try {
      return new String(file.getBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(field, null, "无法读取上传文件内容", "UTF-8 文本文件")),
          "上传文件读取失败");
    }
  }

  private static <E extends Enum<E>> E parseEnum(
      String raw, Class<E> enumType, E defaultValue, String field) {
    if (isBlank(raw)) {
      return defaultValue;
    }
    try {
      return Enum.valueOf(enumType, raw.trim().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  field, raw, "枚举值不合法：" + raw, enumType.getSimpleName())),
          "参数 " + field + " 取值不合法");
    }
  }

  private static int requireInt(JsonNode payload, String field, String objectId) {
    if (payload == null || !payload.hasNonNull(field) || !payload.get(field).isIntegralNumber()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(field, objectId, "缺少或非法的整数字段：" + field, "integer")),
          "缺少或非法的整数字段：" + field);
    }
    return payload.get(field).asInt();
  }

  private static TextInterval parseInterval(JsonNode node, String field) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isObject()
        || !node.hasNonNull("start16")
        || !node.hasNonNull("end16")
        || !node.get("start16").isIntegralNumber()
        || !node.get("end16").isIntegralNumber()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(field, null, "区间须包含整数 start16 与 end16", "{start16,end16}")),
          "区间字段格式非法");
    }
    return buildInterval(node.get("start16").asInt(), node.get("end16").asInt(), field);
  }

  private static TextInterval buildInterval(Integer start16, Integer end16, String field) {
    if (start16 == null && end16 == null) {
      return null;
    }
    if (start16 == null || end16 == null || start16 < 0 || end16 <= start16) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(field, null, "区间必须满足 0 <= start16 < end16", "{start16,end16}")),
          "区间坐标不合法");
    }
    return new TextInterval(start16, end16);
  }

  private static List<String> stringList(JsonNode payload, String field) {
    if (payload == null || !payload.has(field) || !payload.get(field).isArray()) {
      return List.of();
    }
    List<String> out = new ArrayList<>();
    for (JsonNode n : payload.get(field)) {
      if (n != null && !n.isNull() && !n.asText().isBlank()) {
        out.add(n.asText().trim());
      }
    }
    return out;
  }

  private static String resolveFormat(String explicitFormat, String fileName, String fallback) {
    if (!isBlank(explicitFormat)) {
      return explicitFormat.trim().toUpperCase(Locale.ROOT);
    }
    if (!isBlank(fileName) && fileName.contains(".")) {
      String ext = fileName.substring(fileName.lastIndexOf('.') + 1).trim();
      if (!ext.isEmpty()) {
        return ext.toUpperCase(Locale.ROOT);
      }
    }
    return fallback;
  }

  private static String textOrNull(JsonNode node, String field) {
    if (node == null || !node.hasNonNull(field)) {
      return null;
    }
    return node.get(field).asText();
  }

  private static String firstNonBlank(String a, String b) {
    return !isBlank(a) ? a : b;
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }

  private static String nullToEmpty(String s) {
    return s == null ? "" : s;
  }
}
