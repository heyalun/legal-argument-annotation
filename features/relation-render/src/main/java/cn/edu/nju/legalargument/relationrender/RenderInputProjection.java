package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.*;
import cn.edu.nju.legalargument.relationrender.RenderInput.*;
import static cn.edu.nju.legalargument.relationrender.RenderInputProjection.IssueKind.*;

/** Pure projection of one authoritative work snapshot. No permission or export grant. */
public final class RenderInputProjection {
  private RenderInputProjection() {}

  public record Element(String id, Scope scope, String typeCode, int displayNo, int sourceOrder) {}
  public record RelationEntry(Relation relation, String savedExpression) {}
  public record Snapshot(String workId, String caseNo, Scope scope, String gRev, String dRev,
                         String rRev, String finalId, boolean finalized, String generatedAt,
                         List<Element> elements, List<RelationEntry> relations) {
    public Snapshot {
      elements = List.copyOf(elements);
      relations = List.copyOf(relations);
    }
  }

  public enum IssueKind {
    UNSUPPORTED_VIEW, NOT_FINALIZED, MISSING_VERSION, DUPLICATE_ID, DANGLING_ENDPOINT,
    CROSS_VERSION, NON_PROPOSITION_ENDPOINT, INVALID_OPERAND, INVALID_TYPE_CODE,
    MISSING_EXPRESSION, REFERENCE_CYCLE, STRUCTURE_CYCLE, INVALID_INPUT
  }
  public record Issue(IssueKind kind, String targetId, String message) {}
  public sealed interface Result permits Projected, Rejected {}
  public record Projected(RenderInput input) implements Result {}
  public record Rejected(List<Issue> issues) implements Result {
    public Rejected { issues = List.copyOf(issues); }
  }

  private static final Set<String> NON = Set.of("IS", "AS", "SS", "JG", "JD", "Non-O");
  private static final Set<String> PROP = Set.of("SF", "GF", "SM", "SM-C", "GM-L", "GM-I",
      "GM-U", "GM-M", "GM-O");
  private static final String CYCLE = "结构存在循环，请检查关系方向";

  private static boolean fits(String value, int limit) {
    return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= limit;
  }

  private static Rejected reject(IssueKind kind, String id, String reason) {
    return new Rejected(List.of(new Issue(kind, id, reason)));
  }

  private static String symbol(RelationKind kind) {
    return switch (kind) {
      case S -> "●";
      case A -> "○";
      case J, M -> "⊕";
      case I -> "/";
    };
  }

  public static Result project(Snapshot s) { return project(s, View.FULL); }

  public static Result projectFormal(Snapshot s) {
    if (s != null && !s.finalized()) return reject(NOT_FINALIZED, null, "尚未定稿，暂无法生成正式图示");
    var result = project(s);
    if (result instanceof Projected(RenderInput input)) {
      if (input.cycle() != null) return reject(STRUCTURE_CYCLE, null, CYCLE);
      if (!input.meta().exportReady()) return reject(MISSING_VERSION, null, "缺少定稿版本或快照标识");
    }
    return result;
  }

