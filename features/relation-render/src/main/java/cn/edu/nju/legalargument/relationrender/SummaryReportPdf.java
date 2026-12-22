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

/** Single-page SUMMARY_REPORT. The caller supplies the snapshot and the export event time. */
public final class SummaryReportPdf {
  private SummaryReportPdf() {}

  public static byte[] render(
      String caseNo, String gRev, String pRev, String rRev, String finalId,
      String exportedAt, String range, int elements, int relations) {
    Instant.parse(exportedAt);
    String[] fields = {"gRev: " + gRev, "pRev: " + pRev, "rRev: " + rRev,
        "exportedAt: " + exportedAt, "finalId: " + finalId, "range: " + range};
    String meta = "caseNo=" + caseNo + "; gRev=" + gRev + "; pRev=" + pRev
        + "; rRev=" + rRev + "; exportedAt=" + exportedAt + "; finalId=" + finalId;
    var pdf = new Pdf();
    StringBuilder page = new StringBuilder("""
        0.06 0.18 0.27 rg 0 732 595 110 re f
        0.08 0.65 0.60 rg 48 754 5 56 re f
        1 1 1 rg
        """);
    ascii(page, 69, 793, 11, "LEGAL ARGUMENT   /   SUMMARY_REPORT");
    ascii(page, 69, 762, 23, "Summary report");
    page.append("0.06 0.18 0.27 rg\n");
    ascii(page, 48, 701, 11, "caseNo");
    var glyphs = new LinkedHashMap<Integer, Integer>();
    int y = lines(page, glyphs, caseNo, 674, 16) - 12;
    for (String field : fields) {
      y = lines(page, glyphs, field, y, 12) - 12;
    }
    if (y < 155) {
      throw new IllegalArgumentException("Summary fields exceed one A4 page");
    }
    page.append("0.91 0.96 0.96 rg 48 64 499 94 re f\n")
        .append("0.06 0.18 0.27 rg\n");
    ascii(page, 66, 131, 12, "elements");
    ascii(page, 316, 131, 12, "relations");
    ascii(page, 66, 88, 26, Integer.toString(elements));
    ascii(page, 316, 88, 26, Integer.toString(relations));
    ascii(page, 48, 36, 10, "UTC   /   1 of 1");

    int content = pdf.stream(page.toString());
    String fonts = "/F << /Type /Font /Subtype /Type1 /BaseFont /Courier >>";
    if (!glyphs.isEmpty()) {
      fonts += " /C " + chineseFont(pdf, glyphs) + " 0 R";
    }
    return pdf.finish(content, fonts, meta);
  }

  // Courier advances 0.6 em. Each custom glyph occupies one em. Wrap by code point.
  private static int lines(StringBuilder page, Map<Integer, Integer> glyphs,
      String value, int y, int size) {
    int width = 0;
    int start = 0;
    boolean simple = true;
    for (int i = 0; i < value.length(); ) {
      int cp = value.codePointAt(i);
      if (Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE) {
        throw new IllegalArgumentException("Invalid summary character");
      }
      boolean ascii = cp < 127;
      int advance = size * (ascii ? 6 : 10);
      boolean wrap = width + advance > 4950;
      if (wrap || simple != ascii) {
        if (start < i) {
          draw(page, glyphs, value.substring(start, i), simple);
        }
        start = i;
        simple = ascii;
        if (wrap) {
          width = 0;
          y -= size + 7;
        }
      }
      if (i == start) {
        page.append("BT ").append(simple ? "/F " : "/C ").append(size)
            .append(" Tf ").append(48 + width / 10.0).append(' ').append(y).append(" Td ");
      }
      width += advance;
      i += Character.charCount(cp);
    }
    if (start < value.length()) {
      draw(page, glyphs, value.substring(start), simple);
    }
    return y - size - 7;
  }

  private static void draw(StringBuilder page, Map<Integer, Integer> glyphs,
      String text, boolean simple) {
    if (simple) {
      literal(page, text);
    } else {
      page.append('<');
      text.codePoints().forEach(cp -> {
        int id = glyphs.computeIfAbsent(cp, key -> glyphs.size() + 1);
        if (id > 255) {
          throw new IllegalArgumentException("Too many distinct summary glyphs");
        }
        page.append(HexFormat.of().toHexDigits((byte) id));
      });
      page.append("> Tj ET\n");
    }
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

  // Embed only used outlines as a Type 3 subset. ToUnicode preserves text extraction.
  private static int chineseFont(Pdf pdf, Map<Integer, Integer> glyphs) {
    var font = new Font("Noto Sans SC", Font.PLAIN, 1000);
    if (font.getFamily(Locale.ROOT).equalsIgnoreCase("Dialog")) {
      font = new Font("Noto Sans CJK SC", Font.PLAIN, 1000);
    }
    if (font.getFamily(Locale.ROOT).equalsIgnoreCase("Dialog")) {
      throw new IllegalStateException("Install Noto Sans SC or Noto Sans CJK SC for PDF export");
    }
    var names = new StringBuilder();
    var procedures = new StringBuilder();
    var cmap = new StringBuilder("""
        /CIDInit /ProcSet findresource begin 12 dict begin begincmap
        /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
        /CMapName /SummaryUnicode def /CMapType 2 def
        1 begincodespacerange <00> <FF> endcodespacerange
        """);
    for (var entry : glyphs.entrySet()) {
      int cp = entry.getKey();
      String name = "/g" + entry.getValue();
      names.append(name).append(' ');
      procedures.append(name).append(' ').append(pdf.stream(outline(font, cp))).append(" 0 R ");
      cmap.append("1 beginbfchar <").append(HexFormat.of().toHexDigits(entry.getValue().byteValue()))
          .append("> <").append(hex(Character.toString(cp))).append("> endbfchar\n");
    }
    cmap.append("endcmap CMapName currentdict /CMap defineresource pop end end\n");
    return pdf.add("<< /Type /Font /Subtype /Type3 /FontBBox [-500 -500 1500 1500]"
        + " /FontMatrix [.001 0 0 .001 0 0] /FirstChar 1 /LastChar " + glyphs.size()
        + " /Widths [" + "1000 ".repeat(glyphs.size()) + "] /Resources << >>"
        + " /Encoding << /Type /Encoding /Differences [1 " + names + "] >>"
        + " /CharProcs << " + procedures + ">> /ToUnicode " + pdf.stream(cmap.toString()) + " 0 R >>");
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

    byte[] finish(int content, String fonts, String meta) {
      int info = add("<< /Title <FEFF" + hex("Summary report | " + meta)
          + "> /Subject <FEFF" + hex(meta) + "> /Keywords <FEFF" + hex(meta) + "> >>");
      int pages = objects.size() + 1;
      add("<< /Type /Pages /Count 1 /Kids [" + (pages + 1) + " 0 R] >>");
      add("<< /Type /Page /Parent " + pages + " 0 R /MediaBox [0 0 595 842]"
          + " /Resources << /Font << " + fonts + " >> >> /Contents " + content + " 0 R >>");
      int root = add("<< /Type /Catalog /Pages " + pages + " 0 R >>");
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
