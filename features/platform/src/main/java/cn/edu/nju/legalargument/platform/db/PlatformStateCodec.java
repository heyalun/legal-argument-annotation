package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.FinalSnapshot;
import cn.edu.nju.legalargument.platform.kernel.PersonnelChange;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.StoredRelation;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TaskDiscussion;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.List;
import org.springframework.stereotype.Component;

/** PlatformStore 全量状态与 JSON 之间的编解码（PostgreSQL JSON 运行态快照）。 */
@Component
public final class PlatformStateCodec {

  private final ObjectMapper mapper;

  public PlatformStateCodec(ObjectMapper base) {
    ObjectMapper configured =
        (base == null ? JsonMapper.builder().findAndAddModules().build() : base.copy())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    registerMixins(configured);
    this.mapper = configured;
  }

  public String encode(PlatformStore.State state) {
    try {
      return mapper.writeValueAsString(state);
    } catch (Exception e) {
      throw new IllegalStateException("平台运行态序列化失败：" + e.getMessage(), e);
    }
  }

  public PlatformStore.State decode(String json) {
    if (json == null || json.isBlank()) {
      return null;
    }
    try {
      return mapper.readValue(json, PlatformStore.State.class);
    } catch (Exception e) {
      throw new IllegalStateException("平台运行态反序列化失败：" + e.getMessage(), e);
    }
  }

  /** 全量状态编码为 JSON 树（备份 envelope 与规范化摘要共用同一序列化口径）。 */
  public JsonNode encodeNode(PlatformStore.State state) {
    try {
      return mapper.readTree(encode(state));
    } catch (Exception e) {
      throw new IllegalStateException("平台运行态序列化失败：" + e.getMessage(), e);
    }
  }

  /** 从 JSON 树还原全量状态（备份恢复；未知字段忽略）。 */
  public PlatformStore.State decodeNode(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    try {
      return mapper.treeToValue(node, PlatformStore.State.class);
    } catch (Exception e) {
      throw new IllegalStateException("平台运行态反序列化失败：" + e.getMessage(), e);
    }
  }

  private static void registerMixins(ObjectMapper m) {
    m.addMixIn(WorkItem.class, WorkItemMixin.class);
    m.addMixIn(Task.class, TaskMixin.class);
    m.addMixIn(Draft.class, DraftMixin.class);
    m.addMixIn(PropositionBinding.class, PropositionBindingMixin.class);
    m.addMixIn(ReopenRequest.class, ReopenRequestMixin.class);
    m.addMixIn(PersonnelChange.class, PersonnelChangeMixin.class);
    m.addMixIn(StoredRelation.class, StoredRelationMixin.class);
    m.addMixIn(ExportJob.class, ExportJobMixin.class);
    m.addMixIn(FinalSnapshot.class, FinalSnapshotMixin.class);
    m.addMixIn(CompareReport.class, CompareReportMixin.class);
    m.addMixIn(AdjudicationRecord.class, AdjudicationRecordMixin.class);
    m.addMixIn(AdjudicationRecord.Target.class, TargetMixin.class);
    m.addMixIn(AdjudicationRecord.Item.class, ItemMixin.class);
    m.addMixIn(AdjudicationRecord.Issue.class, IssueMixin.class);
  }

  abstract static class WorkItemMixin {
    @JsonCreator
    WorkItemMixin(@JsonProperty("id") String id, @JsonProperty("state") String state) {}
  }

  abstract static class TaskMixin {
    @JsonProperty("discussions")
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    List<TaskDiscussion> discussions;

    @JsonCreator
    TaskMixin(@JsonProperty("id") String id) {}
  }

  abstract static class DraftMixin {
    @JsonCreator
    DraftMixin(
        @JsonProperty("id") String id,
        @JsonProperty("workId") String workId,
        @JsonProperty("ownerId") String ownerId,
        @JsonProperty("kind") String kind,
        @JsonProperty("operation") String operation) {}
  }

