package cn.edu.nju.legalargument.input;

import java.util.Set;

/**
 * 唯一标签字典内置基线（来源：{@code contracts/input/label-dictionary.json} v1.2）。
 *
 * <p>封闭 15 个编码：非命题 6 类 + 命题 9 码；不存在 {@code GM-C}；旧称 {@code Non} 已由 {@code Non-O} 取代。
 */
public final class LabelDictionary {

  /** 六类非命题要素（均不参与关系标注、不得作关系端点）。 */
  public static final Set<String> NON_PROPOSITION_CODES =
      Set.of("IS", "AS", "SS", "JG", "JD", "Non-O");

  /** 命题 9 个可标编码（3 基础 + SM-C 特例 + GM 五子类）。 */
  public static final Set<String> PROPOSITION_CODES =
      Set.of("SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U", "GM-M", "GM-O");

  /** 一般规范判断五子类（合同及合同解释禁止标入此类，LR-04 / FR-F4-04）。 */
  public static final Set<String> GM_SUBTYPE_CODES =
      Set.of("GM-L", "GM-I", "GM-U", "GM-M", "GM-O");

  /** 全部 15 个合法封闭编码。 */
  public static final Set<String> ALL_VALID_CODES =
      Set.of(
          "IS", "AS", "SS", "JG", "JD", "Non-O",
          "SF", "GF", "SM", "SM-C", "GM-L", "GM-I", "GM-U", "GM-M", "GM-O");

  /** 明确禁止或已废弃的旧编码。 */
  public static final Set<String> INVALID_OR_DEPRECATED_CODES = Set.of("GM-C", "Non");

  private LabelDictionary() {}

  public static boolean isValidCode(String code) {
    return code != null && ALL_VALID_CODES.contains(code);
  }

  public static boolean isNonProposition(String code) {
    return code != null && NON_PROPOSITION_CODES.contains(code);
  }

  public static boolean isProposition(String code) {
    return code != null && PROPOSITION_CODES.contains(code);
  }

  public static boolean isGmSubtype(String code) {
    return code != null && GM_SUBTYPE_CODES.contains(code);
  }

  public static boolean isInvalidOrDeprecated(String code) {
    return code != null && INVALID_OR_DEPRECATED_CODES.contains(code);
  }
}
