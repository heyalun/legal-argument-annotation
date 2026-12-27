package cn.edu.nju.legalargument.relationrender;

import java.awt.Font;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.PathIterator;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** A4 SUMMARY_REPORT. The caller supplies the snapshot, annotation rows and export event time. */
public final class SummaryReportPdf {
  private static final int LEFT = 48;
  private static final int RIGHT = 547;
  private static final int BOTTOM = 64;
  private static final int MAX_GLYPHS = 255 * 32;

  private SummaryReportPdf() {}

  public record ElementRow(String label, String typeCode, int start16, int end16, String quote) {
    public ElementRow {
      label = Objects.requireNonNullElse(label, "");
      typeCode = Objects.requireNonNullElse(typeCode, "");
      quote = Objects.requireNonNullElse(quote, "");
    }
  }

  public record RelationRow(String relationId, String kind, String expression) {
    public RelationRow {
      relationId = Objects.requireNonNullElse(relationId, "");
      kind = Objects.requireNonNullElse(kind, "");
      expression = Objects.requireNonNullElse(expression, "");
    }
  }

  public static byte[] render(
      String caseNo, String gRev, String pRev, String rRev, String finalId,
      String exportedAt, String range, int elements, int relations) {
    return render(
        caseNo, gRev, pRev, rRev, finalId, exportedAt, range, elements, relations,
        List.of(), List.of());
  }

  public static byte[] render(
      String caseNo, String gRev, String pRev, String rRev, String finalId,
      String exportedAt, String range, int elements, int relations,
      List<ElementRow> elementRows, List<RelationRow> relationRows) {
    Instant.parse(exportedAt);
    String safeCaseNo = Objects.requireNonNullElse(caseNo, "");
    String meta = "caseNo=" + safeCaseNo + "; gRev=" + gRev + "; pRev=" + pRev
        + "; rRev=" + rRev + "; exportedAt=" + exportedAt + "; finalId=" + finalId;
    List<ElementRow> safeElements = elementRows == null ? List.of() : List.copyOf(elementRows);
    List<RelationRow> safeRelations = relationRows == null ? List.of() : List.copyOf(relationRows);

    Report report = new Report();
    report.firstPage(
        safeCaseNo, gRev, pRev, rRev, finalId, exportedAt, range, elements, relations);
    report.rows("Elements: " + elements, safeElements, true);
    report.rows("Relations: " + relations, safeRelations, false);
    report.footers();

    var pdf = new Pdf();
    List<Integer> contents = new ArrayList<>();
    for (StringBuilder page : report.pages) {
      contents.add(pdf.stream(page.toString()));
    }
    String fonts = "/F << /Type /Font /Subtype /Type1 /BaseFont /Courier >>";
    if (!report.glyphs.isEmpty()) {
      fonts += report.chineseFonts(pdf);
    }
    return pdf.finish(contents, fonts, meta);
  }

  private static final class Report {
    private final List<StringBuilder> pages = new ArrayList<>();
    private final Map<Integer, Integer> glyphs = new LinkedHashMap<>();
    private StringBuilder page;
    private int y;

    private void firstPage(
        String caseNo, String gRev, String pRev, String rRev, String finalId,
        String exportedAt, String range, int elements, int relations) {
      newPage(true);
      ascii(page, 48, 701, 11, "caseNo");
      int nextY = writeWrapped(caseNo, 48, 674, 16) - 12;
      String[] fields = {"gRev: " + gRev, "pRev: " + pRev, "rRev: " + rRev,
          "exportedAt: " + exportedAt, "finalId: " + finalId, "range: " + range};
      for (String field : fields) {
        nextY = writeWrapped(field, 48, nextY, 12) - 14;
      }
      if (nextY < 155) {
        throw new IllegalArgumentException("Summary fields exceed one A4 page");
      }
      int boxTop = nextY + 8;
      int boxBottom = boxTop - 78;
      if (boxBottom < 64) {
        throw new IllegalArgumentException("Summary fields exceed one A4 page");
      }
      page.append("0.91 0.96 0.96 rg 48 ").append(boxBottom).append(" 499 78 re f\n")
          .append("0.06 0.18 0.27 rg\n");
      ascii(page, 66, boxTop - 26, 12, "elements");
      ascii(page, 316, boxTop - 26, 12, "relations");
      ascii(page, 66, boxTop - 62, 26, Integer.toString(elements));
      ascii(page, 316, boxTop - 62, 26, Integer.toString(relations));
      y = boxBottom - 22;
    }

