package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 同文书、同冻结版本的结构检查。通过不代表已满足提交、复核、确认等平台门禁。 */
public final class RelationFinalizeCheck {
  public enum Check { FN_03, FN_04, FN_05, FN_06, FN_07, FN_08 }

  /** 起始值和显示编号均由调用方提供，不从稳定 ID 或输入位置推导。 */
  public record Numbering(int start, Map<String, Integer> byRelationId) {
    public Numbering {
      byRelationId = Map.copyOf(byRelationId);
    }
  }

  /** 仅结构生成场景用 null。已存表达式须原样传入，包括空串。 */
  public record Entry(Relation relation, String savedExpression) {}
  public record Alert(Warning warning, String relationId) {}
  public record Issue(Check check, ErrorCode errorCode, String relationId, Integer relationNo,
                      Operand operand, String savedExpression, List<String> path, String message) {
    public Issue {
      path = List.copyOf(path);
    }
  }

  public record Result(boolean passed, List<Issue> issues, List<Alert> warnings,
                       boolean manualConfirmationRequired) {
    public Result {
      issues = List.copyOf(issues);
      warnings = List.copyOf(warnings);
      passed = issues.isEmpty();
    }
  }

  private final Numbering numbering;
  private final List<Issue> issues = new ArrayList<>();
  private final List<Alert> warnings = new ArrayList<>();
  private final Map<String, Category> types = new HashMap<>();
  private final Map<String, Integer> display = new HashMap<>();
  private final Map<String, Relation> graph = new LinkedHashMap<>();
  private final Set<String> ambiguous = new HashSet<>();

  private RelationFinalizeCheck(Numbering numbering) {
    this.numbering = numbering;
  }

  public static Result check(Scope scope, List<Proposition> snapshot, List<Entry> entries,
                             Numbering numbering) {
    var run = new RelationFinalizeCheck(numbering);
    run.index(scope, snapshot, entries);
    run.inspect(entries);
    return new Result(run.issues.isEmpty(), run.issues, run.warnings, entries.isEmpty());
  }

  private void report(Check check, String id, Operand op, String message) {
    Integer no = id == null ? null : numbering.byRelationId().get(id);
    issues.add(new Issue(check, ErrorCode.VALIDATION_FAILED, id, no, op, null, List.of(), message));
  }

  private void index(Scope scope, List<Proposition> snapshot, List<Entry> entries) {
    if (scope == null || blank(scope.documentId()) || blank(scope.pRev())) {
      report(Check.FN_05, null, null, "缺少文书或冻结版本");
    }
    for (Proposition p : snapshot) {
      if (scope == null || !scope.equals(p.scope())) continue;
      if (display.putIfAbsent(p.id(), p.displayNo()) != null) {
        if (ambiguous.add(p.id())) report(Check.FN_05, null, null, "冻结快照标识重复 " + p.id());
      } else {
        types.put(p.id(), category(p.typeCode()));
      }
    }

    var ids = new HashSet<String>();
    var counts = new HashMap<Integer, Integer>();
    long end = (long) numbering.start() + entries.size();
    for (Entry entry : entries) {
      Relation r = entry.relation();
      String id = r.id();
      if (blank(id) || !ids.add(id)) report(Check.FN_03, id, null, "关系标识缺失或重复");
      Integer no = id == null ? null : numbering.byRelationId().get(id);
      if (no == null || no < numbering.start() || no >= end) {
        report(Check.FN_03, id, null, "关系编号缺失或越界");
      }
      if (no != null) counts.merge(no, 1, Integer::sum);
      if (scope == null || !scope.equals(r.scope())) {
        report(Check.FN_05, id, null, "关系不属于当前文书和冻结版本");
      } else if (!blank(id)) {
        graph.putIfAbsent(id, r);
      }
    }
    for (Entry entry : entries) {
      String id = entry.relation().id();
      if (id != null && counts.getOrDefault(numbering.byRelationId().get(id), 0) > 1) {
        report(Check.FN_03, id, null, "关系编号重复");
      }
    }
    for (long n = numbering.start(); n < end; n++) {
      if (n > Integer.MAX_VALUE || !counts.containsKey((int) n)) {
        issues.add(new Issue(Check.FN_03, ErrorCode.VALIDATION_FAILED, null,
            n > Integer.MAX_VALUE ? null : (int) n, null, null, List.of(), "缺少编号 " + n));
      }
    }
  }

  private void inspect(List<Entry> entries) {
    var order = new ArrayList<Relation>();
    var cycles = new ArrayList<Rejected>();
    traverse(graph, order, cycles);
    var invalid = new HashSet<String>();
    for (Rejected cycle : cycles) {
      invalid.addAll(cycle.path());
      issues.add(new Issue(Check.FN_07, ErrorCode.VALIDATION_FAILED, cycle.relationId(),
          numbering.byRelationId().get(cycle.relationId()), cycle.operand(), null,
          cycle.path(), cycle.message()));
    }

    var ordered = new HashMap<String, List<Operand>>();
    var oldMembers = new HashSet<String>();
    checkMembers(invalid, ordered, oldMembers);
    var valid = checkStructures(order, invalid, oldMembers);
    checkExpressions(entries, valid, ordered);
  }

