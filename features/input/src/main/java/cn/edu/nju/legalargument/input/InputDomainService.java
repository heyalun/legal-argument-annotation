package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.util.List;
import java.util.Set;

/**
 * 输入域（features/input）领域门面接口。
 *
 * <p>对齐 {@code contracts/input/} v1.2（指南导入、文书导入与抽取、任务配置与发布、标签字典护栏）。
 * 领域层不直接依赖 HTTP 或 SQL 实现。
 */
public interface InputDomainService {

  /** 指南导入与三章节校验（POST /api/v1/annotation/guides/import）。 */
  InputOutcome importGuide(GuideImportCommand command);

  /** 文书批量导入与裁判理由范围校验（POST /api/v1/annotation/documents/import）。 */
  InputOutcome importDocuments(DocumentImportCommand command);

  /** 创建任务草稿并校验配置（POST /api/v1/annotation/tasks）。 */
  InputOutcome createTask(TaskCreateCommand command);

  /** 发布任务并校验命题轮人员与兼任标记（POST /api/v1/annotation/tasks/{taskId}/publish）。 */
  InputOutcome publishTask(TaskPublishCommand command);

  /** 已开始任务换绑指南版本守卫（POST /api/v1/annotation/tasks/{taskId}/guide）。 */
  InputOutcome rebindTaskGuide(TaskGuideRebindCommand command);

  /** 标签字典使用护栏校验（如合同内容强制指向 SM-C，LR-04 / FR-F4-04）。 */
  InputOutcome validateLabelUsage(LabelUsageCommand command);

  /** 关系端点资格护栏校验（六类非命题要素不得作关系端点，LR-06 / FR-F4-05 / FR-F6-03）。 */
  InputOutcome validateRelationEndpoint(RelationEndpointCommand command);

  record GuideImportCommand(
      Set<String> actorRoles,
      String fileExtension,
      long sizeBytes,
      String versionNumber,
      String fileFingerprint,
      Set<String> presentSections,
      Set<String> declaredCodes,
      boolean contractClassifiedAsGm,
      String existingRevisionId,
      String existingRevisionState,
      String existingBoundTaskId,
      Boolean fingerprintSameAsExisting,
      String duplicateAction) {}

  record DocumentImportCommand(
      Set<String> actorRoles,
      String fileFormat,
      boolean hasTextLayer,
      int fileCount,
      TextInterval reasoningRange) {}

  record TaskCreateCommand(
      Set<String> actorRoles,
      String taskName,
      String guideRevisionId,
      double diffThreshold,
      int cutToleranceChars) {}

  record TaskPublishCommand(
      Set<String> actorRoles,
      String taskId,
      List<String> propositionAnnotatorIds,
      String propositionAdjudicatorId,
      boolean coAssignmentAcknowledged) {}

  record TaskGuideRebindCommand(
      Set<String> actorRoles,
      String taskId,
      String currentTaskStatus,
      String newGuideRevisionId) {}

  record LabelUsageCommand(
      Set<String> actorRoles,
      String workId,
      String draftId,
      String text,
      boolean contractContent,
      String chosenCode) {}

  record RelationEndpointCommand(
      Set<String> actorRoles,
      String workId,
      String draftId,
      String endpointCode) {}
}
