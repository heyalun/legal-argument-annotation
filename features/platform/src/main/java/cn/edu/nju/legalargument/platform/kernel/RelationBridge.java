package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck;
import cn.edu.nju.legalargument.relationrender.RelationSignatures;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 关系域 ↔ 平台桥接（v1.17，FR-F7-08 / 设计 §3.5.2）：T08 定稿的权威关系集装配、定稿提交集合摘要与
 * {@link RelationFinalizeCheck} 拒绝结果到平台错误外壳的原码映射（FN-03~08 统一 422 VALIDATION_FAILED，
 * 不新增公共错误码）。
 */
public final class RelationBridge {

  private RelationBridge() {}

  /**
   * 定稿提交集合摘要（设计 §3.5.2）：按当前活跃 pRev、事务中当前有效关系标注员中已提交者与已归集的关系
   * 提交草稿确定性计算；提交集合或人员变化后摘要随之变化，客户端经 GET /works/{w} 读取并在定稿时携带。
   */
  public static String submissionDigest(PlatformStore store, WorkItem work) {
    TreeSet<String> parts = new TreeSet<>();
    Set<String> effectiveAnnotators = new LinkedHashSet<>();
    for (String id : work.assignedIds(PlatformKernel.RELATION_ANNOTATOR_ROLE)) {
      Actor actor = id == null ? null : store.findActor(id).orElse(null);
      if (actor != null && actor.hasRole(PlatformKernel.RELATION_ANNOTATOR_ROLE)) {
        effectiveAnnotators.add(id);
      }
    }
    for (String id : work.relationSubmitters) {
      if (effectiveAnnotators.contains(id)) {
        parts.add("submitter:" + id);
      }
    }
    for (String id : work.relationSubmissionDrafts) {
      parts.add("draft:" + id);
    }
    return RequestHasher.hash(
        "FINALIZE_RELATION_DIGEST",
        work.id + "|" + (work.activePRev == null ? "" : work.activePRev),
        String.join("\n", parts));
  }

  /**
   * 编号口径（v1.17）：关系显示号取草稿持久化的 {@link StoredRelation#seq}（1 起），编号起点为 1；
   * 不从稳定 relationId 的数字截取，也不按输入位置补号。重复 relationId 保留首个映射，由 FN-03 报阻断。
   */
  public static RelationFinalizeCheck.Numbering numbering(List<StoredRelation> relations) {
    Map<String, Integer> numbers = new LinkedHashMap<>();
    for (StoredRelation stored : ordered(relations)) {
      if (stored.relationId != null) {
        numbers.putIfAbsent(stored.relationId, stored.seq);
      }
    }
    return new RelationFinalizeCheck.Numbering(1, numbers);
  }

  /**
   * 权威关系集条目（v1.17）：按持久化 seq 升序装配；每条 Entry 携带关系结构与已持久化表达式原串
   * （含空串），结构复用 {@link RelationValidator.Relation} 的稳定 ID 与规范化操作数。
   *
   * <p>issue #31：已存关系的基准版本取持久化 {@link StoredRelation#pRev}，不以当前活跃 pRev 覆盖重解释；
   * 与当前版本不一致或缺失时由结构校验以 FN-05 定位拒绝。
   */
  public static List<RelationFinalizeCheck.Entry> entries(
      List<StoredRelation> relations, String docId, String pRev) {
    RelationValidator.Scope scope = new RelationValidator.Scope(docId, pRev);
    List<RelationFinalizeCheck.Entry> out = new ArrayList<>();
    for (StoredRelation stored : ordered(relations)) {
      out.add(
          new RelationFinalizeCheck.Entry(
              toValidatorRelation(stored, scope), stored.expression));
    }
    return out;
  }

  /**
   * 已存关系 → 校验关系（issue #31）：保留该条关系自身持久化的 pRev 作为作用域版本（仅文书取当前 scope），
   * 使版本不一致/缺失在结构校验中可见并以 FN-05 拒绝；未知的关系类型或操作数角色/类型编码不得抛出
   * 未映射异常（500），统一转换为 422 VALIDATION_FAILED 并按显示号与稳定关系 ID 定位。
   */
  public static RelationValidator.Relation toValidatorRelation(
      StoredRelation stored, RelationValidator.Scope scope) {
    RelationValidator.Scope storedScope =
        new RelationValidator.Scope(scope.documentId(), stored.pRev);
    List<RelationValidator.Operand> ops = new ArrayList<>();
    for (StoredRelation.Operand o : stored.operands) {
      ops.add(
          new RelationValidator.Operand(
              parseRole(stored, o),
              parseOperandKind(stored, o),
              o.id(),
              o.ordinal()));
    }
    return new RelationValidator.Relation(
        stored.relationId, storedScope, parseKind(stored), ops, stored.exceptionReason);
  }

