package cn.edu.nju.legalargument.platform.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 错误码表：直接读取构建时打入 classpath 的 {@code contracts/platform/errors.json}（单一来源）。
 *
 * <p>实现不得自造错误码或文案；新增错误码先改契约（owner PR + 契约测试），再改实现。
 */
@Component
public class ErrorCatalog {

  public record Code(int httpStatus, String code, String message) {}

  private final Map<String, Code> byCode;

  public ErrorCatalog(ObjectMapper mapper) {
    try (InputStream in =
        new ClassPathResource("contracts/platform/errors.json").getInputStream()) {
      JsonNode root = mapper.readTree(in);
      Map<String, Code> map = new LinkedHashMap<>();
      for (JsonNode node : root.path("codes")) {
        String code = node.path("code").asText();
        // errors.json 未单列「文案」字段，骨架以 nameZh（中文名）作为 message 占位；
        // 门禁等场景的固定提示语以 gates.json 为准，后续由对应处理器覆盖。
        map.put(
            code,
            new Code(node.path("httpStatus").asInt(), code, node.path("nameZh").asText()));
      }
      if (map.isEmpty()) {
        throw new IllegalStateException("contracts/platform/errors.json 中没有 codes");
      }
      this.byCode = Map.copyOf(map);
    } catch (IOException e) {
      throw new IllegalStateException("无法加载 contracts/platform/errors.json", e);
    }
  }

  public Code code(String code) {
    Code spec = byCode.get(code);
    if (spec == null) {
      throw new IllegalArgumentException("未在契约 errors.json 中定义的错误码：" + code);
    }
    return spec;
  }
}
