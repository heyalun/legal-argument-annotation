package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout;
import cn.edu.nju.legalargument.relationrender.RenderInput;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;

/**
 * 平台 → 导出域桥接（FR-F8-10~15、FR-F15-06、CR-07、BR13、relation-render/export-spec.json）：
 * 平台负责导出门禁、版本与完整性校验（EX-01~05）、作业与分卷留痕；产物只读派生且不改状态或版本。
 */
public final class ExportBridge {

  private static final Set<String> BASELINE_FORMATS = Set.of("JSON", "CSV", "SVG", "PNG", "PDF");
  private static final Set<String> PENDING_FORMATS = Set.of("JPG", "XLSX");
  private static final Set<String> RANGES = Set.of("SINGLE_DOCUMENT", "WHOLE_TASK");
  private static final Map<String, Set<String>> FORMAT_CONTENT = Map.of(
      "JSON", Set.of("PROPOSITION_DATA", "RELATION_DATA", "MERGED_RESULT", "DIAGRAM"),
      "CSV", Set.of("PROPOSITION_DATA"),
      "SVG", Set.of("DIAGRAM"),
      "PNG", Set.of("DIAGRAM"),
      "PDF", Set.of("SUMMARY_REPORT"));
  private static final String CYCLE_MESSAGE = "结构存在循环，请检查关系方向";

  private ExportBridge() {}

  private record Rendered(
      WorkItem work,
      String filename,
      String contentType,
      byte[] content,
      String caseNo,
      String gRev,
      String pRev,
      String rRev,
      String finalId,
      int elements,
      int relations) {}

