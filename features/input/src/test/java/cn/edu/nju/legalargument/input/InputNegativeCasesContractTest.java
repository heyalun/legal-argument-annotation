package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 输入域契约测试（18 条机读用例，来源：{@code contracts/input/negative-cases.json} v1.4）。
 *
 * <p>由先红阶段演进至实现阶段：现注入 {@link DefaultInputDomainService}，
 * 18 条行为用例与 1 条清单守卫应全部绿灯通过。
 */
class InputNegativeCasesContractTest {

  private static final Set<String> ALL_THREE_SECTIONS =
      Set.of("ELEMENT_TYPES", "RELATION_TYPES", "DIAGRAM_SYMBOLS");

  private final InputDomainService service = new DefaultInputDomainService();

  @Test
  @DisplayName("契约清单守卫：contracts/input/negative-cases.json 共 18 条用例与本测试类 1:1 覆盖")
  void contractNegativeCasesInventoryMatchesAll18Cases() throws IOException {
    Path contractFile = resolveContractFile();
    String json = Files.readString(contractFile, StandardCharsets.UTF_8);

    Matcher idMatcher = Pattern.compile("\"id\"\\s*:\\s*\"(NC-IN-\\d{2})\"").matcher(json);
    Set<String> contractIds = new TreeSet<>();
    while (idMatcher.find()) {
      contractIds.add(idMatcher.group(1));
    }

    assertTrue(
        json.contains("\"contractVersion\": \"v1.4\""),
        "contracts/input/negative-cases.json 版本应已同步至 v1.4");
    assertEquals(18, contractIds.size(), "contracts/input/negative-cases.json 应包含 18 条用例");

    Set<String> testMethodIds =
        Arrays.stream(InputNegativeCasesContractTest.class.getDeclaredMethods())
            .filter(m -> m.isAnnotationPresent(Test.class))
            .map(Method::getName)
            .filter(name -> name.startsWith("ncIn"))
            .map(name -> "NC-IN-" + name.substring(4, 6))
            .collect(Collectors.toCollection(TreeSet::new));

    assertEquals(contractIds, testMethodIds, "每条契约用例必须有且仅有一个对应的自动化测试方法");
  }

