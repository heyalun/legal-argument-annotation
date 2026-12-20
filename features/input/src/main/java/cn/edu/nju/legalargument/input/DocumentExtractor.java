package cn.edu.nju.legalargument.input;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 三类裁判文书「裁判理由」定位、元数据与 {@code caseNo} 业务主键校验及去重引擎（来源：{@code contracts/input/extraction-range.json} v1.3）。
 *
 * <p>对齐 FR-F1-09~12、SR-F1-06~08、BR-EX-01~05、I-04（{@code caseNoPolicy}）：
 * <ul>
 *   <li>普通判决书：{@code 本院认为} 之后（不含锚点与紧随标点）至 {@code 判决如下} 所在句首之前；必填 5 项；
 *   <li>指导性案例：{@code 裁判理由} 章节正文至下一章节前；必填 {@code caseNo}（指导案例编号）+ {@code caseType} + {@code caseName}；
 *   <li>参考案例：{@code 裁判理由} 章节正文至下一章节前；必填 {@code caseNo}（入库编号）+ {@code caseType} + {@code caseName}；
 *   <li>原文逐字保留（不改写标点/全半角，UTF-16 {@code [start16, end16)}），非裁判理由部分只读；
 *   <li>跨类型不做去重合并；同类型同 {@code caseNo} 同内容可选用/跳过，不同内容提示跳过/覆盖/另存（默认另存）。
 * </ul>
 */
public final class DocumentExtractor {

  public static final int MAX_CASE_NO_LENGTH = 100;

  private static final Pattern ORDINARY_START_PATTERN = Pattern.compile("本院认为[：:，,]?");
  private static final Pattern ORDINARY_END_PATTERN = Pattern.compile("判决如下|裁定如下");
  private static final Pattern CASE_REASONING_HEADING =
      Pattern.compile("(?m)^\\s*(?:【?裁判理由】?|裁判理由)[：:]?\\s*$");
  private static final Pattern NEXT_CASE_SECTION_HEADING =
      Pattern.compile("(?m)^\\s*(?:【?(?:裁判要旨|裁判要点|相关法条|关联索引|裁判结果)】?)[：:]?\\s*$");

  private static final Pattern ORDINARY_CASE_NO_PATTERN =
      Pattern.compile("[（(]\\d{4}[）)][\\u4e00-\\u9fa5A-Za-z0-9]+\\d+号");
  private static final Pattern GUIDANCE_CASE_NO_PATTERN = Pattern.compile("指导案例\\s*\\d+\\s*号");
  private static final Pattern REFERENCE_CASE_NO_PATTERN =
      Pattern.compile("\\b\\d{4}-\\d{2}-\\d-\\d{3}-\\d{3}\\b");

  private static final Set<String> VALID_TRIAL_LEVELS = Set.of("一审", "二审", "再审");

  private DocumentExtractor() {}

  public enum DocumentType {
    ORDINARY_JUDGMENT,
    GUIDANCE_CASE,
    REFERENCE_CASE
  }

  public enum LocateStatus {
    LOCATED,
    AUTO_LOCATE_FAILED,
    MULTIPLE_CANDIDATES
  }

  public enum DedupOutcome {
    NEW_DOCUMENT,
    SAME_CONTENT_DUPLICATE,
    DIFFERENT_CONTENT_DUPLICATE
  }

  public record CandidateRange(TextInterval interval, int length16, String preview) {}

  public record LocateResult(LocateStatus status, List<CandidateRange> candidates, String message) {}

  public record ParagraphSpan(int paragraphNo, TextInterval interval, String text) {}

  public record DocumentMetadata(
      DocumentType documentType,
      String caseNo,
      String court,
      String trialLevel,
      String judgmentDate,
      String causeOfAction,
      String caseType,
      String caseName,
      Map<String, String> optionalFields) {}

  public record DocumentRevision(
      String docId,
      String dRev,
      DocumentType documentType,
      String caseNo,
      String contentHash,
      TextInterval reasoningInterval,
      List<TextInterval> readOnlyIntervals,
      List<ParagraphSpan> paragraphs,
      List<InitialCutter.InitialUnit> initialUnits,
      DocumentMetadata metadata,
      String createdAtUtc,
      String boundaryChangeNote) {}

  public record DedupDecision(
      DedupOutcome outcome,
      String existingDocId,
      String existingDRev,
      List<String> mustOffer,
      String defaultAction) {}