  private void checkMembers(Set<String> invalid, Map<String, List<Operand>> ordered,
                            Set<String> oldMembers) {
    for (Relation r : graph.values()) {
      String id = r.id();
      var missing = new HashSet<Operand>();
      for (Operand op : r.operands()) {
        if (op.kind() == OperandKind.PROPOSITION && (types.get(op.id()) == null
            || ambiguous.contains(op.id()) || display.get(op.id()) <= 0)) {
          report(Check.FN_05, id, op, "无法唯一定位有效冻结命题");
          missing.add(op);
        } else if (op.kind() == OperandKind.RELATION && !graph.containsKey(op.id())) {
          report(Check.FN_04, id, op, "缺少同版子关系");
          missing.add(op);
        }
      }
      Rejected error = template(r, types, graph);
      if (error != null && !missing.contains(error.operand())) {
        report(r.kind() == RelationKind.M ? Check.FN_08 : Check.FN_04, id,
            error.operand(), error.message());
      }
      if (error != null || !missing.isEmpty()) {
        invalid.add(id);
        continue;
      }
      var ops = r.operands().stream().sorted(Comparator.comparingInt(Operand::ordinal)).toList();
      ordered.put(id, ops);
      if (group(r.kind())) {
        var comparator = RelationNormalizer.storedOrder(display);
        for (int i = 1; i < ops.size(); i++) {
          if (comparator.compare(ops.get(i - 1), ops.get(i)) > 0) {
            report(Check.FN_08, id, ops.get(i), "成员未按平台规范顺序保存");
          }
        }
      }
      if (r.kind() == RelationKind.I) {
        int max = ops.stream().mapToInt(op -> display.get(op.id())).max().orElseThrow();
        for (Operand op : ops) if (display.get(op.id()) < max) oldMembers.add(op.id());
      }
    }
  }

  private Set<String> checkStructures(List<Relation> order, Set<String> invalid, Set<String> oldMembers) {
    // 内层优先。无效子图不参与结构比较，其他分量仍可独立检查。
    var numbers = new HashMap<String, Integer>();
    var shapes = new LinkedHashMap<Shape, Relation>();
    var depths = new HashMap<String, Integer>();
    for (Relation r : order) {
      if (invalid.contains(r.id())) continue;
      int depth = 1;
      for (Operand op : r.operands()) {
        if (op.kind() == OperandKind.RELATION) {
          if (!depths.containsKey(op.id())) {
            report(Check.FN_04, r.id(), op, "引用的子关系无效");
            invalid.add(r.id());
          } else {
            depth = Math.max(depth, 1 + depths.get(op.id()));
          }
        } else if (r.kind() != RelationKind.I && oldMembers.contains(op.id())) {
          report(Check.FN_04, r.id(), op, "须引用同一组内显示序号最大的命题");
        }
      }
      if (invalid.contains(r.id())) continue;
      depths.put(r.id(), depth);
      if (depth > 5) warnings.add(new Alert(Warning.NESTING_TOO_DEEP, r.id()));
      Shape key = shape(r, numbers);
      Relation prior = shapes.putIfAbsent(key, r);
      if (prior != null) report(Check.FN_04, r.id(), null, "与关系重复 " + prior.id());
      numbers.put(r.id(), prior == null ? shapes.size() : numbers.get(prior.id()));
      if (r.kind() == RelationKind.S || r.kind() == RelationKind.A) {
        var other = r.kind() == RelationKind.S ? RelationKind.A : RelationKind.S;
        var opposite = shapes.get(new Shape(other, key.endpoints()));
        if (opposite != null && blank(opposite.exceptionReason()) && blank(r.exceptionReason())) {
          report(Check.FN_04, r.id(), null, "同向 S/A 冲突且缺少例外理由 " + opposite.id());
        }
        var alerts = new ArrayList<Warning>();
        collectWarnings(r, key, types, alerts);
        for (Warning warning : alerts) warnings.add(new Alert(warning, r.id()));
      }
    }

    return depths.keySet();
  }

  private void checkExpressions(List<Entry> entries, Set<String> valid, Map<String, List<Operand>> ordered) {
    for (Entry entry : entries) {
      String raw = entry.savedExpression();
      if (raw == null) continue;
      Relation r = entry.relation();
      String reason = graph.get(r.id()) == r && valid.contains(r.id())
          ? mismatch(raw, r, ordered) : "结构无效，无法核对原串";
      if (reason != null) {
        issues.add(new Issue(Check.FN_06, ErrorCode.VALIDATION_FAILED, r.id(),
            r.id() == null ? null : numbering.byRelationId().get(r.id()), null, raw, List.of(),
            reason));
      }
    }
  }

  /** 结构引导的逐词匹配。栈只保留当前路径，不展开或缓存整棵表达式。 */
  private String mismatch(String raw, Relation root, Map<String, List<Operand>> ordered) {
    record Frame(Relation relation, int index) {}
    var stack = new ArrayDeque<Frame>();
    stack.push(new Frame(root, 0));
    int pos = 0;
    while (!stack.isEmpty()) {
      Frame frame = stack.pop();
      Relation r = frame.relation();
      List<Operand> ops = ordered.get(r.id());
      int i = frame.index();
      String token = i == 0 ? r.kind() + "(" : i == ops.size() ? ")" : ", ";
      if (!raw.startsWith(token, pos)) return "偏移 " + pos + " 应为 " + token;
      pos += token.length();
      if (i == ops.size()) continue;
      stack.push(new Frame(r, i + 1));
      Operand op = ops.get(i);
      if (op.kind() == OperandKind.RELATION) {
        stack.push(new Frame(graph.get(op.id()), 0));
      } else {
        String leaf = "p" + display.get(op.id());
        if (!raw.startsWith(leaf, pos)) return "偏移 " + pos + " 应为 " + leaf;
        pos += leaf.length();
      }
    }
    return pos == raw.length() ? null : "偏移 " + pos + " 后有多余内容";
  }
}