  @Test
  @DisplayName("NC-IN-01 指南文件格式不支持（.txt → 422 FORMAT_UNSUPPORTED）")
  void ncIn01_guideFileFormatUnsupported() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".txt",
                1024L,
                "v1.2",
                "sha256:aaa",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C"),
                false,
                null,
                null,
                null,
                null,
                null));

    assertEquals(422, outcome.httpStatus());
    assertEquals("FORMAT_UNSUPPORTED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-02 指南文件超过 20MB（20971521 bytes → 413 FILE_TOO_LARGE）")
  void ncIn02_guideFileTooLarge() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".pdf",
                20_971_521L,
                "v1.2",
                "sha256:big",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C"),
                false,
                null,
                null,
                null,
                null,
                null));

    assertEquals(413, outcome.httpStatus());
    assertEquals("FILE_TOO_LARGE", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-03 指南含不存在编码 GM-C（422 VALIDATION_FAILED 且定位 GM-C）")
  void ncIn03_guideContainsInvalidCodeGmC() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                2048L,
                "v1.2",
                "sha256:gmc",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "GM-C"),
                false,
                null,
                null,
                null,
                null,
                null));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertFalse(outcome.persisted());
    assertTrue(
        outcome.details().stream()
            .anyMatch(d -> containsText(d.field(), "GM-C") || containsText(d.reason(), "GM-C")),
        "details 必须定位到具体非法编码 GM-C");
  }

  @Test
  @DisplayName("NC-IN-04 合同及合同解释归入 GM 类：标记 CODE_CONFLICT、不阻断、待确认、不自动改写")
  void ncIn04_contractClassifiedAsGmMarksCodeConflictWithoutBlocking() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                4096L,
                "v1.2",
                "sha256:smc-conflict",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C", "GM-L"),
                true,
                null,
                null,
                null,
                null,
                null));

    assertEquals(200, outcome.httpStatus());
    assertNull(outcome.errorCode());
    assertTrue(outcome.persisted());
    assertEquals("CODE_CONFLICT", outcome.attributes().get("reportCategory"));
    assertEquals(Boolean.FALSE, outcome.attributes().get("bindingBlocked"));
    assertEquals("PENDING_CONFIRMATION", outcome.attributes().get("bindingState"));
    assertEquals(Boolean.TRUE, outcome.attributes().get("requiresCreatorConfirmation"));
    assertEquals(Boolean.FALSE, outcome.attributes().get("autoRewriteGuide"));
    assertTrue(
        containsText(String.valueOf(outcome.attributes().get("reportMessage")), "SM-C"),
        "校验报告必须推荐修正为 SM-C");
  }

  @Test
  @DisplayName("NC-IN-05 关系类型或图示符号章节缺一（422 VALIDATION_FAILED，阻断绑定）")
  void ncIn05_guideMissingDiagramSymbolsSection() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                2048L,
                "v1.2",
                "sha256:missing-sec",
                Set.of("ELEMENT_TYPES", "RELATION_TYPES"),
                Set.of("IS", "SF", "SM-C"),
                false,
                null,
                null,
                null,
                null,
                null));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertEquals(Boolean.TRUE, outcome.attributes().get("bindingBlocked"));
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-06 指南版本号无法识别且未补录（422 VALIDATION_FAILED，阻断绑定）")
  void ncIn06_guideMissingVersionNumber() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".md",
                1024L,
                null,
                "sha256:no-ver",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C"),
                false,
                null,
                null,
                null,
                null,
                null));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertEquals(Boolean.TRUE, outcome.attributes().get("bindingBlocked"));
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-07 重复版本号且指纹不同、未选择覆盖或另存（422 VALIDATION_FAILED，默认另存）")
  void ncIn07_duplicateGuideVersionDifferentFingerprintUnchosen() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                4096L,
                "v1.2",
                "sha256:new-fp",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C"),
                false,
                "gRev-v1.2",
                "PENDING_CONFIRMATION",
                null,
                Boolean.FALSE,
                null));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertFalse(outcome.persisted());
    assertEquals("GUIDE_VERSION_DUPLICATE", outcome.attributes().get("detailsReason"));
    assertEquals("SAVE_AS_NEW", outcome.attributes().get("defaultAction"));
    assertEquals("PENDING_CONFIRMATION", outcome.attributes().get("bindingState"));
    assertEquals(Boolean.TRUE, outcome.attributes().get("existingVersionKept"));
    assertOfferContains(outcome.attributes().get("mustOffer"), "覆盖");
    assertOfferContains(outcome.attributes().get("mustOffer"), "另存为新版本");
  }

  @Test
  @DisplayName("NC-IN-08 文书文件格式不支持（无文本层图片/加密 PDF → 422 FORMAT_UNSUPPORTED）")
  void ncIn08_documentFileFormatUnsupported() {
    InputOutcome outcome =
        service.importDocuments(
            new InputDomainService.DocumentImportCommand(
                Set.of("TASK_CREATOR"), "PDF", false, 1, new TextInterval(0, 100)));

    assertEquals(422, outcome.httpStatus());
    assertEquals("FORMAT_UNSUPPORTED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-09 批量导入文书超过 50 份（51 份 → 422 VALIDATION_FAILED）")
  void ncIn09_batchImportExceeds50Documents() {
    InputOutcome outcome =
        service.importDocuments(
            new InputDomainService.DocumentImportCommand(
                Set.of("TASK_CREATOR"), "DOCX", true, 51, new TextInterval(0, 100)));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-10 裁判理由为空或范围无效（422 VALIDATION_FAILED，保留候选）")
  void ncIn10_emptyReasoningRange() {
    InputOutcome outcome =
        service.importDocuments(
            new InputDomainService.DocumentImportCommand(
                Set.of("TASK_CREATOR"), "DOCX", true, 1, new TextInterval(0, 0)));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertEquals(Boolean.TRUE, outcome.attributes().get("candidateKept"));
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-11 已开始任务换绑指南版本（409 STAGE_CLOSED）")
  void ncIn11_rebindGuideOnPublishedTask() {
    InputOutcome outcome =
        service.rebindTaskGuide(
            new InputDomainService.TaskGuideRebindCommand(
                Set.of("TASK_CREATOR"), "t_2026_001", "PUBLISHED", "gRev-v1.3"));

    assertEquals(409, outcome.httpStatus());
    assertEquals("STAGE_CLOSED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-12 命题轮标注员不足 2 人时发布任务（422 VALIDATION_FAILED，报告缺失条件）")
  void ncIn12_publishTaskWithFewerThanTwoPropositionAnnotators() {
    InputOutcome outcome =
        service.publishTask(
            new InputDomainService.TaskPublishCommand(
                Set.of("TASK_CREATOR"), "t_2026_001", List.of("u_a"), "u_j", false));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertFalse(outcome.persisted());
    assertTrue(
        outcome.details().stream()
            .anyMatch(d -> containsText(d.reason(), "标注员") || containsText(d.expected(), "2")),
        "details 必须报告缺失条件（命题轮标注员少于 2 人）");
  }

  @Test
  @DisplayName("NC-IN-13 同轮兼任未记录兼任标记（422 VALIDATION_FAILED）")
  void ncIn13_sameUserAnnotatorAndAdjudicatorWithoutAcknowledgement() {
    InputOutcome outcome =
        service.publishTask(
            new InputDomainService.TaskPublishCommand(
                Set.of("TASK_CREATOR"), "t_2026_001", List.of("u_a", "u_b"), "u_a", false));

    assertEquals(422, outcome.httpStatus());
    assertEquals("VALIDATION_FAILED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-14 合同内容标为 GM-L（422 INVALID_OPERAND，定位 typeCode 应改 SM-C）")
  void ncIn14_contractContentLabeledAsGmL() {
    InputOutcome outcome =
        service.validateLabelUsage(
            new InputDomainService.LabelUsageCommand(
                Set.of("PROPOSITION_ANNOTATOR"),
                "w_2026_001",
                "d_prop_01",
                "双方在合同中约定违约金比例",
                true,
                "GM-L"));

    assertEquals(422, outcome.httpStatus());
    assertEquals("INVALID_OPERAND", outcome.errorCode());
    assertFalse(outcome.persisted());
    assertTrue(
        outcome.details().stream()
            .anyMatch(
                d ->
                    containsText(d.field(), "typeCode")
                        && (containsText(d.expected(), "SM-C")
                            || containsText(d.reason(), "SM-C"))),
        "details 必须定位字段 typeCode 并提示应改 SM-C");
  }

  @Test
  @DisplayName("NC-IN-15 非命题要素 IS 作为关系端点（422 INVALID_OPERAND）")
  void ncIn15_nonPropositionUsedAsRelationEndpoint() {
    InputOutcome outcome =
        service.validateRelationEndpoint(
            new InputDomainService.RelationEndpointCommand(
                Set.of("RELATION_ANNOTATOR"), "w_2026_001", "d_rel_01", "IS"));

    assertEquals(422, outcome.httpStatus());
    assertEquals("INVALID_OPERAND", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-16 切割差异阈值超出允许区间 [0.05, 0.30]（0.5 → 422 INVALID_OPERAND）")
  void ncIn16_diffThresholdOutOfRange() {
    InputOutcome outcome =
        service.createTask(
            new InputDomainService.TaskCreateCommand(
                Set.of("TASK_CREATOR"), "合同纠纷标注任务", "gRev-v1.2", 0.50, 2));

    assertEquals(422, outcome.httpStatus());
    assertEquals("INVALID_OPERAND", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-17 无新建权角色创建任务（PROPOSITION_ANNOTATOR → 403 SCOPE_DENIED）")
  void ncIn17_unauthorizedRoleCreatesTask() {
    InputOutcome outcome =
        service.createTask(
            new InputDomainService.TaskCreateCommand(
                Set.of("PROPOSITION_ANNOTATOR"), "无权任务", "gRev-v1.2", 0.10, 2));

    assertEquals(403, outcome.httpStatus());
    assertEquals("SCOPE_DENIED", outcome.errorCode());
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("NC-IN-18 已绑定指南版本被同号覆盖（409 STAGE_CLOSED，原版本保留，仅允许另存为新版本）")
  void ncIn18_overwriteBoundGuideVersionRejected() {
    InputOutcome outcome =
        service.importGuide(
            new InputDomainService.GuideImportCommand(
                Set.of("TASK_CREATOR"),
                ".docx",
                4096L,
                "v1.2",
                "sha256:new-fp-bound",
                ALL_THREE_SECTIONS,
                Set.of("IS", "SF", "SM-C"),
                false,
                "gRev-v1.2",
                "BOUND",
                "t_2026_001",
                Boolean.FALSE,
                "OVERWRITE"));

    assertEquals(409, outcome.httpStatus());
    assertEquals("STAGE_CLOSED", outcome.errorCode());
    assertEquals(Boolean.TRUE, outcome.attributes().get("existingVersionKept"));
    assertOfferContains(outcome.attributes().get("mustOffer"), "另存为新版本");
    assertFalse(outcome.persisted());
  }

  @Test
  @DisplayName("issue #30：task-config.schema.json 的 deadlineAt 正则对齐 Instant.parse（支持 0~9 位小数秒）")
  void deadlineAtSchemaPatternAcceptsUpToNineFractionalDigits() throws IOException {
    Path schemaFile = resolveContractFile().resolveSibling("task-config.schema.json");
    String schemaJson = Files.readString(schemaFile, StandardCharsets.UTF_8);

    Matcher block =
        Pattern.compile("\"deadlineAt\"\\s*:\\s*\\{[^{}]*\"pattern\"\\s*:\\s*\"([^\"]+)\"", Pattern.DOTALL)
            .matcher(schemaJson);
    assertTrue(block.find(), "task-config.schema.json 应声明 deadlineAt.pattern");
    Pattern deadlinePattern = Pattern.compile(block.group(1).replace("\\\\", "\\"));

    assertTrue(deadlinePattern.matcher("2026-12-31T23:59:59Z").matches());
    assertTrue(deadlinePattern.matcher("2026-12-31T23:59:59.123456Z").matches());
    assertTrue(deadlinePattern.matcher("2026-12-31T23:59:59.123456789Z").matches());
    assertFalse(deadlinePattern.matcher("2026-12-31T23:59:59.1234567890Z").matches());
    assertFalse(deadlinePattern.matcher("2026-12-31T23:59:59").matches());
    assertFalse(deadlinePattern.matcher("2026-12-31T23:59:59+08:00").matches());
  }

  private static Path resolveContractFile() {
    Path fromRepoRoot = Path.of("contracts/input/negative-cases.json");
    if (Files.exists(fromRepoRoot)) {
      return fromRepoRoot;
    }
    Path fromModuleDir = Path.of("../../contracts/input/negative-cases.json");
    if (Files.exists(fromModuleDir)) {
      return fromModuleDir;
    }
    throw new IllegalStateException(
        "未找到 contracts/input/negative-cases.json，当前工作目录：" + Path.of("").toAbsolutePath());
  }

  private static boolean containsText(String text, String needle) {
    return text != null && text.contains(needle);
  }

  private static void assertOfferContains(Object mustOffer, String expectedSubstring) {
    assertTrue(mustOffer instanceof Collection<?>, "mustOffer 应为选项集合");
    boolean matched =
        ((Collection<?>) mustOffer)
            .stream().anyMatch(item -> item != null && item.toString().contains(expectedSubstring));
    assertTrue(matched, "mustOffer 必须包含选项：" + expectedSubstring);
  }
}
