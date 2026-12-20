package cn.edu.nju.legalargument.input;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 指南解析、三章节抽取与双降级入口引擎（来源：{@code contracts/input/guide-structure.json} v1.3）。
 *
 * <p>对齐 FR-F1-01~08、SR-F1-01~05、GV-01~07：
 * <ul>
 *   <li>支持自动解析（{@code PARSED}）以及解析失败时的两种降级入口：{@code MANUAL}（手工录入）、{@code TEMPLATE_PASTE}（从模板粘贴）；
 *   <li>版本号来源顺序：封面 → 页眉 → 文件名，三处均无法识别时须由创建者补录（GV-01）；
 *   <li>五类校验报告（CONSISTENT / MISSING / EXTRA / CODE_CONFLICT / SEMANTIC_CONFLICT），仅 SEMANTIC_CONFLICT 与缺关系/图示章节阻断绑定（GV-07）；
 *   <li>编码冲突（如「合同及合同解释」归入 GM 类）只推荐 SM-C、不阻断、不自动改写指南原文（FR-F1-06 / SR-F1-04）。
 * </ul>
 */
public final class GuideParser {

  private static final Pattern VERSION_PATTERN =
      Pattern.compile("(?i)(?<![A-Za-z0-9])v\\d+(?:\\.\\d+)+(?![A-Za-z0-9])");
  private static final Pattern CODE_TOKEN_PATTERN =
      Pattern.compile("\\b(GM-[A-Z]|SM-C|Non-O|IS|AS|SS|JG|JD|SF|GF|SM|Non)\\b");

  private GuideParser() {}

  public enum ExtractionMode {
    PARSED,
    MANUAL,
    TEMPLATE_PASTE
  }

  public enum ReportCategory {
    CONSISTENT,
    MISSING,
    EXTRA,
    CODE_CONFLICT,
    SEMANTIC_CONFLICT
  }

  public record ValidationReportItem(
      ReportCategory category,
      String code,
      String location,
      String message,
      String suggestedFix,
      boolean blocking) {}

  public record CalibrationEntry(
      ReportCategory category,
      String originalText,
      String revisedText,
      String operatorId,
      String operatedAtUtc) {}

  public record GuideRevisionDraft(
      String gRev,
      String versionNumber,
      String title,
      String importedAtUtc,
      String fileFingerprint,
      String fileFormat,
      ExtractionMode extractionMode,
      Map<String, String> sections,
      Set<String> extractedCodes,
      List<ValidationReportItem> reportItems,
      List<CalibrationEntry> calibrationList,
      boolean bindingBlocked,
      String bindingState,
      boolean autoRewriteGuide) {}

  /**
   * 自动解析文本/Markdown/已提取文本层的指南内容（PARSED 模式）。
   *
   * <p>版本号按 GV-01 顺序提取：封面（coverText）→ 页眉（headerText）→ 文件名（fileName）→ 人工补录（manualVersionOverride）。
   */
  public static GuideRevisionDraft parseText(
      String coverText,
      String headerText,
      String fileName,
      String bodyText,
      String fileFormat,
      String manualVersionOverride,
      Instant importedAt) {
    return buildDraft(
        coverText,
        headerText,
        fileName,
        bodyText == null ? "" : bodyText,
        fileFormat,
        manualVersionOverride,
        ExtractionMode.PARSED,
        List.of(),
        importedAt);
  }

  /** 降级入口 1：从模板粘贴（TEMPLATE_PASTE，FR-F1-03），同样生成指纹与修正清单。 */
  public static GuideRevisionDraft fromTemplatePaste(
      String title,
      String pastedTemplateText,
      String versionNumber,
      List<CalibrationEntry> calibrationList,
      Instant importedAt) {
    return buildDraft(
        title,
        null,
        null,
        pastedTemplateText == null ? "" : pastedTemplateText,
        "MD",
        versionNumber,
        ExtractionMode.TEMPLATE_PASTE,
        calibrationList == null ? List.of() : calibrationList,
        importedAt);
  }

