package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphPng;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphSvg;
import cn.edu.nju.legalargument.relationrender.RenderInput;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection;
import cn.edu.nju.legalargument.relationrender.SummaryReportPdf;
import com.fasterxml.jackson.databind.JsonNode;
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
  /** 分卷容量默认 200 MiB（EX-A4 / 设计 §8.2、§8.6.2）；可用 la.export.volume-max-bytes 覆盖。 */
  public static final long DEFAULT_VOLUME_MAX_BYTES = 200L * 1024 * 1024;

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

  private record TaskExportMeta(
      String taskId,
      String taskName,
      String range,
      String format,
      String contentItem,
      String gRev,
      String pRev,
      String rRev,
      String finalId,
      String exportedAt,
      Set<String> skipped,
      String message,
      String guideJson) {}

  public record ResumeResult(int reusedParts, List<String> rebuiltParts) {}

  public static ExportJob create(
      PlatformKernel kernel,
      PlatformStore store,
      Actor actor,
      WorkItem work,
      JsonNode payload) {
    return create(kernel, store, actor, work, payload, DEFAULT_VOLUME_MAX_BYTES);
  }

  public static ExportJob create(
      PlatformKernel kernel,
      PlatformStore store,
      Actor actor,
      WorkItem work,
      JsonNode payload,
      long volumeMaxBytes) {
    return create(kernel, store, actor, work, payload, volumeMaxBytes, Instant.now());
  }

  public static ExportJob create(
      PlatformKernel kernel,
      PlatformStore store,
      Actor actor,
      WorkItem work,
      JsonNode payload,
      long volumeMaxBytes,
      Instant exportedAtInstant) {
    long budget = volumeMaxBytes <= 0 ? DEFAULT_VOLUME_MAX_BYTES : volumeMaxBytes;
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
          message,
          budget,
          exportedAtInstant);
    }

    requireVersions(work, gRev, pRev, rRev, finalId);
    String exportedAt = exportedAtInstant.truncatedTo(ChronoUnit.MILLIS).toString();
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
      String message,
      long volumeMaxBytes,
      Instant exportedAtInstant) {
    String exportedAt = exportedAtInstant.truncatedTo(ChronoUnit.MILLIS).toString();
    List<Rendered> rendered = new ArrayList<>();
    for (WorkItem target : targets) {
      rendered.add(renderOne(kernel, store, target, format, contentItem, exportedAt, range));
    }
    Set<String> usedNames = new LinkedHashSet<>();
    List<Rendered> named = new ArrayList<>();
    for (Rendered r : rendered) {
      named.add(withFilename(r, uniqueName(usedNames, r.filename())));
    }
    Task task = store.task(current.taskId);
    String guideJson = task == null ? null : task.publishedGuideJson;
    if (guideJson != null && (!Objects.equals(task.guideRevisionId, gRev)
        || targets.stream().anyMatch(w -> !Objects.equals(w.gRev, gRev)))) {
      throw new ApiException("BASE_CHANGED", List.of(), "工作项与任务指南版本不一致");
    }
    TaskExportMeta meta =
        new TaskExportMeta(
            current.taskId,
            taskName,
            range,
            format,
            contentItem,
            gRev,
            pRev,
            rRev,
            finalId,
            exportedAt,
            skipped,
            message,
            guideJson);
    List<List<Rendered>> groups = groupVolumes(kernel, meta, named, volumeMaxBytes);
    String base =
        sanitizeFilename(
            (taskName == null || taskName.isBlank() ? "任务" : taskName)
                + "_"
                + rRev
                + "_TASK");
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
            message,
            taskName == null ? "" : taskName,
            volumeMaxBytes);
    job.guideSnapshotJson = guideJson;
    job.skipped.addAll(skipped);
    for (int i = 0; i < groups.size(); i++) {
      List<Rendered> group = groups.get(i);
      String part = String.valueOf(i + 1);
      String filename =
          groups.size() == 1 ? base + ".zip" : base + "_vol-" + (i + 1) + ".zip";
      byte[] content = buildVolumeZip(kernel, meta, group, i + 1, groups.size());
      String partSha = sha256(content);
      job.files.add(
          new ExportJob.FilePart(part, filename, "application/zip", content, partSha));
      List<String> workIds = new ArrayList<>();
      List<String> fileNames = new ArrayList<>();
      for (Rendered r : group) {
        workIds.add(r.work().id);
        fileNames.add(r.filename());
      }
      job.volumeSpecs.add(
          new ExportJob.VolumeSpec(part, filename, workIds, fileNames, partSha));
    }
    return job;
  }

  private static Rendered withFilename(Rendered r, String filename) {
    return new Rendered(
        r.work(),
        filename,
        r.contentType(),
        r.content(),
        r.caseNo(),
        r.gRev(),
        r.pRev(),
        r.rRev(),
        r.finalId(),
        r.elements(),
        r.relations());
  }

  private static List<List<Rendered>> groupVolumes(
      PlatformKernel kernel,
      TaskExportMeta meta,
      List<Rendered> named,
      long volumeMaxBytes) {
    List<List<Rendered>> groups = new ArrayList<>();
    for (Rendered r : named) {
      if (groups.isEmpty()) {
        List<Rendered> first = new ArrayList<>();
        first.add(r);
        groups.add(first);
        continue;
      }
      List<Rendered> candidate = new ArrayList<>(groups.get(groups.size() - 1));
      candidate.add(r);
      int index = groups.size();
      byte[] built = buildVolumeZip(kernel, meta, candidate, index, index);
      if (built.length <= volumeMaxBytes) {
        groups.set(groups.size() - 1, candidate);
      } else {
        List<Rendered> next = new ArrayList<>();
        next.add(r);
        groups.add(next);
      }
    }
    boolean changed = true;
    while (changed) {
      changed = false;
      int total = groups.size();
      for (int i = 0; i < total; i++) {
        List<Rendered> group = groups.get(i);
        byte[] built = buildVolumeZip(kernel, meta, group, i + 1, total);
        if (built.length > volumeMaxBytes && group.size() > 1) {
          Rendered last = group.remove(group.size() - 1);
          List<Rendered> next = new ArrayList<>();
          next.add(last);
          groups.add(i + 1, next);
          changed = true;
          break;
        }
      }
    }
    return groups;
  }

  private static byte[] buildVolumeZip(
      PlatformKernel kernel,
      TaskExportMeta meta,
      List<Rendered> group,
      int volumeIndex,
      int volumeCount) {
    Map<String, Object> manifest = new LinkedHashMap<>();
    manifest.put("schemaVersion", "1.0");
    manifest.put("taskId", meta.taskId());
    manifest.put("taskName", meta.taskName() == null ? "" : meta.taskName());
    manifest.put("range", meta.range());
    manifest.put("format", meta.format());
    manifest.put("contentItem", meta.contentItem());
    manifest.put("gRev", meta.gRev());
    manifest.put("pRev", meta.pRev());
    manifest.put("rRev", meta.rRev());
    manifest.put("finalId", meta.finalId());
    manifest.put("exportedAt", meta.exportedAt());
    manifest.put("partial", !meta.skipped().isEmpty());
    if (meta.message() != null) {
      manifest.put("message", meta.message());
    }
    manifest.put("skipped", new ArrayList<>(meta.skipped()));
    manifest.put("skippedCount", meta.skipped().size());
    manifest.put("volume", volumeIndex);
    manifest.put("volumeCount", volumeCount);
    List<Map<String, Object>> fileEntries = new ArrayList<>();
    for (Rendered r : group) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("filename", r.filename());
      entry.put("workId", r.work().id);
      entry.put("caseNo", r.caseNo());
      entry.put("gRev", r.gRev());
      entry.put("pRev", r.pRev());
      entry.put("rRev", r.rRev());
      entry.put("finalId", r.finalId());
      entry.put("sizeBytes", r.content().length);
      entry.put("sha256", sha256(r.content()));
      fileEntries.add(entry);
    }
    manifest.put("files", fileEntries);
    byte[] guide = meta.guideJson() == null ? null : meta.guideJson().getBytes(StandardCharsets.UTF_8);
    if (guide != null) {
      Map<String, Object> info = new LinkedHashMap<>();
      info.put("filename", "guide.json");
      info.put("gRev", meta.gRev());
      info.put("sizeBytes", guide.length);
      info.put("sha256", sha256Hex(guide));
      manifest.put("guide", info);
    }
    byte[] manifestBytes = kernel.toJson(manifest).getBytes(StandardCharsets.UTF_8);
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      try (ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
        for (Rendered r : group) {
          ZipEntry ze = new ZipEntry(r.filename());
          ze.setTime(0L);
          zip.putNextEntry(ze);
          zip.write(r.content());
          zip.closeEntry();
        }
        if (guide != null) {
          ZipEntry ge = new ZipEntry("guide.json");
          ge.setTime(0L);
          zip.putNextEntry(ge);
          zip.write(guide);
          zip.closeEntry();
        }
        ZipEntry me = new ZipEntry("manifest.json");
        me.setTime(0L);
        zip.putNextEntry(me);
        zip.write(manifestBytes);
        zip.closeEntry();
      }
      return out.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException("导出 ZIP 生成失败", e);
    }
  }

  /**
   * 中断恢复（EX-A4 / 设计 §2.8.1、§8.5.2、§8.6.2、IF-CM-03）：按作业固定分卷清单逐卷校验哈希，
   * 已完成卷原样复用不重新生成；缺失或损坏卷仅重建该卷，且重建结果须与原卷哈希一致（快照未变）。
   */
  public static ResumeResult resume(PlatformKernel kernel, PlatformStore store, ExportJob job) {
    if (job.volumeSpecs.isEmpty()) {
      ExportJob.FilePart existing = job.file("1");
      if (existing != null && existing.sha256().equals(sha256(existing.content()))) {
        return new ResumeResult(1, List.of());
      }
      WorkItem w = store.work(job.workId);
      if (w == null || !"FINALIZED".equals(w.state)) {
        throw new ApiException(
            "BASE_CHANGED",
            List.of(
                new ErrorResponse.Detail(
                    "workId", job.workId, "导出快照中的文书已不可用", job.workId)),
            "导出快照已过期，请重新发起导出");
      }
      Rendered r =
          renderOne(kernel, store, w, job.format, job.contentItem, job.exportedAt, job.range);
      ExportJob.FilePart rebuilt = toPart("1", r);
      if (existing != null && !existing.sha256().equals(rebuilt.sha256())) {
        throw new ApiException(
            "BASE_CHANGED",
            List.of(
                new ErrorResponse.Detail(
                    "sha256", job.workId, "重建分卷哈希与原始作业不一致", existing.sha256())),
            "导出快照已过期，请重新发起导出");
      }
      job.files.clear();
      job.files.add(rebuilt);
      return new ResumeResult(0, List.of("1"));
    }
    Map<String, ExportJob.FilePart> existing = new LinkedHashMap<>();
    for (ExportJob.FilePart f : job.files) {
      existing.put(f.part(), f);
    }
    TaskExportMeta meta =
        new TaskExportMeta(
            job.taskId,
            job.taskName,
            job.range,
            job.format,
            job.contentItem,
            job.gRev,
            job.pRev,
            job.rRev,
            job.finalId,
            job.exportedAt,
            new LinkedHashSet<>(job.skipped),
            job.message,
            job.guideSnapshotJson);
    List<ExportJob.FilePart> repaired = new ArrayList<>();
    int reused = 0;
    List<String> rebuiltParts = new ArrayList<>();
    int total = job.volumeSpecs.size();
    for (int i = 0; i < total; i++) {
      ExportJob.VolumeSpec spec = job.volumeSpecs.get(i);
      ExportJob.FilePart old = existing.get(spec.part());
      if (old != null
          && spec.sha256().equals(old.sha256())
          && spec.filename().equals(old.filename())
          && old.sha256().equals(sha256(old.content()))) {
        repaired.add(old);
        reused++;
        continue;
      }
      List<Rendered> rendered = new ArrayList<>();
      for (int j = 0; j < spec.workIds().size(); j++) {
        WorkItem w = store.work(spec.workIds().get(j));
        if (w == null || !"FINALIZED".equals(w.state)) {
          throw new ApiException(
              "BASE_CHANGED",
              List.of(
                  new ErrorResponse.Detail(
                      "workId",
                      job.workId,
                      "导出快照中的文书已不可用",
                      spec.workIds().get(j))),
              "导出快照已过期，请重新发起导出");
        }
        Rendered r =
            renderOne(kernel, store, w, job.format, job.contentItem, job.exportedAt, job.range);
        rendered.add(withFilename(r, spec.fileNames().get(j)));
      }
      byte[] content = buildVolumeZip(kernel, meta, rendered, i + 1, total);
      String builtSha = sha256(content);
      if (!spec.sha256().equals(builtSha)) {
        throw new ApiException(
            "BASE_CHANGED",
            List.of(
                new ErrorResponse.Detail(
                    "sha256",
                    job.workId,
                    "重建分卷哈希与原始作业不一致，导出快照可能已过期",
                    spec.sha256())),
            "导出快照已过期，请重新发起导出");
      }
      repaired.add(
          new ExportJob.FilePart(spec.part(), spec.filename(), "application/zip", content, builtSha));
      rebuiltParts.add(spec.part());
    }
    job.files.clear();
    job.files.addAll(repaired);
    return new ResumeResult(reused, rebuiltParts);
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
    validateSourceAndQuotes(work, binding, frozen, elements);
    // EX-A5 先于图示装配：绑定来源异常按导出契约报 422，不改变既有错误分量
    RenderInputProjection.Snapshot snapshot = GraphBridge.snapshot(kernel, store, work);
    String sourceText = binding.text == null ? "" : binding.text;
    FinalSnapshot finalSnapshot = store.finalSnapshot(work.finalId);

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
                          task,
                          binding,
                          frozen,
                          elements,
                          relations,
                          finalSnapshot,
                          input,
                          title,
                          sourceText,
                          exportedAt,
                          range,
                          contentItem,
                          caseNo))
                  .getBytes(StandardCharsets.UTF_8);
          case "CSV" ->
              renderCsv(
                  elements,
                  sourceText,
                  work,
                  caseNo,
                  exportedAt,
                  range,
                  contentItem);
          case "SVG" -> renderSvg(kernel, input, layout(input), snapshot, exportedAt);
          case "PNG" -> renderPng(kernel, input, layout(input), snapshot, exportedAt);
          case "PDF" ->
              renderPdf(work, snapshot, elements, sourceText, relations, exportedAt, range);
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

  /**
   * EX-A5（export-spec.json）：导出前核验原文来源版本（绑定与工作项/冻结快照一致）、每个要素的
   * UTF-16 半开区间与切片哈希（quoteHash）；异常时以 422 VALIDATION_FAILED 阻止交付并定位要素。
   */
  private static void validateSourceAndQuotes(
      WorkItem work,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen,
      List<PropositionElement> elements) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    if (binding == null) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 缺少命题工作区绑定，无法核验原文来源版本", "PropositionBinding"));
      throw new ApiException("VALIDATION_FAILED", details, "导出完整性校验未通过（EX-A5）");
    }
    if (!Objects.equals(work.id, binding.workId)) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 workId 与工作项不一致", work.id));
    }
    if (!Objects.equals(binding.taskId, work.taskId)
        || !Objects.equals(binding.taskId, frozen.taskId())) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 taskId 与工作项/冻结快照不一致", work.taskId));
    }
    if (!Objects.equals(binding.docId, work.docId)) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 docId 与工作项不一致", work.docId));
    }
    if (!Objects.equals(binding.dRev, work.dRev)
        || !Objects.equals(binding.dRev, frozen.dRev())) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 dRev 与工作项/冻结快照不一致", work.dRev));
    }
    if (!Objects.equals(binding.gRev, work.gRev)
        || !Objects.equals(binding.gRev, frozen.gRev())) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 gRev 与工作项/冻结快照不一致", work.gRev));
    }
    if (!Objects.equals(binding.cRev, frozen.cRev())) {
      details.add(
          new ErrorResponse.Detail(
              "source", work.id, "EX-A5 来源版本不一致：绑定 cRev 与冻结快照不一致", frozen.cRev()));
    }
    String text = binding.text == null ? "" : binding.text;
    for (PropositionElement e : elements) {
      String id = e.elementId();
      if (e.start16() < 0 || e.end16() <= e.start16() || e.end16() > text.length()) {
        details.add(
            new ErrorResponse.Detail(
                "quote",
                id,
                "EX-A5 要素 " + id + " 原文区间越界或为空：[" + e.start16() + "," + e.end16()
                    + ") 不在原文长度 " + text.length() + " 内",
                "0 <= start16 < end16 <= " + text.length()));
        continue;
      }
      if (cutsSurrogate(text, e.start16()) || cutsSurrogate(text, e.end16())) {
        details.add(
            new ErrorResponse.Detail(
                "quote",
                id,
                "EX-A5 要素 " + id + " 原文区间截断 UTF-16 代理对",
                "区间边界不得落在代理对中间"));
        continue;
      }
      String expected = PropositionWorkspace.hash(text.substring(e.start16(), e.end16()));
      if (!expected.equals(e.quoteHash())) {
        details.add(
            new ErrorResponse.Detail(
                "quote",
                id,
                "EX-A5 要素 " + id + " 切片哈希与冻结 quoteHash 不一致",
                e.quoteHash()));
      }
    }
    if (!details.isEmpty()) {
      throw new ApiException("VALIDATION_FAILED", details, "导出完整性校验未通过（EX-A5）");
    }
  }

  private static boolean cutsSurrogate(String text, int offset) {
    return offset > 0
        && offset < text.length()
        && Character.isHighSurrogate(text.charAt(offset - 1))
        && Character.isLowSurrogate(text.charAt(offset));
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
      Task task,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen,
      List<PropositionElement> elements,
      List<StoredRelation> relations,
      FinalSnapshot finalSnapshot,
      RenderInput input,
      String title,
      String sourceText,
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
      m.put("quote", sourceText.substring(e.start16(), e.end16()));
      List<String> flags = new ArrayList<>(e.flags());
      flags.sort(Comparator.naturalOrder());
      m.put("flags", flags);
      Map<String, Object> sourceRefs = new LinkedHashMap<>();
      sourceRefs.put("fromSubmissionIds", new ArrayList<>(e.sourceSubmissionIds()));
      sourceRefs.put("fromElementIds", List.of());
      m.put("sourceRefs", sourceRefs);
      elementList.add(m);
    }
    List<StoredRelation> ordered = new ArrayList<>(relations);
    ordered.sort(
        Comparator.comparingInt((StoredRelation r) -> r.seq)
            .thenComparing(r -> r.relationId == null ? "" : r.relationId));
    List<Map<String, Object>> relationList = new ArrayList<>();
    for (StoredRelation r : ordered) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("relationId", r.relationId);
      m.put("seq", r.seq);
      m.put("kind", r.kind);
      m.put("pRev", r.pRev);
      m.put("expression", r.expression);
      List<Map<String, Object>> operands = new ArrayList<>();
      List<String> nested = new ArrayList<>();
      for (StoredRelation.Operand op : r.operands) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("role", op.role());
        o.put("kind", op.kind());
        o.put("id", op.id());
        o.put("ordinal", op.ordinal());
        operands.add(o);
        if ("RELATION".equals(op.kind())) {
          nested.add(op.id());
        }
      }
      m.put("operands", operands);
      m.put("nestedRefs", nested);
      List<Map<String, Object>> warnings = new ArrayList<>();
      for (StoredRelation.Warning w : r.warnings) {
        Map<String, Object> wm = new LinkedHashMap<>();
        wm.put("code", w.code());
        wm.put("message", w.message());
        warnings.add(wm);
      }
      m.put("warnings", warnings);
      if (r.exceptionReason != null) {
        m.put("exceptionReason", r.exceptionReason);
      }
      if (r.confirmationReason != null) {
        m.put("confirmationReason", r.confirmationReason);
      }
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
    body.put("contentItem", contentItem);
    body.put("meta", meta);
    body.put("elements", elementList);
    body.put("relations", relationList);
    body.put("files", List.of());

    switch (contentItem) {
      case "PROPOSITION_DATA" -> {
        body.put("artifact", "PROPOSITION_ROUND");
        body.put("source", sourceSection(work, binding, frozen, sourceText));
        body.put("propositionRound", propositionRound(frozen));
        body.put("propositionDecision", propositionDecision(frozen));
      }
      case "RELATION_DATA" -> {
        body.put("artifact", "RELATION_ROUND");
        body.put("relationRound", relationRound(work, finalSnapshot));
        body.put("relationDecision", relationDecision(work, finalSnapshot));
      }
      case "MERGED_RESULT" -> {
        body.put("artifact", "MERGED_RESULT");
        body.put("document", documentSection(work, frozen, title, caseNo, sourceText));
        body.put("guide", guideSection(work, task, binding, frozen));
        body.put("cut", cutSection(work, binding, frozen));
        body.put("versions", versionsSection(work, frozen));
        body.put("propositionRound", propositionRound(frozen));
        body.put("propositionDecision", propositionDecision(frozen));
        body.put("relationRound", relationRound(work, finalSnapshot));
        body.put("relationDecision", relationDecision(work, finalSnapshot));
        body.put("finalSnapshot", finalSnapshotSection(work, finalSnapshot));
      }
      case "DIAGRAM" -> {
        body.put("artifact", "DIAGRAM");
        body.put("diagram", diagramSection(work, input, exportedAt));
      }
      default -> throw new IllegalStateException("未支持 JSON 内容项：" + contentItem);
    }
    return body;
  }

  private static Map<String, Object> sourceSection(
      WorkItem work,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen,
      String sourceText) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("workId", work.id);
    m.put("taskId", work.taskId);
    m.put("docId", work.docId);
    m.put("dRev", frozen.dRev());
    m.put("gRev", frozen.gRev());
    m.put("cRev", frozen.cRev());
    m.put("textLength", sourceText.length());
    m.put("participantIds", new ArrayList<>(frozen.participantIds()));
    m.put("sourceSubmissionIds", new ArrayList<>(frozen.sourceSubmissionIds()));
    return m;
  }

  private static Map<String, Object> propositionRound(PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("artifact", "PROPOSITION_ROUND");
    m.put("pRev", frozen.pRev());
    m.put("workId", frozen.workId());
    m.put("taskId", frozen.taskId());
    m.put("dRev", frozen.dRev());
    m.put("gRev", frozen.gRev());
    m.put("cRev", frozen.cRev());
    m.put("sequence", frozen.sequence());
    m.put("status", frozen.status());
    m.put("schemaVersion", frozen.schemaVersion());
    m.put("frozenAt", frozen.frozenAt());
    m.put("adjudicatorId", frozen.adjudicatorId());
    m.put("participantIds", new ArrayList<>(frozen.participantIds()));
    m.put("sourceSubmissionIds", new ArrayList<>(frozen.sourceSubmissionIds()));
    m.put("decisionId", frozen.decisionId());
    m.put("reason", frozen.reason());
    m.put("guideClauses", new ArrayList<>(frozen.guideClauses()));
    m.put("labelCounts", new TreeMap<>(frozen.labelCounts()));
    m.put("unmatchedRate", frozen.unmatchedRate());
    return m;
  }

  private static Map<String, Object> propositionDecision(PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("decisionId", frozen.decisionId());
    m.put("pRev", frozen.pRev());
    m.put("adjudicatorId", frozen.adjudicatorId());
    m.put("decidedAt", frozen.frozenAt());
    m.put("reason", frozen.reason());
    m.put("guideClauses", new ArrayList<>(frozen.guideClauses()));
    m.put("participantIds", new ArrayList<>(frozen.participantIds()));
    m.put("sourceSubmissionIds", new ArrayList<>(frozen.sourceSubmissionIds()));
    return m;
  }

  private static Map<String, Object> relationRound(WorkItem work, FinalSnapshot snapshot) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("artifact", "RELATION_ROUND");
    m.put("rRev", work.rRev);
    m.put("pRev", work.activePRev);
    m.put("finalId", work.finalId);
    m.put("workId", work.id);
    m.put("taskId", work.taskId);
    m.put("docId", work.docId);
    m.put("dRev", work.dRev);
    m.put("gRev", work.gRev);
    m.put("cRev", snapshot != null ? snapshot.cRev : null);
    m.put("finalizedAt", snapshot != null ? snapshot.finalizedAt : null);
    m.put("finalizedBy", snapshot != null ? snapshot.finalizedBy : null);
    m.put("submissionDigest", snapshot != null ? snapshot.submissionDigest : null);
    m.put("relationCount", snapshot != null ? snapshot.relationCount : 0);
    m.put(
        "manualConfirmationRequired",
        snapshot != null && snapshot.manualConfirmationRequired);
    m.put(
        "warnings",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.warnings));
    m.put(
        "participantIds",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.participantIds));
    m.put(
        "submitterIds",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.submitterIds));
    m.put("sourceDraftId", snapshot != null ? snapshot.sourceDraftId : null);
    return m;
  }

  private static Map<String, Object> relationDecision(WorkItem work, FinalSnapshot snapshot) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("decisionId", work.finalId);
    m.put("rRev", work.rRev);
    m.put("pRev", work.activePRev);
    m.put("finalId", work.finalId);
    m.put("adjudicatorId", snapshot != null ? snapshot.finalizedBy : null);
    m.put("decidedAt", snapshot != null ? snapshot.finalizedAt : null);
    m.put("submissionDigest", snapshot != null ? snapshot.submissionDigest : null);
    m.put("relationCount", snapshot != null ? snapshot.relationCount : 0);
    m.put(
        "manualConfirmationRequired",
        snapshot != null && snapshot.manualConfirmationRequired);
    m.put(
        "warnings",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.warnings));
    m.put(
        "participantIds",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.participantIds));
    m.put(
        "submitterIds",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.submitterIds));
    m.put("sourceDraftId", snapshot != null ? snapshot.sourceDraftId : null);
    return m;
  }

  private static Map<String, Object> documentSection(
      WorkItem work,
      PropositionWorkspace.FrozenVersion frozen,
      String title,
      String caseNo,
      String sourceText) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("docId", work.docId);
    m.put("dRev", frozen.dRev());
    m.put("caseNo", caseNo);
    m.put("title", title == null ? "" : title);
    m.put("text", sourceText);
    m.put("textLength", sourceText.length());
    return m;
  }

  private static Map<String, Object> guideSection(
      WorkItem work,
      Task task,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("gRev", frozen.gRev());
    m.put("guideRevisionId", task == null ? null : task.guideRevisionId);
    List<String> labels =
        task != null && !task.enabledLabelCodes.isEmpty()
            ? new ArrayList<>(task.enabledLabelCodes)
            : new ArrayList<>(binding.enabledLabelCodes);
    labels.sort(Comparator.naturalOrder());
    m.put("enabledLabelCodes", labels);
    m.put("guideClauses", new ArrayList<>(frozen.guideClauses()));
    return m;
  }

  private static Map<String, Object> cutSection(
      WorkItem work,
      PropositionBinding binding,
      PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("cRev", frozen.cRev());
    m.put("unifiedCutVersion", work.unifiedCutVersion);
    m.put("unifiedCutBy", work.unifiedCutBy);
    List<Map<String, Object>> units = new ArrayList<>();
    for (var interval : binding.cutUnits) {
      Map<String, Object> u = new LinkedHashMap<>();
      u.put("start16", interval.start16());
      u.put("end16", interval.end16());
      units.add(u);
    }
    m.put("units", units);
    m.put("unitCount", units.size());
    return m;
  }

  private static Map<String, Object> versionsSection(
      WorkItem work, PropositionWorkspace.FrozenVersion frozen) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("gRev", work.gRev);
    m.put("dRev", work.dRev);
    m.put("cRev", frozen.cRev());
    m.put("pRev", work.activePRev);
    m.put("rRev", work.rRev);
    m.put("finalId", work.finalId);
    return m;
  }

  private static Map<String, Object> finalSnapshotSection(
      WorkItem work, FinalSnapshot snapshot) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("finalId", work.finalId);
    m.put("workId", work.id);
    m.put("taskId", work.taskId);
    m.put("docId", work.docId);
    m.put("pRev", work.activePRev);
    m.put("rRev", work.rRev);
    m.put("gRev", work.gRev);
    m.put("dRev", work.dRev);
    m.put("cRev", snapshot != null ? snapshot.cRev : null);
    m.put("finalizedAt", snapshot != null ? snapshot.finalizedAt : null);
    m.put("finalizedBy", snapshot != null ? snapshot.finalizedBy : null);
    m.put("submissionDigest", snapshot != null ? snapshot.submissionDigest : null);
    m.put("relationCount", snapshot != null ? snapshot.relationCount : 0);
    m.put(
        "manualConfirmationRequired",
        snapshot != null && snapshot.manualConfirmationRequired);
    m.put(
        "warnings",
        snapshot == null ? List.of() : new ArrayList<>(snapshot.warnings));
    return m;
  }

  private static Map<String, Object> diagramSection(
      WorkItem work, RenderInput input, String exportedAt) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("schemaVersion", input.schemaVersion());
    Map<String, Object> meta = new LinkedHashMap<>();
    RenderInput.Meta im = input.meta();
    meta.put("workId", im.workId());
    meta.put("caseNo", im.caseNo());
    meta.put("pRev", im.pRev());
    meta.put("rRev", im.rRev());
    meta.put("finalId", im.finalId());
    meta.put("gRev", im.gRev());
    meta.put("dRev", im.dRev());
    meta.put("exportReady", im.exportReady());
    meta.put("preview", im.preview());
    meta.put("generatedAt", im.generatedAt() == null ? exportedAt : im.generatedAt());
    m.put("meta", meta);
    m.put("view", input.view() == null ? null : input.view().name());
    List<Map<String, Object>> nodes = new ArrayList<>();
    for (RenderInput.Node n : input.nodes()) {
      Map<String, Object> nm = new LinkedHashMap<>();
      nm.put("id", n.id());
      nm.put("kind", n.kind() == null ? null : n.kind().name());
      nm.put("label", n.label());
      nm.put("typeCode", n.typeCode());
      nm.put("displayNo", n.displayNo());
      nm.put("relationKind", n.relationKind() == null ? null : n.relationKind().name());
      nm.put("symbol", n.symbol());
      nm.put("expression", n.expression());
      nm.put("collapsed", n.collapsed());
      nodes.add(nm);
    }
    m.put("nodes", nodes);
    List<Map<String, Object>> edges = new ArrayList<>();
    for (RenderInput.Edge e : input.edges()) {
      Map<String, Object> em = new LinkedHashMap<>();
      em.put("id", e.id());
      em.put("from", e.from());
      em.put("to", e.to());
      em.put("role", e.role() == null ? null : e.role().name());
      em.put("ordinal", e.ordinal());
      edges.add(em);
    }
    m.put("edges", edges);
    if (input.cycle() != null) {
      m.put("cycle", new ArrayList<>(input.cycle()));
    }
    List<Map<String, Object>> warnings = new ArrayList<>();
    for (RenderInput.Warning w : input.warnings()) {
      Map<String, Object> wm = new LinkedHashMap<>();
      wm.put("code", w.code());
      wm.put("message", w.message());
      warnings.add(wm);
    }
    m.put("warnings", warnings);
    return m;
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
      String quote = text.substring(e.start16(), e.end16());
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
      RenderInputProjection.Snapshot snapshot,
      String exportedAt) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("caseNo", snapshot.caseNo());
    meta.put("gRev", snapshot.gRev());
    meta.put("pRev", input.meta().pRev());
    meta.put("rRev", input.meta().rRev());
    meta.put("finalId", input.meta().finalId());
    meta.put("dRev", snapshot.dRev());
    meta.put("exportedAt", exportedAt);
    String metaJson = xml(kernel.toJson(meta));
    ArgumentGraphSvg.Layer layer = ArgumentGraphSvg.render(input, layout);
    StringBuilder sb = new StringBuilder();
    sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"")
        .append((int) Math.ceil(layer.width()))
        .append("\" height=\"")
        .append((int) Math.ceil(layer.height()))
        .append("\" viewBox=\"0 0 ")
        .append(layer.width())
        .append(' ')
        .append(layer.height())
        .append("\">\n");
    sb.append("<metadata>").append(metaJson).append("</metadata>\n");
    sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n");
    sb.append(layer.svg());
    sb.append("</svg>\n");
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] renderPng(
      PlatformKernel kernel,
      RenderInput input,
      ArgumentGraphLayout.LayoutResult layout,
      RenderInputProjection.Snapshot snapshot,
      String exportedAt) {
    BufferedImage image = ArgumentGraphPng.render(input, layout);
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
      meta.put("exportedAt", exportedAt);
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
          ByteArrayOutputStream chunk = new ByteArrayOutputStream();
          chunk.write(keyword.getBytes(StandardCharsets.ISO_8859_1));
          chunk.write(0);
          chunk.write(0);
          chunk.write(0);
          chunk.write(0);
          chunk.write(0);
          chunk.write(text.getBytes(StandardCharsets.UTF_8));
          byte[] data = chunk.toByteArray();
          out.write((data.length >>> 24) & 0xff);
          out.write((data.length >>> 16) & 0xff);
          out.write((data.length >>> 8) & 0xff);
          out.write(data.length & 0xff);
          out.write("iTXt".getBytes(StandardCharsets.ISO_8859_1));
          out.write(data);
          CRC32 crc = new CRC32();
          crc.update("iTXt".getBytes(StandardCharsets.ISO_8859_1));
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
      List<PropositionElement> elements,
      String sourceText,
      List<StoredRelation> relations,
      String exportedAt,
      String range) {
    try {
      List<SummaryReportPdf.ElementRow> elementRows = new ArrayList<>();
      for (PropositionElement element : elements) {
        int start = Math.max(0, Math.min(element.start16(), sourceText.length()));
        int end = Math.max(start, Math.min(element.end16(), sourceText.length()));
        elementRows.add(
            new SummaryReportPdf.ElementRow(
                "p" + element.displayNo(),
                element.typeCode(),
                element.start16(),
                element.end16(),
                sourceText.substring(start, end)));
      }
      List<StoredRelation> orderedRelations = new ArrayList<>(relations);
      orderedRelations.sort(
          Comparator.comparingInt((StoredRelation relation) -> relation.seq)
              .thenComparing(relation -> relation.relationId));
      List<SummaryReportPdf.RelationRow> relationRows = new ArrayList<>();
      for (StoredRelation relation : orderedRelations) {
        relationRows.add(
            new SummaryReportPdf.RelationRow(
                relation.relationId, relation.kind, relation.expression));
      }
      return SummaryReportPdf.render(
          snapshot.caseNo(),
          snapshot.gRev(),
          work.activePRev,
          work.rRev,
          work.finalId,
          exportedAt,
          range,
          elements.size(),
          relations.size(),
          elementRows,
          relationRows);
    } catch (IllegalArgumentException e) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "summaryReport", work.id, "汇总报告元信息超出 A4 容量或字形上限", null)),
          "汇总报告生成失败");
    } catch (IllegalStateException e) {
      throw new ApiException(
          "INTERNAL_ERROR",
          List.of(),
          "汇总报告字体或字形不可用");
    }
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

  public static String sha256Hex(byte[] data) {
    return sha256(data);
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
