package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationBatch.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** 仅供已完成命题对齐的跨版分析。正式裁定仍走 RelationBatch.prepare。 */
public final class CrossVersionRelations {
  private CrossVersionRelations() {}

  /** childIds 是本提交内被排除的直接子关系，可沿边回查全部路径，无须展开共享子图。 */
  public record Exclusion(String versionId, Scope scope, Source source, List<String> unmatchedIds,
                          List<String> childIds) {
    public String reason() { return "上游未对齐"; }
  }

  public record Data(List<Located> left, List<Located> right, List<Exclusion> excluded) {}

  public static final class Inspection {
    private final List<Failure> failures;
    private final Data data;

    private Inspection(List<Failure> failures, Data data) {
      this.failures = List.copyOf(failures);
      this.data = data;
    }

    public List<Failure> failures() { return failures; }

    public Data ready() {
      if (data == null) throw new IllegalStateException("请修正失败项后重新提交");
      return data;
    }
  }

  /** 三张表须来自同一次核验。三者均为空表示已完成对齐且无匹配，缺失则拒绝。 */
  public static Inspection inspect(Version left, Version right, Map<String, String> leftKeys,
                                   Map<String, String> rightKeys, Map<String, Integer> commonDisplayNos) {
    if (leftKeys == null || rightKeys == null || commonDisplayNos == null
        || left.id() == null || left.id().equals(right.id())) {
      throw new IllegalArgumentException("缺少对齐依据或提交标识异常");
    }
    var nos = Map.copyOf(commonDisplayNos);
    if (nos.values().stream().anyMatch(n -> n < 1) || new HashSet<>(nos.values()).size() != nos.size()) {
      throw new IllegalArgumentException("公共显示序号非法或重复");
    }
    var failures = new ArrayList<Failure>();
    var a = validate(left, failures);
    var b = validate(right, failures);
    if (left.scope() != null && right.scope() != null
        && !java.util.Objects.equals(left.scope().documentId(), right.scope().documentId())) {
      failures.add(new Failure(right.id(), right.scope(), null, null, "文书不可比"));
    }
    if (!failures.isEmpty()) return new Inspection(failures, null);

    var excluded = new ArrayList<Exclusion>();
    var l = project(left, a, Map.copyOf(leftKeys), nos, excluded);
    var r = project(right, b, Map.copyOf(rightKeys), nos, excluded);
    excluded.sort(Comparator.comparing(Exclusion::versionId).thenComparing(x -> x.source().relationId()));
    return new Inspection(List.of(), new Data(l, r, List.copyOf(excluded)));
  }

  private static List<Relation> validate(Version v, List<Failure> failures) {
    var check = prepare(List.of(v));
    failures.addAll(check.failures());
    failures.addAll(check.unaligned());
    if (!check.failures().isEmpty() || !check.unaligned().isEmpty()) return List.of();

    var graph = new LinkedHashMap<String, Relation>();
    for (Source row : v.rows()) graph.put(row.relationId(), row.relation());
    // 已有结构的签名检查不含 F6 模板校验，未匹配端点也必须校验。
    for (Source row : v.rows()) {
      var others = graph.values().stream().filter(r -> r != row.relation()).toList();
      if (validateCreate(new Context(v.scope(), v.propositions(), others), row.relation()) instanceof Rejected f) {
        failures.add(new Failure(v.id(), v.scope(), row, f.operand(), f.message()));
      }
    }
    var order = new ArrayList<Relation>();
    traverse(graph, order); // prepare 已拒绝环
    return order;
  }

  private static List<Located> project(Version v, List<Relation> order, Map<String, String> keys,
                                       Map<String, Integer> nos, List<Exclusion> excluded) {
    var ids = new HashSet<String>();
    for (Proposition p : v.propositions()) ids.add(p.id());
    if (!ids.containsAll(keys.keySet()) || keys.size() != nos.size()
        || !new HashSet<>(keys.values()).equals(nos.keySet())
        || keys.values().stream().anyMatch(RelationValidator::blank)) {
      throw new IllegalArgumentException("提交与公共键不一致");
    }
    var rows = new LinkedHashMap<String, Source>();
    for (Source row : v.rows()) rows.put(row.relationId(), row);
    var missing = new HashMap<String, List<String>>();
    for (Relation relation : order) {
      var roots = new TreeSet<String>();
      var children = new TreeSet<String>();
      for (Operand op : relation.operands()) {
        if (op.kind() == OperandKind.PROPOSITION) {
          if (!keys.containsKey(op.id())) roots.add(op.id());
        } else if (missing.containsKey(op.id())) {
          children.add(op.id());
          roots.addAll(missing.get(op.id()));
        }
      }
      if (!roots.isEmpty()) {
        var causes = List.copyOf(roots);
        missing.put(relation.id(), causes);
        excluded.add(new Exclusion(v.id(), v.scope(), rows.get(relation.id()), causes, List.copyOf(children)));
      }
    }
    var kept = rows.values().stream().filter(row -> !missing.containsKey(row.relationId()))
        .map(Source::relation).toList();
    var context = new Context(v.scope(), v.propositions(), kept);
    return RelationSignatures.project(context, keys, nos).stream()
        .map(s -> new Located(v.id(), v.scope(), rows.get(s.original().id()), s.signature())).toList();
  }
}