    private void newPage(boolean first) {
      page = new StringBuilder();
      pages.add(page);
      if (first) {
        page.append("0.06 0.18 0.27 rg 0 732 595 110 re f\n")
            .append("0.08 0.65 0.60 rg 48 754 5 56 re f\n")
            .append("1 1 1 rg\n");
        ascii(page, 69, 793, 11, "LEGAL ARGUMENT   /   SUMMARY_REPORT");
        ascii(page, 69, 762, 23, "Summary report");
        page.append("0.06 0.18 0.27 rg\n");
      } else {
        page.append("0.06 0.18 0.27 rg 0 790 595 52 re f\n")
            .append("0.08 0.65 0.60 rg 48 808 5 20 re f\n")
            .append("1 1 1 rg\n");
        ascii(page, 69, 811, 11, "LEGAL ARGUMENT   /   SUMMARY_REPORT");
        page.append("0.06 0.18 0.27 rg\n");
        y = 754;
      }
    }

    private void footers() {
      int total = pages.size();
      for (int i = 0; i < total; i++) {
        ascii(pages.get(i), 48, 36, 10, "UTC   /   " + (i + 1) + " of " + total);
      }
    }

    private void sectionHeading(String title) {
      int lines = wrap(title, 14, maxUnits(LEFT)).size();
      int height = lines * 21 + 14;
      if (y - height < BOTTOM) {
        newPage(false);
      }
      y = writeWrapped(title, LEFT, y, 14);
      y -= 6;
    }

    private void rows(String title, List<?> rawRows, boolean elementRows) {
      sectionHeading(title);
      if (rawRows.isEmpty()) {
        if (y - 18 < BOTTOM) {
          newPage(false);
          sectionHeading(title);
        }
        ascii(page, LEFT, y, 11, "(none)");
        y -= 18;
        return;
      }
      for (Object raw : rawRows) {
        if (elementRows) {
          ElementRow row = (ElementRow) raw;
          String head = row.label() + "  " + row.typeCode()
              + "  [" + row.start16() + ", " + row.end16() + ")";
          List<String> headLines = wrap(head, 11, maxUnits(LEFT));
          String quote = row.quote().replaceAll("[\\r\\n\\t]+", " ").trim();
          List<String> quoteLines = quote.isEmpty() ? List.of() : wrap(quote, 11, maxUnits(LEFT + 16));
          int height = headLines.size() * 18 + quoteLines.size() * 18 + 8;
          if (y - height < BOTTOM) {
            newPage(false);
            sectionHeading(title + " - continued");
          }
          y = drawLines(headLines, LEFT, y, 11);
          if (!quoteLines.isEmpty()) {
            y = drawLines(quoteLines, LEFT + 16, y, 11);
          }
          y -= 8;
        } else {
          RelationRow row = (RelationRow) raw;
          String line = row.relationId() + "  " + row.kind() + "  " + row.expression();
          List<String> lines = wrap(line.replaceAll("[\\r\\n\\t]+", " "), 11, maxUnits(LEFT));
          int height = lines.size() * 18 + 8;
          if (y - height < BOTTOM) {
            newPage(false);
            sectionHeading(title + " - continued");
          }
          y = drawLines(lines, LEFT, y, 11);
          y -= 8;
        }
      }
    }

    private int writeWrapped(String value, int x, int yStart, int size) {
      List<String> lines = wrap(value, size, maxUnits(x));
      int cursor = yStart;
      for (String line : lines) {
        drawMixed(line, x, cursor, size);
        cursor -= size + 7;
      }
      return cursor;
    }

    private int drawLines(List<String> lines, int x, int yStart, int size) {
      int cursor = yStart;
      for (String line : lines) {
        drawMixed(line, x, cursor, size);
        cursor -= size + 7;
      }
      return cursor;
    }

