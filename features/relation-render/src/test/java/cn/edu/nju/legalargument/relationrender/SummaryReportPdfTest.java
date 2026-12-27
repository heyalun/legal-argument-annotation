package cn.edu.nju.legalargument.relationrender;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;

class SummaryReportPdfTest {
  private static final String TIME = "2026-12-22T02:08:21.123Z";

  private static String report(String caseNo) {
    return new String(SummaryReportPdf.render(caseNo, "G-01", "P-01", "R-01", "F-02",
        TIME, "SINGLE_DOCUMENT", 126, 37), StandardCharsets.US_ASCII);
  }

  @Test
  void visiblePlatformFieldsAndEscaping() {
    String pdf = report("(2026)A\\B");
    assertTrue(pdf.startsWith("%PDF-1.4"));
    for (String line : new String[]{"gRev: G-01", "pRev: P-01", "rRev: R-01",
        "exportedAt: " + TIME, "finalId: F-02", "range: SINGLE_DOCUMENT",
        "\\(2026\\)A\\\\B", "126", "37"}) {
      assertTrue(pdf.contains("(" + line + ") Tj"), line);
    }
  }

  @Test
  void embedsUnicodeOrFailsExplicitlyOnMinimalHosts() {
    String number = "（2026）苏0106民初18909号(合成)\\附卷".repeat(4);
    String pdf;
    try {
      pdf = report(number);
    } catch (IllegalStateException missing) {
      assertTrue(missing.getMessage().startsWith("Install Noto Sans"), missing.getMessage());
      return;
    }
    assertTrue(pdf.contains("/ToUnicode"));
    String meta = "caseNo=" + number + "; gRev=G-01; pRev=P-01; rRev=R-01; exportedAt=" + TIME;
    String hex = HexFormat.of().formatHex(meta.getBytes(StandardCharsets.UTF_16BE));
    for (String key : new String[]{"Title", "Subject", "Keywords"}) {
      String value = pdf.split("/" + key + " <FEFF")[1].split(">")[0];
      assertTrue(value.contains(hex));
    }
  }

  @Test
  void includesElementAndRelationAnnotations() {
    String pdf;
    try {
      pdf = new String(SummaryReportPdf.render(
          "(2023)苏0106民初18909号", "G-01", "P-01", "R-01", "F-02", TIME,
          "SINGLE_DOCUMENT", 2, 1,
          List.of(
              new SummaryReportPdf.ElementRow("p1", "SF", 0, 4, "原告事实。"),
              new SummaryReportPdf.ElementRow("p2", "SM", 4, 12, "应当支付报酬。")),
          List.of(new SummaryReportPdf.RelationRow("r_1", "S", "S(p1, p2)"))),
          StandardCharsets.US_ASCII);
    } catch (IllegalStateException missing) {
      if (missing.getMessage().startsWith("Install Noto Sans")) {
        return;
      }
      throw missing;
    }
    assertTrue(pdf.contains("(Elements: 2) Tj"), "应列出要素分区");
    assertTrue(pdf.contains("(Relations: 1) Tj"), "应列出关系分区");
    assertTrue(pdf.contains("(p1  SF  [0, 4\\)) Tj"), "应包含要素序号、类型与区间");
    assertTrue(pdf.contains("(p2  SM  [4, 12\\)) Tj"), "应包含全部要素");
    assertTrue(pdf.contains("(r_1  S  S\\(p1, p2\\)) Tj"), "应包含关系表达式");
    for (String cp : new String[]{"原", "告", "事", "实", "应", "当", "支", "付", "报", "酬"}) {
      String unicodeHex = HexFormat.of().formatHex(cp.getBytes(StandardCharsets.UTF_16BE));
      assertTrue(pdf.contains(unicodeHex), "应嵌入原文引文字形：" + cp);
    }
  }

  @Test
  void paginatesLongAnnotationRowsWithoutDroppingContent() {
    List<SummaryReportPdf.ElementRow> rows = new ArrayList<>();
    for (int i = 1; i <= 70; i++) {
      rows.add(new SummaryReportPdf.ElementRow("p" + i, "SF", i, i + 4, "Fact " + i + " ."));
    }
    String pdf = new String(SummaryReportPdf.render(
        "CASE-001", "G-01", "P-01", "R-01", "F-02", TIME,
        "SINGLE_DOCUMENT", rows.size(), 0, rows, List.of()), StandardCharsets.US_ASCII);
    assertTrue(pdf.contains("(UTC   /   2 of "), "长列表应自动分页");
    assertTrue(pdf.contains("(p1  SF  [1, 5\\)) Tj"));
    assertTrue(pdf.contains("(p70  SF  [70, 74\\)) Tj"));
  }

  @Test
  void rejectsOverflowAndUnavailableGlyphs() {
    assertThrows(IllegalArgumentException.class, () -> report("A".repeat(2000)));
    assertThrows(IllegalStateException.class, () -> report("\uFFFF"));
  }
}
