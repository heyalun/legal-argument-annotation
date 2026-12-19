package cn.edu.nju.legalargument.input;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 输入域默认领域服务实现（纯领域计算，不依赖 HTTP / SQL）。
 *
 * <p>严格对齐 {@code contracts/input/} v1.2 及 {@code contracts/platform/errors.json} 唯一错误码。
 */
public final class DefaultInputDomainService implements InputDomainService {

  public static final long MAX_GUIDE_SIZE_BYTES = 20_971_520L;
  public static final int MAX_DOCUMENTS_PER_TASK = 50;
  public static final double MIN_DIFF_THRESHOLD = 0.05;
  public static final double MAX_DIFF_THRESHOLD = 0.30;

  private static final Set<String> SUPPORTED_GUIDE_EXTENSIONS = Set.of(".pdf", ".docx", ".md");
  private static final Set<String> SUPPORTED_DOCUMENT_FORMATS = Set.of("PDF", "DOCX", "TXT", "TEXT");
  private static final Set<String> REQUIRED_GUIDE_SECTIONS =
      Set.of("ELEMENT_TYPES", "RELATION_TYPES", "DIAGRAM_SYMBOLS");

  @Override
  public InputOutcome importGuide(GuideImportCommand cmd) {
    if (!hasRole(cmd.actorRoles(), "TASK_CREATOR")) {
      return error(
          403,
          "SCOPE_DENIED",
          List.of(new InputOutcome.Detail("actorRoles", null, "仅任务创建者可导入指南", "TASK_CREATOR")),
          Map.of());
    }

    String ext = cmd.fileExtension() == null ? "" : cmd.fileExtension().trim().toLowerCase(Locale.ROOT);
    if (!SUPPORTED_GUIDE_EXTENSIONS.contains(ext)) {
      return error(
          422,
          "FORMAT_UNSUPPORTED",
          List.of(
              new InputOutcome.Detail(
                  "fileExtension", null, "指南仅支持 PDF / DOCX / MD 格式：" + ext, ".pdf/.docx/.md")),
          Map.of());
    }

    if (cmd.sizeBytes() > MAX_GUIDE_SIZE_BYTES) {
      return error(
          413,
          "FILE_TOO_LARGE",
          List.of(
              new InputOutcome.Detail(
                  "sizeBytes", null, "指南文件大小超过 20 MB 上限", "<= 20971520")),
          Map.of());
    }

    if (cmd.versionNumber() == null || cmd.versionNumber().isBlank()) {
      return error(
          422,
          "VALIDATION_FAILED",
          List.of(new InputOutcome.Detail("versionNumber", null, "指南版本号无法识别且未补录", "非空版本号")),
          Map.of("bindingBlocked", true));
    }

    Set<String> present = cmd.presentSections() == null ? Set.of() : cmd.presentSections();
    List<String> missingSections = new ArrayList<>();
    for (String required : REQUIRED_GUIDE_SECTIONS) {
      if (!present.contains(required)) {
        missingSections.add(required);
      }
    }
    if (!missingSections.isEmpty()) {
      return error(
          422,
          "VALIDATION_FAILED",
          List.of(
              new InputOutcome.Detail(
                  "presentSections",
                  null,
                  "指南三章节解析不完整，缺少：" + String.join(", ", missingSections),
                  "ELEMENT_TYPES, RELATION_TYPES, DIAGRAM_SYMBOLS")),
          Map.of("bindingBlocked", true));
    }

    if (cmd.declaredCodes() != null) {
      for (String code : cmd.declaredCodes()) {
        if ("GM-C".equals(code)) {
          return error(
              422,
              "VALIDATION_FAILED",
              List.of(
                  new InputOutcome.Detail(
                      "declaredCodes[GM-C]",
                      null,
                      "指南包含不存在编码 GM-C，合同及合同解释应使用 SM-C",
                      "SM-C")),
              Map.of("bindingBlocked", true));
        }
        if (!LabelDictionary.isValidCode(code)) {
          return error(
              422,
              "VALIDATION_FAILED",
              List.of(
                  new InputOutcome.Detail(
                      "declaredCodes[" + code + "]",
                      null,
                      "指南包含未在唯一标签字典登记的编码：" + code,
                      "15 个封闭标签编码")),
              Map.of("bindingBlocked", true));
        }
      }
    }

    // 同号覆盖分层守卫（NC-IN-18 / NC-IN-07 / GV-03）
    if (cmd.existingRevisionId() != null && Boolean.FALSE.equals(cmd.fingerprintSameAsExisting())) {
      boolean isBound = "BOUND".equals(cmd.existingRevisionState());
      String action = cmd.duplicateAction() == null ? "" : cmd.duplicateAction().trim();

      if (isBound && "OVERWRITE".equals(action)) {
        return error(
            409,
            "STAGE_CLOSED",
            List.of(
                new InputOutcome.Detail(
                    "duplicateAction",
                    cmd.existingRevisionId(),
                    "已绑定指南版本不得同号覆盖，只能另存为新版本",
                    "SAVE_AS_NEW")),
            Map.of(
                "existingVersionKept", true,
                "mustOffer", List.of("另存为新版本")));
      }

      if (action.isEmpty()) {
        return error(
            422,
            "VALIDATION_FAILED",
            List.of(
                new InputOutcome.Detail(
                    "versionNumber",
                    cmd.existingRevisionId(),
                    "版本号重名且文件指纹不同，请选择「覆盖」或「另存为新版本（默认）」",
                    "SAVE_AS_NEW")),
            Map.of(
                "detailsReason", "GUIDE_VERSION_DUPLICATE",
                "mustOffer", List.of("覆盖", "另存为新版本（默认）"),
                "defaultAction", "SAVE_AS_NEW",
                "bindingState", "PENDING_CONFIRMATION",
                "existingVersionKept", true));
      }
    }

    // 编码冲突：不阻断绑定、待创建者确认、不自动改写指南（NC-IN-04 / SR-F1-04 / GV-07）
    if (cmd.contractClassifiedAsGm()) {
      Map<String, Object> attrs = new HashMap<>();
      attrs.put("reportCategory", "CODE_CONFLICT");
      attrs.put("reportMessage", "「合同及合同解释」应为 SM-C 而非 GM 类；只推荐、不自动改写指南内容");
      attrs.put("bindingBlocked", false);
      attrs.put("bindingState", "PENDING_CONFIRMATION");
      attrs.put("requiresCreatorConfirmation", true);
      attrs.put("autoRewriteGuide", false);
      return new InputOutcome(200, null, true, List.of(), attrs);
    }

    return new InputOutcome(
        200,
        null,
        true,
        List.of(),
        Map.of(
            "reportCategory", "CONSISTENT",
            "bindingBlocked", false,
            "bindingState", "PENDING_CONFIRMATION",
            "autoRewriteGuide", false));
  }

