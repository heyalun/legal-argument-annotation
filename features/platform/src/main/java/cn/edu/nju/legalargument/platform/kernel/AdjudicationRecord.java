package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 逐条裁定认定记录（v1.24；FR-F5-05/06/12/13、FR-F7-07/13、ADJ-01~04/07）：
 * 命题轮与关系轮共用，按「工作项 + 轮次 + 裁定者」保存一份可自动保存的认定草稿。
 * 每次保存整份替换为不可变新记录；冻结/定稿后只读，历史记录保留回读。
 */
public final class AdjudicationRecord {

  public final String id;
  public final String workId;
  public final String round;
  public final String adjudicatorId;
  public final long revision;
  public final String reportId;
  public final String submissionSetDigest;
  public final List<Item> items;
  public final List<Issue> difficultIssues;
  public final String savedAt;

  public AdjudicationRecord(
      String id,
      String workId,
      String round,
      String adjudicatorId,
      long revision,
      String reportId,
      String submissionSetDigest,
      List<Item> items,
      List<Issue> difficultIssues,
      String savedAt) {
    this.id = id;
    this.workId = workId;
    this.round = round;
    this.adjudicatorId = adjudicatorId;
    this.revision = revision;
    this.reportId = reportId;
    this.submissionSetDigest = submissionSetDigest;
    this.items = List.copyOf(items);
    this.difficultIssues = List.copyOf(difficultIssues);
    this.savedAt = savedAt;
  }

  public String etag() {
    return "\"" + revision + "\"";
  }

  public int openDifficultIssueCount() {
    int count = 0;
    for (Issue issue : difficultIssues) {
      if ("OPEN".equals(issue.status)) {
        count++;
      }
    }
    return count;
  }

  public Map<String, Object> view() {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("recordId", id);
    view.put("workId", workId);
    view.put("round", round);
    view.put("adjudicatorId", adjudicatorId);
    view.put("exists", true);
    view.put("revision", revision);
    view.put("etag", etag());
    view.put("reportId", reportId);
    view.put("submissionSetDigest", submissionSetDigest);
    List<Map<String, Object>> itemViews = new ArrayList<>();
    for (Item item : items) {
      itemViews.add(item.view());
    }
    view.put("items", itemViews);
    List<Map<String, Object>> issueViews = new ArrayList<>();
    for (Issue issue : difficultIssues) {
      issueViews.add(issue.view());
    }
    view.put("difficultIssues", issueViews);
    view.put("itemCount", items.size());
    view.put("difficultIssueCount", difficultIssues.size());
    view.put("openDifficultIssueCount", openDifficultIssueCount());
    view.put("savedAt", savedAt);
    return view;
  }

  public Map<String, Object> summary() {
    Map<String, Object> summary = new LinkedHashMap<>();
    summary.put("recordId", id);
    summary.put("round", round);
    summary.put("reportId", reportId);
    summary.put("submissionSetDigest", submissionSetDigest);
    summary.put("revision", revision);
    summary.put("itemCount", items.size());
    summary.put("difficultIssueCount", difficultIssues.size());
    summary.put("openDifficultIssueCount", openDifficultIssueCount());
    List<String> openIssueIds = new ArrayList<>();
    List<String> handoverIssueIds = new ArrayList<>();
    for (Issue issue : difficultIssues) {
      if ("OPEN".equals(issue.status)) {
        openIssueIds.add(issue.issueId);
      }
      if (issue.handoverFromAdjudicatorId != null) {
        handoverIssueIds.add(issue.issueId + "<-" + issue.handoverFromAdjudicatorId);
      }
    }
    summary.put("openIssueIds", openIssueIds);
    summary.put("handoverIssueIds", handoverIssueIds);
    return summary;
  }

  public String signature() {
    StringBuilder sb = new StringBuilder();
    sb.append(id)
        .append('|')
        .append(workId)
        .append('|')
        .append(round)
        .append('|')
        .append(adjudicatorId)
        .append('|')
        .append(revision)
        .append('|')
        .append(reportId)
        .append('|')
        .append(submissionSetDigest)
        .append('|')
        .append(savedAt)
        .append("|items=");
    for (Item item : items) {
      sb.append(item.signature()).append(';');
    }
    sb.append("|issues=");
    for (Issue issue : difficultIssues) {
      sb.append(issue.signature()).append(';');
    }
    return sb.toString();
  }

  /** 差异/疑难的定位目标（命题轮 ELEMENT，关系轮 RELATION）。 */
  public static final class Target {
    public final String kind;
    public final String differenceCode;
    public final String elementId;
    public final String relationId;
    public final String signatureType;
    public final List<String> signatureOperands;
    public final List<String> versionUserIds;

    public Target(
        String kind,
        String differenceCode,
        String elementId,
        String relationId,
        String signatureType,
        List<String> signatureOperands,
        List<String> versionUserIds) {
      this.kind = kind;
      this.differenceCode = differenceCode;
      this.elementId = elementId;
      this.relationId = relationId;
      this.signatureType = signatureType;
      this.signatureOperands =
          signatureOperands == null ? List.of() : List.copyOf(signatureOperands);
      this.versionUserIds = versionUserIds == null ? List.of() : List.copyOf(versionUserIds);
    }

