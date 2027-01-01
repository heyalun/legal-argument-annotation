package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 任务（platform v1.8；FR-F2-01~10、UC03）：草稿（DRAFT）可缺项保存，发布（T01）后置 PUBLISHED、
 * 锁定阶段一配置并为每份选入文书生成一个 PENDING_CUT 工作项。
 */
public class Task {

  public final String id;
  public String name = "";
  public String description = "";
  public String course = "";
  public String guideRevisionId;
  // Captured at publication so exports never resolve a newer revision by name.
  public String publishedGuideJson;

  public List<TaskConfigCodec.Doc> documents = new ArrayList<>();

  public List<String> enabledLabelCodes = new ArrayList<>(TaskConfigCodec.ALL_LABEL_CODES);
  public boolean cancelRequiredSubclassAcknowledged;

  public double diffThreshold = 0.10;
  public int cutToleranceChars = 2;
  public String advanceMode = "MANUAL";

  public TaskConfigCodec.Round proposition = new TaskConfigCodec.Round(List.of(), null, false);
  public TaskConfigCodec.Round relation = new TaskConfigCodec.Round(List.of(), null, false);

  /** DRAFT | PUBLISHED */
  public String status = "DRAFT";

  /** 发布时刻（UTC ISO-8601）；草稿为 null。 */
  public String publishedAt;

  /** 发布后阶段一配置锁定（不可改配置/换绑指南，人员只可增不可减，FR-F2-09）。 */
  public boolean configLocked;

  /** v1.14（FR-F16-09）：按任务归档（只读封存），默认 false；仅本任务创建者可归档/恢复。 */
  public boolean archived;

  /** 归档时刻（UTC ISO-8601）；未归档为 null。 */
  public String archivedAt;

  /** 归档操作者；未归档为 null。 */
  public String archivedBy;

  /** v1.15（FR-F16-05）：任务截止时间（可选，UTC ISO-8601）；未配置为 null。 */
  public String deadlineAt;

  /** 发布生成的工作项 ID（每份选入文书一个，(taskId, docId) 唯一）。 */
  public List<String> workIds = new ArrayList<>();

  // Included only by PlatformStateCodec. Publish a complete immutable list for concurrent readers.
  volatile List<TaskDiscussion> discussions = List.of();

  public String createdBy;

  /** 任务配置并发修订（ETag）。 */
  public long revision = 1;

  public Task(String id) {
    this.id = id;
  }

  public String etag() {
    return "\"" + revision + "\"";
  }

  /** 任务可见性：任务创建者本人，或被分配到任一有效轮次的标注员/裁定者。 */
  public boolean visibleTo(Actor actor) {
    if (actor == null) {
      return false;
    }
    if (actor.id().equals(createdBy)) {
      return true;
    }
    if (proposition.annotatorIds().contains(actor.id())
        || actor.id().equals(proposition.adjudicatorId())
        || relation.annotatorIds().contains(actor.id())
        || actor.id().equals(relation.adjudicatorId())) {
      return true;
    }
    return false;
  }

  /** 去重后的有效标注员（保留配置顺序）。 */
  public static List<String> distinct(List<String> ids) {
    Set<String> out = new LinkedHashSet<>();
    if (ids != null) {
      for (String id : ids) {
        if (id != null && !id.isBlank()) {
          out.add(id.trim());
        }
      }
    }
    return new ArrayList<>(out);
  }
}
