package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** F7 比对前置检查与差异展示。仅接收已通过 F6 的结构或上游解析失败记录。 */
public final class RelationBatch {
  private RelationBatch() {}

  public record Source(String relationId, String expression, Relation relation, String parseError) {
    public Source {
      if (relation == null ? blank(parseError) : parseError != null || blank(relationId) || !relationId.equals(relation.id())) {
        throw new IllegalArgumentException("须提供对应原关系或解析失败原因");
      }
    }
  }

  public record Version(String id, Scope scope, List<Proposition> propositions, List<Source> rows) {
    public Version {
      propositions = List.copyOf(propositions);
      rows = List.copyOf(rows);
    }
  }

  /** 版本级问题的 source 为空。 */
  public record Failure(String versionId, Scope scope, Source source, Operand operand, String reason) {}
  public record Located(String versionId, Scope scope, Source source, RelationSignatures.Signature signature) {}

  /** 保留外部汇总的版本顺序和平票 null，不重新计票。 */
  public record Presence(RelationSignatures.Signature signature, List<String> presentVersionIds,
                         List<String> absentVersionIds, Boolean majorityPresent, List<Located> matches) {}

  public static final class Result {
    private final List<Failure> failures = new ArrayList<>();
    private final List<Failure> unaligned = new ArrayList<>();
    private final Map<String, List<Located>> versions = new LinkedHashMap<>();

    private Result() {}

    public List<Failure> failures() { return List.copyOf(failures); }
    public List<Failure> unaligned() { return List.copyOf(unaligned); }

    public Presence locate(RelationSignatures.Signature signature, List<String> present,
                           List<String> absent, Boolean majorityPresent) {
      var all = ready();
      var matched = new ArrayList<Located>();
      var seen = new HashSet<String>();
      for (String id : present) {
        var rows = all.getOrDefault(id, List.of()).stream()
            .filter(row -> row.signature().equals(signature)).toList();
        if (!seen.add(id) || rows.isEmpty()) throw new IllegalArgumentException("存在版本无法定位");
        matched.addAll(rows);
      }
      for (String id : absent) {
        if (!seen.add(id) || !all.containsKey(id)
            || all.get(id).stream().anyMatch(row -> row.signature().equals(signature))) {
          throw new IllegalArgumentException("缺失版本与提交不符");
        }
      }
      if (seen.size() != all.size()) throw new IllegalArgumentException("版本列表不完整");
      return new Presence(signature, List.copyOf(present), List.copyOf(absent),
          majorityPresent, List.copyOf(matched));
    }

    public Map<String, List<Located>> ready() {
      if (!failures.isEmpty() || !unaligned.isEmpty()) {
        throw new IllegalStateException("请修正失败项或补齐对齐依据后重新提交");
      }
      return Collections.unmodifiableMap(versions);
    }
  }

  /** 外部比对结果回填原关系。缺失侧为 null，排名由调用方提供，1 为最高。 */
  public record Difference(String code, Located left, Located right, int rank) {}
  public record Display(Map<String, List<Difference>> groups, List<Difference> expanded) {}

  public static Result prepare(List<Version> versions) {
    return inspect(versions, null);
  }

  /** 仅供显式提供跨冻结版本公共键的探针使用。 */
  public static Result aligned(List<Version> versions, Map<Scope, Map<String, String>> keys) {
    return inspect(versions, keys == null ? Map.of() : keys);
  }

  private static Result inspect(List<Version> versions, Map<Scope, Map<String, String>> keys) {
    var result = new Result();
    var ids = new HashSet<String>();
    for (Version version : versions) {
      if (blank(version.id()) || !ids.add(version.id())) {
        throw new IllegalArgumentException("提交版本标识缺失或重复");
      }
      inspectVersion(result, version, versions.getFirst().scope(), keys);
    }
    return result;
  }

  private static void inspectVersion(Result result, Version v, Scope first,
                                     Map<Scope, Map<String, String>> keys) {
    var scope = v.scope();
    var rows = new LinkedHashMap<String, Source>();
    var props = new HashSet<String>();
    for (Proposition p : v.propositions()) props.add(p.id());
    boolean comparable = scope != null && first != null && !blank(scope.documentId())
        && !blank(scope.pRev()) && scope.documentId().equals(first.documentId())
        && (keys != null || scope.equals(first));
    var mapping = keys == null || scope == null ? null : keys.get(scope);
    if (mapping != null && mapping.isEmpty()) mapping = null;
    if (!comparable || keys != null && mapping == null) {
      result.unaligned.add(new Failure(v.id(), scope, null, null,
          comparable ? "缺少版本对齐依据" : "文书或冻结版本不可比"));
    }

    boolean valid = true;
    for (Source row : v.rows()) {
      if (row.relation() == null) {
        result.failures.add(new Failure(v.id(), scope, row, null, row.parseError()));
        valid = false;
      } else if (rows.putIfAbsent(row.relationId(), row) != null) {
        result.failures.add(new Failure(v.id(), scope, row, null, "关系标识重复"));
        valid = false;
      }
    }
    for (Source row : rows.values()) {
      for (Operand op : row.relation().operands()) {
        boolean child = op.kind() == OperandKind.RELATION;
        if (child ? !rows.containsKey(op.id()) : !props.contains(op.id())) {
          result.failures.add(new Failure(v.id(), scope, row, op, child ? "悬空子关系" : "悬空命题"));
          valid = false;
        } else if (!child && mapping != null && blank(mapping.get(op.id()))) {
          result.unaligned.add(new Failure(v.id(), scope, row, op, "缺少公共键"));
          valid = false;
        }
      }
    }
    if (!valid || !comparable || keys != null && mapping == null) return;
    var context = new Context(scope, v.propositions(), rows.values().stream().map(Source::relation).toList());
    try {
      var signed = keys == null ? RelationSignatures.sameVersion(List.of(context))
          : RelationSignatures.aligned(List.of(context), keys);
      result.versions.put(v.id(), signed.getFirst().stream().map(s ->
          new Located(v.id(), scope, rows.get(s.original().id()), s.signature())).toList());
    } catch (RelationSignatures.Incomparable error) {
      var source = error.original() == null ? null : rows.get(error.original().id());
      result.failures.add(new Failure(v.id(), scope, source, error.operand(), error.getMessage()));
    }
  }

  public static Display display(List<Difference> rows) {
    if (rows.size() <= 50) return new Display(Map.of(), List.copyOf(rows));
    var groups = new LinkedHashMap<String, List<Difference>>();
    for (Difference row : rows) {
      groups.computeIfAbsent(row.code(), ignored -> new ArrayList<>()).add(row);
    }
    groups.replaceAll((code, group) -> List.copyOf(group));
    return new Display(Collections.unmodifiableMap(groups),
        rows.stream().sorted(Comparator.comparingInt(Difference::rank)).limit(20).toList());
  }
}
