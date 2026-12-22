package cn.edu.nju.legalargument.relationrender;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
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
  void rejectsOverflowAndUnavailableGlyphs() {
    assertThrows(IllegalArgumentException.class, () -> report("A".repeat(2000)));
    assertThrows(IllegalStateException.class, () -> report("\uFFFF"));
  }
}