    public Map<String, Object> signatureView() {
      if (signatureType == null) {
        return null;
      }
      Map<String, Object> signature = new LinkedHashMap<>();
      signature.put("type", signatureType);
      signature.put("operands", new ArrayList<>(signatureOperands));
      return signature;
    }

    public void putView(Map<String, Object> view) {
      view.put("targetKind", kind);
      view.put("differenceCode", differenceCode);
      view.put("elementId", elementId);
      view.put("relationId", relationId);
      view.put("signature", signatureView());
      view.put("versionUserIds", new ArrayList<>(versionUserIds));
    }

    public String signature() {
      return kind
          + "|"
          + differenceCode
          + "|"
          + (elementId == null ? "" : elementId)
          + "|"
          + (relationId == null ? "" : relationId)
          + "|"
          + (signatureType == null ? "" : signatureType)
          + "|"
          + signatureOperands
          + "|"
          + versionUserIds;
    }
  }

  /** 单条差异认定（方式、来源提交、裁定者、时间、指南条款与理由）。 */
  public static final class Item {
    public final String recordId;
    public final Target target;
    public final String method;
    public final String sourceSubmissionId;
    public final String sourceUserId;
    public final List<String> guideClauses;
    public final String reason;
    public final String adjudicatorId;
    public final String decidedAt;

    public Item(
        String recordId,
        Target target,
        String method,
        String sourceSubmissionId,
        String sourceUserId,
        List<String> guideClauses,
        String reason,
        String adjudicatorId,
        String decidedAt) {
      this.recordId = recordId;
      this.target = target;
      this.method = method;
      this.sourceSubmissionId = sourceSubmissionId;
      this.sourceUserId = sourceUserId;
      this.guideClauses = List.copyOf(guideClauses);
      this.reason = reason;
      this.adjudicatorId = adjudicatorId;
      this.decidedAt = decidedAt;
    }

    public Map<String, Object> view() {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("recordId", recordId);
      target.putView(view);
      view.put("method", method);
      view.put("sourceSubmissionId", sourceSubmissionId);
      view.put("sourceUserId", sourceUserId);
      view.put("guideClauses", new ArrayList<>(guideClauses));
      view.put("reason", reason);
      view.put("adjudicatorId", adjudicatorId);
      view.put("decidedAt", decidedAt);
      return view;
    }

    public String signature() {
      return recordId
          + "#"
          + target.signature()
          + "#"
          + method
          + "#"
          + (sourceSubmissionId == null ? "" : sourceSubmissionId)
          + "#"
          + (sourceUserId == null ? "" : sourceUserId)
          + "#"
          + guideClauses
          + "#"
          + reason
          + "#"
          + adjudicatorId
          + "#"
          + decidedAt;
    }
  }

  /** 疑难问题条目（登记专家裁决；OPEN 不当作已决，不视为已认定）。 */
  public static final class Issue {
    public final String issueId;
    public final String title;
    public final String description;
    public final Target target;
    public final String status;
    public final String resolution;
    public final List<String> guideClauses;
    public final String adjudicatorId;
    public final String createdAt;
    public final String updatedAt;
    public final String handoverFromAdjudicatorId;
    public final String handoverFromRecordId;

    public Issue(
        String issueId,
        String title,
        String description,
        Target target,
        String status,
        String resolution,
        List<String> guideClauses,
        String adjudicatorId,
        String createdAt,
        String updatedAt,
        String handoverFromAdjudicatorId,
        String handoverFromRecordId) {
      this.issueId = issueId;
      this.title = title;
      this.description = description;
      this.target = target;
      this.status = status;
      this.resolution = resolution;
      this.guideClauses = guideClauses == null ? List.of() : List.copyOf(guideClauses);
      this.adjudicatorId = adjudicatorId;
      this.createdAt = createdAt;
      this.updatedAt = updatedAt;
      this.handoverFromAdjudicatorId = handoverFromAdjudicatorId;
      this.handoverFromRecordId = handoverFromRecordId;
    }

    public Map<String, Object> view() {
      Map<String, Object> view = new LinkedHashMap<>();
      view.put("issueId", issueId);
      view.put("title", title);
      view.put("description", description);
      target.putView(view);
      view.put("status", status);
      view.put("resolution", resolution);
      view.put("guideClauses", new ArrayList<>(guideClauses));
      view.put("adjudicatorId", adjudicatorId);
      view.put("createdAt", createdAt);
      view.put("updatedAt", updatedAt);
      view.put("handoverFromAdjudicatorId", handoverFromAdjudicatorId);
      view.put("handoverFromRecordId", handoverFromRecordId);
      return view;
    }

    public String signature() {
      return issueId
          + "#"
          + title
          + "#"
          + description
          + "#"
          + target.signature()
          + "#"
          + status
          + "#"
          + (resolution == null ? "" : resolution)
          + "#"
          + guideClauses
          + "#"
          + adjudicatorId
          + "#"
          + createdAt
          + "#"
          + updatedAt
          + "#"
          + (handoverFromAdjudicatorId == null ? "" : handoverFromAdjudicatorId)
          + "#"
          + (handoverFromRecordId == null ? "" : handoverFromRecordId);
    }
  }
}