  /**
   * 按文书类型自动定位「裁判理由」区间（BR-EX-01/02）。
   *
   * <p>定位结果仅供操作者确认，不得绕过人工确认直接固定。
   */
  public static LocateResult locateReasoningRange(DocumentType type, String fullText) {
    if (fullText == null || fullText.isBlank()) {
      return new LocateResult(LocateStatus.AUTO_LOCATE_FAILED, List.of(), "原文为空，自动定位失败，请进入人工框选");
    }

    List<CandidateRange> candidates =
        type == DocumentType.ORDINARY_JUDGMENT
            ? locateOrdinaryJudgment(fullText)
            : locateCaseSection(fullText);

    if (candidates.isEmpty()) {
      return new LocateResult(
          LocateStatus.AUTO_LOCATE_FAILED, List.of(), "自动定位失败：未找到裁判理由锚点，请进入人工框选（BR-EX-01）");
    }
    if (candidates.size() > 1) {
      return new LocateResult(
          LocateStatus.MULTIPLE_CANDIDATES,
          List.copyOf(candidates),
          "检测到多个候选区间（" + candidates.size() + " 个），请人工选择或框选（BR-EX-01）");
    }
    return new LocateResult(LocateStatus.LOCATED, List.copyOf(candidates), "已定位唯一候选区间，请人工确认后固定（BR-EX-02）");
  }

  /** 按文书类型从原文尝试提取业务主键 {@code caseNo}（未载明时返回 null，交由操作者补录）。 */
  public static String extractCaseNo(DocumentType type, String fullText) {
    if (fullText == null || fullText.isBlank()) {
      return null;
    }
    Pattern pattern =
        switch (type) {
          case ORDINARY_JUDGMENT -> ORDINARY_CASE_NO_PATTERN;
          case GUIDANCE_CASE -> GUIDANCE_CASE_NO_PATTERN;
          case REFERENCE_CASE -> REFERENCE_CASE_NO_PATTERN;
        };
    Matcher m = pattern.matcher(fullText);
    if (!m.find()) {
      return null;
    }
    return m.group().replaceAll("\\s+", "");
  }

  /**
   * 校验三类文书必填元数据与 {@code caseNoPolicy}（I-04）。
   *
   * @return 校验通过返回 200；缺项或非法返回 422 {@code VALIDATION_FAILED} 并保留候选（不落库）。
   */
  public static InputOutcome validateMetadata(DocumentMetadata meta) {
    List<InputOutcome.Detail> errors = new ArrayList<>();
    if (meta == null || meta.documentType() == null) {
      return new InputOutcome(
          422,
          "VALIDATION_FAILED",
          false,
          List.of(new InputOutcome.Detail("documentType", null, "文书类型不能为空", "ORDINARY_JUDGMENT / GUIDANCE_CASE / REFERENCE_CASE")),
          Map.of("candidateKept", true));
    }

    String caseNo = meta.caseNo() == null ? "" : meta.caseNo().trim();
    if (caseNo.isEmpty() || caseNo.length() > MAX_CASE_NO_LENGTH) {
      errors.add(
          new InputOutcome.Detail(
              "caseNo",
              null,
              "业务主键 caseNo 必填且长度不得超过 100 字符（原文未载明须由操作者补录，caseNoPolicy）",
              "1..100 字符"));
    }

    switch (meta.documentType()) {
      case ORDINARY_JUDGMENT -> {
        requireNonBlank(errors, "court", meta.court(), "裁判法院必填");
        if (isBlank(meta.trialLevel()) || !VALID_TRIAL_LEVELS.contains(meta.trialLevel().trim())) {
          errors.add(new InputOutcome.Detail("trialLevel", null, "审级必填且须为 一审/二审/再审", "一审 | 二审 | 再审"));
        }
        requireNonBlank(errors, "judgmentDate", meta.judgmentDate(), "裁判日期必填");
        requireNonBlank(errors, "causeOfAction", meta.causeOfAction(), "案由必填");
      }
      case GUIDANCE_CASE, REFERENCE_CASE -> {
        requireNonBlank(errors, "caseType", meta.caseType(), "案例类型必填");
        requireNonBlank(errors, "caseName", meta.caseName(), "案件名称必填");
      }
    }

    if (!errors.isEmpty()) {
      return new InputOutcome(422, "VALIDATION_FAILED", false, errors, Map.of("candidateKept", true));
    }
    return new InputOutcome(200, null, true, List.of(), Map.of("caseNo", caseNo));
  }

