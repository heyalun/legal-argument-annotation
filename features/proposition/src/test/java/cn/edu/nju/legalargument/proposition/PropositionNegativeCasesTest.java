package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.prepare;
import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** 契约 v1.1 的 14 条独立用例（负向、幂等重放、非阻断提示）。 */
class PropositionNegativeCasesTest {

  @TestFactory
  Stream<DynamicTest> propositionCases() throws Exception {
    JsonNode contract = read("contracts/proposition/negative-cases.json");
    JsonNode cases = contract.path("cases");
    JsonNode dictionary = read("contracts/input/label-dictionary.json");
    JsonNode errors = read("contracts/platform/errors.json").path("codes");
    assertEquals("v1.1", contract.path("contractVersion").asText());
    assertEquals(14, cases.size(), "应覆盖命题域所有 14 条契约用例");
    Set<String> ids = new HashSet<>();

    return StreamSupport.stream(cases.spliterator(), false).map(testCase -> {
      String id = testCase.path("id").asText();
      assertTrue(ids.add(id), "重复用例编号：" + id);
      return DynamicTest.dynamicTest(id + " " + testCase.path("title").asText(),
          () -> runCase(testCase, dictionary, errors));
    });
  }

  private void runCase(JsonNode testCase, JsonNode dictionary, JsonNode errors) {
    JsonNode expected = testCase.path("expect");
    if (expected.has("errorCode")) {
      assertTrue(StreamSupport.stream(errors.spliterator(), false).anyMatch(code ->
              code.path("code").asText().equals(expected.path("errorCode").asText())
                  && code.path("httpStatus").asInt() == expected.path("httpStatus").asInt()),
          "错误码和 HTTP 状态必须来自平台错误字典");
    }
    var scenario = prepare(testCase, dictionary);
    var session = PropositionContractDriver.application(scenario.id()).prepare(scenario);
    JsonNode snapshot = session.snapshot();
    assertNotNull(snapshot, "测试适配器必须提供真实存储快照");
    JsonNode before = snapshot.deepCopy();
    var response = session.execute(scenario.request());
    assertNotNull(response, "业务入口必须产生结果");

    switch (testCase.path("kind").asText()) {
      case "NEGATIVE" -> assertNegative(expected, response, session, before);
      case "REPLAY" -> assertReplay(expected, scenario, response, session, before);
      case "WARNING" -> assertWarning(expected, response);
      default -> fail("未知的契约用例类型：" + testCase.path("kind").asText());
    }
  }

  private void assertNegative(
      JsonNode expected, PropositionContractDriver.Response response,
      PropositionContractDriver.Session session, JsonNode before) {
    assertEquals(expected.path("httpStatus").asInt(), response.httpStatus(),
        "HTTP 状态：" + response.body());
    JsonNode error = response.body().path("error");
    assertEquals(expected.path("errorCode").asText(), error.path("code").asText(),
        "唯一错误码：" + response.body());
    assertTrue(error.path("correlationId").isTextual()
        && !error.path("correlationId").asText().isBlank(), "统一错误外壳须含关联号");

    if (expected.has("message")) {
      assertEquals(expected.path("message").asText(), error.path("message").asText());
    }
    if (expected.has("detailsMustLocate")) {
      JsonNode details = error.path("details");
      assertTrue(details.isArray() && !details.isEmpty(), "必须提供具体问题定位");
      String[] parts = expected.path("detailsMustLocate").asText().split(" ", 2);
      for (String part : parts) {
        assertTrue(details.toString().contains(part), "定位信息缺少 " + part + "：" + details);
      }
    }
    if (expected.has("mustReport")) {
      JsonNode mustReport = expected.get("mustReport");
      String description = error.path("message").asText() + error.path("details");
      if (mustReport.isArray()) {
        mustReport.forEach(term ->
            assertTrue(description.contains(term.asText()), "拒绝响应缺少 " + term));
      } else {
        assertTrue(description.contains(mustReport.asText()), "拒绝响应缺少规定提示");
      }
    }
    if (expected.has("comparisonBlocked")) {
      assertEquals(expected.get("comparisonBlocked"),
          response.body().findValue("comparisonBlocked"), "关系表达式不可解析时须阻断比对");
    }
    if (expected.has("persisted")) {
      assertFalse(expected.path("persisted").asBoolean(), "负向用例应要求无持久化副作用");
      assertEquals(before, session.snapshot(), "拒绝后状态、版本、原记录和审计必须保持");
    }
  }

  private void assertReplay(
      JsonNode expected, PropositionContractDriver.Scenario scenario,
      PropositionContractDriver.Response response,
      PropositionContractDriver.Session session, JsonNode before) {
    assertEquals("原成功状态（重放）", expected.path("httpStatus").asText());
    var prior = scenario.priorResponse();
    assertNotNull(prior, "重放场景必须预先存在成功回执");
    assertEquals(prior.httpStatus(), response.httpStatus());
    assertEquals(prior.body(), response.body(), "同键同摘要应返回原成功回执");
    if (expected.path("sameObjectId").asBoolean()) {
      assertEquals(prior.body().path("workId"), response.body().path("workId"));
    }
    if (expected.path("samePREv").asBoolean()) {
      assertEquals(prior.body().path("pRev"), response.body().path("pRev"));
    }
    if (!expected.path("newPREvCreated").asBoolean() && !expected.path("newAuditEvent").asBoolean()) {
      assertEquals(before, session.snapshot(), "重放不得新建 pRev、回执、审计或推进状态");
    }
  }

  private void assertWarning(JsonNode expected, PropositionContractDriver.Response response) {
    assertEquals(expected.path("httpStatus").asInt(), response.httpStatus());
    assertEquals(expected.get("warningCode"), response.body().findValue("warningCode"));
    assertEquals(expected.get("message"), response.body().findValue("message"));
    assertEquals(expected.get("blocked"), response.body().findValue("blocked"),
        "超过未匹配阈值应提示，不能阻断比对");
  }
}
