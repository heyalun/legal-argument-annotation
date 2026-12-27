package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/** 导出作业（F8 / 契约 relation-render/export-spec.json）：固定工作项、版本、格式、范围与产物清单。 */
public class ExportJob {

  public record FilePart(
      String part, String filename, String contentType, byte[] content, String sha256) {}

  /** 分卷绑定清单（EX-A4 / 设计 §8.6.2）：记录本卷文书范围与固定文件名，供中断恢复定点重建。 */
  public record VolumeSpec(
      String part,
      String filename,
      List<String> workIds,
      List<String> fileNames,
      String sha256) {}

  public String guideSnapshotJson;
  public final String jobId;
  public final String workId;
  public final String taskId;
  public final String actorId;
  public final String range;
  public final String format;
  public final String contentItem;
  public final String gRev;
  public final String pRev;
  public final String rRev;
  public final String finalId;
  public final String exportedAt;
  public final boolean partial;
  public final String message;
  public final String taskName;
  public final long volumeMaxBytes;
  public final List<String> skipped = new ArrayList<>();
  public final List<FilePart> files = new ArrayList<>();
  public final List<VolumeSpec> volumeSpecs = new ArrayList<>();

  public ExportJob(
      String jobId,
      String workId,
      String taskId,
      String actorId,
      String range,
      String format,
      String contentItem,
      String gRev,
      String pRev,
      String rRev,
      String finalId,
      String exportedAt,
      boolean partial,
      String message) {
    this(
        jobId,
        workId,
        taskId,
        actorId,
        range,
        format,
        contentItem,
        gRev,
        pRev,
        rRev,
        finalId,
        exportedAt,
        partial,
        message,
        null,
        0L);
  }

  public ExportJob(
      String jobId,
      String workId,
      String taskId,
      String actorId,
      String range,
      String format,
      String contentItem,
      String gRev,
      String pRev,
      String rRev,
      String finalId,
      String exportedAt,
      boolean partial,
      String message,
      String taskName,
      long volumeMaxBytes) {
    this.jobId = jobId;
    this.workId = workId;
    this.taskId = taskId;
    this.actorId = actorId;
    this.range = range;
    this.format = format;
    this.contentItem = contentItem;
    this.gRev = gRev;
    this.pRev = pRev;
    this.rRev = rRev;
    this.finalId = finalId;
    this.exportedAt = exportedAt;
    this.partial = partial;
    this.message = message;
    this.taskName = taskName;
    this.volumeMaxBytes = volumeMaxBytes;
  }

  public FilePart file(String part) {
    for (FilePart f : files) {
      if (f.part().equals(part)) {
        return f;
      }
    }
    return null;
  }
}
