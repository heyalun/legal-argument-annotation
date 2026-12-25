package cn.edu.nju.legalargument.platform.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * 平台契约只读视图：直接读取构建时打入 classpath 的 contracts/platform/*.json（单一来源）。
 *
 * <p>状态中文名、角色权限矩阵、门禁固定文案均从契约读取，实现不另抄枚举或文案。
 */
@Component
public class ContractCatalog {

  public record Gate(int httpStatus, String errorCode, String message) {}

  private final Map<String, String> stateNames = new LinkedHashMap<>();
  private final Map<String, Map<String, String>> permissionMatrix = new LinkedHashMap<>();
  private final Map<String, Gate> gates = new LinkedHashMap<>();
  private final Set<String> roles = new LinkedHashSet<>();
  private final Set<String> systemPermissions = new LinkedHashSet<>();
  private final int passwordMinLength;
  private final int passwordMaxLength;

  public ContractCatalog(ObjectMapper mapper) {
    try {
      JsonNode states = read(mapper, "states.json");
      for (JsonNode s : states.path("states")) {
        stateNames.put(s.path("code").asText(), s.path("nameZh").asText());
      }

      JsonNode rolesDoc = read(mapper, "roles.json");
      for (JsonNode r : rolesDoc.path("roles")) {
        roles.add(r.path("code").asText());
      }
      for (JsonNode p : rolesDoc.path("systemPermissions")) {
        systemPermissions.add(p.path("code").asText());
      }
      JsonNode accountPolicy = rolesDoc.path("accountPolicy");
      passwordMinLength = accountPolicy.path("passwordMinLength").asInt(8);
      passwordMaxLength = accountPolicy.path("passwordMaxLength").asInt(128);

      JsonNode permissions = read(mapper, "permissions.json");
      permissions
          .path("rolePermissionMatrix")
          .fields()
          .forEachRemaining(
              e -> {
                Map<String, String> row = new LinkedHashMap<>();
                e.getValue()
                    .fields()
                    .forEachRemaining(op -> row.put(op.getKey(), op.getValue().asText()));
                permissionMatrix.put(e.getKey(), row);
              });

      JsonNode gatesDoc = read(mapper, "gates.json");
      for (JsonNode g : gatesDoc.path("gates")) {
        gates.put(
            g.path("id").asText(),
            new Gate(
                g.path("httpStatus").asInt(),
                g.path("errorCode").asText(),
                g.path("message").asText()));
      }
      for (JsonNode l : gatesDoc.path("readonlyLocks")) {
        gates.put(
            l.path("id").asText(),
            new Gate(
                gates.getOrDefault("G1", new Gate(409, "STAGE_CLOSED", "")).httpStatus(),
                l.path("errorCode").asText(),
                l.path("message").asText()));
      }
      if (stateNames.isEmpty() || permissionMatrix.isEmpty() || gates.isEmpty()) {
        throw new IllegalStateException("contracts/platform 契约内容缺失");
      }
    } catch (IOException e) {
      throw new IllegalStateException("无法加载 contracts/platform 契约 JSON", e);
    }
  }

  private static JsonNode read(ObjectMapper mapper, String name) throws IOException {
    try (InputStream in =
        new ClassPathResource("contracts/platform/" + name).getInputStream()) {
      return mapper.readTree(in);
    }
  }

  public String stateName(String code) {
    String name = stateNames.get(code);
    if (name == null) {
      throw new IllegalArgumentException("未在 states.json 定义的状态：" + code);
    }
    return name;
  }

  public boolean isKnownState(String code) {
    return stateNames.containsKey(code);
  }

  /** 角色权限矩阵：仅当该角色在该操作上为 ALLOW 时返回 true（仍须再校验分配与门禁）。 */
  public boolean roleAllowed(String role, String operation) {
    Map<String, String> row = permissionMatrix.get(role);
    return row != null && "ALLOW".equals(row.get(operation));
  }

  public Gate gate(String id) {
    Gate g = gates.get(id);
    if (g == null) {
      throw new IllegalArgumentException("未在 gates.json 定义的门禁/锁：" + id);
    }
    return g;
  }

  public Set<String> roleCodes() {
    return Set.copyOf(roles);
  }

  public boolean isKnownRole(String code) {
    return code != null && roles.contains(code);
  }

  public Set<String> systemPermissionCodes() {
    return Set.copyOf(systemPermissions);
  }

  public boolean isKnownSystemPermission(String code) {
    return code != null && systemPermissions.contains(code);
  }

  public int passwordMinLength() {
    return passwordMinLength;
  }

  public int passwordMaxLength() {
    return passwordMaxLength;
  }
}