    private void drawMixed(String text, int x, int yPos, int size) {
      int width = 0;
      for (int i = 0; i < text.length(); ) {
        int cp = text.codePointAt(i);
        int charCount = Character.charCount(cp);
        if (cp < 127) {
          int start = i;
          int startWidth = width;
          while (i < text.length()) {
            int next = text.codePointAt(i);
            if (next >= 127) break;
            width += size * 6;
            i += Character.charCount(next);
          }
          page.append("BT /F ").append(size).append(" Tf ")
              .append(x + startWidth / 10.0).append(' ').append(yPos).append(" Td ");
          literal(page, text.substring(start, i));
        } else {
          int id = glyphs.computeIfAbsent(cp, key -> glyphs.size() + 1);
          if (id > MAX_GLYPHS) {
            throw new IllegalArgumentException("Too many distinct summary glyphs");
          }
          int bucket = (id - 1) / 255;
          int code = (id - 1) % 255 + 1;
          page.append("BT /C").append(bucket).append(' ').append(size).append(" Tf ")
              .append(x + width / 10.0).append(' ').append(yPos).append(" Td <")
              .append(HexFormat.of().toHexDigits((byte) code)).append("> Tj ET\n");
          width += size * 10;
          i += charCount;
        }
      }
    }

    private String chineseFonts(Pdf pdf) {
      var font = new Font("Noto Sans SC", Font.PLAIN, 1000);
      if (font.getFamily(Locale.ROOT).equalsIgnoreCase("Dialog")) {
        font = new Font("Noto Sans CJK SC", Font.PLAIN, 1000);
      }
      if (font.getFamily(Locale.ROOT).equalsIgnoreCase("Dialog")) {
        throw new IllegalStateException("Install Noto Sans SC or Noto Sans CJK SC for PDF export");
      }
      int fontCount = (glyphs.size() + 254) / 255;
      var refs = new StringBuilder();
      for (int bucket = 0; bucket < fontCount; bucket++) {
        int from = bucket * 255 + 1;
        int to = Math.min(glyphs.size(), from + 254);
        int count = to - from + 1;
        var names = new StringBuilder();
        var procedures = new StringBuilder();
        var cmap = new StringBuilder("""
            /CIDInit /ProcSet findresource begin 12 dict begin begincmap
            /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
            /CMapName /SummaryUnicode def /CMapType 2 def
            1 begincodespacerange <00> <FF> endcodespacerange
            """);
        for (int id = from; id <= to; id++) {
          int code = id - from + 1;
          int cp = codePointForGlyph(id);
          String name = "/g" + code;
          names.append(name).append(' ');
          procedures.append(name).append(' ').append(pdf.stream(outline(font, cp))).append(" 0 R ");
          cmap.append("1 beginbfchar <")
              .append(HexFormat.of().toHexDigits((byte) code))
              .append("> <").append(hex(Character.toString(cp))).append("> endbfchar\n");
        }
        cmap.append("endcmap CMapName currentdict /CMap defineresource pop end end\n");
        int fontObject = pdf.add(
            "<< /Type /Font /Subtype /Type3 /FontBBox [-500 -500 1500 1500]"
                + " /FontMatrix [.001 0 0 .001 0 0] /FirstChar 1 /LastChar " + count
                + " /Widths [" + "1000 ".repeat(count) + "] /Resources << >>"
                + " /Encoding << /Type /Encoding /Differences [1 " + names + "] >>"
                + " /CharProcs << " + procedures + ">> /ToUnicode "
                + pdf.stream(cmap.toString()) + " 0 R >>");
        refs.append(" /C").append(bucket).append(' ').append(fontObject).append(" 0 R");
      }
      return refs.toString();
    }

    private int codePointForGlyph(int id) {
      for (var entry : glyphs.entrySet()) {
        if (entry.getValue() == id) {
          return entry.getKey();
        }
      }
      throw new IllegalStateException("Missing glyph id " + id);
    }
  }

  private static int maxUnits(int x) {
    return (RIGHT - x) * 10;
  }

