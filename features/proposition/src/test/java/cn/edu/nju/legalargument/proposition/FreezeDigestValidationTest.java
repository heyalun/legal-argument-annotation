package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.prepare;
import static cn.edu.nju.legalargument.proposition.PropositionContractFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class FreezeDigestValidationTest {

  @ParameterizedTest
  @ValueSource(strings = {"missing", "null", "empty", "blank"})
  void freezeRequiresNonBlankSubmissionDigest(String input) throws Exception {
    ObjectNode fixture = null;
    for (JsonNode testCase : read("contracts/proposition/negative-cases.json").path("cases")) {
      if ("NC-P-08".equals(testCase.path("id").asText())) {
        fixture = testCase.deepCopy();
        break;
      }
    }
    assertNotNull(fixture);
    ((ObjectNode) fixture.path("given")).put("confirmed", true);
    var scenario = prepare(fixture, read("contracts/input/label-dictionary.json"));
    var session = PropositionContractDriver.application("freezeDigest").prepare(scenario);
    var validRequest = scenario.request();
    ObjectNode body = validRequest.body().deepCopy();
    switch (input) {
      case "missing" -> body.remove("submissionDigest");
      case "null" -> body.putNull("submissionDigest");
      case "empty" -> body.put("submissionDigest", "");
      case "blank" -> body.put("submissionDigest", "   ");
      default -> throw new IllegalArgumentException(input);
    }
    var request = new PropositionContractDriver.Request(
        validRequest.method(), validRequest.path(), validRequest.headers(), body);
    JsonNode before = session.snapshot();

    var response = session.execute(request);
    assertEquals(422, response.httpStatus(), response.body().toString());
    JsonNode error = response.body().path("error");
    assertEquals("INVALID_OPERAND", error.path("code").asText());
    assertEquals("submissionDigest", error.path("details").get(0).path("field").asText());
    assertEquals(before, session.snapshot(), "非法摘要不得写入冻结版本、回执、审计或状态迁移");

    // A corrected request can still freeze using the original idempotency key.
    assertEquals(200, session.execute(validRequest).httpStatus());
  }
}
