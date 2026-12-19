package cn.edu.nju.legalargument.proposition;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * 命题域契约测试的适配边界，仅存在于测试代码。
 *
 * <p>命题模块不能反向依赖 platform（platform 已依赖 proposition）。实现命题服务后，
 * 由本测试模块的适配器连接真实命令、比对和一致率计算入口及实际存储；HTTP 语义沿用平台契约。
 * 适配器不得用 expect 构造返回值，也不得以模拟快照代替真实持久化状态。完成实际服务连接后，
 * 在 src/test/resources/META-INF/services/cn.edu.nju.legalargument.proposition.PropositionContractDriver
 * 登记测试适配器的全限定类名即可执行同一批断言。
 */
public interface PropositionContractDriver {

  record Request(String method, String path, Map<String, String> headers, JsonNode body) {}

  record Response(int httpStatus, JsonNode body) {}

  record Scenario(String id, JsonNode initialState, Request request, Response priorResponse) {}

  interface Session {
    Response execute(Request request);

    /** 返回业务记录、版本、回执、审计和状态迁移等完整可比较的实际持久化快照。 */
    JsonNode snapshot();
  }

  Session prepare(Scenario scenario);

  /** 调用真实一致率计算入口，返回契约定义的报告字段。 */
  JsonNode calculateConsistency(JsonNode input);

  static PropositionContractDriver application(String caseName) {
    return ServiceLoader.load(PropositionContractDriver.class)
        .findFirst()
        .orElseGet(() -> fail(
            caseName + "：命题域应用入口尚未接入，请实现命题服务并注册实际应用适配器。"));
  }
}