  // Courier advances 0.6 em. Each custom glyph occupies one em. Wrap by code point.
  private static List<String> wrap(String value, int size, int maxUnits) {
    List<String> lines = new ArrayList<>();
    if (value == null || value.isEmpty()) {
      return lines;
    }
    var line = new StringBuilder();
    int width = 0;
    for (int i = 0; i < value.length(); ) {
      int cp = value.codePointAt(i);
      if (Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE) {
        throw new IllegalArgumentException("Invalid summary character");
      }
      boolean ascii = cp < 127;
      int advance = size * (ascii ? 6 : 10);
      if (width + advance > maxUnits && line.length() > 0) {
        lines.add(line.toString());
        line.setLength(0);
        width = 0;
      }
      line.appendCodePoint(cp);
      width += advance;
      i += Character.charCount(cp);
    }
    if (line.length() > 0) {
      lines.add(line.toString());
    }
    return lines;
  }

  private static void ascii(StringBuilder page, int x, int y, int size, String text) {
    page.append("BT /F ").append(size).append(" Tf ").append(x).append(' ')
        .append(y).append(" Td ");
    literal(page, text);
  }

  private static void literal(StringBuilder page, String text) {
    page.append('(').append(text.replace("\\", "\\\\").replace("(", "\\(")
        .replace(")", "\\)")).append(") Tj ET\n");
  }

  private static String outline(Font font, int cp) {
    var context = new FontRenderContext(null, true, true);
    var shape = font.createGlyphVector(context, Character.toString(cp)).getOutline();
    if (!font.canDisplay(cp) || (shape.getBounds().isEmpty() && !Character.isSpaceChar(cp))) {
      throw new IllegalStateException("Missing PDF glyph U+" + Integer.toHexString(cp));
    }
    var path = shape.getPathIterator(AffineTransform.getScaleInstance(1, -1), 1);
    var result = new StringBuilder("1000 0 d0\n");
    double[] xy = new double[6];
    while (!path.isDone()) {
      int kind = path.currentSegment(xy);
      if (kind == PathIterator.SEG_CLOSE) {
        result.append("h\n");
      } else {
        result.append(Math.round(xy[0])).append(' ').append(Math.round(xy[1]))
            .append(kind == PathIterator.SEG_MOVETO ? " m\n" : " l\n");
      }
      path.next();
    }
    return result.append("f\n").toString();
  }

  private static String hex(String value) {
    return HexFormat.of().formatHex(value.getBytes(StandardCharsets.UTF_16BE));
  }

  // ASCII-only objects (Unicode strings are hex), so byte offsets equal character offsets.
  private static final class Pdf {
    private final List<String> objects = new ArrayList<>();

    int add(String object) {
      objects.add(object);
      return objects.size();
    }

    int stream(String data) {
      return add("<< /Length " + data.length() + " >>\nstream\n" + data + "\nendstream");
    }

    byte[] finish(List<Integer> contents, String fonts, String meta) {
      int info = add("<< /Title <FEFF" + hex("Summary report | " + meta)
          + "> /Subject <FEFF" + hex(meta) + "> /Keywords <FEFF" + hex(meta) + "> >>");
      int pagesId = objects.size() + 1;
      var kids = new StringBuilder();
      for (int i = 0; i < contents.size(); i++) {
        kids.append(pagesId + 1 + i).append(" 0 R ");
      }
      add("<< /Type /Pages /Count " + contents.size() + " /Kids [" + kids.toString().trim() + "] >>");
      for (int content : contents) {
        add("<< /Type /Page /Parent " + pagesId + " 0 R /MediaBox [0 0 595 842]"
            + " /Resources << /Font << " + fonts + " >> >> /Contents " + content + " 0 R >>");
      }
      int root = add("<< /Type /Catalog /Pages " + pagesId + " 0 R >>");
      var out = new StringBuilder("%PDF-1.4\n");
      int count = objects.size() + 1;
      var xref = new StringBuilder("xref\n0 " + count + "\n0000000000 65535 f \n");
      int id = 1;
      for (String object : objects) {
        xref.append(String.format(Locale.ROOT, "%010d 00000 n \n", out.length()));
        out.append(id++).append(" 0 obj\n").append(object).append("\nendobj\n");
      }
      int offset = out.length();
      return out.append(xref).append("trailer\n<< /Size ").append(count)
          .append(" /Root ").append(root).append(" 0 R /Info ").append(info)
          .append(" 0 R >>\nstartxref\n").append(offset).append("\n%%EOF\n")
          .toString().getBytes(StandardCharsets.US_ASCII);
    }
  }
}