  public static ExportJob create(
      PlatformKernel kernel,
      PlatformStore store,
      Actor actor,
      WorkItem work,
      JsonNode payload) {
    if (payload != null && !payload.isObject()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(new ErrorResponse.Detail(null, work.id, "请求体应为 JSON 对象", null)));
    }
    if (!"FINALIZED".equals(work.state)) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "state", work.id, "工作项尚未定稿，不能导出", "FINALIZED")),
          "关系轮尚未定稿，暂不可导出");
    }

    String range = upper(text(payload, "range"), "SINGLE_DOCUMENT");
    if (!RANGES.contains(range)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "range", work.id, "导出范围不合法", "SINGLE_DOCUMENT|WHOLE_TASK")));
    }
    String format = upper(text(payload, "format"), "JSON");
    if (PENDING_FORMATS.contains(format)) {
      throw new ApiException(
          "FORMAT_UNSUPPORTED",
          List.of(
              new ErrorResponse.Detail(
                  "format",
                  work.id,
                  "该格式为待确认项，基线暂不承诺",
                  "JSON|CSV|SVG|PNG|PDF")),
          "格式暂不支持：" + format);
    }
    if (!BASELINE_FORMATS.contains(format)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "format", work.id, "未知导出格式", "JSON|CSV|SVG|PNG|PDF")));
    }
    String contentItem = upper(text(payload, "contentItem"), defaultContentItem(format));
    Set<String> allowed = FORMAT_CONTENT.get(format);
    if (allowed == null || !allowed.contains(contentItem)) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "contentItem",
                  work.id,
                  format + " 不支持该内容项",
                  String.join("|", new java.util.TreeSet<>(allowed)))));
    }

    Map<String, String> versions = resolveVersions(kernel, work, payload);
    String gRev = versions.get("gRev");
    String pRev = versions.get("pRev");
    String rRev = versions.get("rRev");
    String finalId = versions.get("finalId");

    List<WorkItem> targets = new ArrayList<>();
    Set<String> skipped = new LinkedHashSet<>();
    if ("SINGLE_DOCUMENT".equals(range)) {
      targets.add(work);
    } else {
      List<String> ids = new ArrayList<>();
      Task task = work.taskId == null ? null : store.task(work.taskId);
      if (task != null && !task.workIds.isEmpty()) {
        ids.addAll(task.workIds);
      } else {
        store.works().values().stream()
            .filter(w -> Objects.equals(w.taskId, work.taskId))
            .map(w -> w.id)
            .sorted()
            .forEach(ids::add);
      }
      if (!ids.contains(work.id)) {
        ids.add(0, work.id);
      }
      for (String id : ids) {
        WorkItem w = store.work(id);
        if (w == null) {
          continue;
        }
        if (!"FINALIZED".equals(w.state)) {
          skipped.add(w.id);
          continue;
        }
        requireVersions(w, w.gRev, w.activePRev, w.rRev, w.finalId);
        targets.add(w);
      }
      String taskName = task == null ? "" : task.name;
      String message = skipped.isEmpty() ? null : skipped.size() + " 份未定稿将被跳过";
      return buildWholeTaskJob(
          kernel,
          store,
          actor,
          work,
          taskName,
          range,
          format,
          contentItem,
          gRev,
          pRev,
          rRev,
          finalId,
          targets,
          skipped,
          message);
    }

    requireVersions(work, gRev, pRev, rRev, finalId);
    String exportedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    Rendered rendered =
        renderOne(kernel, store, work, format, contentItem, exportedAt, range);
    ExportJob job =
        new ExportJob(
            kernel.nextId("exp"),
            work.id,
            work.taskId,
            actor.id(),
            range,
            format,
            contentItem,
            gRev,
            pRev,
            rRev,
            finalId,
            exportedAt,
            false,
            null);
    job.files.add(toPart("1", rendered));
    return job;
  }

  private static ExportJob buildWholeTaskJob(
      PlatformKernel kernel,
      PlatformStore store,
      Actor actor,
      WorkItem current,
      String taskName,
      String range,
      String format,
      String contentItem,
      String gRev,
      String pRev,
      String rRev,
      String finalId,
      List<WorkItem> targets,
      Set<String> skipped,
      String message) {
    String exportedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    List<Rendered> rendered = new ArrayList<>();
    for (WorkItem target : targets) {
      rendered.add(renderOne(kernel, store, target, format, contentItem, exportedAt, range));
    }
    Set<String> usedNames = new LinkedHashSet<>();
    Map<String, Object> manifest = new LinkedHashMap<>();
    manifest.put("schemaVersion", "1.0");
    manifest.put("taskId", current.taskId);
    manifest.put("taskName", taskName == null ? "" : taskName);
    manifest.put("range", range);
    manifest.put("format", format);
    manifest.put("contentItem", contentItem);
    manifest.put("gRev", gRev);
    manifest.put("pRev", pRev);
    manifest.put("rRev", rRev);
    manifest.put("finalId", finalId);
    manifest.put("exportedAt", exportedAt);
    manifest.put("partial", !skipped.isEmpty());
    if (message != null) {
      manifest.put("message", message);
    }
    manifest.put("skipped", new ArrayList<>(skipped));
    manifest.put("skippedCount", skipped.size());
    List<Map<String, Object>> fileEntries = new ArrayList<>();
    Map<String, byte[]> zipEntries = new LinkedHashMap<>();
    for (Rendered r : rendered) {
      String filename = uniqueName(usedNames, r.filename());
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("filename", filename);
      entry.put("workId", r.work().id);
      entry.put("caseNo", r.caseNo());
      entry.put("gRev", r.gRev());
      entry.put("pRev", r.pRev());
      entry.put("rRev", r.rRev());
      entry.put("finalId", r.finalId());
      entry.put("sizeBytes", r.content().length);
      entry.put("sha256", sha256(r.content()));
      fileEntries.add(entry);
      zipEntries.put(filename, r.content());
    }
    manifest.put("files", fileEntries);
    byte[] manifestBytes = kernel.toJson(manifest).getBytes(StandardCharsets.UTF_8);
    byte[] zipBytes;
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
        for (Map.Entry<String, byte[]> e : zipEntries.entrySet()) {
          ZipEntry ze = new ZipEntry(e.getKey());
          ze.setTime(0L);
          zip.putNextEntry(ze);
          zip.write(e.getValue());
          zip.closeEntry();
        }
        ZipEntry me = new ZipEntry("manifest.json");
        me.setTime(0L);
        zip.putNextEntry(me);
        zip.write(manifestBytes);
        zip.closeEntry();
      }
      zipBytes = out.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException("导出 ZIP 生成失败", e);
    }
    String zipName = sanitizeFilename((taskName == null || taskName.isBlank() ? "任务" : taskName)
        + "_" + rRev + "_TASK.zip");
    ExportJob job =
        new ExportJob(
            kernel.nextId("exp"),
            current.id,
            current.taskId,
            actor.id(),
            range,
            format,
            contentItem,
            gRev,
            pRev,
            rRev,
            finalId,
            exportedAt,
            !skipped.isEmpty(),
            message);
    job.skipped.addAll(skipped);
    job.files.add(
        new ExportJob.FilePart(
            "1", zipName, "application/zip", zipBytes, sha256(zipBytes)));
    return job;
  }

  private static String uniqueName(Set<String> usedNames, String filename) {
    if (usedNames.add(filename)) {
      return filename;
    }
    int dot = filename.lastIndexOf('.');
    String base = dot > 0 ? filename.substring(0, dot) : filename;
    String ext = dot > 0 ? filename.substring(dot) : "";
    int n = 2;
    String candidate;
    do {
      candidate = base + "_" + n++ + ext;
    } while (!usedNames.add(candidate));
    return candidate;
  }

  private static ExportJob.FilePart toPart(String part, Rendered rendered) {
    return new ExportJob.FilePart(
        part,
        rendered.filename(),
        rendered.contentType(),
        rendered.content(),
        sha256(rendered.content()));
  }

  private static Map<String, String> resolveVersions(
      PlatformKernel kernel, WorkItem work, JsonNode payload) {
    kernel.requireBasePRev(payload, work);
    Map<String, String> out = new LinkedHashMap<>();
    JsonNode versions = payload == null ? null : payload.get("versions");
    if (versions != null && !versions.isNull()) {
      if (!versions.isObject()) {
        throw new ApiException(
            "INVALID_OPERAND",
            List.of(
                new ErrorResponse.Detail(
                    "versions", work.id, "versions 应为对象", "{gRev,pRev,rRev,finalId}")));
      }
      for (String key : List.of("gRev", "pRev", "rRev", "finalId")) {
        String value = text(versions, key);
        if (value == null || value.isBlank()) {
          throw missingVersion(work.id, "versions." + key, key);
        }
        out.put(key, value.trim());
      }
      String actualPRev = work.activePRev;
      Map<String, String> actual = new LinkedHashMap<>();
      actual.put("gRev", work.gRev);
      actual.put("pRev", actualPRev);
      actual.put("rRev", work.rRev);
      actual.put("finalId", work.finalId);
      for (String key : List.of("gRev", "pRev", "rRev", "finalId")) {
        if (actual.get(key) != null && !Objects.equals(actual.get(key), out.get(key))) {
          throw new ApiException(
              "BASE_CHANGED",
              List.of(
                  new ErrorResponse.Detail(
                      key,
                      work.id,
                      "请求版本与当前定稿快照不一致",
                      actual.get(key))));
        }
      }
      return out;
    }
    out.put("gRev", work.gRev);
    out.put("pRev", work.activePRev);
    out.put("rRev", work.rRev);
    out.put("finalId", work.finalId);
    requireVersions(work, work.gRev, work.activePRev, work.rRev, work.finalId);
    return out;
  }

  private static void requireVersions(
      WorkItem work, String gRev, String pRev, String rRev, String finalId) {
    Map<String, String> values = new LinkedHashMap<>();
    values.put("gRev", gRev);
    values.put("pRev", pRev);
    values.put("rRev", rRev);
    values.put("finalId", finalId);
    for (String key : List.of("gRev", "pRev", "rRev", "finalId")) {
      String v = values.get(key);
      if (v == null || v.isBlank()) {
        throw missingVersion(work.id, key, key);
      }
    }
  }

  private static ApiException missingVersion(String workId, String field, String key) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(
            new ErrorResponse.Detail(
                field,
                workId,
                "EX-03 缺少 " + key + "（三版本号与定稿标识须齐全）",
                key)));
  }

  private static Rendered renderOne(
      PlatformKernel kernel,
      PlatformStore store,
      WorkItem work,
      String format,
      String contentItem,
      String exportedAt,
      String range) {
    RenderInputProjection.Snapshot snapshot = GraphBridge.snapshot(kernel, store, work);
    PropositionBinding binding = kernel.propositionBinding(work.id);
    PropositionWorkspace.FrozenVersion frozen = activeFrozen(binding, work);
    if (frozen == null) {
      throw new ApiException(
          "BASE_CHANGED",
          List.of(
              new ErrorResponse.Detail(
                  "pRev", work.id, "当前活跃 pRev 缺少 ACTIVE 冻结命题快照或版本不一致", work.activePRev)));
    }
    List<PropositionElement> elements = new ArrayList<>(frozen.elements());
    elements.sort(
        Comparator.comparingInt(PropositionElement::start16)
            .thenComparingInt(PropositionElement::displayNo)
            .thenComparing(PropositionElement::elementId));
    checkEx01(work, elements);

    RenderInputProjection.Result projected = RenderInputProjection.projectFormal(snapshot);
    if (projected instanceof RenderInputProjection.Rejected rejected) {
      throw integrityFailure(work, rejected.issues());
    }
    RenderInput input = ((RenderInputProjection.Projected) projected).input();
    List<Draft> drafts = kernel.authoritativeRelationDrafts(work);
    if (drafts.size() > 1) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(
              new ErrorResponse.Detail(
                  "draft", work.id, "存在多份权威关系定稿草稿，无法确定导出关系集", "唯一一份")),
          "存在多份关系定稿草稿，暂无法导出");
    }
    List<StoredRelation> relations = drafts.isEmpty() ? List.of() : drafts.get(0).relations;

    Task task = store.task(work.taskId);
    String caseNo = snapshot.caseNo();
    String title = "";
    if (task != null) {
      for (TaskConfigCodec.Doc doc : task.documents) {
        if (Objects.equals(work.docId, doc.docId())) {
          caseNo = doc.caseNo();
          title = doc.title() == null ? "" : doc.title();
          break;
        }
      }
    }
    String filename = exportFilename(caseNo, title, work, contentItem, format);
    String contentType =
        switch (format) {
          case "JSON" -> "application/json; charset=UTF-8";
          case "CSV" -> "text/csv; charset=UTF-8";
          case "SVG" -> "image/svg+xml; charset=UTF-8";
          case "PNG" -> "image/png";
          case "PDF" -> "application/pdf";
          default -> "application/octet-stream";
        };
    byte[] content =
        switch (format) {
          case "JSON" ->
              kernel
                  .toJson(
                      jsonExport(
                          work,
                          frozen,
                          elements,
                          relations,
                          exportedAt,
                          range,
                          contentItem,
                          caseNo))
                  .getBytes(StandardCharsets.UTF_8);
          case "CSV" ->
              renderCsv(
                  elements,
                  binding == null ? "" : binding.text,
                  work,
                  caseNo,
                  exportedAt,
                  range,
                  contentItem);
          case "SVG" -> renderSvg(kernel, input, layout(input), work, snapshot);
          case "PNG" -> renderPng(kernel, input, layout(input), work, snapshot);
          case "PDF" ->
              renderPdf(work, snapshot, elements.size(), relations.size(), exportedAt, range,
                  contentItem);
          default -> throw new IllegalStateException("未支持格式：" + format);
        };
    return new Rendered(
        work,
        filename,
        contentType,
        content,
        caseNo,
        work.gRev,
        work.activePRev,
        work.rRev,
        work.finalId,
        elements.size(),
        relations.size());
  }

  private static PropositionWorkspace.FrozenVersion activeFrozen(
      PropositionBinding binding, WorkItem work) {
    if (binding == null) {
      return null;
    }
    return binding.versions.stream()
        .filter(
            v ->
                work.activePRev != null
                    && work.activePRev.equals(v.pRev())
                    && "ACTIVE".equals(v.status())
                    && Objects.equals(work.dRev, v.dRev())
                    && Objects.equals(work.gRev, v.gRev()))
        .findFirst()
        .orElse(null);
  }

  private static void checkEx01(WorkItem work, List<PropositionElement> elements) {
    int n = elements.size();
    boolean[] seen = new boolean[n + 1];
    for (PropositionElement e : elements) {
      int no = e.displayNo();
      if (no < 1 || no > n || seen[no]) {
        throw new ApiException(
            "VALIDATION_FAILED",
            List.of(
                new ErrorResponse.Detail(
                    "elements",
                    work.id,
                    "EX-01 命题序号不连续或重复",
                    "1.." + n)));
      }
      seen[no] = true;
    }
  }

  private static ApiException integrityFailure(
      WorkItem work, List<RenderInputProjection.Issue> issues) {
    boolean cycle =
        issues.stream()
            .anyMatch(
                i ->
                    i.kind() == RenderInputProjection.IssueKind.STRUCTURE_CYCLE
                        || i.kind() == RenderInputProjection.IssueKind.REFERENCE_CYCLE);
    if (cycle) {
      List<ErrorResponse.Detail> details = new ArrayList<>();
      for (RenderInputProjection.Issue i : issues) {
        details.add(
            new ErrorResponse.Detail(
                "relations", i.targetId() == null ? work.id : i.targetId(), i.message(), "无结构环"));
      }
      return new ApiException("VALIDATION_FAILED", details, CYCLE_MESSAGE);
    }
    boolean missingVersion =
        issues.stream()
            .anyMatch(i -> i.kind() == RenderInputProjection.IssueKind.MISSING_VERSION);
    if (missingVersion) {
      return missingVersion(work.id, "versions", "rRev/finalId");
    }
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (RenderInputProjection.Issue i : issues) {
      details.add(
          new ErrorResponse.Detail(
              "relations",
              i.targetId() == null ? work.id : i.targetId(),
              "EX-02 " + i.message(),
              "每条关系两端均存在于当前 pRev 且内层已闭合"));
    }
    return new ApiException("VALIDATION_FAILED", details, "导出完整性校验未通过（EX-02）");
  }

  private static ArgumentGraphLayout.LayoutResult layout(RenderInput input) {
    return ArgumentGraphLayout.layout(
        input,
        new ArgumentGraphLayout.LayoutConfig(
            GraphBridge.VIEWPORT_WIDTH, GraphBridge.VIEWPORT_HEIGHT));
  }

  private static Map<String, Object> jsonExport(
      WorkItem work,
      PropositionWorkspace.FrozenVersion frozen,
      List<PropositionElement> elements,
      List<StoredRelation> relations,
      String exportedAt,
      String range,
      String contentItem,
      String caseNo) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("schemaVersion", "1.0");
    meta.put("caseNo", caseNo);
    meta.put("dRev", work.dRev);
    meta.put("gRev", work.gRev);
    meta.put("pRev", work.activePRev);
    meta.put("rRev", work.rRev);
    meta.put("finalId", work.finalId);
    meta.put("exportedAt", exportedAt);
    meta.put("range", range);
    meta.put("contentItem", contentItem);

    List<Map<String, Object>> elementList = new ArrayList<>();
    for (PropositionElement e : elements) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("elementId", e.elementId());
      m.put("displayNo", e.displayNo());
      m.put("typeCode", e.typeCode());
      m.put("start16", e.start16());
      m.put("end16", e.end16());
      m.put("quoteHash", e.quoteHash());
      elementList.add(m);
    }
    List<StoredRelation> ordered = new ArrayList<>(relations);
    ordered.sort(
        Comparator.comparingInt((StoredRelation r) -> r.seq)
            .thenComparing(r -> r.relationId));
    List<Map<String, Object>> relationList = new ArrayList<>();
    for (StoredRelation r : ordered) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("relationId", r.relationId);
      m.put("kind", r.kind);
      m.put("expression", r.expression);
      List<Map<String, Object>> operands = new ArrayList<>();
      List<String> nested = new ArrayList<>();
      for (StoredRelation.Operand op : r.operands) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("role", op.role());
        o.put("kind", op.kind());
        o.put("id", op.id());
        operands.add(o);
        if ("RELATION".equals(op.kind())) {
          nested.add(op.id());
        }
      }
      m.put("operands", operands);
      m.put("nestedRefs", nested);
      relationList.add(m);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("schemaVersion", "1.0");
    body.put("caseNo", caseNo);
    body.put("dRev", work.dRev);
    body.put("gRev", work.gRev);
    body.put("pRev", work.activePRev);
    body.put("rRev", work.rRev);
    body.put("finalId", work.finalId);
    body.put("generatedAt", exportedAt);
    body.put("range", range);
    body.put("meta", meta);
    body.put("elements", elementList);
    body.put("relations", relationList);
    body.put("files", List.of());
    return body;
  }

  private static byte[] renderCsv(
      List<PropositionElement> elements,
      String text,
      WorkItem work,
      String caseNo,
      String exportedAt,
      String range,
      String contentItem) {
    StringBuilder sb = new StringBuilder();
    sb.append("\uFEFF");
    sb.append("# caseNo=").append(csvComment(caseNo)).append('\n');
    sb.append("# gRev=").append(work.gRev).append('\n');
    sb.append("# pRev=").append(work.activePRev).append('\n');
    sb.append("# rRev=").append(work.rRev).append('\n');
    sb.append("# exportedAt=").append(exportedAt).append('\n');
    sb.append("# finalId=").append(work.finalId).append('\n');
    sb.append("# dRev=").append(work.dRev).append('\n');
    sb.append("# range=").append(range).append('\n');
    sb.append("# contentItem=").append(contentItem).append('\n');
    sb.append("# schemaVersion=1.0\n");
    sb.append("elementId,displayNo,typeCode,start16,end16,quote\n");
    for (PropositionElement e : elements) {
      String quote = "";
      if (text != null
          && e.start16() >= 0
          && e.end16() >= e.start16()
          && e.end16() <= text.length()) {
        quote = text.substring(e.start16(), e.end16());
      }
      sb.append(csv(e.elementId()))
          .append(',')
          .append(e.displayNo())
          .append(',')
          .append(csv(e.typeCode()))
          .append(',')
          .append(e.start16())
          .append(',')
          .append(e.end16())
          .append(',')
          .append(csv(quote))
          .append('\n');
    }
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static String csvComment(String value) {
    return value == null ? "" : value.replaceAll("[\\r\\n]", " ");
  }

  private static String csv(String value) {
    String v = value == null ? "" : value;
    if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
      return "\"" + v.replace("\"", "\"\"") + "\"";
    }
    return v;
  }

  private static byte[] renderSvg(
      PlatformKernel kernel,
      RenderInput input,
      ArgumentGraphLayout.LayoutResult layout,
      WorkItem work,
      RenderInputProjection.Snapshot snapshot) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("caseNo", snapshot.caseNo());
    meta.put("gRev", snapshot.gRev());
    meta.put("pRev", input.meta().pRev());
    meta.put("rRev", input.meta().rRev());
    meta.put("finalId", input.meta().finalId());
    meta.put("dRev", snapshot.dRev());
    meta.put("exportedAt", snapshot.generatedAt());
    String metaJson = xml(kernel.toJson(meta));
    StringBuilder sb = new StringBuilder();
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"")
        .append((int) Math.ceil(layout.canvasWidth()))
        .append("\" height=\"")
        .append((int) Math.ceil(layout.canvasHeight()))
        .append("\" viewBox=\"0 0 ")
        .append(layout.canvasWidth())
        .append(' ')
        .append(layout.canvasHeight())
        .append("\">\n");
    sb.append("<metadata>").append(metaJson).append("</metadata>\n");
    sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n");
    Map<String, ArgumentGraphLayout.LayoutNode> nodes = new LinkedHashMap<>();
    for (ArgumentGraphLayout.LayoutNode n : layout.nodes()) {
      nodes.put(n.id(), n);
    }
    for (ArgumentGraphLayout.LayoutEdge e : layout.edges()) {
      ArgumentGraphLayout.LayoutNode from = nodes.get(e.from());
      ArgumentGraphLayout.LayoutNode to = nodes.get(e.to());
      if (from == null || to == null) {
        continue;
      }
      double x1 = from.x() + from.width() / 2;
      double y1 = from.y() + from.height() / 2;
      double x2 = to.x() + to.width() / 2;
      double y2 = to.y() + to.height() / 2;
      sb.append(String.format(
          java.util.Locale.ROOT,
          "<line x1=\"%.1f\" y1=\"%.1f\" x2=\"%.1f\" y2=\"%.1f\" stroke=\"#37474f\" stroke-width=\"2\"/>\n",
          x1, y1, x2, y2));
    }
    for (ArgumentGraphLayout.LayoutNode n : layout.nodes()) {
      if (!n.visible()) {
        continue;
      }
      sb.append(String.format(
          java.util.Locale.ROOT,
          "<g data-node-id=\"%s\"><rect x=\"%.1f\" y=\"%.1f\" width=\"%.1f\" height=\"%.1f\" rx=\"6\" fill=\"#f5f7fa\" stroke=\"#37474f\"/><text x=\"%.1f\" y=\"%.1f\" font-family=\"sans-serif\" font-size=\"12\" fill=\"#111\">%s</text></g>\n",
          xml(n.id()),
          n.x(),
          n.y(),
          n.width(),
          n.height(),
          n.x() + 6,
          n.y() + n.height() / 2 + 4,
          xml(n.label() == null ? n.id() : n.label())));
    }
    sb.append("</svg>\n");
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] renderPng(
      PlatformKernel kernel,
      RenderInput input,
      ArgumentGraphLayout.LayoutResult layout,
      WorkItem work,
      RenderInputProjection.Snapshot snapshot) {
    int w = (int) Math.max(1, Math.ceil(layout.canvasWidth()));
    int h = (int) Math.max(1, Math.ceil(layout.canvasHeight()));
    BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = image.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, w, h);
      Map<String, ArgumentGraphLayout.LayoutNode> nodes = new LinkedHashMap<>();
      for (ArgumentGraphLayout.LayoutNode n : layout.nodes()) {
        nodes.put(n.id(), n);
      }
      g.setColor(new Color(0x37, 0x47, 0x4f));
      g.setStroke(new BasicStroke(2f));
      for (ArgumentGraphLayout.LayoutEdge e : layout.edges()) {
        ArgumentGraphLayout.LayoutNode from = nodes.get(e.from());
        ArgumentGraphLayout.LayoutNode to = nodes.get(e.to());
        if (from == null || to == null) {
          continue;
        }
        g.drawLine(
            (int) Math.round(from.x() + from.width() / 2),
            (int) Math.round(from.y() + from.height() / 2),
            (int) Math.round(to.x() + to.width() / 2),
            (int) Math.round(to.y() + to.height() / 2));
      }
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
      for (ArgumentGraphLayout.LayoutNode n : layout.nodes()) {
        if (!n.visible()) {
          continue;
        }
        g.setColor(new Color(0xf5, 0xf7, 0xfa));
        g.fillRoundRect(
            (int) Math.round(n.x()),
            (int) Math.round(n.y()),
            (int) Math.round(n.width()),
            (int) Math.round(n.height()),
            6,
            6);
        g.setColor(new Color(0x37, 0x47, 0x4f));
        g.drawRoundRect(
            (int) Math.round(n.x()),
            (int) Math.round(n.y()),
            (int) Math.round(n.width()),
            (int) Math.round(n.height()),
            6,
            6);
        g.setColor(Color.BLACK);
        g.drawString(
            n.label() == null ? n.id() : n.label(),
            (int) Math.round(n.x() + 6),
            (int) Math.round(n.y() + n.height() / 2 + 4));
      }
    } finally {
      g.dispose();
    }
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(image, "png", out);
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("caseNo", snapshot.caseNo());
      meta.put("gRev", snapshot.gRev());
      meta.put("pRev", input.meta().pRev());
      meta.put("rRev", input.meta().rRev());
      meta.put("finalId", input.meta().finalId());
      meta.put("dRev", snapshot.dRev());
      meta.put("exportedAt", snapshot.generatedAt());
      return insertPngText(out.toByteArray(), "Meta", kernel.toJson(meta));
    } catch (IOException e) {
      throw new IllegalStateException("PNG 生成失败", e);
    }
  }

  private static byte[] insertPngText(byte[] png, String keyword, String text) {
    if (png.length < 8) {
      return png;
    }
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      out.write(png, 0, 8);
      int pos = 8;
      while (pos + 12 <= png.length) {
        int len =
            ((png[pos] & 0xff) << 24)
                | ((png[pos + 1] & 0xff) << 16)
                | ((png[pos + 2] & 0xff) << 8)
                | (png[pos + 3] & 0xff);
        String type = new String(png, pos + 4, 4, StandardCharsets.ISO_8859_1);
        if ("IEND".equals(type)) {
          byte[] data = (keyword + "\0" + text).getBytes(StandardCharsets.ISO_8859_1);
          out.write((data.length >>> 24) & 0xff);
          out.write((data.length >>> 16) & 0xff);
          out.write((data.length >>> 8) & 0xff);
          out.write(data.length & 0xff);
          out.write("tEXt".getBytes(StandardCharsets.ISO_8859_1));
          out.write(data);
          CRC32 crc = new CRC32();
          crc.update("tEXt".getBytes(StandardCharsets.ISO_8859_1));
          crc.update(data);
          long c = crc.getValue();
          out.write((int) ((c >>> 24) & 0xff));
          out.write((int) ((c >>> 16) & 0xff));
          out.write((int) ((c >>> 8) & 0xff));
          out.write((int) (c & 0xff));
        }
        out.write(png, pos, 12 + len);
        pos += 12 + len;
      }
      return out.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException("PNG 元信息写入失败", e);
    }
  }

  private static byte[] renderPdf(
      WorkItem work,
      RenderInputProjection.Snapshot snapshot,
      int elementCount,
      int relationCount,
      String exportedAt,
      String range,
      String contentItem) {
    String gRev = snapshot.gRev();
    String pRev = work.activePRev;
    String rRev = work.rRev;
    String finalId = work.finalId;
    String caseNo = pdfAscii(snapshot.caseNo());
    String subject =
        "gRev=" + pdfAscii(gRev) + "; pRev=" + pdfAscii(pRev) + "; rRev=" + pdfAscii(rRev)
            + "; finalId=" + pdfAscii(finalId) + "; exportedAt=" + pdfAscii(exportedAt);
    String keywords =
        "gRev=" + pdfAscii(gRev) + ",pRev=" + pdfAscii(pRev) + ",rRev=" + pdfAscii(rRev)
            + ",finalId=" + pdfAscii(finalId);
    String title = "Legal Argument Summary Report";
    String lines =
        "BT /F1 14 Tf 50 800 Td (" + pdfEsc(title) + ") Tj "
            + "0 -24 Td /F1 10 Tf (caseNo: " + pdfEsc(caseNo) + ") Tj "
            + "0 -16 Td (gRev: " + pdfEsc(gRev) + ") Tj "
            + "0 -16 Td (pRev: " + pdfEsc(pRev) + ") Tj "
            + "0 -16 Td (rRev: " + pdfEsc(rRev) + ") Tj "
            + "0 -16 Td (finalId: " + pdfEsc(finalId) + ") Tj "
            + "0 -16 Td (exportedAt: " + pdfEsc(exportedAt) + ") Tj "
            + "0 -16 Td (range: " + pdfEsc(range) + ", contentItem: " + pdfEsc(contentItem)
            + ") Tj "
            + "0 -16 Td (elements: " + elementCount + ", relations: " + relationCount + ") Tj ET";
    byte[] stream = lines.getBytes(StandardCharsets.ISO_8859_1);
    String info =
        "<< /Title (" + pdfEsc(title) + ") /Subject (" + pdfEsc(subject) + ") /Keywords ("
            + pdfEsc(keywords) + ") >>";
    String objs =
        "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
            + "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n"
            + "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
            + "/Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>\nendobj\n"
            + "4 0 obj\n<< /Length " + stream.length + " >>\nstream\n"
            + lines + "\nendstream\nendobj\n"
            + "5 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n"
            + "6 0 obj\n" + info + "\nendobj\n";
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      out.write("%PDF-1.4\n".getBytes(StandardCharsets.ISO_8859_1));
      List<Integer> offsets = new ArrayList<>();
      String[] parts = objs.split("(?=\\d 0 obj\\n)");
      for (String part : parts) {
        offsets.add(out.size());
        out.write(part.getBytes(StandardCharsets.ISO_8859_1));
      }
      int xref = out.size();
      StringBuilder x = new StringBuilder();
      x.append("xref\n0 ").append(offsets.size() + 1).append('\n');
      x.append("0000000000 65535 f \n");
      for (int off : offsets) {
        x.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", off));
      }
      x.append("trailer\n<< /Size ")
          .append(offsets.size() + 1)
          .append(" /Root 1 0 R /Info 6 0 R >>\nstartxref\n")
          .append(xref)
          .append("\n%%EOF\n");
      out.write(x.toString().getBytes(StandardCharsets.ISO_8859_1));
      return out.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException("PDF 生成失败", e);
    }
  }

  private static String pdfAscii(String value) {
    if (value == null) {
      return "";
    }
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < value.length(); i++) {
      char c = value.charAt(i);
      sb.append(c >= 0x20 && c <= 0x7e ? c : '?');
    }
    return sb.toString();
  }

  private static String pdfEsc(String value) {
    return value.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)");
  }

  private static String exportFilename(
      String caseNo, String title, WorkItem work, String contentItem, String format) {
    String ext =
        switch (format) {
          case "JSON" -> "json";
          case "CSV" -> "csv";
          case "SVG" -> "svg";
          case "PNG" -> "png";
          case "PDF" -> "pdf";
          default -> "bin";
        };
    String version = "PROPOSITION_DATA".equals(contentItem) ? work.activePRev : work.rRev;
    String shortTitle = shortTitle(title, caseNo);
    String name =
        sanitizeComponent(caseNo == null || caseNo.isBlank() ? "case" : caseNo)
            + "_"
            + shortTitle
            + "_"
            + sanitizeComponent(version)
            + "_"
            + contentItem
            + "."
            + ext;
    return sanitizeFilename(name);
  }

  private static String shortTitle(String title, String caseNo) {
    String source = title == null || title.isBlank() ? caseNo : title;
    if (source == null) {
      source = "文书";
    }
    StringBuilder sb = new StringBuilder();
    int count = 0;
    for (int cp : source.codePoints().toArray()) {
      if (Character.isWhitespace(cp) || "/\\:*?\"<>|".indexOf(cp) >= 0) {
        continue;
      }
      if (count++ >= 20) {
        break;
      }
      sb.appendCodePoint(cp);
    }
    return sb.length() == 0 ? "文书" : sb.toString();
  }

  private static String sanitizeComponent(String value) {
    String v = value == null ? "" : value;
    return v.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_");
  }

  private static String sanitizeFilename(String name) {
    String v = sanitizeComponent(name).replace("..", "_");
    if (v.length() > 200) {
      int dot = v.lastIndexOf('.');
      String ext = dot > 0 ? v.substring(dot) : "";
      v = v.substring(0, 200 - ext.length()) + ext;
    }
    return v;
  }

  private static String upper(String value, String fallback) {
    if (value == null || value.isBlank()) {
      return fallback;
    }
    return value.trim().toUpperCase(java.util.Locale.ROOT);
  }

  private static String defaultContentItem(String format) {
    return switch (format) {
      case "CSV" -> "PROPOSITION_DATA";
      case "SVG", "PNG" -> "DIAGRAM";
      case "PDF" -> "SUMMARY_REPORT";
      default -> "RELATION_DATA";
    };
  }

  private static String text(JsonNode node, String field) {
    if (node == null || !node.hasNonNull(field) || !node.get(field).isTextual()) {
      return null;
    }
    return node.get(field).asText();
  }

  private static String xml(String value) {
    return value == null
        ? ""
        : value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;");
  }

  private static String sha256(byte[] bytes) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(bytes));
    } catch (Exception e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }
}