  /** 降级入口 2：手工录入三章节结构（MANUAL，FR-F1-03），同样生成指纹与修正清单。 */
  public static GuideRevisionDraft fromManualEntry(
      String title,
      String versionNumber,
      String elementTypesSection,
      String relationTypesSection,
      String diagramSymbolsSection,
      List<CalibrationEntry> calibrationList,
      Instant importedAt) {
    Map<String, String> manualSections = new LinkedHashMap<>();
    if (elementTypesSection != null && !elementTypesSection.isBlank()) {
      manualSections.put("ELEMENT_TYPES", elementTypesSection);
    }
    if (relationTypesSection != null && !relationTypesSection.isBlank()) {
      manualSections.put("RELATION_TYPES", relationTypesSection);
    }
    if (diagramSymbolsSection != null && !diagramSymbolsSection.isBlank()) {
      manualSections.put("DIAGRAM_SYMBOLS", diagramSymbolsSection);
    }
    String canonicalSource =
        (title == null ? "" : title)
            + "\n"
            + manualSections.getOrDefault("ELEMENT_TYPES", "")
            + "\n"
            + manualSections.getOrDefault("RELATION_TYPES", "")
            + "\n"
            + manualSections.getOrDefault("DIAGRAM_SYMBOLS", "");

    return evaluateSections(
        title == null ? "手工录入指南" : title,
        versionNumber,
        canonicalSource,
        "MANUAL",
        ExtractionMode.MANUAL,
        manualSections,
        calibrationList == null ? List.of() : calibrationList,
        importedAt);
  }

  /** 按 GV-01 顺序提取版本号：封面 → 页眉 → 文件名 → 人工补录。 */
  public static String resolveVersionNumber(
      String coverText, String headerText, String fileName, String manualVersionOverride) {
    String fromCover = findVersion(coverText);
    if (fromCover != null) {
      return fromCover;
    }
    String fromHeader = findVersion(headerText);
    if (fromHeader != null) {
      return fromHeader;
    }
    String fromFile = findVersion(fileName);
    if (fromFile != null) {
      return fromFile;
    }
    if (manualVersionOverride != null && !manualVersionOverride.isBlank()) {
      return manualVersionOverride.trim();
    }
    return null;
  }

  private static GuideRevisionDraft buildDraft(
      String coverText,
      String headerText,
      String fileName,
      String bodyText,
      String fileFormat,
      String manualVersionOverride,
      ExtractionMode mode,
      List<CalibrationEntry> calibrationList,
      Instant importedAt) {
    String version = resolveVersionNumber(coverText, headerText, fileName, manualVersionOverride);
    Map<String, String> sections = extractThreeSections(bodyText);
    String title =
        (coverText != null && !coverText.isBlank())
            ? coverText.lines().findFirst().orElse("未命名指南").trim()
            : (fileName != null && !fileName.isBlank() ? fileName : "未命名指南");
    return evaluateSections(
        title, version, bodyText, fileFormat, mode, sections, calibrationList, importedAt);
  }

