import cn.edu.nju.legalargument.relationrender.*;
import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.*;
import java.nio.file.*;
import java.util.*;

// Offline synthetic fixtures only. No platform snapshot or export call.
public class Generate {
  public static void main(String[] args) throws Exception {
    for (String block : Files.readString(Path.of(args[0], "cases.txt")).strip().split("\\R\\s*\\R")) {
      var lines = block.lines().toList();
      String id = lines.getFirst().split(" ")[0];
      var scope = new Scope(id, "sample-p1");
      var elements = new ArrayList<Element>();
      var entries = new ArrayList<RelationEntry>();
      var expressions = new HashMap<String, String>();
      for (String line : lines.subList(1, lines.size())) {
        var row = line.split(" ");
        if (row[0].startsWith("P-")) {
          int no = elements.size() + 1;
          elements.add(new Element(row[0], scope, row[1], no, no));
          expressions.put(row[0], "p" + no);
          continue;
        }
        var kind = RelationKind.valueOf(row[1]);
        var ops = new ArrayList<Operand>();
        var expr = new StringJoiner(",", kind + "(", ")");
        for (int i = 2; i < row.length; i++) {
          var role = kind == RelationKind.J ? Role.MEMBER : i == 2 ? Role.SOURCE : Role.TARGET;
          var type = row[i].startsWith("P-") ? OperandKind.PROPOSITION : OperandKind.RELATION;
          ops.add(new Operand(role, type, row[i], i - 1));
          expr.add(Objects.requireNonNull(expressions.get(row[i])));
        }
        expressions.put(row[0], expr.toString());
        entries.add(new RelationEntry(new Relation(row[0], scope, kind, ops, null), expr.toString()));
      }
      var snapshot = new Snapshot(id, id, scope, "v1.2", "sample-d1", "sample-r1",
          "sample-" + id, true, "2026-12-22T00:00:00Z", elements, entries);
      var result = RenderInputProjection.projectFormal(snapshot);
      if (!(result instanceof Projected ok)) throw new IllegalArgumentException(result.toString());
      var layout = ArgumentGraphLayout.layout(ok.input(), new ArgumentGraphLayout.LayoutConfig(960, 720));
      var layer = ArgumentGraphSvg.render(ok.input(), layout);
      Files.writeString(Path.of(args[0], id + ".svg"),
          "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + layer.width() + " "
          + layer.height() + "\">" + layer.svg() + "</svg>\n");
    }
  }
}