  /**
   * 按 {@code caseNoPolicy} 执行去重判断：跨类型不合并；同类型同 {@code caseNo} 区分同内容与不同内容（默认另存为新版本）。
   */
  public static DedupDecision checkDuplicate(
      DocumentType type, String caseNo, String newContentHash, List<DocumentRevision> existingRevisions) {
    if (caseNo == null || caseNo.isBlank() || existingRevisions == null) {
      return new DedupDecision(DedupOutcome.NEW_DOCUMENT, null, null, List.of(), null);
    }
    String normalized = caseNo.trim();
    for (DocumentRevision rev : existingRevisions) {
      // 跨类型不做去重合并（caseNoPolicy.dedup）
      if (rev.documentType() == type && normalized.equals(rev.caseNo())) {
        if (rev.contentHash().equals(newContentHash)) {
          return new DedupDecision(
              DedupOutcome.SAME_CONTENT_DUPLICATE,
              rev.docId(),
              rev.dRev(),
              List.of("选用已有版本", "跳过"),
              "USE_EXISTING");
        }
        return new DedupDecision(
            DedupOutcome.DIFFERENT_CONTENT_DUPLICATE,
            rev.docId(),
            rev.dRev(),
            List.of("跳过", "覆盖", "另存为新版本（默认）"),
            "SAVE_AS_NEW");
      }
    }
    return new DedupDecision(DedupOutcome.NEW_DOCUMENT, null, null, List.of(), null);
  }

  /**
   * 人工确认后固定裁判理由原文，生成 {@code DocumentRevision} 与无标签初始 U 单元（UC02 步骤 3）。
   *
   * <p>原文逐字保留不改写；非裁判理由首部与尾部标记为只读区间（FR-F1-12）。
   */
  public static DocumentRevision confirmAndFix(
      String docId,
      String dRev,
      String fullText,
      TextInterval confirmedRange,
      DocumentMetadata metadata,
      Instant confirmedAt,
      String boundaryChangeNote) {
    if (fullText == null || confirmedRange == null || confirmedRange.length16() <= 0) {
      throw new IllegalArgumentException("确认范围无效或裁判理由为空（BR-EX-03）");
    }
    if (confirmedRange.end16() > fullText.length()) {
      throw new IllegalArgumentException("确认范围超出原文 UTF-16 长度");
    }
    if (isSurrogateSplit(fullText, confirmedRange.start16())
        || isSurrogateSplit(fullText, confirmedRange.end16())) {
      throw new IllegalArgumentException("区间坐标不得截断 UTF-16 代理对");
    }
    InputOutcome metaCheck = validateMetadata(metadata);
    if (metaCheck.httpStatus() != 200) {
      throw new IllegalArgumentException("文书元数据或 caseNo 校验不通过：" + metaCheck.details());
    }

    String reasoningText = fullText.substring(confirmedRange.start16(), confirmedRange.end16());
    List<TextInterval> readOnly = new ArrayList<>();
    if (confirmedRange.start16() > 0) {
      readOnly.add(new TextInterval(0, confirmedRange.start16()));
    }
    if (confirmedRange.end16() < fullText.length()) {
      readOnly.add(new TextInterval(confirmedRange.end16(), fullText.length()));
    }

    List<ParagraphSpan> paragraphs = buildParagraphs(reasoningText, confirmedRange.start16());
    List<InitialCutter.InitialUnit> localUnits = InitialCutter.cut(reasoningText);
    // 将局部坐标映射到原文坐标系或保留说理文本坐标（均严格为 UTF-16 半开区间）
    List<InitialCutter.InitialUnit> units = new ArrayList<>(localUnits.size());
    for (InitialCutter.InitialUnit u : localUnits) {
      TextInterval absInterval =
          new TextInterval(
              confirmedRange.start16() + u.interval().start16(),
              confirmedRange.start16() + u.interval().end16());
      units.add(new InitialCutter.InitialUnit(u.uNo(), absInterval, u.text(), u.crossParagraph()));
    }

    return new DocumentRevision(
        docId,
        dRev,
        metadata.documentType(),
        metadata.caseNo().trim(),
        GuideParser.sha256Hex(fullText),
        confirmedRange,
        List.copyOf(readOnly),
        List.copyOf(paragraphs),
        List.copyOf(units),
        metadata,
        (confirmedAt == null ? Instant.now() : confirmedAt).toString(),
        boundaryChangeNote);
  }