  private static GuideRevisionDraft evaluateSections(
      String title,
      String versionNumber,
      String rawContentForFingerprint,
      String fileFormat,
      ExtractionMode mode,
      Map<String, String> sections,
      List<CalibrationEntry> calibrationList,
      Instant importedAt) {
    List<ValidationReportItem> items = new ArrayList<>();
    boolean blocked = false;

    if (versionNumber == null || versionNumber.isBlank()) {
      blocked = true;
      items.add(
          new ValidationReportItem(
              ReportCategory.MISSING,
              "versionNumber",
              "封面/页眉/文件名",
              "版本号无法识别且未补录，不允许绑定（FR-F1-04 / GV-01）",
              "请补录指南版本号（如 v1.2）",
              true));
    }

    if (!sections.containsKey("ELEMENT_TYPES")) {
      blocked = true;
      items.add(
          new ValidationReportItem(
              ReportCategory.MISSING,
              "ELEMENT_TYPES",
              "§4 要素类型体系",
              "缺少要素类型体系章节",
              "请补齐要素类型体系或改用手工录入/模板粘贴",
              true));
    }
    if (!sections.containsKey("RELATION_TYPES")) {
      blocked = true;
      items.add(
          new ValidationReportItem(
              ReportCategory.MISSING,
              "RELATION_TYPES",
              "§5 命题间关系类型",
              "缺少命题间关系类型章节，判定解析不完整并阻断绑定（FR-F1-07）",
              "请补齐五类关系类型（S/A/J/M/I）章节",
              true));
    }
    if (!sections.containsKey("DIAGRAM_SYMBOLS")) {
      blocked = true;
      items.add(
          new ValidationReportItem(
              ReportCategory.MISSING,
              "DIAGRAM_SYMBOLS",
              "§6 图示规则",
              "缺少法律论证结构图示规则章节，判定解析不完整并阻断绑定（FR-F1-07）",
              "请补齐图示符号与关系类型成对映射章节",
              true));
    }

    String elementSection = sections.getOrDefault("ELEMENT_TYPES", "");
    Set<String> extractedCodes = extractCodes(elementSection);

    // GV-05：含不存在编码 GM-C 阻断并定位
    if (extractedCodes.contains("GM-C")) {
      blocked = true;
      items.add(
          new ValidationReportItem(
              ReportCategory.SEMANTIC_CONFLICT,
              "GM-C",
              "§4 要素类型体系",
              "检测到不存在编码 GM-C，合同及合同解释应使用 SM-C（UC01 分支 2a / GV-05）",
              "请更正为 SM-C",
              true));
    }

    // D-02：旧称 Non 提示已由 Non-O 取代
    if (extractedCodes.contains("Non") && !extractedCodes.contains("Non-O")) {
      items.add(
          new ValidationReportItem(
              ReportCategory.CODE_CONFLICT,
              "Non",
              "§4.1 非命题要素",
              "检测到旧称 Non，现行基线已统一为 Non-O（D-02）",
              "建议确认映射至 Non-O（不自动改写原文）",
              false));
    }

    // SR-F1-04 / FR-F1-05 / FR-F1-06 / GV-07：「合同及合同解释」归入一般规范判断 → 编码冲突、不阻断、不自动改写
    if (detectContractMisclassifiedUnderGm(elementSection)) {
      items.add(
          new ValidationReportItem(
              ReportCategory.CODE_CONFLICT,
              "SM-C",
              "§4.2 命题要素类型体系",
              "检测到「合同及合同解释」被归入一般规范判断（GM 类）；应为 SM-C，只推荐、不自动改写指南内容（SR-F1-04）",
              "推荐修正为 SM-C（待创建者确认）",
              false));
    }

    // 对比内置 15 码基线：缺项计入 MISSING（不阻断），多余未知编码计入 EXTRA（不阻断）
    for (String baseCode : LabelDictionary.ALL_VALID_CODES) {
      if (!elementSection.isBlank() && !extractedCodes.contains(baseCode)) {
        items.add(
            new ValidationReportItem(
                ReportCategory.MISSING,
                baseCode,
                "§4 要素类型体系",
                "要素类型体系未显式包含内置基线编码：" + baseCode,
                "请核对指南是否启用该编码",
                false));
      }
    }
    for (String found : extractedCodes) {
      if (!LabelDictionary.isValidCode(found) && !LabelDictionary.isInvalidOrDeprecated(found)) {
        items.add(
            new ValidationReportItem(
                ReportCategory.EXTRA,
                found,
                "§4 要素类型体系",
                "检测到内置基线之外的扩展编码：" + found,
                "请确认是否需新指南版本登记",
                false));
      }
    }

    if (items.isEmpty()) {
      items.add(
          new ValidationReportItem(
              ReportCategory.CONSISTENT,
              "ALL",
              "三章节",
              "三章节完整且与 15 码内置标签基线完全一致",
              null,
              false));
    }

    String gRev = versionNumber == null || versionNumber.isBlank() ? null : "gRev-" + versionNumber;
    String fingerprint = sha256Hex(rawContentForFingerprint == null ? "" : rawContentForFingerprint);
    String ts = (importedAt == null ? Instant.now() : importedAt).toString();

    return new GuideRevisionDraft(
        gRev,
        versionNumber,
        title,
        ts,
        fingerprint,
        fileFormat,
        mode,
        Map.copyOf(sections),
        Set.copyOf(extractedCodes),
        List.copyOf(items),
        List.copyOf(calibrationList),
        blocked,
        blocked ? "BLOCKED" : "PENDING_CONFIRMATION",
        false);
  }

