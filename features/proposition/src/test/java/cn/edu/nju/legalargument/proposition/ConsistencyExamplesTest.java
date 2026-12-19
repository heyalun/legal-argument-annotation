package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 执行现行 consistency.json 中的 8 个算例，覆盖 Q-05 单维与合法零权重。 */
class ConsistencyExamplesTest {

  @TestFactory
  Stream<DynamicTest> consistencyExamples() throws Exception {
    JsonNode contract = read("contracts/proposition/consistency.json");
    JsonNode examples = contract.path("workedExamples");
    String algorithmVersion = read("contracts/proposition/samples/consistency-report.sample.json")
        .path("algorithmVersion").asText();
    assertEquals("v1.1", contract.path("contractVersion").asText());
    assertEquals(8, examples.size(), "应执行 v1.1 全部一致率算例");

    return StreamSupport.stream(examples.spliterator(), false)
        .map(example -> DynamicTest.dynamicTest(example.path("name").asText(),
            () -> runExample(example, algorithmVersion)));
  }

  private void runExample(JsonNode example, String algorithmVersion) {
    JsonNode input = example.path("input").deepCopy();
    JsonNode configuredWeights = input.path("weights").deepCopy();
    JsonNode report = PropositionContractDriver.application(example.path("name").asText())
        .calculateConsistency(input);
    assertNotNull(report, "一致率计算必须生成报告");
    assertEquals(algorithmVersion, report.path("algorithmVersion").asText());
    assertEquals(2, report.path("dimensions").size(), "报告必须列出两维及可比数量");

    int comparableDimensions = 0;
    for (String dimension : List.of("element", "relation")) {
      int comparable = input.path(dimension + "Comparable").asInt();
      int consistent = input.path(dimension + "Consistent").asInt();
      JsonNode score = findDimension(report.path("dimensions"), dimension);
      assertNotNull(score, "报告缺少维度：" + dimension);
      assertEquals(comparable, score.path("comparable").asInt(-1));
      assertEquals(consistent, score.path("consistent").asInt(-1));
      JsonNode actualWeight = report.path("weights").path(dimension);
      assertTrue(actualWeight.isNumber(), "报告须呈现教师配置权重");
      assertEquals(0, configuredWeights.path(dimension).decimalValue()
          .compareTo(actualWeight.decimalValue()), "配置权重不得被有效权重改写");
      if (comparable == 0) {
        assertTrue(score.has("score") && (score.path("score").isNull()
                || "N/A".equals(score.path("score").asText())),
            "无可比较单位的维度得分应为 N/A");
      } else {
        comparableDimensions++;
        BigDecimal expectedScore = BigDecimal.valueOf(consistent)
            .divide(BigDecimal.valueOf(comparable), 4, RoundingMode.HALF_UP);
        assertDecimal(expectedScore, score.path("score"),
            "可比维度即使配置权重为零也必须有数值维度得分");
      }
    }
    assertEquals(configuredWeights, input.path("weights"), "计算不得修改输入配置权重");

    String result = example.path("result").asText();
    if ("无可比数据".equals(result)) {
      assertEquals(0, comparableDimensions);
      assertTrue(report.has("overallRate") && report.path("overallRate").isNull(),
          "两维均不可比：overallRate 必须为 null");
    } else {
      assertTrue(comparableDimensions > 0);
      BigDecimal expectedOverall = new BigDecimal(result.substring(0, result.indexOf('%')))
          .movePointLeft(2);
      assertDecimal(expectedOverall, report.path("overallRate"),
          "总一致率须符合契约算例（仅一维时直接使用该维得分）");
      if (comparableDimensions == 1) {
        String applicable = input.path("elementComparable").asInt() > 0 ? "element" : "relation";
        JsonNode dimension = findDimension(report.path("dimensions"), applicable);
        assertDecimal(dimension.path("score").decimalValue(), report.path("overallRate"),
            "单维有效权重必须为 1，允许该维原配置权重为 0");
      }
    }
  }

  private JsonNode findDimension(JsonNode dimensions, String name) {
    for (JsonNode dimension : dimensions) {
      if (name.equals(dimension.path("dimension").asText())) {
        return dimension;
      }
    }
    return null;
  }

  private void assertDecimal(BigDecimal expected, JsonNode actual, String message) {
    assertTrue(actual.isNumber(), message + "：" + actual);
    assertEquals(expected.setScale(4, RoundingMode.HALF_UP),
        actual.decimalValue().setScale(4, RoundingMode.HALF_UP), message);
  }
}
