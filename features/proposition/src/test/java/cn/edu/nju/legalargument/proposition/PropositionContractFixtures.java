package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 将契约 given / when 译为独立初始数据和命令。不给适配器传递 expect。 */
final class PropositionContractFixtures {

  static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String ACTOR_ID = "u_prop_adj_01";
  private static final String[] TEXT_UNITS = {"本案争议。", "事实已经查明。", "请求应予支持。"};
  private static final String[] LABELS = {"IS", "SF", "SM"};

  private PropositionContractFixtures() {}

  static JsonNode read(String relativePath) throws IOException {
    try (InputStream input =
        PropositionContractFixtures.class.getClassLoader().getResourceAsStream(relativePath)) {
      assertNotNull(input, "未找到构建时的契约资源：" + relativePath);
      return MAPPER.readTree(input);
    }
  }

  static PropositionContractDriver.Scenario prepare(JsonNode testCase, JsonNode dictionary) {
    String id = testCase.path("id").asText();
    JsonNode given = testCase.path("given");
    JsonNode when = testCase.path("when");
    String relativePath = when.path("path").asText();
    String path = relativePath.startsWith("/teaching/")
        ? "/api/v1" + relativePath
        : "/api/v1/annotation" + relativePath;

    ObjectNode state = baseline(dictionary);
    ObjectNode body = MAPPER.createObjectNode();
    state.set("given", given.deepCopy()); // 保留原始给定条件以便测试适配器核对。
    state.set("actorRoles", given.path("actorRoles").isArray()
        ? given.path("actorRoles").deepCopy()
        : MAPPER.createArrayNode().add("PROPOSITION_ADJUDICATOR"));
    state.put("state", given.path("state").asText("PENDING_PROPOSITION_ADJUDICATION"));
    state.put("submitted", given.path("submitted").asInt(2));
    state.put("required", given.path("required").asInt(2));
    state.put("reason", given.path("reason").asText(state.path("reason").asText()));
    state.put("confirmed", given.path("confirmed").asBoolean(true));
    if (given.has("activePRev")) {
      state.set("activePRev", given.get("activePRev").deepCopy());
    } else if (state.path("state").asText().startsWith("PENDING_RELATION_")) {
      state.put("activePRev", "P-03");
    }

    ArrayNode elements = (ArrayNode) state.path("elements");
    switch (id) {
      case "NC-P-01" -> {
        // 三个完整要素，只破坏显示序号的连续性。
        String[] numbers = given.path("elements").asText().split("=")[1].split(",");
        assertTrue(numbers.length == elements.size(), "序号用例与初始要素数不一致");
        for (int i = 0; i < numbers.length; i++) {
          ((ObjectNode) elements.get(i)).put("displayNo", Integer.parseInt(numbers[i].trim()));
        }
      }
      case "NC-P-02" -> {
        String invalidType = given.path("typeCode").asText().split(" ")[0];
        ((ObjectNode) elements.get(1)).put("typeCode", invalidType);
      }
      case "NC-P-03" -> {
        int uncovered = given.path("uncoveredCutUnits").asInt();
        for (int i = 0; i < uncovered; i++) {
          elements.remove(elements.size() - 1);
        }
      }
      case "NC-P-06" -> {
        // 已冻结的有效要素保存在初始数据；将变更作为 PUT 请求提交。
        ArrayNode requestedElements = elements.deepCopy();
        ((ObjectNode) requestedElements.get(1)).put("typeCode", "GF");
        body.set("elements", requestedElements);
      }
      case "NC-P-09" -> state.put("requestedSubmissionDigest", "digest-before-new-submission");
      case "NC-P-10" -> {
        body.set("pRev", given.get("requestedPRev").deepCopy());
        body.put("kind", "S");
        ArrayNode members = body.putArray("members");
        members.addObject().put("role", "SOURCE").put("kind", "PROPOSITION").put("id", "p_0002");
        members.addObject().put("role", "TARGET").put("kind", "PROPOSITION").put("id", "p_0003");
      }
      case "NC-P-11" -> {
        ArrayNode expressions = state.putArray("relationExpressions");
        for (int i = 0; i < given.path("unparsableExpressions").asInt(); i++) {
          expressions.add("S(p_0002,");
        }
      }
      case "NC-P-12" -> {
        // Build independent snapshots whose actual interval matching yields the given rate:
        // 29 matched pairs + 21 unmatched elements per side = 42 / 100.
        int perSide = 50;
        int unmatchedPerSide = (int) Math.round(given.path("unmatchedRate").asDouble() * perSide);
        int shared = perSide - unmatchedPerSide;
        int unitCount = perSide + unmatchedPerSide;
        state.put("dText", "事实".repeat(unitCount));
        ArrayNode comparisonUnits = state.putArray("cutUnits");
        for (int i = 0; i < unitCount; i++) {
          comparisonUnits.addObject().put("ordinal", i + 1).put("start16", i * 2)
              .put("end16", i * 2 + 2).put("crossParagraph", false);
        }
        ArrayNode left = state.putArray("comparisonLeft");
        ArrayNode right = state.putArray("comparisonRight");
        for (int i = 0; i < perSide; i++) {
          addComparisonElement(left, "left-" + i, i + 1, i);
          int unit = i < shared ? i : perSide + (i - shared);
          addComparisonElement(right, "right-" + i, i + 1, unit);
        }
      }
      case "NC-P-13" -> {
        state.set("coAssigned", given.get("coAssigned").deepCopy());
        state.set("noAlternateAdjudicator", given.get("noAlternateAdjudicator").deepCopy());
      }
      case "NC-P-14" -> body.set("weights", given.get("weights").deepCopy());
      default -> {
        // 其余用例的变化已由 state、submitted、required、reason、confirmed 表达。
      }
    }

    if (relativePath.endsWith("/freeze")) {
      body.put("confirmed", state.path("confirmed").asBoolean());
      body.put("reason", state.path("reason").asText());
      body.set("guideClauses", state.path("guideClauses").deepCopy());
      body.put("submissionDigest", state.path("requestedSubmissionDigest").asText());
    }

    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Actor-Id", ACTOR_ID);
    headers.put("Idempotency-Key", "idem-" + id);
    headers.put("If-Match", "\"1\"");
    PropositionContractDriver.Response priorResponse = null;

    if (given.path("priorReceiptExists").asBoolean(false)) {
      // 回执来自已成功的旧冻结；当前状态和 ETag 已变，不能因为当前门禁拒绝重放。
      assertTrue(given.path("sameKey").asBoolean() && given.path("sameRequestHash").asBoolean(),
          "重放用例要求同键同摘要");
      state.put("state", "PENDING_RELATION_ANNOTATION");
      state.put("activePRev", "P-03");
      state.put("revision", 2);
      ObjectNode response = MAPPER.createObjectNode()
          .put("workId", state.path("workId").asText())
          .put("pRev", "P-03")
          .put("state", "PENDING_RELATION_ANNOTATION")
          .put("revision", 2L);
      priorResponse = new PropositionContractDriver.Response(200, response);
    }

    var request = new PropositionContractDriver.Request(
        when.path("method").asText(), path, Map.copyOf(headers), body);
    return new PropositionContractDriver.Scenario(id, state, request, priorResponse);
  }