  abstract static class PropositionBindingMixin {
    @JsonCreator
    PropositionBindingMixin(
        @JsonProperty("workId") String workId,
        @JsonProperty("taskId") String taskId,
        @JsonProperty("docId") String docId,
        @JsonProperty("dRev") String dRev,
        @JsonProperty("gRev") String gRev,
        @JsonProperty("cRev") String cRev,
        @JsonProperty("text") String text,
        @JsonProperty("cutUnits") List<?> cutUnits,
        @JsonProperty("enabledLabelCodes") java.util.Set<String> enabledLabelCodes) {}
  }

  abstract static class ReopenRequestMixin {
    @JsonCreator
    ReopenRequestMixin(
        @JsonProperty("id") String id,
        @JsonProperty("workId") String workId,
        @JsonProperty("requestedBy") String requestedBy,
        @JsonProperty("reason") String reason,
        @JsonProperty("targetWorkId") String targetWorkId,
        @JsonProperty("originalPRev") String originalPRev,
        @JsonProperty("impactPreview") String impactPreview,
        @JsonProperty("workItemRevisionAtRequest") long workItemRevisionAtRequest) {}
  }

  abstract static class PersonnelChangeMixin {
    @JsonCreator
    PersonnelChangeMixin(
        @JsonProperty("id") String id,
        @JsonProperty("taskId") String taskId,
        @JsonProperty("workId") String workId,
        @JsonProperty("round") String round,
        @JsonProperty("beforeAnnotators") List<String> beforeAnnotators,
        @JsonProperty("afterAnnotators") List<String> afterAnnotators,
        @JsonProperty("beforeAdjudicator") String beforeAdjudicator,
        @JsonProperty("afterAdjudicator") String afterAdjudicator,
        @JsonProperty("beforeCoAssignmentAcknowledged") boolean beforeCoAssignmentAcknowledged,
        @JsonProperty("coAssignmentAcknowledged") boolean coAssignmentAcknowledged,
        @JsonProperty("actor") String actor,
        @JsonProperty("at") String at,
        @JsonProperty("reason") String reason) {}
  }

  abstract static class StoredRelationMixin {
    @JsonCreator
    StoredRelationMixin(
        @JsonProperty("relationId") String relationId,
        @JsonProperty("kind") String kind,
        @JsonProperty("pRev") String pRev,
        @JsonProperty("operands") List<StoredRelation.Operand> operands,
        @JsonProperty("expression") String expression,
        @JsonProperty("warnings") List<StoredRelation.Warning> warnings,
        @JsonProperty("exceptionReason") String exceptionReason,
        @JsonProperty("confirmationReason") String confirmationReason,
        @JsonProperty("seq") int seq) {}
  }

  abstract static class ExportJobMixin {
    @JsonCreator
    ExportJobMixin(
        @JsonProperty("jobId") String jobId,
        @JsonProperty("workId") String workId,
        @JsonProperty("taskId") String taskId,
        @JsonProperty("actorId") String actorId,
        @JsonProperty("range") String range,
        @JsonProperty("format") String format,
        @JsonProperty("contentItem") String contentItem,
        @JsonProperty("gRev") String gRev,
        @JsonProperty("pRev") String pRev,
        @JsonProperty("rRev") String rRev,
        @JsonProperty("finalId") String finalId,
        @JsonProperty("exportedAt") String exportedAt,
        @JsonProperty("partial") boolean partial,
        @JsonProperty("message") String message,
        @JsonProperty("taskName") String taskName,
        @JsonProperty("volumeMaxBytes") long volumeMaxBytes) {}
  }

