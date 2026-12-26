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
    MISSING_EXPRESSION, REFERENCE_CYCLE, STRUCTURE_CYCLE, INVALID_INPUT,
    MISSING_VERSIONS, MISSING_DIFF, INVALID_DIFF
  }
  public record Issue(IssueKind kind, String targetId, String message) {}
  public sealed interface Result permits Projected, Rejected {}
  public record Projected(RenderInput input) implements Result {}
  public record Rejected(List<Issue> issues) implements Result, ComparisonResult {
    public Rejected { issues = List.copyOf(issues); }
  }

  /** 对照投影的一份授权版本：版本标识由调用方（平台）按授权范围给出，投影不自行发现版本。 */
  public record ComparisonVersion(String versionId, Snapshot snapshot) {}
  /** 差异引用一侧的已授权提交关系（versionId + relationId）。 */
  public record DiffSide(String versionId, String relationId) {}
  /** 与 contracts/proposition/difference-rules.json relationDiff.classes 同码的成对差异引用。 */
  public record Difference(String code, List<DiffSide> sides) {
    public Difference {
      sides = sides == null ? null
          : Collections.unmodifiableList(new ArrayList<>(sides));
    }
  }
  public record Comparison(List<ComparisonVersion> versions, List<Difference> differences) {
    public Comparison {
      versions = versions == null ? null
          : Collections.unmodifiableList(new ArrayList<>(versions));
      differences = differences == null ? null
          : Collections.unmodifiableList(new ArrayList<>(differences));
    }
  }
  public record ComparisonLane(String versionId, RenderInput input) {}
  public record DiffMark(String versionId, String relationId, List<String> codes) {
    public DiffMark { codes = List.copyOf(codes); }
  }
  public sealed interface ComparisonResult permits ComparisonProjected, Rejected {}
  public record ComparisonProjected(List<ComparisonLane> lanes, List<DiffMark> marks)
      implements ComparisonResult {
    public ComparisonProjected { lanes = List.copyOf(lanes); marks = List.copyOf(marks); }
  }

  public static final List<String> RELATION_DIFF_CODES = List.of(
      "RELATION_TYPE_MISMATCH", "DIRECTION_OR_TARGET_MISMATCH", "RELATION_MISSING_OR_EXTRA");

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
    if (view == null) return reject(INVALID_INPUT, null, "缺少投影视图");
    if (view == View.PROPOSITION_ROUND) return projectPropositionRound(s);
    if (view == View.COMPARISON)
      return reject(UNSUPPORTED_VIEW, null, "对照视图需多份授权版本与差异数据，请使用 projectComparison");
    return projectGraph(s, View.FULL);
  }

  /** 命题轮视图：只投影冻结命题（不含非命题要素与关系），类型分布由调用方按 typeCode 统计。 */
  private static Result projectPropositionRound(Snapshot s) {
    var invalid = validateBase(s);
    if (invalid != null) return invalid;
    var nodes = new ArrayList<Node>();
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
      if (kind == NodeKind.PROPOSITION)
        nodes.add(new Node(e.id(), kind, "p" + e.displayNo(), e.typeCode(), e.displayNo(),
            null, null, null, false));
    }
    var meta = new Meta(s.workId(), s.caseNo(), s.scope().pRev(), null, null, s.gRev(), s.dRev(),
        false, !s.finalized(), s.generatedAt());
    return new Projected(new RenderInput("1.0", meta, View.PROPOSITION_ROUND, nodes, List.of(),
        null, List.of()));
  }

  private static Result projectGraph(Snapshot s, View view) {
    var invalid = validateBase(s);
    if (invalid != null) return invalid;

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

    boolean formal = view == View.FULL;
    String rev = formal && s.finalized() && fits(s.rRev(), 64) ? s.rRev() : null;
    String fid = formal && s.finalized() && fits(s.finalId(), 64) ? s.finalId() : null;
    var draft = new RenderInput("1.0", null, view, nodes, edges, null, List.of());
    var problems = inspect(draft, true);
    if (!problems.isEmpty()) return new Rejected(problems);
    var cycle = new RenderTopology(draft).cycle();
    var meta = new Meta(s.workId(), s.caseNo(), s.scope().pRev(), rev, fid, s.gRev(), s.dRev(),
        formal && rev != null && fid != null && cycle == null, !s.finalized(), s.generatedAt());
    return new Projected(new RenderInput("1.0", meta, view, nodes, edges, cycle,
        cycle == null ? List.of() : List.of(new RenderInput.Warning(STRUCTURE_CYCLE.name(), CYCLE))));
  }

  private static Rejected validateBase(Snapshot s) {
    if (s == null || s.scope() == null || !fits(s.scope().documentId(), 80)
        || !fits(s.caseNo(), 100) || !fits(s.workId(), 64) || !fits(s.generatedAt(), 27)
        || !s.generatedAt().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}([.][0-9]{1,6})?Z"))
      return reject(INVALID_INPUT, null, "来源或生成时间不合法");
    if (!fits(s.gRev(), 64) || !fits(s.dRev(), 64) || !fits(s.scope().pRev(), 64))
      return reject(MISSING_VERSION, null, "缺少指南、文书或命题版本");
    return null;
  }

  /**
   * 对照视图投影：只接受调用方已授权的 2~5 份同基准版本快照与丙域差异码引用；
   * 不自行发现版本、不重算差异、不把单份快照伪装为对照。差异为 null 时安全拒绝。
   */
  public static ComparisonResult projectComparison(Comparison comparison) {
    if (comparison == null || comparison.versions() == null)
      return reject(INVALID_INPUT, null, "缺少对照版本输入");
    if (comparison.differences() == null)
      return reject(MISSING_DIFF, null, "缺少授权差异数据，无法生成差异叠加");
    var versions = comparison.versions();
    if (versions.size() < 2 || versions.size() > 5)
      return reject(MISSING_VERSIONS, null, "对照视图仅支持 2~5 份已授权提交版本");
    var seen = new HashSet<String>();
    for (var v : versions) {
      if (v == null || v.snapshot() == null || !fits(v.versionId(), 80))
        return reject(INVALID_INPUT, v == null ? null : v.versionId(), "对照版本标识或快照不合法");
      if (!seen.add(v.versionId()))
        return reject(DUPLICATE_ID, v.versionId(), "重复对照版本");
    }
    var sorted = new ArrayList<>(versions);
    sorted.sort(Comparator.comparing(ComparisonVersion::versionId));
    var lanes = new ArrayList<ComparisonLane>();
    RenderInput first = null;
    for (var v : sorted) {
      var result = projectGraph(v.snapshot(), View.COMPARISON);
      if (result instanceof Rejected rejected) return rejected;
      var input = ((Projected) result).input();
      if (first == null) first = input;
      else if (!sameComparisonBase(first, input))
        return reject(CROSS_VERSION, v.versionId(), "对照各版本的工作项、文书、冻结命题集或定稿状态不一致");
      lanes.add(new ComparisonLane(v.versionId(), input));
    }
    var relationsByVersion = new HashMap<String, Set<String>>();
    for (var lane : lanes) {
      var ids = new HashSet<String>();
      for (var node : lane.input().nodes())
        if (node.kind() == NodeKind.RELATION) ids.add(node.id());
      relationsByVersion.put(lane.versionId(), ids);
    }
    var marks = new LinkedHashMap<String, Map<String, Set<String>>>();
    for (var diff : comparison.differences()) {
      if (diff == null || diff.code() == null || !RELATION_DIFF_CODES.contains(diff.code()))
        return reject(INVALID_DIFF, null, "差异码不合法");
      var sides = diff.sides();
      if (sides == null || sides.isEmpty() || sides.stream().anyMatch(Objects::isNull))
        return reject(INVALID_DIFF, null, "差异缺少有效关系引用");
      var sideVersions = new HashSet<String>();
      for (var side : sides) {
        if (!fits(side.versionId(), 80) || !fits(side.relationId(), 80))
          return reject(INVALID_DIFF, null, "差异引用标识不合法");
        if (!relationsByVersion.containsKey(side.versionId()))
          return reject(INVALID_DIFF, side.relationId(), "差异引用未知版本 " + side.versionId());
        if (!relationsByVersion.get(side.versionId()).contains(side.relationId()))
          return reject(INVALID_DIFF, side.relationId(),
              "差异引用未知关系 " + side.versionId() + "/" + side.relationId());
        if (!sideVersions.add(side.versionId()))
          return reject(INVALID_DIFF, side.relationId(), "差异同一侧重复引用版本 " + side.versionId());
        marks.computeIfAbsent(side.versionId(), k -> new LinkedHashMap<>())
            .computeIfAbsent(side.relationId(), k -> new LinkedHashSet<>()).add(diff.code());
      }
      boolean missingOrExtra = "RELATION_MISSING_OR_EXTRA".equals(diff.code());
      if (missingOrExtra && sides.size() != 1)
        return reject(INVALID_DIFF, null, "缺失或多余差异须且仅须指向存在的一侧关系");
      if (!missingOrExtra && sides.size() != 2)
        return reject(INVALID_DIFF, null, "关系类型或指向差异须指向两个不同版本的关系");
    }
    var outMarks = new ArrayList<DiffMark>();
    for (var lane : lanes) {
      var byRelation = marks.getOrDefault(lane.versionId(), Map.of());
      var relationIds = new ArrayList<>(byRelation.keySet());
      Collections.sort(relationIds);
      for (var relationId : relationIds) {
        var codes = new ArrayList<>(byRelation.get(relationId));
        codes.sort(Comparator.comparingInt(RELATION_DIFF_CODES::indexOf));
        outMarks.add(new DiffMark(lane.versionId(), relationId, codes));
      }
    }
    return new ComparisonProjected(lanes, outMarks);
  }

  private static boolean sameComparisonBase(RenderInput a, RenderInput b) {
    var ma = a.meta();
    var mb = b.meta();
    if (!Objects.equals(ma.workId(), mb.workId()) || !Objects.equals(ma.caseNo(), mb.caseNo())
        || !Objects.equals(ma.pRev(), mb.pRev()) || !Objects.equals(ma.gRev(), mb.gRev())
        || !Objects.equals(ma.dRev(), mb.dRev()) || ma.preview() != mb.preview()) return false;
    var ea = a.nodes().stream().filter(n -> n.kind() != NodeKind.RELATION).toList();
    var eb = b.nodes().stream().filter(n -> n.kind() != NodeKind.RELATION).toList();
    return ea.equals(eb);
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
