package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.*;
import cn.edu.nju.legalargument.relationrender.RenderInput.*;

/** Reconstruct operand order once, independently of the order of stored relations. */
final class RenderTopology {
  final Map<String, Node> nodes = new LinkedHashMap<>();
  final Map<String, List<Edge>> operands = new LinkedHashMap<>();

  RenderTopology(RenderInput input) {
    for (Node n : input.nodes()) {
      nodes.put(n.id(), n);
      if (n.kind() == NodeKind.RELATION) operands.put(n.id(), new ArrayList<>());
    }
    for (Edge e : input.edges()) {
      if (operands.containsKey(e.to())) operands.get(e.to()).add(e);
    }
    operands.values().forEach(list -> list.sort(Comparator.comparingInt(Edge::ordinal)));
  }

  String target(String id) {
    return operands.get(id).get(1).from();
  }

  String source(String id) {
    String first = operands.get(id).getFirst().from();
    // S(M(...), p) starts at the general proposition reached by M.
    return nodes.get(id).relationKind() == RelationKind.S
        && nodes.get(first).relationKind() == RelationKind.M ? target(first) : first;
  }

  List<String> cycle() {
    var graph = new GraphDependencies();
    operands.forEach((id, edges) -> {
      if (edges.getFirst().role() != Role.MEMBER) {
        graph.add(source(id), id);
        graph.add(id, target(id));
      }
    });
    var cyclic = graph.cycles();
    return cyclic.isEmpty() ? null : nodes.keySet().stream().filter(cyclic::contains).toList();
  }
}