  public static Result project(Snapshot s, View view) {
    if (view != View.FULL) return reject(UNSUPPORTED_VIEW, null, "仅支持 FULL");
    if (s == null || s.scope() == null || !fits(s.scope().documentId(), 80)
        || !fits(s.caseNo(), 100) || !fits(s.workId(), 64) || !fits(s.generatedAt(), 27)
        || !s.generatedAt().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?Z"))
      return reject(INVALID_INPUT, null, "来源或生成时间不合法");
    if (!fits(s.gRev(), 64) || !fits(s.dRev(), 64) || !fits(s.scope().pRev(), 64))
      return reject(MISSING_VERSION, null, "缺少指南、文书或命题版本");

    var nodes = new ArrayList<Node>();
    var edges = new ArrayList<Edge>();
    var kinds = new HashMap<String, NodeKind>();
    var elements = new ArrayList<>(s.elements());
    elements.sort(Comparator.comparingInt(Element::sourceOrder).thenComparingInt(Element::displayNo)
        .thenComparing(Element::id, Comparator.nullsFirst(Comparator.naturalOrder())));
    for (var e : elements) {
      if (!s.scope().equals(e.scope())) return reject(CROSS_VERSION, e.id(), "文书或命题轮不一致");
      if (!fits(e.id(), 80) || e.displayNo() < 1) return reject(INVALID_INPUT, e.id(), "标识或序号不合法");
      if (e.typeCode() == null || !(NON.contains(e.typeCode()) || PROP.contains(e.typeCode())))
        return reject(INVALID_TYPE_CODE, e.id(), "未知类型");
      var kind = NON.contains(e.typeCode()) ? NodeKind.NON_PROPOSITION : NodeKind.PROPOSITION;
      if (kinds.put(e.id(), kind) != null) return reject(DUPLICATE_ID, e.id(), "重复要素");
      nodes.add(new Node(e.id(), kind, "p" + e.displayNo(), e.typeCode(), e.displayNo(),
          null, null, null, false));
    }
    var entries = new TreeMap<String, RelationEntry>();
    for (var entry : s.relations()) {
      var r = entry.relation();
      if (r == null || !fits(r.id(), 80) || r.kind() == null) return reject(INVALID_INPUT, null, "无效关系");
      if (kinds.put(r.id(), NodeKind.RELATION) != null) return reject(DUPLICATE_ID, r.id(), "重复关系");
      if (!s.scope().equals(r.scope())) return reject(CROSS_VERSION, r.id(), "文书或命题轮不一致");
      entries.put(r.id(), entry);
    }
    int serial = 0;
    for (var entry : entries.values()) {
      var r = entry.relation();
      String expr = entry.savedExpression();
      if (!fits(expr, 2000)) return reject(MISSING_EXPRESSION, r.id(), "表达式缺失或超长");
      String mark = symbol(r.kind());
      nodes.add(new Node(r.id(), NodeKind.RELATION, fits(expr, 200) ? expr : mark,
          null, null, r.kind(), mark, expr, false));
      var ops = new ArrayList<>(r.operands());
      ops.sort(Comparator.comparingInt(Operand::ordinal));
      for (var op : ops) {
        var kind = kinds.get(op.id());
        if (kind == null) return reject(DANGLING_ENDPOINT, r.id(), "悬空操作数 " + op.id());
        if (kind == NodeKind.NON_PROPOSITION)
          return reject(NON_PROPOSITION_ENDPOINT, r.id(), "非命题端点 " + op.id());
        if (op.kind() == null || (kind == NodeKind.RELATION) != (op.kind() == OperandKind.RELATION))
          return reject(INVALID_OPERAND, r.id(), "端点类别错误 " + op.id());
        String edgeId;
        do { edgeId = "e_" + (++serial); } while (kinds.containsKey(edgeId));
        edges.add(new Edge(edgeId, op.id(), r.id(), op.role(), op.ordinal()));
      }
    }

    String rev = s.finalized() && fits(s.rRev(), 64) ? s.rRev() : null;
    String fid = s.finalized() && fits(s.finalId(), 64) ? s.finalId() : null;
    var draft = new RenderInput("1.0", null, view, nodes, edges, null, List.of());
    var problems = inspect(draft, true);
    if (!problems.isEmpty()) return new Rejected(problems);
    var cycle = new RenderTopology(draft).cycle();
    var meta = new Meta(s.workId(), s.caseNo(), s.scope().pRev(), rev, fid, s.gRev(), s.dRev(),
        rev != null && fid != null && cycle == null, !s.finalized(), s.generatedAt());
    return new Projected(new RenderInput("1.0", meta, view, nodes, edges, cycle,
        cycle == null ? List.of() : List.of(new RenderInput.Warning(STRUCTURE_CYCLE.name(), CYCLE))));
  }

  public static List<Issue> diagnose(RenderInput input) {
    return inspect(input, false);
  }

  private static List<Issue> inspect(RenderInput input, boolean snapshot) {
    var issues = new ArrayList<Issue>();
    var g = new RenderTopology(input);
    var seen = new HashSet<String>();
    for (Node n : input.nodes()) {
      if (!seen.add(n.id())) issues.add(new Issue(DUPLICATE_ID, n.id(), "重复节点"));
      if (n.kind() == NodeKind.RELATION && !fits(n.expression(), 2000))
        issues.add(new Issue(MISSING_EXPRESSION, n.id(), "表达式缺失或超长"));
    }
    var refs = new GraphDependencies();
    for (Edge e : input.edges()) {
      String id = snapshot ? e.to() : e.id();
      if (!seen.add(e.id())) issues.add(new Issue(DUPLICATE_ID, e.id(), "重复边"));
      Node from = g.nodes.get(e.from());
      if (from == null || !g.operands.containsKey(e.to()))
        issues.add(new Issue(DANGLING_ENDPOINT, id, "无效端点 " + e.from() + " → " + e.to()));
      else if (from.kind() == NodeKind.NON_PROPOSITION)
        issues.add(new Issue(NON_PROPOSITION_ENDPOINT, id, "非命题端点 " + e.from()));
      else if (from.kind() == NodeKind.RELATION) refs.add(e.to(), e.from());
    }
    if (!issues.isEmpty()) return List.copyOf(issues);

    var components = refs.components();
    for (Edge e : input.edges()) {
      if (refs.cyclicEdge(components, e.to(), e.from()))
        issues.add(new Issue(REFERENCE_CYCLE, e.to(), CYCLE + "（引用 " + e.to() + " → "
            + e.from() + "，" + e.id() + "，位次 " + e.ordinal() + "）"));
    }
    if (!issues.isEmpty()) return List.copyOf(issues);

    g.operands.forEach((id, ops) -> {
      var kind = g.nodes.get(id).relationKind();
      boolean members = kind == RelationKind.J || kind == RelationKind.I;
      if (kind == null || ops.size() < 2 || (!members && ops.size() != 2)) {
        issues.add(new Issue(INVALID_OPERAND, id, "关系类型或操作数数量错误"));
        return;
      }
      var distinct = new HashSet<String>();
      for (int i = 0; i < ops.size(); i++) {
        var edge = ops.get(i);
        var role = members ? Role.MEMBER : i == 0 ? Role.SOURCE : Role.TARGET;
        if (edge.role() != role || edge.ordinal() != i + 1 || !distinct.add(edge.from())
            || !allowed(g, kind, role, g.nodes.get(edge.from())))
          issues.add(new Issue(INVALID_OPERAND, snapshot ? id : edge.id(),
              "操作数类型、角色、位次或重复引用错误 " + edge.from()));
      }
    });
    return List.copyOf(issues);
  }

  private static boolean individual(Node n) {
    return n.kind() == NodeKind.PROPOSITION &&
        ("SM".equals(n.typeCode()) || "SM-C".equals(n.typeCode()) || "SF".equals(n.typeCode()));
  }

  private static boolean allowed(RenderTopology g, RelationKind kind, Role role, Node n) {
    boolean p = n.kind() == NodeKind.PROPOSITION;
    return switch (kind) {
      case S -> p || role == Role.SOURCE &&
          (n.relationKind() == RelationKind.J || n.relationKind() == RelationKind.M);
      case A -> p || role == Role.TARGET && n.relationKind() == RelationKind.S;
      case J -> p || n.relationKind() == RelationKind.M;
      case I -> p;
      case M -> role == Role.TARGET ? p && !individual(n)
          : individual(n) || n.relationKind() == RelationKind.J && g.operands.get(n.id()).stream()
              .allMatch(e -> individual(g.nodes.get(e.from())));
    };
  }
}