  private static RelationValidator.RelationKind parseKind(StoredRelation stored) {
    try {
      return RelationValidator.RelationKind.valueOf(stored.kind);
    } catch (IllegalArgumentException | NullPointerException e) {
      throw corrupted(
          stored, "关系类型编码未知：" + stored.kind + "（应为 S/A/J/M/I）");
    }
  }

  private static RelationValidator.Role parseRole(
      StoredRelation stored, StoredRelation.Operand o) {
    try {
      return RelationValidator.Role.valueOf(o.role());
    } catch (IllegalArgumentException | NullPointerException e) {
      throw corrupted(
          stored, "操作数角色编码未知：" + o.role() + "（应为 SOURCE/TARGET/MEMBER）");
    }
  }

  private static RelationValidator.OperandKind parseOperandKind(
      StoredRelation stored, StoredRelation.Operand o) {
    try {
      return RelationValidator.OperandKind.valueOf(o.kind());
    } catch (IllegalArgumentException | NullPointerException e) {
      throw corrupted(
          stored, "操作数类型编码未知：" + o.kind() + "（应为 PROPOSITION/RELATION）");
    }
  }

  private static ApiException corrupted(StoredRelation stored, String reason) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(
            new ErrorResponse.Detail(
                "relations[" + stored.seq + "]",
                stored.relationId,
                "FN-04 " + reason,
                null)),
        "关系结构完整性校验未通过（FR-F7-08）：已存关系条目无法解析");
  }

  private static List<StoredRelation> ordered(List<StoredRelation> relations) {
    List<StoredRelation> copy = new ArrayList<>(relations);
    copy.sort(
        Comparator.comparingInt((StoredRelation r) -> r.seq)
            .thenComparing(r -> r.relationId == null ? "" : r.relationId));
    return copy;
  }

  /**
   * 阻断问题 → 422 VALIDATION_FAILED：逐条定位显示号（relations[显示号]）、稳定关系 ID、操作数与引用路径；
   * 位置保留领域返回的 FN 编号，不新增错误码。
   */
  public static ApiException structureRejected(RelationFinalizeCheck.Result result) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (RelationFinalizeCheck.Issue issue : result.issues()) {
      String code = issue.check().name().replace('_', '-');
      String field =
          issue.relationNo() == null ? "relation" : "relations[" + issue.relationNo() + "]";
      String objectId =
          issue.relationId() != null
              ? issue.relationId()
              : (issue.relationNo() == null ? null : "relations[" + issue.relationNo() + "]");
      StringBuilder reason = new StringBuilder(code).append(' ').append(issue.message());
      String expected = null;
      if (issue.operand() != null && issue.operand().id() != null) {
        reason
            .append("（操作数 ")
            .append(issue.operand().role())
            .append(' ')
            .append(issue.operand().id())
            .append('）');
        expected = issue.operand().id();
      } else if (issue.savedExpression() != null) {
        expected = issue.savedExpression();
      }
      if (!issue.path().isEmpty()) {
        reason.append("（引用路径：").append(String.join(" → ", issue.path())).append('）');
      }
      details.add(new ErrorResponse.Detail(field, objectId, reason.toString(), expected));
    }
    return new ApiException(
        "VALIDATION_FAILED",
        details,
        "定稿前关系结构完整性校验未通过（FR-F7-08）：" + result.issues().size() + " 项阻断");
  }

  /**
   * 权威关系集规范签名（v1.26，issue #102）：与正式关系比对报告同口径，按 relationId → Signature(type, operands)
   * 返回；调用前须已通过 {@link RelationFinalizeCheck#check}。空关系集返回空映射。
   */
  public static Map<String, RelationSignatures.Signature> signatures(
      List<RelationFinalizeCheck.Entry> entries,
      RelationValidator.Scope scope,
      List<RelationValidator.Proposition> propositions) {
    if (entries.isEmpty()) {
      return Map.of();
    }
    List<RelationValidator.Relation> relations = new ArrayList<>();
    for (RelationFinalizeCheck.Entry entry : entries) {
      relations.add(entry.relation());
    }
    try {
      List<RelationSignatures.Signed> signed =
          RelationSignatures.sameVersion(
                  List.of(new RelationValidator.Context(scope, propositions, relations)))
              .getFirst();
      Map<String, RelationSignatures.Signature> out = new LinkedHashMap<>();
      for (RelationSignatures.Signed item : signed) {
        out.put(item.original().id(), item.signature());
      }
      return out;
    } catch (RelationSignatures.Incomparable ex) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "relations",
                  ex.original() == null ? null : ex.original().id(),
                  "权威关系集无法生成规范签名：" + ex.getMessage(),
                  null)),
          "定稿前无法核对权威关系集规范签名");
    }
  }

  /** F6 告警回显（非阻断）：层级过深/跨类型反对/不典型支持已在新增关系时按确认理由门禁处理。 */
  public static List<Map<String, Object>> warningsView(RelationFinalizeCheck.Result result) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (RelationFinalizeCheck.Alert alert : result.warnings()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("code", alert.warning().name());
      m.put("relationId", alert.relationId());
      out.add(m);
    }
    return out;
  }
}
