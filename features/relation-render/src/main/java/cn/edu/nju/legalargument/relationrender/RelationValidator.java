package cn.edu.nju.legalargument.relationrender;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** F6 纯领域校验。所有 id 均为稳定标识，displayNo 用于展示和选择同一组代表。 */
public final class RelationValidator {
  private RelationValidator() {}

  public enum RelationKind { S, A, J, M, I }
  public enum Role { SOURCE, TARGET, MEMBER }
  public enum OperandKind { PROPOSITION, RELATION }
  public enum ErrorCode { INVALID_OPERAND, VALIDATION_FAILED }

  public record Scope(String documentId, String pRev) {}

  public record Proposition(String id, Scope scope, String typeCode, int displayNo) {}

  /** ordinal 从 1 开始，二元关系 SOURCE 为 1，TARGET 为 2。 */
  public record Operand(Role role, OperandKind kind, String id, int ordinal) {}

  /** 无例外理由时 exceptionReason 为 null。 */
  public record Relation(String id, Scope scope, RelationKind kind,
                         List<Operand> operands, String exceptionReason) {
    public Relation {
      operands = List.copyOf(operands);
    }
  }

  /** scope 为当前文书和冻结版本。保留各端点自身的归属，以便定位跨文书、跨版本引用。 */
  public record Context(Scope scope, List<Proposition> propositions, List<Relation> existing) {
    public Context {
      propositions = List.copyOf(propositions);
      existing = List.copyOf(existing);
    }
  }

  public sealed interface Result permits Accepted, Rejected, Pending {}

  public enum Warning {
    CROSS_TYPE_ATTACK("跨类型反对需人工从严确认"),
    UNUSUAL_SUPPORT("不典型的支持类型"),
    NESTING_TOO_DEEP("层级过深，建议拆分");

    private final String message;

    Warning(String message) {
      this.message = message;
    }

    public String message() {
      return message;
    }
  }

  /** 仅表示结构合法，不能代替人工确认。depth 是候选关系的最大关系层数，0 表示未统计。 */
  public record Accepted(List<Warning> warnings, int depth) implements Result {
    public Accepted {
      warnings = List.copyOf(warnings);
    }

    public Accepted(List<Warning> warnings) {
      this(warnings, 0);
    }

    public Accepted() {
      this(List.of());
    }
  }

  /** 仅表示尚未实现，不能当作校验成功或业务拒绝。 */
  public enum Pending implements Result { INSTANCE }

  /**
   * relationId 指向出错关系，重复或冲突时指向已有关系。无特定操作数时 operand 为 null。
   * 引用路径按引用方向首尾闭合，依赖集合分别列出直接和间接引用者。无对应定位时集合为空。
   */
  public record Rejected(ErrorCode errorCode, String message, String relationId, Operand operand,
                         List<String> path, Set<String> direct, Set<String> transitive) implements Result {
    public Rejected {
      path = List.copyOf(path);
      direct = Set.copyOf(direct);
      transitive = Set.copyOf(transitive);
    }
  }

  /** 三色 DFS。灰色节点在当前路径上，黑色节点已按内层优先顺序输出。 */
  static Result traverse(Map<String, Relation> graph, List<Relation> order) {
    return traverse(graph, order, null);
  }

  // 定稿时收集各分量回边。新增校验仍在首个环停止。
  static Result traverse(Map<String, Relation> graph, List<Relation> order, List<Rejected> cycles) {
    record Frame(Relation relation, Iterator<Operand> remaining) {
      Frame(Relation relation) {
        this(relation, relation.operands().iterator());
      }
    }
    var done = new HashSet<String>();
    var active = new LinkedHashSet<String>();
    var stack = new ArrayDeque<Frame>();
    for (Relation root : graph.values()) {
      if (done.contains(root.id())) continue;
      stack.push(new Frame(root));
      active.add(root.id());
      while (!stack.isEmpty()) {
        Frame frame = stack.peek();
        Relation current = frame.relation();
        if (!frame.remaining().hasNext()) {
          stack.pop();
          active.remove(current.id());
          done.add(current.id());
          order.add(current);
          continue;
        }
        Operand edge = frame.remaining().next();
        if (edge.kind() != OperandKind.RELATION || done.contains(edge.id())) continue;
        Relation next = graph.get(edge.id());
        if (next == null) continue; // 悬空端点由模板校验定位
        if (!active.add(next.id())) {
          var path = new ArrayList<>(active);
          path.subList(0, path.indexOf(next.id())).clear();
          path.add(next.id());
          var cycle = new Rejected(ErrorCode.VALIDATION_FAILED, "关系循环引用", current.id(), edge,
              path, Set.of(), Set.of());
          if (cycles == null) return cycle;
          cycles.add(cycle);
          continue;
        }
        stack.push(new Frame(next));
      }
    }
    return new Accepted();
  }

