import cn.edu.nju.legalargument.relationrender.*;
import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

// Offline candidate previews for the three input demo fixtures. No formal rRev/finalId,
// no platform snapshot, no authorization or export grant.
public class GenerateCandidates {
  record Doc(String id, String workId, String caseNo, String pRev, String gRev, String dRev,
             String frozenAt, String svgFile) {}
  record RelLine(String id, RelationKind kind, String expected, String operands) {}

  public static void main(String[] args) throws Exception {
    Path dir = Path.of(args[0]);
    var lines = Files.readAllLines(dir.resolve("demo-cases.tsv"), StandardCharsets.UTF_8);
    int documentCount = 0;
    int i = 0;
    while (i < lines.size()) {
      String line = lines.get(i++).strip();
      if (line.isEmpty() || line.startsWith("#")) continue;
      String[] head = line.split("\t", -1);
      if (!head[0].equals("DOC") || head.length != 9)
        throw new IllegalArgumentException("demo-cases.tsv: expected DOC row: " + line);
      Doc doc = new Doc(head[1], head[2], head[3], head[4], head[5], head[6], head[7], head[8]);
      var scope = new Scope(doc.id(), doc.pRev());
      var elements = new ArrayList<Element>();
      var relLines = new ArrayList<RelLine>();
      boolean closed = false;
      while (i < lines.size()) {
        String next = lines.get(i++).strip();
        if (next.isEmpty()) continue;
        if (next.equals("ENDDOC")) { closed = true; break; }
        String[] cols = next.split("\t", -1);
        if (cols[0].equals("E") && cols.length == 4) {
          elements.add(new Element(cols[1], scope, cols[2], Integer.parseInt(cols[3]),
              elements.size() + 1));
        } else if (cols[0].equals("R") && cols.length == 5) {
          relLines.add(new RelLine(cols[1], RelationKind.valueOf(cols[2]), cols[3], cols[4]));
        } else {
          throw new IllegalArgumentException("demo-cases.tsv: unexpected row: " + next);
        }
      }
      if (!closed) throw new IllegalArgumentException("demo-cases.tsv: missing ENDDOC for " + doc.id());

      var propositions = new ArrayList<Proposition>();
      for (var e : elements) {
        propositions.add(new Proposition(e.id(), scope, e.typeCode(), e.displayNo()));
      }
      var existing = new ArrayList<Relation>();
      var entries = new ArrayList<RelationEntry>();
      int maxDepth = 0;
      for (RelLine row : relLines) {
        String[] specs = row.operands().split(";");
        var operands = new ArrayList<Operand>();
        for (int k = 0; k < specs.length; k++) {
          String[] parts = specs[k].split(":");
          if (parts.length != 3)
            throw new IllegalArgumentException(doc.id() + " " + row.id() + ": bad operand " + specs[k]);
          operands.add(new Operand(Role.valueOf(parts[0]), OperandKind.valueOf(parts[1]),
              parts[2], k + 1));
        }
        var candidate = new Relation(row.id(), scope, row.kind(), operands, null);
        var context = new Context(scope, propositions, existing);
        var result = RelationNormalizer.normalize(context, candidate);
        if (result instanceof RelationNormalizer.Rejected rejected) {
          var failure = rejected.rejection();
          throw new IllegalArgumentException(doc.id() + " " + row.id() + " 领域校验拒绝: "
              + failure.errorCode() + " " + failure.message() + " relation=" + failure.relationId()
              + " operand=" + failure.operand());
        }
        var normalized = (RelationNormalizer.Normalized) result;
        if (!normalized.warnings().isEmpty())
          throw new IllegalArgumentException(doc.id() + " " + row.id() + " 存在需人工确认警告: "
              + normalized.warnings());
        if (!normalized.expression().equals(row.expected()))
          throw new IllegalArgumentException(doc.id() + " " + row.id() + " 表达式不一致: expected="
              + row.expected() + " actual=" + normalized.expression());
        existing.add(normalized.relation());
        entries.add(new RelationEntry(normalized.relation(), normalized.expression()));
        maxDepth = Math.max(maxDepth, normalized.depth());
      }

      // final=false keeps preview=true, exportReady=false and rRev/finalId null (layout-rules preview).
      var snapshot = new Snapshot(doc.workId(), doc.caseNo(), scope, doc.gRev(), doc.dRev(),
          null, null, false, doc.frozenAt(), elements, entries);
      var projected = RenderInputProjection.project(snapshot);
      if (!(projected instanceof Projected ok))
        throw new IllegalArgumentException(doc.id() + ": 投影失败 " + projected);
      var input = ok.input();
      if (!input.meta().preview() || input.meta().exportReady()
          || input.meta().rRev() != null || input.meta().finalId() != null)
        throw new IllegalArgumentException(doc.id() + ": 候选预览不应携带正式版本号或可导出状态");
      var layout = ArgumentGraphLayout.layout(input,
          new ArgumentGraphLayout.LayoutConfig(960, 720));
      if (layout.cycle() != null || !layout.warnings().isEmpty() || !layout.preview()
          || layout.exportReady())
        throw new IllegalArgumentException(doc.id() + ": 布局出现环/警告或导出就绪");
      var layer = ArgumentGraphSvg.render(input, layout);
      String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + layer.width()
          + " " + layer.height() + "\">" + layer.svg() + "</svg>\n";
      for (var element : elements) {
        if (!svg.contains("data-node=\"" + element.id() + "\""))
          throw new IllegalArgumentException(doc.id() + ": 图示缺少要素节点 " + element.id());
      }
      for (var entry : entries) {
        String expression = entry.savedExpression()
            .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&apos;");
        if (!svg.contains(expression))
          throw new IllegalArgumentException(doc.id() + ": 图示缺少关系表达式 " + entry.savedExpression());
      }
      Files.writeString(dir.resolve(doc.svgFile()), svg, StandardCharsets.UTF_8);
      documentCount++;
      System.out.println(doc.id() + ": PASS elements=" + elements.size() + " relations="
          + entries.size() + " maxDepth=" + maxDepth
          + " preview=true exportReady=false rRev=null finalId=null warnings=0");
    }
    if (documentCount != 3) throw new IllegalStateException("expected 3 demo documents");
    System.out.println("ALL PASS documents=" + documentCount);
  }
}
