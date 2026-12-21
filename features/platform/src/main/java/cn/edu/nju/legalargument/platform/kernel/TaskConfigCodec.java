package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;

/**
 * 任务配置解析与校验（platform v1.8 / T01；FR-F2-01~10、R-TASK-01~13、UC03）。
 *
 * <p>标签编码枚举、差异阈值/切点容差区间、文书上限均从 classpath 的
 * {@code contracts/input/task-config.schema.json} 读取（单一来源，不另抄枚举与数值）。
 * 草稿允许缺项保存；字段一旦出现即校验：结构/取值非法 → 422 INVALID_OPERAND，
 * 业务规则未通过（取消必备子类未二次确认、同轮兼任未记录）→ 422 VALIDATION_FAILED。
 */
public final class TaskConfigCodec {

  /** 文书及其生效版本（FR-F2-02）。 */
  public record Doc(String docId, String dRev, String title, String caseNo) {}

  /** 单轮分配：标注员列表、裁定者、兼任标记（FR-F2-06/07/08）。 */
  public record Round(List<String> annotatorIds, String adjudicatorId, boolean coAssignmentAcknowledged) {
    public Round {
      annotatorIds = annotatorIds == null ? List.of() : List.copyOf(annotatorIds);
    }
  }

  /** 一次配置请求解析后的完整配置（已校验）。 */
  public record Config(
      String name,
      String description,
      String course,
      String guideRevisionId,
      List<Doc> documents,
      List<String> enabledLabelCodes,
      boolean cancelRequiredSubclassAcknowledged,
      double diffThreshold,
      int cutToleranceChars,
      String advanceMode,
      Round proposition,
      Round relation,
      String deadlineAt) {}

  /** 15 个要素类型编码（label-dictionary.json / task-config.schema.json enum）。 */
  public static final List<String> ALL_LABEL_CODES;

  public static final double THRESHOLD_MIN;
  public static final double THRESHOLD_MAX;
  public static final int TOLERANCE_MIN;
  public static final int TOLERANCE_MAX;
  public static final int MAX_DOCUMENTS;

  /** 必备子类：取消须二次确认（FR-F2-04）。 */
  public static final String REQUIRED_SUBCLASS = "SM-C";

  private static final Set<String> KNOWN_FIELDS =
      Set.of(
          "taskId",
          "name",
          "description",
          "course",
          "guideRevisionId",
          "documents",
          "enabledLabelCodes",
          "cancelRequiredSubclassAcknowledged",
          "diffThreshold",
          "cutToleranceChars",
          "advanceMode",
          "rounds",
          "deadlineAt");

  static {
    try (InputStream in =
        new ClassPathResource("contracts/input/task-config.schema.json").getInputStream()) {
      JsonNode props = new ObjectMapper().readTree(in).path("properties");
      List<String> codes = new ArrayList<>();
      for (JsonNode c : props.path("enabledLabelCodes").path("items").path("enum")) {
        codes.add(c.asText());
      }
      ALL_LABEL_CODES = List.copyOf(codes);
      THRESHOLD_MIN = props.path("diffThreshold").path("minimum").asDouble();
      THRESHOLD_MAX = props.path("diffThreshold").path("maximum").asDouble();
      TOLERANCE_MIN = props.path("cutToleranceChars").path("minimum").asInt();
      TOLERANCE_MAX = props.path("cutToleranceChars").path("maximum").asInt();
      MAX_DOCUMENTS = props.path("documents").path("maxItems").asInt();
      if (ALL_LABEL_CODES.isEmpty() || !ALL_LABEL_CODES.contains(REQUIRED_SUBCLASS)) {
        throw new IllegalStateException("contracts/input/task-config.schema.json 缺少要素编码枚举");
      }
    } catch (Exception e) {
      throw new IllegalStateException("无法加载 contracts/input/task-config.schema.json", e);
    }
  }

  private TaskConfigCodec() {}

  /** 解析并校验一份任务配置请求（整份配置；缺项按契约默认值补齐，字段出现即校验）。 */
  public static Config parse(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw invalid("body", "任务配置应为 JSON 对象", "contracts/input/task-config.schema.json");
    }
    payload
        .fieldNames()
        .forEachRemaining(
            f -> {
              if (!KNOWN_FIELDS.contains(f)) {
                throw invalid(f, "未知的任务配置字段：" + f, "contracts/input/task-config.schema.json");
              }
            });