  /** 仅检查给定关系图的引用环，独立于操作数模板校验。 */
  public static Result checkCycles(List<Relation> relations) {
    var graph = new LinkedHashMap<String, Relation>();
    for (Relation r : relations) graph.put(r.id(), r);
    return traverse(graph, new ArrayList<>());
  }

  static boolean blank(String value) {
    return value == null || value.codePoints().allMatch(c ->
        Character.isWhitespace(c) || Character.isSpaceChar(c));
  }

  private static Rejected invalid(String id, Operand operand, String message) {
    return new Rejected(ErrorCode.INVALID_OPERAND, message, id, operand, List.of(), Set.of(), Set.of());
  }

  private static Rejected conflict(String id, String message) {
    return new Rejected(ErrorCode.VALIDATION_FAILED, message, id, null, List.of(), Set.of(), Set.of());
  }

  enum Category { SF, SM, GF, GM }

  static Category category(String code) {
    return switch (code) {
      case "SM", "SM-C" -> Category.SM;
      case "SF" -> Category.SF;
      case "GF" -> Category.GF;
      case "GM-L", "GM-I", "GM-U", "GM-M", "GM-O" -> Category.GM;
      case null, default -> null;
    };
  }

  private static boolean individual(Category type) {
    return type == Category.SF || type == Category.SM;
  }

  static boolean group(RelationKind kind) {
    return kind == RelationKind.J || kind == RelationKind.I;
  }

  private static boolean allows(RelationKind outer, Role role, RelationKind inner) {
    return switch (outer) {
      case S -> role == Role.SOURCE && (inner == RelationKind.J || inner == RelationKind.M);
      case A -> role == Role.TARGET && inner == RelationKind.S;
      case J -> inner == RelationKind.M;
      case M -> role == Role.SOURCE && inner == RelationKind.J;
      case I -> false;
    };
  }

  private record Endpoint(OperandKind kind, String id) {}

  static Rejected template(Relation r, Map<String, Category> types, Map<String, Relation> graph) {
    int count = r.operands().size();
    boolean members = group(r.kind());
    if (r.kind() == null || count < 2 || (!members && count != 2)) {
      return invalid(r.id(), null, "关系类型或操作数数量不符");
    }
    var positions = new HashSet<Integer>();
    var seen = new HashSet<Endpoint>();
    for (Operand op : r.operands()) {
      Role expected = members ? Role.MEMBER : op.ordinal() == 1 ? Role.SOURCE : Role.TARGET;
      if (op.ordinal() < 1 || op.ordinal() > count || !positions.add(op.ordinal())
          || op.role() != expected || op.kind() == null || blank(op.id())) {
        return invalid(r.id(), op, "操作数角色、位次或标识非法");
      }
      if (members && !seen.add(new Endpoint(op.kind(), op.id()))) {
        return invalid(r.id(), op, "组内成员重复");
      }
      if (op.kind() == OperandKind.PROPOSITION) {
        Category type = types.get(op.id());
        if (type == null) return invalid(r.id(), op, "端点必须是本文书当前冻结版本的命题");
        if (r.kind() == RelationKind.M && individual(type) != (op.role() == Role.SOURCE)) {
          return invalid(r.id(), op, "M 必须由个别判断指向一般判断");
        }
      } else {
        Relation inner = graph.get(op.id());
        if (inner == null) return invalid(r.id(), op, "当前文书与版本中缺少内层关系");
        if (!allows(r.kind(), op.role(), inner.kind())) {
          return invalid(r.id(), op, r.kind() == RelationKind.A && op.role() == Role.TARGET
              ? "A 的目标仅命题或被攻击的 S；A→A 待专业方确认（D05）" : "关系不符合嵌套模板");
        }
        if (r.kind() == RelationKind.M && inner.operands().stream().anyMatch(member ->
            member.kind() != OperandKind.PROPOSITION || !individual(types.get(member.id())))) {
          return invalid(r.id(), op, "M 的组合来源必须全为个别判断");
        }
      }
    }
    return null;
  }