  abstract static class FinalSnapshotMixin {
    @JsonCreator
    FinalSnapshotMixin(
        @JsonProperty("finalId") String finalId,
        @JsonProperty("workId") String workId,
        @JsonProperty("taskId") String taskId,
        @JsonProperty("docId") String docId,
        @JsonProperty("pRev") String pRev,
        @JsonProperty("rRev") String rRev,
        @JsonProperty("gRev") String gRev,
        @JsonProperty("dRev") String dRev,
        @JsonProperty("cRev") String cRev,
        @JsonProperty("finalizedAt") String finalizedAt,
        @JsonProperty("finalizedBy") String finalizedBy,
        @JsonProperty("submissionDigest") String submissionDigest,
        @JsonProperty("relationCount") int relationCount,
        @JsonProperty("manualConfirmationRequired") boolean manualConfirmationRequired,
        @JsonProperty("warnings") List<java.util.Map<String, Object>> warnings,
        @JsonProperty("participantIds") List<String> participantIds,
        @JsonProperty("submitterIds") List<String> submitterIds,
        @JsonProperty("sourceDraftId") String sourceDraftId,
        @JsonProperty("relations") List<StoredRelation> relations) {}
  }

  abstract static class CompareReportMixin {
    @JsonCreator
    CompareReportMixin(
        @JsonProperty("reportId") String reportId,
        @JsonProperty("workId") String workId,
        @JsonProperty("taskId") String taskId,
        @JsonProperty("docId") String docId,
        @JsonProperty("round") String round,
        @JsonProperty("dRev") String dRev,
        @JsonProperty("gRev") String gRev,
        @JsonProperty("cRev") String cRev,
        @JsonProperty("pRev") String pRev,
        @JsonProperty("algorithmVersion") String algorithmVersion,
        @JsonProperty("submissionSetDigest") String submissionSetDigest,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("createdBy") String createdBy,
        @JsonProperty("body") java.util.Map<String, Object> body) {}
  }

  abstract static class AdjudicationRecordMixin {
    @JsonCreator
    AdjudicationRecordMixin(
        @JsonProperty("id") String id,
        @JsonProperty("workId") String workId,
        @JsonProperty("round") String round,
        @JsonProperty("adjudicatorId") String adjudicatorId,
        @JsonProperty("revision") long revision,
        @JsonProperty("reportId") String reportId,
        @JsonProperty("submissionSetDigest") String submissionSetDigest,
        @JsonProperty("items") List<AdjudicationRecord.Item> items,
        @JsonProperty("difficultIssues") List<AdjudicationRecord.Issue> difficultIssues,
        @JsonProperty("savedAt") String savedAt) {}
  }

  abstract static class TargetMixin {
    @JsonCreator
    TargetMixin(
        @JsonProperty("kind") String kind,
        @JsonProperty("differenceCode") String differenceCode,
        @JsonProperty("elementId") String elementId,
        @JsonProperty("relationId") String relationId,
        @JsonProperty("signatureType") String signatureType,
        @JsonProperty("signatureOperands") List<String> signatureOperands,
        @JsonProperty("versionUserIds") List<String> versionUserIds) {}
  }

  abstract static class ItemMixin {
    @JsonCreator
    ItemMixin(
        @JsonProperty("recordId") String recordId,
        @JsonProperty("target") AdjudicationRecord.Target target,
        @JsonProperty("method") String method,
        @JsonProperty("sourceSubmissionId") String sourceSubmissionId,
        @JsonProperty("sourceUserId") String sourceUserId,
        @JsonProperty("guideClauses") List<String> guideClauses,
        @JsonProperty("reason") String reason,
        @JsonProperty("adjudicatorId") String adjudicatorId,
        @JsonProperty("decidedAt") String decidedAt) {}
  }

  abstract static class IssueMixin {
    @JsonCreator
    IssueMixin(
        @JsonProperty("issueId") String issueId,
        @JsonProperty("title") String title,
        @JsonProperty("description") String description,
        @JsonProperty("target") AdjudicationRecord.Target target,
        @JsonProperty("status") String status,
        @JsonProperty("resolution") String resolution,
        @JsonProperty("guideClauses") List<String> guideClauses,
        @JsonProperty("adjudicatorId") String adjudicatorId,
        @JsonProperty("createdAt") String createdAt,
        @JsonProperty("updatedAt") String updatedAt,
        @JsonProperty("handoverFromAdjudicatorId") String handoverFromAdjudicatorId,
        @JsonProperty("handoverFromRecordId") String handoverFromRecordId) {}
  }
}