  @Override
  public InputOutcome importDocuments(DocumentImportCommand cmd) {
    if (!hasRole(cmd.actorRoles(), "TASK_CREATOR")) {
      return error(
          403,
          "SCOPE_DENIED",
          List.of(new InputOutcome.Detail("actorRoles", null, "仅任务创建者可导入文书", "TASK_CREATOR")),
          Map.of());
    }

    String fmt = cmd.fileFormat() == null ? "" : cmd.fileFormat().trim().toUpperCase(Locale.ROOT);
    if (!SUPPORTED_DOCUMENT_FORMATS.contains(fmt) || !cmd.hasTextLayer()) {
      return error(
          422,
          "FORMAT_UNSUPPORTED",
          List.of(
              new InputOutcome.Detail(
                  "fileFormat", null, "文书格式不支持或缺少可提取文本层（不接受纯图片/加密 PDF）", "带文本层的 PDF/DOCX/TXT")),
          Map.of());
    }

    if (cmd.fileCount() < 1 || cmd.fileCount() > MAX_DOCUMENTS_PER_TASK) {
      return error(
          422,
          "VALIDATION_FAILED",
          List.of(
              new InputOutcome.Detail(
                  "fileCount", null, "单次批量导入文书数量须在 1~50 份以内：" + cmd.fileCount(), "1..50")),
          Map.of());
    }

    if (cmd.reasoningRange() == null || cmd.reasoningRange().length16() <= 0) {
      return error(
          422,
          "VALIDATION_FAILED",
          List.of(
              new InputOutcome.Detail(
                  "reasoningRange", null, "裁判理由为空或提取范围无效，保留候选待人工框选", "length16 > 0")),
          Map.of("candidateKept", true));
    }

    return new InputOutcome(200, null, true, List.of(), Map.of("importedCount", cmd.fileCount()));
  }