  // 仅在一次校验内为相同子结构分配同一个编号，避免共享子图反复展开。
  record Shape(RelationKind kind, List<Endpoint> endpoints) {}

  static Shape shape(Relation r, Map<String, Integer> numbers) {
    var endpoints = new ArrayList<Endpoint>();
    for (Operand op : r.operands()) {
      String key = op.kind() == OperandKind.RELATION ? String.valueOf(numbers.get(op.id())) : op.id();
      Endpoint endpoint = new Endpoint(op.kind(), key);
      if (op.role() == Role.SOURCE) endpoints.addFirst(endpoint);
      else endpoints.add(endpoint);
    }
    if (group(r.kind())) endpoints.sort(Comparator.comparing(Endpoint::kind).thenComparing(Endpoint::id));
    return new Shape(r.kind(), endpoints);
  }

  /** candidate 尚未加入 existing。只在当前文书与版本内比较。 */
  public static Result validateCreate(Context context, Relation candidate) {
    return validate(context, candidate, true);
  }

  /** 仅用于回读已保存关系。新增或替换候选必须走 validateCreate。 */
  static Result validateStored(Context context, Relation stored) {
    return validate(context, stored, false);
  }

  private static Result validate(Context context, Relation candidate, boolean writing) {
    Scope scope = context.scope();
    if (scope == null || blank(scope.documentId()) || blank(scope.pRev())
        || !scope.equals(candidate.scope()) || blank(candidate.id())) {
      return invalid(candidate.id(), null, "候选关系标识、文书或冻结版本非法");
    }
    var display = new HashMap<String, Integer>();
    var types = new HashMap<String, Category>();
    for (Proposition p : context.propositions()) {
      if (!scope.equals(p.scope())) continue;
      types.put(p.id(), category(p.typeCode()));
      display.put(p.id(), p.displayNo());
    }
    var graph = new LinkedHashMap<String, Relation>();
    for (Relation r : context.existing()) {
      if (scope.equals(r.scope())) graph.put(r.id(), r);
    }
    if (graph.putIfAbsent(candidate.id(), candidate) != null) {
      return conflict(candidate.id(), "关系标识已存在");
    }
    var order = new ArrayList<Relation>();
    Result cycles = traverse(graph, order);
    if (cycles instanceof Rejected) return cycles;

    var required = new HashSet<String>();
    required.add(candidate.id());
    for (Relation r : order.reversed()) {
      if (!required.contains(r.id())) continue;
      Rejected failure = template(r, types, graph);
      if (failure != null) return failure;
      for (Operand op : r.operands()) {
        if (op.kind() == OperandKind.RELATION) required.add(op.id());
      }
    }

    // 只校验新关系直接引用的命题，不追溯改写内层，也不合并或裁定 I 组。
    if (writing && candidate.kind() != RelationKind.I) {
      var oldMembers = new HashSet<String>();
      for (Relation group : graph.values()) {
        if (group.kind() != RelationKind.I || template(group, types, graph) != null) continue;
        int max = group.operands().stream().mapToInt(op -> display.get(op.id())).max().orElseThrow();
        for (Operand member : group.operands()) {
          if (display.get(member.id()) < max) oldMembers.add(member.id());
        }
      }
      for (Operand op : candidate.operands()) {
        if (op.kind() == OperandKind.PROPOSITION && oldMembers.contains(op.id())) {
          return invalid(candidate.id(), op, "请引用同一组内显示序号最大的命题");
        }
      }
    }

    var numbers = new HashMap<String, Integer>();
    var structures = new HashMap<Shape, Integer>();
    var existing = new HashMap<Shape, String>();
    for (Relation r : order) {
      Shape key = shape(r, numbers);
      numbers.put(r.id(), structures.computeIfAbsent(key, ignored -> structures.size()));
      if (r != candidate) existing.putIfAbsent(key, r.id());
    }
    Shape key = shape(candidate, numbers);
    if (existing.containsKey(key)) return conflict(existing.get(key), "同类型关系重复");
    var warnings = new ArrayList<Warning>();
    if (candidate.kind() == RelationKind.S || candidate.kind() == RelationKind.A) {
      RelationKind other = candidate.kind() == RelationKind.S ? RelationKind.A : RelationKind.S;
      String opposite = existing.get(new Shape(other, key.endpoints()));
      if (opposite != null && blank(candidate.exceptionReason())) {
        return conflict(opposite, "同向 S/A 冲突，要求二选一或提供面向裁定者的例外理由");
      }
      collectWarnings(candidate, key, types, warnings);
    }
    return assessDepth(order.stream().filter(r -> required.contains(r.id())).toList(), candidate, warnings);
  }

