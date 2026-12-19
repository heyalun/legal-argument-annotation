package cn.edu.nju.legalargument.input;

/**
 * 契约测试先红阶段的占位实现（所有领域方法尚未实现）。
 *
 * <p>待各条契约测试就位后，在后续实现任务中逐步替换为真实领域逻辑，使 18 条用例由红转绿。
 */
public final class UnimplementedInputDomainService implements InputDomainService {

  @Override
  public InputOutcome importGuide(GuideImportCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: importGuide");
  }

  @Override
  public InputOutcome importDocuments(DocumentImportCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: importDocuments");
  }

  @Override
  public InputOutcome createTask(TaskCreateCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: createTask");
  }

  @Override
  public InputOutcome publishTask(TaskPublishCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: publishTask");
  }

  @Override
  public InputOutcome rebindTaskGuide(TaskGuideRebindCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: rebindTaskGuide");
  }

  @Override
  public InputOutcome validateLabelUsage(LabelUsageCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: validateLabelUsage");
  }

  @Override
  public InputOutcome validateRelationEndpoint(RelationEndpointCommand command) {
    throw new UnsupportedOperationException("NOT_IMPLEMENTED: validateRelationEndpoint");
  }
}