  /** 抽取三章节正文：要素类型体系 / 命题间关系类型 / 图示规则。 */
  static Map<String, String> extractThreeSections(String bodyText) {
    Map<String, String> result = new LinkedHashMap<>();
    if (bodyText == null || bodyText.isBlank()) {
      return result;
    }

    String currentKey = null;
    StringBuilder buffer = new StringBuilder();
    for (String line : bodyText.split("\\R", -1)) {
      String trimmed = line.trim();
      String matchedSection = matchSectionHeading(trimmed);
      if (matchedSection != null) {
        if (currentKey != null && !buffer.toString().isBlank()) {
          result.put(currentKey, buffer.toString().trim());
        }
        currentKey = matchedSection;
        buffer.setLength(0);
      } else if (isOtherTopHeading(trimmed)) {
        if (currentKey != null && !buffer.toString().isBlank()) {
          result.put(currentKey, buffer.toString().trim());
        }
        currentKey = null;
        buffer.setLength(0);
      } else if (currentKey != null) {
        buffer.append(line).append('\n');
      }
    }
    if (currentKey != null && !buffer.toString().isBlank()) {
      result.put(currentKey, buffer.toString().trim());
    }
    return result;
  }

  private static String matchSectionHeading(String trimmed) {
    if (trimmed.isEmpty()) {
      return null;
    }
    boolean looksHeading =
        trimmed.startsWith("#")
            || trimmed.matches("^(?:§|\\d+\\.|第[一二三四五六七八九十]+章).*");
    if (!looksHeading && trimmed.length() > 30) {
      return null;
    }
    if (trimmed.contains("要素类型")) {
      return "ELEMENT_TYPES";
    }
    if (trimmed.contains("关系类型") || trimmed.contains("命题间关系")) {
      return "RELATION_TYPES";
    }
    if (trimmed.contains("图示规则") || trimmed.contains("图示符号") || trimmed.contains("图示方法")) {
      return "DIAGRAM_SYMBOLS";
    }
    return null;
  }

  private static boolean isOtherTopHeading(String trimmed) {
    return trimmed.matches("^#\\s+.*") || trimmed.matches("^[7-9]\\..*") || trimmed.matches("^§[7-9].*");
  }

  private static Set<String> extractCodes(String elementSection) {
    Set<String> codes = new LinkedHashSet<>();
    if (elementSection == null || elementSection.isBlank()) {
      return codes;
    }
    Matcher m = CODE_TOKEN_PATTERN.matcher(elementSection);
    while (m.find()) {
      codes.add(m.group(1));
    }
    return codes;
  }

  private static boolean detectContractMisclassifiedUnderGm(String elementSection) {
    if (elementSection == null || elementSection.isBlank()) {
      return false;
    }
    for (String line : elementSection.split("\\R")) {
      if (!line.contains("合同及合同解释")) {
        continue;
      }
      if (line.contains("归入一般规范")
          || line.contains("属于一般规范")
          || line.contains("一般规范判断")
          || line.contains("GM 类")
          || line.contains("GM类")) {
        return true;
      }
    }
    return false;
  }

  private static String findVersion(String text) {
    if (text == null || text.isBlank()) {
      return null;
    }
    Matcher m = VERSION_PATTERN.matcher(text);
    return m.find() ? m.group().toLowerCase() : null;
  }

  public static String sha256Hex(String content) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(content.getBytes(StandardCharsets.UTF_8));
      StringBuilder sb = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
        sb.append(Character.forDigit(b & 0xF, 16));
      }
      return sb.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
