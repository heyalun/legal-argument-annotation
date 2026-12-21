package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/** 导出作业（F8 / 契约 relation-render/export-spec.json）：固定工作项、版本、格式、范围与产物清单。 */
public class ExportJob {

  public record FilePart(
      String part, String filename, String contentType, byte[] content, String sha256) {}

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
  public final List<String> skipped = new ArrayList<>();
  public final List<FilePart> files = new ArrayList<>();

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