    String name = optionalText(payload, "name", 100);
    if (payload.has("name") && (name == null || name.isBlank())) {
      throw invalid("name", "任务名称不得为空", "1..100 字符");
    }
    String description = optionalText(payload, "description", 1000);
    String course = optionalText(payload, "course", 100);
    String guideRevisionId = optionalText(payload, "guideRevisionId", 64);
    if (guideRevisionId != null && guideRevisionId.isBlank()) {
      guideRevisionId = null;
    }

    List<Doc> documents = parseDocuments(payload);

    List<String> codes = parseLabelCodes(payload);
    boolean cancelAck = optionalBoolean(payload, "cancelRequiredSubclassAcknowledged");
    if (!codes.contains(REQUIRED_SUBCLASS) && !cancelAck) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "cancelRequiredSubclassAcknowledged",
                  null,
                  "取消必备子类 " + REQUIRED_SUBCLASS + " 须二次确认（取消后该类型要素将无处可标）",
                  "true")),
          "取消必备子类 "
              + REQUIRED_SUBCLASS
              + " 须二次确认（cancelRequiredSubclassAcknowledged=true）：取消后该类型要素将无处可标");
    }

    double diffThreshold = 0.10;
    if (payload.has("diffThreshold") && !payload.get("diffThreshold").isNull()) {
      JsonNode n = payload.get("diffThreshold");
      if (!n.isNumber()) {
        throw invalid("diffThreshold", "差异阈值应为数值", THRESHOLD_MIN + ".." + THRESHOLD_MAX);
      }
      diffThreshold = n.asDouble();
      if (!Double.isFinite(diffThreshold)
          || diffThreshold < THRESHOLD_MIN - 1e-12
          || diffThreshold > THRESHOLD_MAX + 1e-12) {
        throw invalid(
            "diffThreshold",
            "差异阈值超出允许区间 [" + THRESHOLD_MIN + ", " + THRESHOLD_MAX + "]：当前 " + n.asText(),
            "0.05~0.30（默认 0.10）");
      }
    }

    int cutToleranceChars = 2;
    if (payload.has("cutToleranceChars") && !payload.get("cutToleranceChars").isNull()) {
      JsonNode n = payload.get("cutToleranceChars");
      // v1.9：先校验原始数值范围可无损转为 int，再比较区间；不得 asInt() 截断（NC-43）
      if (!n.isIntegralNumber() || !n.canConvertToInt()) {
        throw invalid(
            "cutToleranceChars",
            "切点容差应为整数（代码单元）且不被截断：当前 " + n.asText(),
            TOLERANCE_MIN + ".." + TOLERANCE_MAX);
      }
      int tolerance = n.intValue();
      if (tolerance < TOLERANCE_MIN || tolerance > TOLERANCE_MAX) {
        throw invalid(
            "cutToleranceChars",
            "切点容差超出允许区间 [" + TOLERANCE_MIN + ", " + TOLERANCE_MAX + "]：当前 " + tolerance,
            "0..10（默认 2）");
      }
      cutToleranceChars = tolerance;
    }

    String advanceMode = "MANUAL";
    if (payload.has("advanceMode") && !payload.get("advanceMode").isNull()) {
      JsonNode n = payload.get("advanceMode");
      if (!n.isTextual() || (!"AUTO".equals(n.asText()) && !"MANUAL".equals(n.asText()))) {
        throw invalid("advanceMode", "推进方式只允许 AUTO（自动推进）或 MANUAL（人工确认后推进）", "AUTO|MANUAL");
      }
      advanceMode = n.asText();
    }

    JsonNode rounds = payload.path("rounds");
    if (rounds.isMissingNode() || rounds.isNull()) {
      rounds = null;
    } else if (!rounds.isObject()) {
      throw invalid("rounds", "两轮分配应为对象", "rounds.{proposition,relation}");
    }
    Round proposition =
        parseRound(rounds == null ? null : rounds.path("proposition"), "proposition");
    Round relation = parseRound(rounds == null ? null : rounds.path("relation"), "relation");

    // v1.15（FR-F16-05）：可选 deadlineAt（UTC ISO-8601，供临近截止站内提醒）；字段出现即校验格式
    String deadlineAt = null;
    if (payload.has("deadlineAt") && !payload.get("deadlineAt").isNull()) {
      JsonNode n = payload.get("deadlineAt");
      if (!n.isTextual() || n.asText().isBlank()) {
        throw invalid(
            "deadlineAt", "任务截止时间应为 UTC ISO-8601 字符串", "如 2026-12-31T23:59:59Z");
      }
      String v = n.asText().trim();
      try {
        if (!v.endsWith("Z")) {
          throw new IllegalArgumentException("not utc");
        }
        java.time.Instant.parse(v);
      } catch (Exception e) {
        throw invalid("deadlineAt", "任务截止时间格式非法（须为 UTC ISO-8601，Z 结尾）：" + v, "如 2026-12-31T23:59:59Z");
      }
      deadlineAt = v;
    }

    return new Config(
        name,
        description,
        course,
        guideRevisionId,
        documents,
        codes,
        cancelAck,
        diffThreshold,
        cutToleranceChars,
        advanceMode,
        proposition,
        relation,
        deadlineAt);
  }

  /** 把已校验配置写入任务（整份替换；缺省项回到契约默认值）。 */
  public static void apply(Task task, Config config) {
    task.name = config.name() == null ? "" : config.name();
    task.description = config.description() == null ? "" : config.description();
    task.course = config.course() == null ? "" : config.course();
    task.guideRevisionId = config.guideRevisionId();
    task.documents = new ArrayList<>(config.documents());
    task.enabledLabelCodes = new ArrayList<>(config.enabledLabelCodes());
    task.cancelRequiredSubclassAcknowledged = config.cancelRequiredSubclassAcknowledged();
    task.diffThreshold = config.diffThreshold();
    task.cutToleranceChars = config.cutToleranceChars();
    task.advanceMode = config.advanceMode();
    task.proposition = config.proposition();
    task.relation = config.relation();
    task.deadlineAt = config.deadlineAt();
  }

  /**
   * 发布校验（R-TASK-13、UC03 步骤 4–5、states.json T01）：只校验公共配置与命题轮，
   * 关系轮人员允许暂缺（冻结前补齐）；缺任一项阻止发布并全部列出。
   */
  public static List<String> missingForPublish(Task task) {
    List<String> missing = new ArrayList<>();
    if (task.guideRevisionId == null || task.guideRevisionId.isBlank()) {
      missing.add("指南版本未绑定（guideRevisionId 为空）");
    }
    if (task.documents == null || task.documents.isEmpty()) {
      missing.add("至少选入 1 份有效文书（当前 0 份）");
    } else if (task.documents.size() > MAX_DOCUMENTS) {
      missing.add("选入文书不得超过 " + MAX_DOCUMENTS + " 份（当前 " + task.documents.size() + " 份）");
    }

    List<String> propAnnotators = Task.distinct(task.proposition.annotatorIds());
    if (propAnnotators.size() < 2) {
      missing.add("命题轮标注员少于 2 人（当前 " + propAnnotators.size() + " 人）");
    }
    String propAdjudicator = task.proposition.adjudicatorId();
    if (propAdjudicator == null || propAdjudicator.isBlank()) {
      missing.add("命题轮未指定裁定者（须 1 人）");
    } else if (propAnnotators.contains(propAdjudicator)
        && !task.proposition.coAssignmentAcknowledged()) {
      missing.add("命题轮同一人兼任标注员与裁定者（职责冲突），须记录兼任标记 coAssignmentAcknowledged=true");
    }

    List<String> relAnnotators = Task.distinct(task.relation.annotatorIds());
    String relAdjudicator = task.relation.adjudicatorId();
    if (relAdjudicator != null
        && !relAdjudicator.isBlank()
        && relAnnotators.contains(relAdjudicator)
        && !task.relation.coAssignmentAcknowledged()) {
      missing.add("关系轮同一人兼任标注员与裁定者（职责冲突），须记录兼任标记 coAssignmentAcknowledged=true");
    }

    if (task.diffThreshold < THRESHOLD_MIN - 1e-12 || task.diffThreshold > THRESHOLD_MAX + 1e-12) {
      missing.add("差异阈值超出允许区间 0.05~0.30（当前 " + task.diffThreshold + "）");
    }
    if (task.cutToleranceChars < TOLERANCE_MIN || task.cutToleranceChars > TOLERANCE_MAX) {
      missing.add("切点容差超出允许区间 0~10（当前 " + task.cutToleranceChars + "）");
    }
    if (!"AUTO".equals(task.advanceMode) && !"MANUAL".equals(task.advanceMode)) {
      missing.add("推进方式须为 AUTO 或 MANUAL（当前 " + task.advanceMode + "）");
    }
    // v1.15（FR-F16-05）：若配置了截止时间，发布时须晚于当前时刻（草稿不阻断）
    if (task.deadlineAt != null && !task.deadlineAt.isBlank()) {
      try {
        if (!java.time.Instant.parse(task.deadlineAt).isAfter(java.time.Instant.now())) {
          missing.add("截止时间（deadlineAt）须晚于发布时刻（当前 " + task.deadlineAt + "）");
        }
      } catch (Exception e) {
        missing.add("截止时间（deadlineAt）格式非法（须为 UTC ISO-8601）：" + task.deadlineAt);
      }
    }

    List<String> codes = task.enabledLabelCodes;
    if (codes == null || codes.isEmpty()) {
      missing.add("未启用任何要素类型编码（至少 1 个）");
    } else {
      for (String code : codes) {
        if (!ALL_LABEL_CODES.contains(code)) {
          missing.add("启用编码不在 15 个合法编码内：" + code);
          break;
        }
      }
      if (!codes.contains(REQUIRED_SUBCLASS) && !task.cancelRequiredSubclassAcknowledged) {
        missing.add(
            "取消必备子类 "
                + REQUIRED_SUBCLASS
                + " 未二次确认（cancelRequiredSubclassAcknowledged=true）：取消后该类型要素将无处可标");
      }
    }
    return missing;
  }

  // ---------- 解析辅助 ----------

  private static List<Doc> parseDocuments(JsonNode payload) {
    List<Doc> out = new ArrayList<>();
    JsonNode docs = payload.path("documents");
    if (docs.isMissingNode() || docs.isNull()) {
      return out;
    }
    if (!docs.isArray()) {
      throw invalid("documents", "文书清单应为数组", "documents[]");
    }
    if (docs.size() > MAX_DOCUMENTS) {
      throw invalid(
          "documents", "选入文书不得超过 " + MAX_DOCUMENTS + " 份（当前 " + docs.size() + " 份）", "1..50");
    }
    Set<String> seen = new LinkedHashSet<>();
    for (JsonNode d : docs) {
      if (!d.isObject()) {
        throw invalid("documents", "文书条目应为对象 docId/dRev", "documents[]");
      }
      String docId = requiredText(d, "docId", "documents.docId", 64);
      String dRev = requiredText(d, "dRev", "documents.dRev", 64);
      if (!seen.add(docId)) {
        throw invalid("documents.docId", "同一任务内文书 docId 不得重复：" + docId, "唯一");
      }
      String title = optionalText(d, "title", 200);
      String caseNo = optionalText(d, "caseNo", 100);
      out.add(new Doc(docId, dRev, title == null ? "" : title, caseNo == null ? "" : caseNo));
    }
    return out;
  }

  private static List<String> parseLabelCodes(JsonNode payload) {
    JsonNode node = payload.path("enabledLabelCodes");
    if (node.isMissingNode() || node.isNull()) {
      return new ArrayList<>(ALL_LABEL_CODES);
    }
    if (!node.isArray() || node.isEmpty()) {
      throw invalid("enabledLabelCodes", "启用编码应为非空数组（缺省视为 15 个全启用）", "label-dictionary.json 编码");
    }
    LinkedHashSet<String> set = new LinkedHashSet<>();
    for (JsonNode c : node) {
      String code = c.isTextual() ? c.asText() : String.valueOf(c);
      if (!c.isTextual() || !ALL_LABEL_CODES.contains(code)) {
        throw invalid(
            "enabledLabelCodes",
            "启用编码不在 15 个合法编码内：" + code,
            String.join("/", ALL_LABEL_CODES));
      }
      if (!set.add(code)) {
        throw invalid("enabledLabelCodes", "启用编码不得重复：" + code, "uniqueItems");
      }
    }
    return new ArrayList<>(set);
  }

  private static Round parseRound(JsonNode node, String roundKey) {
    if (node == null || node.isMissingNode() || node.isNull()) {
      return new Round(List.of(), null, false);
    }
    if (!node.isObject()) {
      throw invalid("rounds." + roundKey, "轮次分配应为对象", "rounds." + roundKey);
    }
    List<String> annotators = new ArrayList<>();
    JsonNode arr = node.path("annotatorIds");
    if (arr.isArray()) {
      for (JsonNode id : arr) {
        if (!id.isTextual() || id.asText().isBlank()) {
          throw invalid(
              "rounds." + roundKey + ".annotatorIds", "标注员应为非空 userId 字符串", "userId");
        }
        String v = id.asText().trim();
        if (v.length() > 64) {
          throw invalid("rounds." + roundKey + ".annotatorIds", "标注员 userId 过长", "≤64");
        }
        annotators.add(v);
      }
    } else if (!arr.isMissingNode() && !arr.isNull()) {
      throw invalid("rounds." + roundKey + ".annotatorIds", "标注员列表应为数组", "userId[]");
    }
    annotators = Task.distinct(annotators);

    String adjudicatorId = null;
    if (node.hasNonNull("adjudicatorId")) {
      if (!node.get("adjudicatorId").isTextual()) {
        throw invalid("rounds." + roundKey + ".adjudicatorId", "裁定者应为 userId 字符串", "userId");
      }
      String v = node.get("adjudicatorId").asText().trim();
      if (!v.isEmpty()) {
        if (v.length() > 64) {
          throw invalid("rounds." + roundKey + ".adjudicatorId", "裁定者 userId 过长", "≤64");
        }
        adjudicatorId = v;
      }
    }

    boolean ack = false;
    if (node.has("coAssignmentAcknowledged") && !node.get("coAssignmentAcknowledged").isNull()) {
      if (!node.get("coAssignmentAcknowledged").isBoolean()) {
        throw invalid(
            "rounds." + roundKey + ".coAssignmentAcknowledged", "兼任标记应为布尔值", "true|false");
      }
      ack = node.get("coAssignmentAcknowledged").asBoolean();
    }

    if (adjudicatorId != null && annotators.contains(adjudicatorId) && !ack) {
      String roundZh = "proposition".equals(roundKey) ? "命题轮" : "关系轮";
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "rounds." + roundKey + ".coAssignmentAcknowledged",
                  null,
                  roundZh
                      + "同一人兼任标注员与裁定者（职责冲突），须提示分离；创建者坚持时须记录兼任标记 coAssignmentAcknowledged=true",
                  "true")),
          roundZh
              + "同一人兼任标注员与裁定者（职责冲突）：须分离职责，或在创建者坚持时记录兼任标记 coAssignmentAcknowledged=true");
    }
    return new Round(annotators, adjudicatorId, ack);
  }

  private static String optionalText(JsonNode node, String field, int maxLength) {
    if (!node.has(field) || node.get(field).isNull()) {
      return null;
    }
    JsonNode v = node.get(field);
    if (!v.isTextual()) {
      throw invalid(field, "字段应为字符串", "string");
    }
    if (v.asText().length() > maxLength) {
      throw invalid(field, "字段长度超出上限 " + maxLength + " 字符", "≤" + maxLength);
    }
    return v.asText();
  }

  private static String requiredText(JsonNode node, String field, String path, int maxLength) {
    if (!node.hasNonNull(field) || !node.get(field).isTextual() || node.get(field).asText().isBlank()) {
      throw invalid(path, "缺少必填字符串字段 " + field, "非空字符串");
    }
    String v = node.get(field).asText();
    if (v.length() > maxLength) {
      throw invalid(path, "字段长度超出上限 " + maxLength + " 字符", "≤" + maxLength);
    }
    return v;
  }

  private static boolean optionalBoolean(JsonNode node, String field) {
    if (!node.has(field) || node.get(field).isNull()) {
      return false;
    }
    if (!node.get(field).isBoolean()) {
      throw invalid(field, "字段应为布尔值", "true|false");
    }
    return node.get(field).asBoolean();
  }

  private static ApiException invalid(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }
}
