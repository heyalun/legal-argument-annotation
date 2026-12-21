package cn.edu.nju.legalargument.platform.isolation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 两库隔离启动自检（v1.16；FR-F16-06、ISO-02、设计 §2.7.2、AGENTS.md §2）。
 *
 * <p>单制品按数据域分别部署（{@code contracts/platform/isolation.json} deployment）：
 * <ul>
 *   <li>教学侧进程（side=TEACHING）不得加载正式库连接/凭据（FORMAL_DB_URL / FORMAL_DB_USER / FORMAL_DB_PASSWORD）；
 *   <li>正式侧进程（side=FORMAL）不得加载教学库连接/凭据（TEACHING_DB_URL / TEACHING_DB_USER / TEACHING_DB_PASSWORD）；
 *   <li>未声明 side 按默认 FORMAL；非法取值或跨侧凭据存在时拒绝启动（fail closed），报错只列键名、不输出值。
 * </ul>
 * 检测到违规时在 Bean 构造阶段抛 {@link IllegalStateException} 使 Spring 上下文启动失败；健康检查
 * （{@code GET /api/v1/health}）的 {@code components.isolation} 反映自检通过与部署侧别。
 */
@Component
public class IsolationGuard {

  public static final String SIDE_PROPERTY = "la.deployment.side";
  public static final String SIDE_ENV_VAR = "LA_DEPLOYMENT_SIDE";
  public static final String FORMAL = "FORMAL";
  public static final String TEACHING = "TEACHING";
  public static final String DEFAULT_SIDE = FORMAL;

  public static final List<String> FORMAL_CREDENTIAL_KEYS =
      List.of("FORMAL_DB_URL", "FORMAL_DB_USER", "FORMAL_DB_PASSWORD");
  public static final List<String> TEACHING_CREDENTIAL_KEYS =
      List.of("TEACHING_DB_URL", "TEACHING_DB_USER", "TEACHING_DB_PASSWORD");

  private final String side;

  public IsolationGuard(Environment environment) {
    String rawSide = environment.getProperty(SIDE_PROPERTY);
    if (rawSide == null || rawSide.isBlank()) {
      rawSide = environment.getProperty(SIDE_ENV_VAR);
    }
    this.side = verify(rawSide, environment::getProperty);
  }

  /** 自检通过的部署侧别（FORMAL / TEACHING）。 */
  public String side() {
    return side;
  }

  /**
   * 隔离自检（纯函数，便于单测）：解析侧别并拒绝跨侧连接/凭据键；成功返回规范化的侧别。
   *
   * @param rawSide 侧别声明（可为空，空按 DEFAULT_SIDE）
   * @param lookup 按键读取配置值（环境变量/系统属性），仅判断非空白存在性；报错不回显值
   */
  public static String verify(String rawSide, Function<String, String> lookup) {
    String side =
        rawSide == null || rawSide.isBlank() ? DEFAULT_SIDE : rawSide.trim().toUpperCase(Locale.ROOT);
    if (!FORMAL.equals(side) && !TEACHING.equals(side)) {
      throw new IllegalStateException(
          "隔离自检失败：部署侧别（"
              + SIDE_PROPERTY
              + "）仅支持 FORMAL 或 TEACHING，当前取值非法（ISO-02）");
    }
    List<String> forbidden = TEACHING.equals(side) ? FORMAL_CREDENTIAL_KEYS : TEACHING_CREDENTIAL_KEYS;
    List<String> found = new ArrayList<>();
    for (String key : forbidden) {
      String value = lookup.apply(key);
      if (value != null && !value.isBlank()) {
        found.add(key);
      }
    }
    if (!found.isEmpty()) {
      String sideZh = TEACHING.equals(side) ? "教学侧" : "正式侧";
      String otherZh = TEACHING.equals(side) ? "正式库" : "教学库";
      throw new IllegalStateException(
          "隔离自检失败："
              + sideZh
              + "进程不得加载"
              + otherZh
              + "的连接/凭据（发现 "
              + String.join("、", found)
              + "）；请按数据域分别注入配置（ISO-02，"
              + SIDE_PROPERTY
              + "="
              + side
              + "）");
    }
    return side;
  }
}