  static void collectWarnings(Relation candidate, Shape key, Map<String, Category> types,
                              List<Warning> warnings) {
    Endpoint source = key.endpoints().getFirst();
    Endpoint target = key.endpoints().getLast();
    if (source.kind() == OperandKind.PROPOSITION && target.kind() == OperandKind.PROPOSITION) {
      Category from = types.get(source.id());
      Category to = types.get(target.id());
      if (candidate.kind() == RelationKind.A && from != to) {
        warnings.add(Warning.CROSS_TYPE_ATTACK);
      }
      if (candidate.kind() == RelationKind.S && from == Category.SM && !individual(to)) {
        warnings.add(Warning.UNUSUAL_SUPPORT);
      }
    }
  }

  /** 使用环检测产出的内层优先顺序。按最长路径计层，共享子关系只计算一次。 */
  static Accepted assessDepth(List<Relation> order, Relation candidate, List<Warning> warnings) {
    var depths = new HashMap<String, Integer>();
    for (Relation r : order) {
      int depth = 1;
      for (Operand op : r.operands()) {
        if (op.kind() == OperandKind.RELATION) {
          depth = Math.max(depth, 1 + depths.get(op.id()));
        }
      }
      if (r.id().equals(candidate.id())) {
        if (depth <= 5) return new Accepted(warnings, depth);
        var combined = new ArrayList<>(warnings);
        combined.add(Warning.NESTING_TOO_DEEP);
        return new Accepted(combined, depth);
      }
      depths.put(r.id(), depth);
    }
    throw new IllegalArgumentException("候选关系不在遍历序列中");
  }

  /** 检查未确认级联或重标时的删除请求。 */
  public static Result validateDelete(Context context, String relationId) {
    var reverse = new HashMap<String, Set<String>>();
    boolean found = false;
    for (Relation r : context.existing()) {
      if (!context.scope().equals(r.scope())) continue;
      if (r.id().equals(relationId)) found = true;
      for (Operand op : r.operands()) {
        if (op.kind() == OperandKind.RELATION) {
          reverse.computeIfAbsent(op.id(), ignored -> new HashSet<>()).add(r.id());
        }
      }
    }
    if (!found) return invalid(relationId, null, "当前文书与版本中缺少待删除关系");
    var direct = reverse.getOrDefault(relationId, Set.of());
    if (direct.isEmpty()) return new Accepted();
    var queue = new ArrayDeque<>(direct);
    var indirect = new HashSet<String>();
    while (!queue.isEmpty()) {
      for (String parent : reverse.getOrDefault(queue.remove(), Set.of())) {
        if (!parent.equals(relationId) && !direct.contains(parent) && indirect.add(parent)) {
          queue.add(parent);
        }
      }
    }
    return new Rejected(ErrorCode.VALIDATION_FAILED, "删除前请检查直接与传递依赖列表",
        relationId, null, List.of(), direct, indirect);
  }
}