  /** 边界调整：重算段落编号、字符索引与初始 U 单元，生成新 {@code dRev} 并留痕（BR-EX-04 / FR-F1-10）。 */
  public static DocumentRevision adjustBoundary(
      DocumentRevision previous,
      String newDRev,
      String fullText,
      TextInterval newRange,
      String changeReason,
      Instant adjustedAt) {
    if (changeReason == null || changeReason.isBlank()) {
      throw new IllegalArgumentException("边界调整必须留痕记录原因（BR-EX-04）");
    }
    return confirmAndFix(
        previous.docId(),
        newDRev,
        fullText,
        newRange,
        previous.metadata(),
        adjustedAt,
        "由 " + previous.dRev() + " 调整边界：" + changeReason.trim());
  }

  private static List<CandidateRange> locateOrdinaryJudgment(String fullText) {
    List<CandidateRange> candidates = new ArrayList<>();
    Matcher startMatcher = ORDINARY_START_PATTERN.matcher(fullText);
    while (startMatcher.find()) {
      int start = startMatcher.end();
      while (start < fullText.length() && Character.isWhitespace(fullText.charAt(start))) {
        start++;
      }
      Matcher endMatcher = ORDINARY_END_PATTERN.matcher(fullText);
      if (endMatcher.find(start)) {
        // 定位到含「判决如下」所在句的句首之前（指南 §2.2.1 / anchorNote）
        int end = findSentenceStartBefore(fullText, start, endMatcher.start());
        while (end > start && Character.isWhitespace(fullText.charAt(end - 1))) {
          end--;
        }
        if (end > start) {
          TextInterval iv = new TextInterval(start, end);
          candidates.add(new CandidateRange(iv, iv.length16(), preview(fullText, iv)));
        }
      }
    }
    return candidates;
  }

  private static List<CandidateRange> locateCaseSection(String fullText) {
    List<CandidateRange> candidates = new ArrayList<>();
    Matcher headingMatcher = CASE_REASONING_HEADING.matcher(fullText);
    while (headingMatcher.find()) {
      int start = headingMatcher.end();
      while (start < fullText.length() && (fullText.charAt(start) == '\r' || fullText.charAt(start) == '\n')) {
        start++;
      }
      Matcher nextHeading = NEXT_CASE_SECTION_HEADING.matcher(fullText);
      int end = nextHeading.find(start) ? nextHeading.start() : fullText.length();
      while (end > start && Character.isWhitespace(fullText.charAt(end - 1))) {
        end--;
      }
      if (end > start) {
        TextInterval iv = new TextInterval(start, end);
        candidates.add(new CandidateRange(iv, iv.length16(), preview(fullText, iv)));
      }
    }
    return candidates;
  }

  private static int findSentenceStartBefore(String text, int lowerBound, int anchorStart) {
    for (int i = anchorStart - 1; i >= lowerBound; i--) {
      char ch = text.charAt(i);
      if (ch == '。' || ch == '\n') {
        return i + 1;
      }
    }
    return anchorStart;
  }

  private static List<ParagraphSpan> buildParagraphs(String reasoningText, int baseOffset16) {
    List<ParagraphSpan> result = new ArrayList<>();
    int pos = 0;
    int paraNo = 1;
    int len = reasoningText.length();
    while (pos < len) {
      int nl = reasoningText.indexOf('\n', pos);
      int lineEnd = nl < 0 ? len : nl;
      int trimmedEnd = lineEnd;
      if (trimmedEnd > pos && reasoningText.charAt(trimmedEnd - 1) == '\r') {
        trimmedEnd--;
      }
      if (trimmedEnd > pos && !reasoningText.substring(pos, trimmedEnd).isBlank()) {
        TextInterval iv = new TextInterval(baseOffset16 + pos, baseOffset16 + trimmedEnd);
        result.add(new ParagraphSpan(paraNo++, iv, reasoningText.substring(pos, trimmedEnd)));
      }
      pos = nl < 0 ? len : nl + 1;
    }
    return result;
  }

  private static String preview(String fullText, TextInterval iv) {
    String slice = fullText.substring(iv.start16(), iv.end16()).replaceAll("\\s+", " ").trim();
    return slice.length() <= 40 ? slice : slice.substring(0, 40) + "…";
  }

  private static boolean isSurrogateSplit(String text, int index) {
    return index > 0
        && index < text.length()
        && Character.isHighSurrogate(text.charAt(index - 1))
        && Character.isLowSurrogate(text.charAt(index));
  }

  private static void requireNonBlank(
      List<InputOutcome.Detail> errors, String field, String value, String reason) {
    if (isBlank(value)) {
      errors.add(new InputOutcome.Detail(field, null, reason, "非空字符串"));
    }
  }

  private static boolean isBlank(String value) {
    return value == null || value.isBlank();
  }
}
