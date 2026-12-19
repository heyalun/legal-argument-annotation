package cn.edu.nju.legalargument.platform;

import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台域契约测试：逐条执行 contracts/platform/negative-cases.json（19 条，含 NC-17/18/19）。
 *
 * <p>期望值全部从契约 JSON 读取（HTTP 状态、唯一错误码、固定文案、mustReport 必报项、
 * 状态保持/推进、无持久化副作用、重放不重复写入、争议放行留痕），实现不得反向改测试迁就代码。
 */
@SpringBootTest
@AutoConfigureMockMvc
class PlatformNegativeCasesTest {

  private static final String CASES_RESOURCE = "contracts/platform/negative-cases.json";

  @Autowired private MockMvc mvc;
  @Autowired private PlatformStore store;
  @Autowired private ObjectMapper mapper;

  private JsonNode cases;

  @BeforeEach
  void loadContract() throws Exception {
    store.reset();
    try (var in = new ClassPathResource(CASES_RESOURCE).getInputStream()) {
      cases = mapper.readTree(in).path("cases");
    }
  }

  @TestFactory
  Stream<DynamicTest> platformNegativeCases() {
    List<DynamicTest> tests = new ArrayList<>();
    assertEquals(19, cases.size(), "contracts/platform/negative-cases.json 应含 19 条用例（v1.3）");
    for (JsonNode c : cases) {
      String id = c.path("id").asText();
      String title = c.path("title").asText();
      tests.add(DynamicTest.dynamicTest(id + " " + title, () -> runCase(c)));
    }
    return tests.stream();
  }

  private void runCase(JsonNode c) throws Exception {
    ContractCaseSupport.Prepared p = ContractCaseSupport.prepare(c, store, mapper);
    MvcResult result = mvc.perform(p.request()).andReturn();
    int status = result.getResponse().getStatus();
    String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    JsonNode body = raw.isBlank() ? mapper.nullNode() : mapper.readTree(raw);
    JsonNode expect = c.path("expect");
    String kind = c.path("kind").asText();

    switch (kind) {
      case "REPLAY" -> assertReplay(c, p, status, body, raw);
      case "POSITIVE" -> assertPositive(c, p, expect, status, body, raw);
      default -> assertNegative(c, p, expect, status, body, raw);
    }
  }

  /** NC-14：同键同摘要重放返回原成功回执，不重复写业务记录、审计与回执（步骤 3 先于门禁/版本）。 */
  private void assertReplay(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(200, status, "重放应返回原成功状态：" + raw);
    assertEquals(p.seededResponseJson(), raw.trim(), "重放应原样返回既有成功回执");
    assertEquals(7, body.path("revision").asInt(), raw);
    assertEquals("w_2026_001", body.path("workId").asText(), raw);
    assertEquals("P-03", body.path("pRev").asText(), raw);
    assertEquals(p.before(), store.snapshot(), "重放不得产生新的业务记录、版本、审计或回执");
  }

  /** NC-19：满足升级门槛并确认基准切割后走 PASS_PROPORTION_DISPUTE 放行，且统一版与依据可追溯。 */
  private void assertPositive(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(expect.path("route").asText(), body.path("route").asText(), raw);
    assertEquals(expect.path("stateAfter").asText(), body.path("state").asText(), raw);

    var work = store.work(p.workId());
    assertNotNull(work, "工作项应存在");
    assertEquals(expect.path("stateAfter").asText(), work.state, "主状态应推进到待要素标注");

    JsonNode g = c.path("given");
    String benchmark = g.path("adjudicatorBenchmarkCut").asText();
    assertEquals(benchmark, work.unifiedCutVersion, "基准切割即统一切割版");
    assertEquals(benchmark, work.disputeBenchmarkCut, "应保存争议基准切割");
    assertEquals(ContractCaseSupport.ACTOR_ID, work.disputeDecidedBy, "应记录确认基准的命题裁定者");
    assertNotNull(work.disputeEscalationReason, "应记录争议升级原因");
    assertFalse(work.disputeEscalationReason.isBlank(), "争议升级原因不得为空");
    assertEquals(g.path("verifyRounds").asInt(), work.verifyRounds, "应记录校验轮次");
    for (JsonNode r : g.path("independentReports")) {
      assertTrue(
          work.disputeReports.contains(r.asText()),
          "应记录各轮独立校验报告：" + r.asText());
    }

    boolean hasTransition =
        store.transitions().stream()
            .anyMatch(
                t ->
                    t.action().equals("CUT_VERIFY_PASS")
                        && t.toState().equals("PENDING_ELEMENT_ANNOTATION")
                        && t.fromState().equals("CUT_ALIGNING"));
    assertTrue(hasTransition, "应写入 T03 状态变更版本记录");
    boolean hasAudit =
        store.auditEvents().stream()
            .anyMatch(
                e ->
                    e.action().equals("CUT_VERIFY_PASS")
                        && e.objectId().equals(p.workId())
                        && e.actor().equals(ContractCaseSupport.ACTOR_ID));
    assertTrue(hasAudit, "应写入强制审计事件");
  }

  private void assertNegative(
      JsonNode c,
      ContractCaseSupport.Prepared p,
      JsonNode expect,
      int status,
      JsonNode body,
      String raw) {
    assertEquals(expect.path("httpStatus").asInt(), status, raw);
    assertEquals(
        expect.path("errorCode").asText(),
        body.path("error").path("code").asText(),
        "错误码应为唯一契约错误码：" + raw);
    assertTrue(body.path("error").has("correlationId"), "错误外壳应含 correlationId：" + raw);

    if (expect.has("message")) {
      assertEquals(
          expect.get("message").asText(),
          body.path("error").path("message").asText(),
          "同一原因同一句文案（IF-UI-05）：" + raw);
    }

    if (expect.has("mustReport")) {
      String combined =
          body.path("error").path("message").asText()
              + " "
              + body.path("error").path("details").toString();
      for (JsonNode token : expect.get("mustReport")) {
        assertTrue(
            combined.contains(token.asText()),
            "拒绝消息应报告「" + token.asText() + "」（FR-F15-09）：" + raw);
      }
    }

    if (expect.has("stateAfter")) {
      assertEquals(
          expect.get("stateAfter").asText(),
          store.work(p.workId()).state,
          "被拒后主状态应保持：" + raw);
    }

    if (expect.has("persisted") && !expect.get("persisted").asBoolean()) {
      assertEquals(p.before(), store.snapshot(), "被拒绝的请求不得产生任何持久化副作用");
    }

    if (expect.path("mustNotLeakExistence").asBoolean(false)) {
      assertFalse(
          raw.contains(p.targetId()),
          "错误响应不得泄露对象是否存在（不得出现目标 ID）：" + raw);
    }
  }
}