  @Override
  public InputOutcome createTask(TaskCreateCommand cmd) {
    if (!hasRole(cmd.actorRoles(), "TASK_CREATOR")) {
      return error(
          403,
          "SCOPE_DENIED",
          List.of(new InputOutcome.Detail("actorRoles", null, "无新建任务权限", "TASK_CREATOR")),
          Map.of());
    }

    if (Double.isNaN(cmd.diffThreshold())
        || cmd.diffThreshold() < MIN_DIFF_THRESHOLD
        || cmd.diffThreshold() > MAX_DIFF_THRESHOLD) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(
              new InputOutcome.Detail(
                  "diffThreshold",
                  null,
                  "切割差异阈值超出允许区间：" + cmd.diffThreshold(),
                  "[0.05, 0.30]")),
          Map.of());
    }

    if (cmd.cutToleranceChars() < 0) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(new InputOutcome.Detail("cutToleranceChars", null, "切割容差不得为负", ">= 0")),
          Map.of());
    }

    return new InputOutcome(
        200,
        null,
        true,
        List.of(),
        Map.of("taskStatus", "DRAFT", "diffThreshold", cmd.diffThreshold()));
  }

  @Override
  public InputOutcome publishTask(TaskPublishCommand cmd) {
    if (!hasRole(cmd.actorRoles(), "TASK_CREATOR")) {
      return error(
          403,
          "SCOPE_DENIED",
          List.of(new InputOutcome.Detail("actorRoles", cmd.taskId(), "仅任务配置者可发布任务", "TASK_CREATOR")),
          Map.of());
    }

    Set<String> distinctAnnotators = new HashSet<>();
    if (cmd.propositionAnnotatorIds() != null) {
      for (String id : cmd.propositionAnnotatorIds()) {
        if (id != null && !id.isBlank()) {
          distinctAnnotators.add(id.trim());
        }
      }
    }

    List<InputOutcome.Detail> missing = new ArrayList<>();
    if (distinctAnnotators.size() < 2) {
      missing.add(
          new InputOutcome.Detail(
              "rounds.proposition.annotatorIds",
              cmd.taskId(),
              "缺失条件：命题轮标注员少于 2 人（当前 " + distinctAnnotators.size() + " 人）",
              ">= 2"));
    }
    if (cmd.propositionAdjudicatorId() == null || cmd.propositionAdjudicatorId().isBlank()) {
      missing.add(
          new InputOutcome.Detail(
              "rounds.proposition.adjudicatorId", cmd.taskId(), "缺失条件：缺少命题轮裁定者", "1 人"));
    }
    if (!missing.isEmpty()) {
      return error(422, "VALIDATION_FAILED", missing, Map.of());
    }

    // 同轮兼任必须记录兼任标记（NC-IN-13 / R-TASK-09 / FR-F2-08）
    if (distinctAnnotators.contains(cmd.propositionAdjudicatorId().trim())
        && !cmd.coAssignmentAcknowledged()) {
      return error(
          422,
          "VALIDATION_FAILED",
          List.of(
              new InputOutcome.Detail(
                  "coAssignmentAcknowledged",
                  cmd.taskId(),
                  "同一用户同时担任命题轮标注员与裁定者，须显式确认并记录兼任标记",
                  "true")),
          Map.of());
    }

    return new InputOutcome(
        200,
        null,
        true,
        List.of(),
        Map.of(
            "taskStatus", "PUBLISHED",
            "coAssignmentRecorded", distinctAnnotators.contains(cmd.propositionAdjudicatorId().trim())));
  }

  @Override
  public InputOutcome rebindTaskGuide(TaskGuideRebindCommand cmd) {
    if (!hasRole(cmd.actorRoles(), "TASK_CREATOR")) {
      return error(
          403,
          "SCOPE_DENIED",
          List.of(new InputOutcome.Detail("actorRoles", cmd.taskId(), "仅任务配置者可修改指南绑定", "TASK_CREATOR")),
          Map.of());
    }

    if (!"DRAFT".equals(cmd.currentTaskStatus())) {
      return error(
          409,
          "STAGE_CLOSED",
          List.of(
              new InputOutcome.Detail(
                  "guideRevisionId",
                  cmd.taskId(),
                  "任务已开始（当前状态 " + cmd.currentTaskStatus() + "），不得换绑指南版本（BR02 / FR-F1-08）",
                  "仅 DRAFT 状态可调整绑定")),
          Map.of());
    }

    return new InputOutcome(
        200, null, true, List.of(), Map.of("guideRevisionId", cmd.newGuideRevisionId()));
  }

  @Override
  public InputOutcome validateLabelUsage(LabelUsageCommand cmd) {
    if (!LabelDictionary.isValidCode(cmd.chosenCode())) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(
              new InputOutcome.Detail(
                  "typeCode", cmd.draftId(), "非法的标签编码：" + cmd.chosenCode(), "唯一标签字典 15 码")),
          Map.of());
    }

    if (cmd.contractContent() && LabelDictionary.isGmSubtype(cmd.chosenCode())) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(
              new InputOutcome.Detail(
                  "typeCode",
                  cmd.draftId(),
                  "合同及合同解释禁止标为 GM 子类（" + cmd.chosenCode() + "），应改标 SM-C（FR-F4-04 / LR-04）",
                  "SM-C")),
          Map.of());
    }

    return new InputOutcome(200, null, true, List.of(), Map.of("typeCode", cmd.chosenCode()));
  }

  @Override
  public InputOutcome validateRelationEndpoint(RelationEndpointCommand cmd) {
    if (LabelDictionary.isNonProposition(cmd.endpointCode())) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(
              new InputOutcome.Detail(
                  "endpointCode",
                  cmd.draftId(),
                  "非命题要素（" + cmd.endpointCode() + "）不得作为任何关系端点（FR-F4-05 / FR-F6-03 / CR-06）",
                  "命题 9 码")),
          Map.of());
    }
    if (!LabelDictionary.isProposition(cmd.endpointCode())) {
      return error(
          422,
          "INVALID_OPERAND",
          List.of(
              new InputOutcome.Detail(
                  "endpointCode", cmd.draftId(), "非法的关系端点编码：" + cmd.endpointCode(), "命题 9 码")),
          Map.of());
    }

    return new InputOutcome(200, null, true, List.of(), Map.of("endpointCode", cmd.endpointCode()));
  }

  private static boolean hasRole(Set<String> roles, String requiredRole) {
    return roles != null && roles.contains(requiredRole);
  }

  private static InputOutcome error(
      int httpStatus, String errorCode, List<InputOutcome.Detail> details, Map<String, Object> attrs) {
    return new InputOutcome(httpStatus, errorCode, false, details, attrs);
  }
}