  private static ObjectNode baseline(JsonNode dictionary) {
    ObjectNode state = MAPPER.createObjectNode();
    state.put("workId", "w_2026_001");
    state.put("actorId", ACTOR_ID);
    state.put("dRev", "dRev-0001");
    state.put("gRev", "gRev-v1.2");
    state.put("cRev", "cRev-unified-01");
    state.put("revision", 1);
    state.putNull("activePRev");
    state.put("reason", "已复核原文、统一切割及各份命题提交");
    state.put("confirmed", true);
    state.put("submissionDigest", "digest-current-submissions");
    state.put("requestedSubmissionDigest", "digest-current-submissions");
    state.putArray("guideClauses").add("指南 §4.2.3 表 5");
    state.putArray("sourceSubmissionIds").add("sub_a").add("sub_b");
    state.putArray("participantIds").add("u_prop_ann_01").add("u_prop_ann_02");
    state.put("requiredRelation", 2);
    state.put("relationAdjudicatorId", "u_rel_adj_01");
    state.put("dText", String.join("", TEXT_UNITS));

    ArrayNode enabled = state.putArray("enabledLabelCodes");
    dictionary.path("labels").forEach(label -> enabled.add(label.path("code").asText()));
    ArrayNode cutUnits = state.putArray("cutUnits");
    ArrayNode elements = state.putArray("elements");
    int start = 0;
    for (int i = 0; i < TEXT_UNITS.length; i++) {
      String text = TEXT_UNITS[i];
      int end = start + text.length();
      String label = LABELS[i];
      assertTrue(StreamSupport.stream(enabled.spliterator(), false)
              .anyMatch(code -> label.equals(code.asText())),
          "测试标签必须来自绑定指南字典");
      cutUnits.addObject()
          .put("ordinal", i + 1)
          .put("start16", start)
          .put("end16", end)
          .put("crossParagraph", false);
      ObjectNode element = elements.addObject()
          .put("elementId", "p_000" + (i + 1))
          .put("displayNo", i + 1)
          .put("start16", start)
          .put("end16", end)
          .put("typeCode", LABELS[i])
          .put("quoteHash", hash(text));
      element.putArray("flags");
      element.putObject("sourceRefs").putArray("fromSubmissionIds").add("sub_a").add("sub_b");
      start = end;
    }
    state.putObject("weights").put("element", 0.6).put("relation", 0.4);
    return state;
  }

  private static void addComparisonElement(ArrayNode elements, String id, int displayNo, int unit) {
    ObjectNode element = elements.addObject().put("elementId", id).put("displayNo", displayNo)
        .put("start16", unit * 2).put("end16", unit * 2 + 2).put("typeCode", "SF")
        .put("quoteHash", hash("事实"));
    element.putArray("flags");
    element.putObject("sourceRefs").putArray("fromSubmissionIds");
  }

  private static String hash(String text) {
    try {
      byte[] bytes = MessageDigest.getInstance("SHA-256")
          .digest(text.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(bytes);
    } catch (NoSuchAlgorithmException ex) {
      throw new IllegalStateException("JDK 缺少 SHA-256", ex);
    }
  }
}
