package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.*;

/** Schema 1.0. Element order carries snapshot source order across the layout boundary. */
public record RenderInput(String schemaVersion, Meta meta, View view, List<Node> nodes,
                          List<Edge> edges, List<String> cycle, List<Warning> warnings) {
  public RenderInput {
    nodes = List.copyOf(nodes);
    edges = List.copyOf(edges);
    cycle = cycle == null ? null : List.copyOf(cycle);
    warnings = List.copyOf(warnings);
  }

  public enum View { FULL, COMPARISON, PROPOSITION_ROUND }
  public enum NodeKind { PROPOSITION, NON_PROPOSITION, RELATION }
  public record Meta(String workId, String caseNo, String pRev, String rRev, String finalId,
                     String gRev, String dRev, boolean exportReady, boolean preview, String generatedAt) {}
  public record Node(String id, NodeKind kind, String label, String typeCode, Integer displayNo,
                     RelationKind relationKind, String symbol, String expression, boolean collapsed) {}
  public record Edge(String id, String from, String to, Role role, int ordinal) {}
  public record Warning(String code, String message) {}
}
