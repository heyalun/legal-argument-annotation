package cn.edu.nju.legalargument.platform.kernel;

/**
 * 幂等成功回执（设计 §6.7.2、api-conventions.json Idempotency-Key）：
 * 作用域 = 主体 + 动作 + 目标对象 + 键；requestHash 为规范化业务载荷摘要。
 */
public record Receipt(
    String principal,
    String action,
    String objectId,
    String key,
    String requestHash,
    int httpStatus,
    String responseJson,
    String objectRef,
    long revision) {

  public static String mapKey(String principal, String action, String objectId, String key) {
    return principal + "|" + action + "|" + objectId + "|" + key;
  }
}
