package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** F7 对已通过 F6 文法校验的结构化提交生成签名。输入、输出均按提交及原关系顺序对应。 */
public final class RelationSignatures {
  private RelationSignatures() {}

  public record Signature(String type, List<String> operands) {
    public Signature {
      operands = List.copyOf(operands);
    }

    // 类型标记与 UTF-16 长度前缀使嵌套边界独立于键中的任意字符。
    private String asOperand() {
      var out = new StringBuilder("R").append(type);
      for (String key : operands) out.append(key.length()).append(':').append(key);
      return out.toString();
    }
  }

  public record Signed(Relation original, Signature signature) {}

  /** 整批停止。index 从 0 开始，空提交没有原关系，版本级问题没有特定操作数。 */
  public static final class Incomparable extends IllegalArgumentException {
    private final int index;
    private final Scope scope;
    private final Relation original;
    private final Operand operand;

    private Incomparable(String message, int index, Scope scope, Relation original, Operand operand) {
      super(message);
      this.index = index;
      this.scope = scope;
      this.original = original;
      this.operand = operand;
    }

    public int index() { return index; }
    public Scope scope() { return scope; }
    public Relation original() { return original; }
    public Operand operand() { return operand; }
  }

  /** 正式比对仅允许同文书同冻结版本。 */
  public static List<List<Signed>> sameVersion(List<Context> drafts) {
    return build(drafts, null);
  }

  /** 技术探针。调用者提供已核验的各版本稳定命题 ID 到公共键的映射。 */
  public static List<List<Signed>> aligned(List<Context> drafts, Map<Scope, Map<String, String>> keys) {
    return build(drafts, Objects.requireNonNullElse(keys, Map.of()));
  }

  private static List<List<Signed>> build(List<Context> drafts, Map<Scope, Map<String, String>> keys) {
    var result = new ArrayList<List<Signed>>();
    for (Context draft : drafts) {
      Scope scope = draft.scope();
      Scope first = drafts.getFirst().scope();
      int index = result.size();
      Relation sample = draft.existing().isEmpty() ? null : draft.existing().getFirst();
      if (scope == null || blank(scope.documentId()) || blank(scope.pRev())
          || !scope.documentId().equals(first.documentId()) || keys == null && !scope.equals(first)) {
        throw new Incomparable("文书或冻结版本不可比", index, scope, sample, null);
      }
      Map<String, String> mapping = keys == null ? null : keys.get(scope);
      if (keys != null && (mapping == null || mapping.isEmpty())) {
        throw new Incomparable("缺少版本对齐依据", index, scope, sample, null);
      }
      result.add(new Submission(index, scope, mapping, Comparator.naturalOrder()).sign(draft));
    }
    return List.copyOf(result);
  }

  static List<Signed> project(Context draft, Map<String, String> keys, Map<String, Integer> nos) {
    Comparator<String> order = Comparator.comparing((String key) -> key.startsWith("R"))
        .thenComparingInt(key -> key.startsWith("P") ? nos.get(key.substring(1)) : 0)
        .thenComparing(Comparator.naturalOrder());
    return new Submission(0, draft.scope(), keys, order).sign(draft);
  }

  private record Submission(int index, Scope scope, Map<String, String> mapping,
                            Comparator<String> memberOrder) {
    List<Signed> sign(Context draft) {
      var props = new HashSet<String>();
      for (Proposition p : draft.propositions()) {
        if (!scope.equals(p.scope()) || blank(p.id()) || !props.add(p.id())) {
          throw new Incomparable("冻结命题归属或标识异常 " + p.id(), index, scope, null, null);
        }
      }
      var graph = new LinkedHashMap<String, Relation>();
      for (Relation r : draft.existing()) {
        if (!scope.equals(r.scope()) || blank(r.id()) || graph.put(r.id(), r) != null) {
          throw new Incomparable("关系归属或标识异常", index, scope, r, null);
        }
      }
      var order = new ArrayList<Relation>();
      if (traverse(graph, order) instanceof Rejected failure) {
        throw new Incomparable(failure.message(), index, scope, graph.get(failure.relationId()),
            failure.operand());
      }
      var signed = new HashMap<String, Signed>();
      for (Relation r : order) {
        var operands = new ArrayList<>(r.operands());
        operands.sort(Comparator.comparingInt(Operand::ordinal));
        var values = new ArrayList<String>();
        for (Operand op : operands) {
          if (op.kind() == OperandKind.RELATION) {
            Signed child = signed.get(op.id());
            if (child == null) throw new Incomparable("悬空子关系", index, scope, r, op);
            values.add(child.signature().asOperand());
          } else {
            values.add(propositionKey(props, r, op));
          }
        }
        if (group(r.kind())) values.sort(memberOrder);
        signed.put(r.id(), new Signed(r, new Signature(r.kind().name(), values)));
      }
      return graph.keySet().stream().map(signed::get).toList();
    }

    private String propositionKey(Set<String> props, Relation r, Operand op) {
      if (!props.contains(op.id())) throw new Incomparable("悬空命题", index, scope, r, op);
      String key = mapping == null ? op.id() : mapping.get(op.id());
      if (blank(key)) throw new Incomparable("缺少公共键", index, scope, r, op);
      return "P" + key;
    }
  }
}
