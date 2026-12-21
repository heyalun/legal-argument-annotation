package cn.edu.nju.legalargument.relationrender;

import java.util.*;

/** Iterative SCC traversal keeps deep chains safe and excludes tails from cycle diagnostics. */
final class GraphDependencies {
  private final Map<String, List<String>> next = new LinkedHashMap<>();
  private final Map<String, List<String>> back = new HashMap<>();

  void add(String from, String to) {
    next.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
    back.computeIfAbsent(to, k -> new ArrayList<>()).add(from);
  }

  private record Frame(String id, Iterator<String> children) {}

  private Frame frame(String id) {
    return new Frame(id, next.getOrDefault(id, List.of()).iterator());
  }

  // Component IDs increase in topological order.
  Map<String, Integer> components() {
    var seen = new HashSet<String>();
    var order = new ArrayDeque<String>();
    var stack = new ArrayDeque<Frame>();
    for (String start : next.keySet()) {
      if (!seen.add(start)) continue;
      stack.push(frame(start));
      while (!stack.isEmpty()) {
        var children = stack.peek().children();
        if (!children.hasNext()) order.push(stack.pop().id());
        else {
          String child = children.next();
          if (seen.add(child)) stack.push(frame(child));
        }
      }
    }
    var ids = new LinkedHashMap<String, Integer>();
    var todo = new ArrayDeque<String>();
    for (String start : order) {
      int component = ids.size();
      if (ids.putIfAbsent(start, component) != null) continue;
      todo.push(start);
      while (!todo.isEmpty()) {
        for (String parent : back.getOrDefault(todo.pop(), List.of())) {
          if (ids.putIfAbsent(parent, component) == null) todo.push(parent);
        }
      }
    }
    return ids;
  }

  boolean cyclicEdge(Map<String, Integer> ids, String from, String to) {
    return ids.containsKey(from) && ids.get(from).equals(ids.get(to));
  }

  Set<String> cycles() {
    var ids = components();
    var result = new HashSet<String>();
    next.forEach((from, targets) -> {
      for (String to : targets) if (cyclicEdge(ids, from, to)) result.add(from);
    });
    return result;
  }

  /** Longest distance on the condensation DAG. Cyclic dependencies share a row. */
  Map<String, Integer> layers() {
    var ids = components();
    var depth = new int[ids.size()];
    ids.forEach((from, a) -> {
      for (String to : next.getOrDefault(from, List.of())) {
        int b = ids.get(to);
        if (a != b) depth[b] = Math.max(depth[b], depth[a] + 1);
      }
    });
    ids.replaceAll((id, component) -> depth[component]);
    return ids;
  }
}
