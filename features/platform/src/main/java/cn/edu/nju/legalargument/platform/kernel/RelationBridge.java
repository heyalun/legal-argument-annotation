package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.relationrender.RelationFinalizeCheck;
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

  public static RelationValidator.Relation toValidatorRelation(
      StoredRelation stored, RelationValidator.Scope scope) {
    List<RelationValidator.Operand> ops = new ArrayList<>();
    for (StoredRelation.Operand o : stored.operands) {
      ops.add(
          new RelationValidator.Operand(
              RelationValidator.Role.valueOf(o.role()),
              RelationValidator.OperandKind.valueOf(o.kind()),
              o.id(),
              o.ordinal()));
    }
    return new RelationValidator.Relation(
        stored.relationId,
        scope,
        RelationValidator.RelationKind.valueOf(stored.kind),
        ops,
        stored.exceptionReason);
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
