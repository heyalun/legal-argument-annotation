package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.PropositionSnapshotGuard;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 逐条裁定认定记录入口（v1.24；FR-F5-05/06/12/13、FR-F7-07/13、ADJ-01~04/07）：
 * 命题轮与关系轮共用，按轮次复用 ADJUDICATE_PROPOSITION / ADJUDICATE_RELATION 权限；
 * GET 只读回读，PUT 自动保存整份认定草稿（引用当前有效正式比对报告、真实来源提交 ID、零副作用、幂等与 If-Match）。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformAdjudicationController {

  private static final Set<String> PROPOSITION_CODES =
      Set.of(
          "LABEL_MISMATCH",
          "BOUNDARY_MISMATCH",
          "ORDER_OR_OWNERSHIP_MISMATCH",
          "UNMATCHED_ELEMENT");
  private static final Set<String> RELATION_CODES =
      Set.of(
          "RELATION_TYPE_MISMATCH",
          "DIRECTION_OR_TARGET_MISMATCH",
          "RELATION_MISSING_OR_EXTRA");
  private static final Set<String> RELATION_SIGNATURE_TYPES = Set.of("S", "A", "J", "M", "I");

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final ObjectMapper mapper;

  public PlatformAdjudicationController(
      PlatformKernel kernel, PlatformStore store, ObjectMapper mapper) {
    this.kernel = kernel;
    this.store = store;
    this.mapper = mapper;
  }

  @GetMapping("/works/{workId}/adjudication-records/{round}")
  public ResponseEntity<?> getRecord(
      @PathVariable String workId,
      @PathVariable("round") String roundPath,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String round = normalizeRound(roundPath, workId);
    kernel.requireWriteScope(actor, work, operationOf(round));
    AdjudicationRecord record = store.adjudicationRecord(workId, round, actor.id());
    Map<String, Object> view =
        record == null ? emptyView(workId, round, actor.id()) : new LinkedHashMap<>(record.view());
    view.put("handoverOpenIssues", handoverOpenIssues(workId, round, actor.id()));
    return kernel.jsonOk(view);
  }

  @PutMapping("/works/{workId}/adjudication-records/{round}")
  public ResponseEntity<?> saveRecord(
      @PathVariable String workId,
      @PathVariable("round") String roundPath,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String round = normalizeRound(roundPath, workId);
    String action = "SAVE_ADJUDICATION_RECORD";
    String requestHash = RequestHasher.hash("PUT", request.getRequestURI(), rawBody);
    synchronized (store.adjudicationRecordLock()) {
      Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireWriteScope(actor, work, operationOf(round));
      kernel.requireNotArchived(work);
      String roundZh = "PROPOSITION".equals(round) ? "命题轮" : "关系轮";
      if ("PROPOSITION".equals(round)) {
        if (!"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
          throw kernel.rejectStage(
              work,
              "工作项处于待命题裁定状态且命题集未冻结",
              "等待全部有效命题标注员提交并进入待命题裁定后再保存认定记录");
        }
      } else {
        if (!"PENDING_RELATION_ADJUDICATION".equals(work.state)) {
          throw kernel.rejectStage(
              work,
              "工作项处于待关系裁定状态且关系集未定稿",
              "等待全部有效关系标注员提交并进入待关系裁定后再保存认定记录");
        }
        PropositionBinding binding =
            PropositionSnapshotGuard.requireBinding(
                kernel, work, "保存关系裁定认定记录", "完成命题冻结并进入关系裁定后再保存认定记录");
        PropositionSnapshotGuard.requireActiveFrozen(work, binding);
      }

      AdjudicationRecord existing = store.adjudicationRecord(workId, round, actor.id());
      kernel.requireIfMatch(ifMatch, existing == null ? "\"0\"" : existing.etag());
      JsonNode payload = kernel.validatePayload(rawBody);
      if (payload == null || !payload.isObject()) {
        throw invalidOperand("body", workId, "请求体应为 JSON 对象", "object");
      }
      String reportId = requiredText(payload, "reportId", "reportId", workId);
      CompareReport report = store.compareReport(reportId);
      if (report == null
          || !Objects.equals(report.workId, work.id)
          || !Objects.equals(report.round, round)) {
        throw validationFailed(
            "reportId",
            workId,
            "认定记录必须引用本工作项本轮的正式比对报告（" + reportId + "）",
            "先保存本工作项本轮正式比对报告（POST /works/" + work.id + "/" + routeRound(round) + "-compare-reports）");
      }
      if (!CompareBridge.reportCurrent(kernel, store, work, report)) {
        throw new ApiException(
            "BASE_CHANGED",
            List.of(
                new ErrorResponse.Detail(
                    "reportId",
                    reportId,
                    "引用的正式比对报告已不是当前有效报告（提交集合、版本或状态已变化），需重新比对并引用最新报告",
                    "当前有效报告")),
            "引用的正式比对报告已过期（提交集合或版本已变化），请重新比对并引用最新报告。");
      }

      ReportInfo info = reportInfo(report);
      String now = Instant.now().toString();
      List<ErrorResponse.Detail> errors = new ArrayList<>();
      List<ParsedItem> parsedItems =
          parseItems(payload, workId, round, existing, info, actor.id(), errors);
      List<ParsedIssue> parsedIssues =
          parseIssues(payload, workId, round, existing, info, actor.id(), now, errors);
      if (!errors.isEmpty()) {
        throw new ApiException(
            "VALIDATION_FAILED",
            errors,
            "裁定认定记录校验失败（" + errors.size() + " 项）：" + errors.get(0).reason());
      }

      List<AdjudicationRecord.Item> items = new ArrayList<>();
      for (ParsedItem parsed : parsedItems) {
        String recordId = parsed.recordId != null ? parsed.recordId : store.nextId("adj");
        items.add(
            new AdjudicationRecord.Item(
                recordId,
                parsed.target,
                parsed.method,
                parsed.sourceSubmissionId,
                parsed.sourceUserId,
                parsed.guideClauses,
                parsed.reason,
                actor.id(),
                now));
      }
      List<AdjudicationRecord.Issue> issues = new ArrayList<>();
      int handoverCount = 0;
      for (ParsedIssue parsed : parsedIssues) {
        String issueId = parsed.issueId != null ? parsed.issueId : store.nextId("adjq");
        String createdAt =
            parsed.existing != null && parsed.existing.createdAt != null
                ? parsed.existing.createdAt
                : now;
        if (parsed.handoverFromAdjudicatorId != null) {
          handoverCount++;
        }
        issues.add(
            new AdjudicationRecord.Issue(
                issueId,
                parsed.title,
                parsed.description,
                parsed.target,
                parsed.status,
                parsed.resolution,
                parsed.guideClauses,
                actor.id(),
                createdAt,
                now,
                parsed.handoverFromAdjudicatorId,
                parsed.handoverFromRecordId));
      }
      AdjudicationRecord next =
          new AdjudicationRecord(
              existing == null ? store.nextId("adr") : existing.id,
              workId,
              round,
              actor.id(),
              existing == null ? 1 : existing.revision + 1,
              report.reportId,
              report.submissionSetDigest,
              items,
              issues,
              now);
      store.putAdjudicationRecord(next);
      Map<String, Object> resp = new LinkedHashMap<>(next.view());
      resp.put("handoverOpenIssues", handoverOpenIssues(workId, round, actor.id()));
      kernel.recordAudit(
          actor,
          action,
          workId,
          "保存"
              + roundZh
              + "裁定认定记录（ADJ-02/ADJ-03）"
              + (handoverCount > 0 ? "，承接既有未决疑难 " + handoverCount + " 条" : ""),
          "OTHER",
          existing == null ? null : existing.summary(),
          next.summary());
      kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, next.revision);
      return kernel.jsonOk(resp);
    }
  }

  private List<ParsedItem> parseItems(
      JsonNode payload,
      String workId,
      String round,
      AdjudicationRecord existing,
      ReportInfo info,
      String actorId,
      List<ErrorResponse.Detail> errors) {
    List<ParsedItem> out = new ArrayList<>();
    JsonNode itemsNode = payload.get("items");
    if (itemsNode == null || itemsNode.isNull()) {
      return out;
    }
    if (!itemsNode.isArray()) {
      throw invalidOperand("items", workId, "items 应为数组", "array");
    }
    Set<String> existingIds = new LinkedHashSet<>();
    if (existing != null) {
      for (AdjudicationRecord.Item item : existing.items) {
        existingIds.add(item.recordId);
      }
    }
    Set<String> seenRecordIds = new HashSet<>();
    String expectedKind = "PROPOSITION".equals(round) ? "ELEMENT" : "RELATION";
    for (int i = 0; i < itemsNode.size(); i++) {
      JsonNode node = itemsNode.get(i);
      String path = "items[" + i + "]";
      if (node == null || !node.isObject()) {
        throw invalidOperand(path, workId, "认定条目应为对象", "object");
      }
      String recordId = optionalText(node, "recordId", path + ".recordId", workId);
      if (recordId != null) {
        if (!existingIds.contains(recordId)) {
          errors.add(
              new ErrorResponse.Detail(
                  path + ".recordId",
                  workId,
                  "只能沿用已有认定记录 ID，新记录请省略 recordId",
                  "已有 recordId"));
        } else if (!seenRecordIds.add(recordId)) {
          errors.add(
              new ErrorResponse.Detail(
                  path + ".recordId", workId, "recordId 在同一次保存中重复", "唯一 recordId"));
        }
      }
      AdjudicationRecord.Target target = parseTarget(node, path, workId, expectedKind);
      validateTarget(target, path, workId, info, actorId, errors);
      String method = requiredText(node, "method", path + ".method", workId);
      if (!"ADOPT_ANNOTATOR".equals(method) && !"REDRAW".equals(method)) {
        throw invalidOperand(
            path + ".method",
            workId,
            "认定方式只允许 ADOPT_ANNOTATOR 或 REDRAW",
            "ADOPT_ANNOTATOR|REDRAW");
      }
      String sourceSubmissionId =
          optionalText(node, "sourceSubmissionId", path + ".sourceSubmissionId", workId);
      String sourceUserId = null;
      if ("ADOPT_ANNOTATOR".equals(method)) {
        if (sourceSubmissionId == null) {
          errors.add(
              new ErrorResponse.Detail(
                  path + ".sourceSubmissionId",
                  workId,
                  "认可标注员必须提供来源提交 ID（ADOPT_ANNOTATOR，来源须为当前报告中已提交草稿的真实 submissionId）",
                  "已提交草稿 submissionId"));
        } else {
          VersionInfo sourceVersion = info.versionBySubmissionId.get(sourceSubmissionId);
          if (sourceVersion == null) {
            errors.add(
                new ErrorResponse.Detail(
                    path + ".sourceSubmissionId",
                    workId,
                    "来源提交 ID 须为当前正式比对报告中已提交草稿的真实 submissionId",
                    "当前报告 versions[].submissionId"));
          } else {
            sourceUserId = sourceVersion.userId;
            if (!containsTarget(sourceVersion, target)) {
              errors.add(
                  new ErrorResponse.Detail(
                      path + ".sourceSubmissionId",
                      workId,
                      "来源提交中不存在该目标要素/关系，不能认可该标注员",
                      "来源版本包含目标 " + targetLabel(target)));
            }
            if (!isActualDifferenceParticipant(info, target, sourceUserId)) {
              errors.add(
                  new ErrorResponse.Detail(
                      path + ".sourceSubmissionId",
                      workId,
                      "来源标注员须为该目标实际差异的参与版本作者",
                      "报告实际差异参与版本"));
            }
            if (!target.versionUserIds.isEmpty()
                && !target.versionUserIds.contains(sourceUserId)) {
              errors.add(
                  new ErrorResponse.Detail(
                      path + ".sourceSubmissionId",
                      workId,
                      "来源标注员须位于 versionUserIds 定位范围内",
                      target.versionUserIds.toString()));
            }
            if (actorId.equals(sourceUserId)) {
              errors.add(
                  new ErrorResponse.Detail(
                      path + ".sourceSubmissionId",
                      workId,
                      "兼任同轮标注员的裁定者须回避本人提交涉及的争议项（ADJ-04/FR-F2-08）",
                      "由替代裁定者认定本人提交"));
            }
          }
        }
      } else if (sourceSubmissionId != null) {
        errors.add(
            new ErrorResponse.Detail(
                path + ".sourceSubmissionId",
                workId,
                "自行重标不回写个人提交，不得携带 sourceSubmissionId（ADJ-02）",
                "null 或缺省"));
      }
      List<String> guideClauses =
          stringArray(
              node,
              "guideClauses",
              path,
              workId,
              true,
              errors,
              "认定记录须至少记录一条非空指南条款（ADJ-02/FZ-09）");
      String reason = optionalText(node, "reason", path + ".reason", workId);
      if (reason == null) {
        errors.add(
            new ErrorResponse.Detail(path + ".reason", workId, "认定记录须填写裁定理由（FZ-09）", "非空理由"));
      }
      out.add(
          new ParsedItem(
              recordId, target, method, sourceSubmissionId, sourceUserId, guideClauses, reason));
    }
    return out;
  }

  private List<ParsedIssue> parseIssues(
      JsonNode payload,
      String workId,
      String round,
      AdjudicationRecord existing,
      ReportInfo info,
      String actorId,
      String now,
      List<ErrorResponse.Detail> errors) {
    List<ParsedIssue> out = new ArrayList<>();
    JsonNode issuesNode = payload.get("difficultIssues");
    Map<String, AdjudicationRecord.Issue> existingById = new LinkedHashMap<>();
    if (existing != null) {
      for (AdjudicationRecord.Issue issue : existing.difficultIssues) {
        existingById.put(issue.issueId, issue);
      }
    }
    Map<String, IssueOccurrence> inheritable =
        inheritableOpenIssues(workId, round, actorId, existingById.keySet());
    Set<String> seenIssueIds = new HashSet<>();
    String expectedKind = "PROPOSITION".equals(round) ? "ELEMENT" : "RELATION";
    if (issuesNode != null && !issuesNode.isNull()) {
      if (!issuesNode.isArray()) {
        throw invalidOperand("difficultIssues", workId, "difficultIssues 应为数组", "array");
      }
      for (int i = 0; i < issuesNode.size(); i++) {
        JsonNode node = issuesNode.get(i);
        String path = "difficultIssues[" + i + "]";
        if (node == null || !node.isObject()) {
          throw invalidOperand(path, workId, "疑难问题条目应为对象", "object");
        }
        String issueId = optionalText(node, "issueId", path + ".issueId", workId);
        AdjudicationRecord.Issue priorIssue = null;
        String handoverFromAdjudicatorId = null;
        String handoverFromRecordId = null;
        if (issueId != null) {
          AdjudicationRecord.Issue ownPrior = existingById.get(issueId);
          if (ownPrior != null) {
            priorIssue = ownPrior;
            handoverFromAdjudicatorId = ownPrior.handoverFromAdjudicatorId;
            handoverFromRecordId = ownPrior.handoverFromRecordId;
          } else {
            IssueOccurrence inherited = inheritable.get(issueId);
            if (inherited != null) {
              priorIssue = inherited.issue;
              handoverFromAdjudicatorId = inherited.record.adjudicatorId;
              handoverFromRecordId = inherited.record.id;
            } else {
              errors.add(
                  new ErrorResponse.Detail(
                      path + ".issueId",
                      workId,
                      "只能沿用已有疑难问题 ID 或承接当前工作项本轮的既有 OPEN 疑难问题 ID，新条目请省略 issueId",
                      "已有/可承接 issueId"));
            }
          }
          if (priorIssue != null && !seenIssueIds.add(issueId)) {
            errors.add(
                new ErrorResponse.Detail(
                    path + ".issueId", workId, "issueId 在同一次保存中重复", "唯一 issueId"));
          }
        }
        String title = requiredText(node, "title", path + ".title", workId);
        String description = requiredText(node, "description", path + ".description", workId);
        AdjudicationRecord.Target target = parseTarget(node, path, workId, expectedKind);
        validateTarget(target, path, workId, info, actorId, errors);
        String status = requiredText(node, "status", path + ".status", workId);
        if (!"OPEN".equals(status) && !"RESOLVED".equals(status)) {
          throw invalidOperand(
              path + ".status", workId, "疑难问题状态只允许 OPEN 或 RESOLVED", "OPEN|RESOLVED");
        }
        String resolution = optionalText(node, "resolution", path + ".resolution", workId);
        if ("RESOLVED".equals(status)) {
          if (resolution == null) {
            errors.add(
                new ErrorResponse.Detail(
                    path + ".resolution",
                    workId,
                    "已决疑难问题须记录专家裁决/处理结论（未决疑难不得视为已决）",
                    "非空 resolution"));
          }
        } else if (resolution != null) {
          errors.add(
              new ErrorResponse.Detail(
                  path + ".resolution",
                  workId,
                  "OPEN 状态的疑难问题不得填写 resolution（未决疑难不得视为已决）",
                  "null 或缺省"));
        }
        List<String> guideClauses =
            stringArray(
                node,
                "guideClauses",
                path,
                workId,
                "RESOLVED".equals(status),
                errors,
                "已决疑难问题须至少记录一条非空指南条款（FZ-09）");
        out.add(
            new ParsedIssue(
                issueId,
                title,
                description,
                target,
                status,
                resolution,
                guideClauses,
                priorIssue,
                handoverFromAdjudicatorId,
                handoverFromRecordId));
      }
    }
    if (existing != null) {
      for (AdjudicationRecord.Issue prior : existing.difficultIssues) {
        if ("OPEN".equals(prior.status) && !seenIssueIds.contains(prior.issueId)) {
          errors.add(
              new ErrorResponse.Detail(
                  "difficultIssues",
                  workId,
                  "未决疑难问题须保留并显式解决（status=RESOLVED 且填写 resolution），不得通过删除条目消除："
                      + prior.issueId,
                  "保留 issueId " + prior.issueId));
        }
      }
    }
    return out;
  }

  private Map<String, IssueOccurrence> inheritableOpenIssues(
      String workId, String round, String actorId, Set<String> ownIssueIds) {
    Map<String, IssueOccurrence> out = new LinkedHashMap<>();
    for (Map.Entry<String, IssueOccurrence> entry :
        latestIssueOccurrences(workId, round).entrySet()) {
      IssueOccurrence occurrence = entry.getValue();
      if ("OPEN".equals(occurrence.issue.status)
          && !actorId.equals(occurrence.record.adjudicatorId)
          && !ownIssueIds.contains(entry.getKey())) {
        out.put(entry.getKey(), occurrence);
      }
    }
    return out;
  }

  private List<Map<String, Object>> handoverOpenIssues(
      String workId, String round, String actorId) {
    AdjudicationRecord own = store.adjudicationRecord(workId, round, actorId);
    Set<String> ownIssueIds = new HashSet<>();
    if (own != null) {
      for (AdjudicationRecord.Issue issue : own.difficultIssues) {
        ownIssueIds.add(issue.issueId);
      }
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (Map.Entry<String, IssueOccurrence> entry :
        latestIssueOccurrences(workId, round).entrySet()) {
      IssueOccurrence occurrence = entry.getValue();
      if (!"OPEN".equals(occurrence.issue.status)
          || actorId.equals(occurrence.record.adjudicatorId)
          || ownIssueIds.contains(entry.getKey())) {
        continue;
      }
      Map<String, Object> item = new LinkedHashMap<>(occurrence.issue.view());
      item.put("sourceAdjudicatorId", occurrence.record.adjudicatorId);
      item.put("sourceRecordId", occurrence.record.id);
      item.put("sourceRevision", occurrence.record.revision);
      out.add(item);
    }
    out.sort(
        java.util.Comparator.comparing(
            (Map<String, Object> item) -> String.valueOf(item.get("issueId"))));
    return out;
  }

  private Map<String, IssueOccurrence> latestIssueOccurrences(String workId, String round) {
    Map<String, IssueOccurrence> latest = new LinkedHashMap<>();
    for (AdjudicationRecord record : store.adjudicationRecords(workId, round)) {
      for (AdjudicationRecord.Issue issue : record.difficultIssues) {
        IssueOccurrence prior = latest.get(issue.issueId);
        if (prior == null
            || issueIsNewer(issue, record, prior.issue, prior.record)) {
          latest.put(issue.issueId, new IssueOccurrence(record, issue));
        }
      }
    }
    return latest;
  }

  private static boolean issueIsNewer(
      AdjudicationRecord.Issue issue,
      AdjudicationRecord record,
      AdjudicationRecord.Issue priorIssue,
      AdjudicationRecord priorRecord) {
    int cmp = text(issue.updatedAt).compareTo(text(priorIssue.updatedAt));
    if (cmp != 0) {
      return cmp > 0;
    }
    cmp = text(record.savedAt).compareTo(text(priorRecord.savedAt));
    if (cmp != 0) {
      return cmp > 0;
    }
    cmp = Long.compare(record.revision, priorRecord.revision);
    if (cmp != 0) {
      return cmp > 0;
    }
    return record.id.compareTo(priorRecord.id) > 0;
  }

  private static String text(String value) {
    return value == null ? "" : value;
  }

  private AdjudicationRecord.Target parseTarget(
      JsonNode node, String path, String workId, String expectedKind) {
    String targetKind = requiredText(node, "targetKind", path + ".targetKind", workId);
    if (!expectedKind.equals(targetKind)) {
      throw invalidOperand(
          path + ".targetKind",
          workId,
          "命题轮 targetKind 只允许 ELEMENT，关系轮只允许 RELATION",
          expectedKind);
    }
    String differenceCode =
        requiredText(node, "differenceCode", path + ".differenceCode", workId);
    Set<String> allowedCodes = "ELEMENT".equals(targetKind) ? PROPOSITION_CODES : RELATION_CODES;
    if (!allowedCodes.contains(differenceCode)) {
      throw invalidOperand(
          path + ".differenceCode",
          workId,
          "差异编码不属于本轮的正式差异类：" + differenceCode,
          allowedCodes.toString());
    }
    String elementId = optionalText(node, "elementId", path + ".elementId", workId);
    String relationId = optionalText(node, "relationId", path + ".relationId", workId);
    if ("ELEMENT".equals(targetKind) && elementId == null) {
      throw invalidOperand(path + ".elementId", workId, "ELEMENT 目标须提供 elementId", "非空 elementId");
    }
    String signatureType = null;
    List<String> signatureOperands = List.of();
    if (node.has("signature") && !node.get("signature").isNull()) {
      JsonNode signature = node.get("signature");
      if (!signature.isObject()) {
        throw invalidOperand(path + ".signature", workId, "signature 应为对象", "object");
      }
      signatureType =
          requiredText(signature, "type", path + ".signature.type", workId);
      if (!RELATION_SIGNATURE_TYPES.contains(signatureType)) {
        throw invalidOperand(
            path + ".signature.type",
            workId,
            "关系签名类型只允许 S/A/J/M/I",
            "S|A|J|M|I");
      }
      JsonNode operands = signature.get("operands");
      if (operands == null || !operands.isArray() || operands.isEmpty()) {
        throw invalidOperand(
            path + ".signature.operands",
            workId,
            "signature.operands 应为非空字符串数组",
            "非空数组");
      }
      List<String> parsedOperands = new ArrayList<>();
      for (int i = 0; i < operands.size(); i++) {
        JsonNode operand = operands.get(i);
        if (operand == null || !operand.isTextual() || operand.asText().isBlank()) {
          throw invalidOperand(
              path + ".signature.operands[" + i + "]",
              workId,
              "signature.operands 元素须为非空字符串",
              null);
        }
        parsedOperands.add(operand.asText().trim());
      }
      signatureOperands = List.copyOf(parsedOperands);
    }
    if ("RELATION".equals(targetKind) && relationId == null && signatureType == null) {
      throw invalidOperand(
          path, workId, "RELATION 目标须提供 relationId 或 signature 用于定位", "relationId 或 signature");
    }
    List<String> versionUserIds =
        versionUserIds(node, path, workId);
    return new AdjudicationRecord.Target(
        targetKind,
        differenceCode,
        elementId,
        relationId,
        signatureType,
        signatureOperands,
        versionUserIds);
  }

  private List<String> versionUserIds(JsonNode node, String path, String workId) {
    JsonNode arr = node.get("versionUserIds");
    if (arr == null || arr.isNull()) {
      return List.of();
    }
    if (!arr.isArray() || arr.isEmpty()) {
      throw invalidOperand(
          path + ".versionUserIds",
          workId,
          "versionUserIds 应为非空字符串数组",
          "非空数组");
    }
    LinkedHashSet<String> out = new LinkedHashSet<>();
    for (int i = 0; i < arr.size(); i++) {
      JsonNode item = arr.get(i);
      if (item == null || !item.isTextual() || item.asText().isBlank()) {
        throw invalidOperand(
            path + ".versionUserIds[" + i + "]", workId, "versionUserIds 元素须为非空字符串", null);
      }
      out.add(item.asText().trim());
    }
    return new ArrayList<>(out);
  }

  private void validateTarget(
      AdjudicationRecord.Target target,
      String path,
      String workId,
      ReportInfo info,
      String actorId,
      List<ErrorResponse.Detail> errors) {
    Set<String> restrict = new LinkedHashSet<>(target.versionUserIds);
    for (String user : restrict) {
      if (!info.users.contains(user)) {
        errors.add(
            new ErrorResponse.Detail(
                path + ".versionUserIds",
                workId,
                "versionUserIds 包含当前正式比对报告中不存在的版本用户：" + user,
                info.users.toString()));
      }
    }
    List<DifferenceFact> targetFacts = matchingDifferences(info, target);
    if (targetFacts.isEmpty()) {
      errors.add(
          new ErrorResponse.Detail(
              path,
              workId,
              "目标未对应引用的正式比对报告中实际存在的差异或未匹配记录（须以实际 elementId/relationId/规范化 signature 定位到 "
                  + targetLabel(target)
                  + " 的 "
                  + target.differenceCode
                  + "）",
              "报告 comparisons 中实际差异或 unmatched 列表"));
      return;
    }
    if (!restrict.isEmpty()) {
      boolean scoped = false;
      for (DifferenceFact fact : targetFacts) {
        if (fact.participants().containsAll(restrict)) {
          scoped = true;
          break;
        }
      }
      if (!scoped) {
        errors.add(
            new ErrorResponse.Detail(
                path + ".versionUserIds",
                workId,
                "versionUserIds 须限定为目标实际差异的参与版本子集：" + restrict,
                "实际差异参与版本"));
      }
    }
    Set<String> involved = new LinkedHashSet<>();
    for (DifferenceFact fact : targetFacts) {
      involved.addAll(fact.participants());
    }
    if (involved.contains(actorId)) {
      errors.add(
          new ErrorResponse.Detail(
              path,
              workId,
              "兼任同轮标注员的裁定者须回避本人提交涉及的争议项/疑难问题（ADJ-04/FR-F2-08），须安排替代裁定者",
              "由不涉及该实际差异提交的裁定者认定"));
    }
  }

  private static List<DifferenceFact> matchingDifferences(
      ReportInfo info, AdjudicationRecord.Target target) {
    List<DifferenceFact> out = new ArrayList<>();
    for (DifferenceFact fact : info.differences) {
      if (factMatchesTarget(fact, target)) {
        out.add(fact);
      }
    }
    return out;
  }

  private static boolean isActualDifferenceParticipant(
      ReportInfo info, AdjudicationRecord.Target target, String userId) {
    for (DifferenceFact fact : info.differences) {
      if (factMatchesTarget(fact, target) && fact.participants().contains(userId)) {
        return true;
      }
    }
    return false;
  }

  private static boolean factMatchesTarget(
      DifferenceFact fact, AdjudicationRecord.Target target) {
    if (!fact.code.equals(target.differenceCode)) {
      return false;
    }
    if ("ELEMENT".equals(target.kind)) {
      if (!fact.proposition || target.elementId == null) {
        return false;
      }
      return target.elementId.equals(fact.leftElementId)
          || target.elementId.equals(fact.rightElementId);
    }
    if (fact.proposition) {
      return false;
    }
    return sideMatchesTarget(fact.leftRelation, target)
        || sideMatchesTarget(fact.rightRelation, target);
  }

  private static boolean sideMatchesTarget(
      RelationInfo side, AdjudicationRecord.Target target) {
    if (side == null) {
      return false;
    }
    if (target.relationId != null && !target.relationId.equals(side.relationId)) {
      return false;
    }
    if (target.signatureType != null
        && (!target.signatureType.equals(side.signatureType)
            || !target.signatureOperands.equals(side.signatureOperands))) {
      return false;
    }
    return target.relationId != null || target.signatureType != null;
  }

  private static boolean containsTarget(VersionInfo version, AdjudicationRecord.Target target) {
    if ("ELEMENT".equals(target.kind)) {
      return target.elementId != null && version.elementIds.contains(target.elementId);
    }
    for (RelationInfo relation : version.relations) {
      boolean idOk = target.relationId == null || target.relationId.equals(relation.relationId);
      boolean signatureOk =
          target.signatureType == null
              || (target.signatureType.equals(relation.signatureType)
                  && target.signatureOperands.equals(relation.signatureOperands));
      if (idOk && signatureOk) {
        return true;
      }
    }
    return false;
  }

  private static String targetLabel(AdjudicationRecord.Target target) {
    if ("ELEMENT".equals(target.kind)) {
      return "elementId=" + target.elementId;
    }
    if (target.relationId != null) {
      return "relationId=" + target.relationId;
    }
    return "signature=" + target.signatureType + target.signatureOperands;
  }

  private List<String> stringArray(
      JsonNode node,
      String field,
      String path,
      String workId,
      boolean required,
      List<ErrorResponse.Detail> errors,
      String missingReason) {
    JsonNode arr = node.get(field);
    if (arr == null || arr.isNull()) {
      if (required) {
        errors.add(new ErrorResponse.Detail(path + "." + field, workId, missingReason, "非空字符串数组"));
      }
      return List.of();
    }
    if (!arr.isArray()) {
      throw invalidOperand(path + "." + field, workId, field + " 应为字符串数组", "array");
    }
    List<String> out = new ArrayList<>();
    for (int i = 0; i < arr.size(); i++) {
      JsonNode item = arr.get(i);
      if (item == null || !item.isTextual() || item.asText().isBlank()) {
        throw invalidOperand(
            path + "." + field + "[" + i + "]", workId, field + " 元素须为非空字符串", null);
      }
      out.add(item.asText().trim());
    }
    if (required && out.isEmpty()) {
      errors.add(new ErrorResponse.Detail(path + "." + field, workId, missingReason, "非空字符串数组"));
    }
    return out;
  }

  private ReportInfo reportInfo(CompareReport report) {
    JsonNode body = mapper.valueToTree(report.body);
    ReportInfo info = new ReportInfo();
    JsonNode versions = body.path("versions");
    if (versions.isArray()) {
      for (JsonNode versionNode : versions) {
        VersionInfo version = new VersionInfo();
        version.userId = versionNode.path("userId").asText("");
        version.draftId = versionNode.path("draftId").asText("");
        String submissionId =
            versionNode.hasNonNull("submissionId")
                ? versionNode.path("submissionId").asText("")
                : null;
        version.submissionId = submissionId == null || submissionId.isBlank() ? null : submissionId;
        if (!version.userId.isBlank()) {
          info.users.add(version.userId);
        }
        JsonNode elements = versionNode.path("elements");
        if (elements.isArray()) {
          for (JsonNode element : elements) {
            String elementId = element.path("elementId").asText("");
            if (!elementId.isBlank()) {
              version.elementIds.add(elementId);
            }
          }
        }
        JsonNode relations = versionNode.path("relations");
        if (relations.isArray()) {
          for (JsonNode relation : relations) {
            RelationInfo row = new RelationInfo();
            row.relationId = relation.path("relationId").asText("");
            JsonNode signature = relation.path("signature");
            row.signatureType = signature.path("type").asText("");
            List<String> operands = new ArrayList<>();
            JsonNode ops = signature.path("operands");
            if (ops.isArray()) {
              for (JsonNode op : ops) {
                operands.add(op.asText(""));
              }
            }
            row.signatureOperands = List.copyOf(operands);
            version.relations.add(row);
          }
        }
        if (version.submissionId != null) {
          info.versionBySubmissionId.put(version.submissionId, version);
        }
        info.versions.add(version);
      }
    }
    JsonNode comparisons = body.path("comparisons");
    if (comparisons.isArray()) {
      for (JsonNode comparison : comparisons) {
        String leftUserId = comparison.path("leftUserId").asText("");
        String rightUserId = comparison.path("rightUserId").asText("");
        JsonNode matches = comparison.path("matches");
        if (matches.isArray()) {
          for (JsonNode match : matches) {
            String leftElementId = match.path("left").path("elementId").asText("");
            String rightElementId = match.path("right").path("elementId").asText("");
            JsonNode diffs = match.path("differences");
            if (diffs.isArray()) {
              for (JsonNode codeNode : diffs) {
                String code = codeNode.asText("");
                if (!code.isBlank()) {
                  info.differences.add(
                      DifferenceFact.proposition(
                          code, leftUserId, rightUserId, leftElementId, rightElementId));
                }
              }
            }
          }
        }
        addUnmatchedDifferences(
            info, comparison.path("unmatchedLeft"), leftUserId, rightUserId, true);
        addUnmatchedDifferences(
            info, comparison.path("unmatchedRight"), leftUserId, rightUserId, false);
        JsonNode relationDiffs = comparison.path("differences");
        if (relationDiffs.isArray()) {
          for (JsonNode diff : relationDiffs) {
            String code = diff.path("code").asText("");
            if (code.isBlank()) {
              continue;
            }
            info.differences.add(
                DifferenceFact.relation(
                    code,
                    leftUserId,
                    rightUserId,
                    relationSide(diff.get("left")),
                    relationSide(diff.get("right"))));
          }
        }
      }
    }
    return info;
  }

  private static void addUnmatchedDifferences(
      ReportInfo info,
      JsonNode unmatched,
      String leftUserId,
      String rightUserId,
      boolean left) {
    if (!unmatched.isArray()) {
      return;
    }
    for (JsonNode element : unmatched) {
      String elementId = element.path("elementId").asText("");
      if (elementId.isBlank()) {
        continue;
      }
      info.differences.add(
          DifferenceFact.proposition(
              "UNMATCHED_ELEMENT",
              leftUserId,
              rightUserId,
              left ? elementId : null,
              left ? null : elementId));
    }
  }

  private static RelationInfo relationSide(JsonNode side) {
    if (side == null || !side.isObject()) {
      return null;
    }
    RelationInfo row = new RelationInfo();
    row.relationId = side.path("relationId").asText("");
    JsonNode signature = side.path("signature");
    if (signature.isObject()) {
      row.signatureType = signature.path("type").asText("");
      List<String> operands = new ArrayList<>();
      JsonNode ops = signature.path("operands");
      if (ops.isArray()) {
        for (JsonNode op : ops) {
          operands.add(op.asText(""));
        }
      }
      row.signatureOperands = List.copyOf(operands);
    }
    return row;
  }

  private static Map<String, Object> emptyView(String workId, String round, String adjudicatorId) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("recordId", null);
    view.put("workId", workId);
    view.put("round", round);
    view.put("adjudicatorId", adjudicatorId);
    view.put("exists", false);
    view.put("revision", 0);
    view.put("etag", "\"0\"");
    view.put("reportId", null);
    view.put("submissionSetDigest", null);
    view.put("items", new ArrayList<>());
    view.put("difficultIssues", new ArrayList<>());
    view.put("itemCount", 0);
    view.put("difficultIssueCount", 0);
    view.put("openDifficultIssueCount", 0);
    view.put("handoverOpenIssues", new ArrayList<>());
    view.put("savedAt", null);
    return view;
  }

  private String normalizeRound(String raw, String workId) {
    String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    if (!"PROPOSITION".equals(value) && !"RELATION".equals(value)) {
      throw invalidOperand(
          "round", workId, "round 路径参数只允许 PROPOSITION 或 RELATION", "PROPOSITION|RELATION");
    }
    return value;
  }

  private static String operationOf(String round) {
    return "PROPOSITION".equals(round) ? "ADJUDICATE_PROPOSITION" : "ADJUDICATE_RELATION";
  }

  private static String routeRound(String round) {
    return "PROPOSITION".equals(round) ? "proposition" : "relation";
  }

  private String requiredText(JsonNode node, String field, String path, String workId) {
    String value = optionalText(node, field, path, workId);
    if (value == null) {
      throw invalidOperand(path, workId, "缺少必填字段 " + field, "非空字符串");
    }
    return value;
  }

  private String optionalText(JsonNode node, String field, String path, String workId) {
    if (node == null || !node.has(field) || node.get(field).isNull()) {
      return null;
    }
    JsonNode value = node.get(field);
    if (!value.isTextual()) {
      throw invalidOperand(path, workId, field + " 应为字符串", "string");
    }
    String text = value.asText().trim();
    return text.isEmpty() ? null : text;
  }

  private ApiException invalidOperand(
      String field, String workId, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, workId, reason, expected)),
        reason);
  }

  private ApiException validationFailed(
      String field, String workId, String reason, String expected) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(new ErrorResponse.Detail(field, workId, reason, expected)),
        reason);
  }

  private record ParsedItem(
      String recordId,
      AdjudicationRecord.Target target,
      String method,
      String sourceSubmissionId,
      String sourceUserId,
      List<String> guideClauses,
      String reason) {}

  private record ParsedIssue(
      String issueId,
      String title,
      String description,
      AdjudicationRecord.Target target,
      String status,
      String resolution,
      List<String> guideClauses,
      AdjudicationRecord.Issue existing,
      String handoverFromAdjudicatorId,
      String handoverFromRecordId) {}

  private record IssueOccurrence(AdjudicationRecord record, AdjudicationRecord.Issue issue) {}

  private static final class ReportInfo {
    final Set<String> users = new LinkedHashSet<>();
    final Map<String, VersionInfo> versionBySubmissionId = new LinkedHashMap<>();
    final List<VersionInfo> versions = new ArrayList<>();
    final List<DifferenceFact> differences = new ArrayList<>();
  }

  private static final class DifferenceFact {
    final boolean proposition;
    final String code;
    final String leftUserId;
    final String rightUserId;
    final String leftElementId;
    final String rightElementId;
    final RelationInfo leftRelation;
    final RelationInfo rightRelation;

    private DifferenceFact(
        boolean proposition,
        String code,
        String leftUserId,
        String rightUserId,
        String leftElementId,
        String rightElementId,
        RelationInfo leftRelation,
        RelationInfo rightRelation) {
      this.proposition = proposition;
      this.code = code;
      this.leftUserId = leftUserId;
      this.rightUserId = rightUserId;
      this.leftElementId = leftElementId;
      this.rightElementId = rightElementId;
      this.leftRelation = leftRelation;
      this.rightRelation = rightRelation;
    }

    static DifferenceFact proposition(
        String code,
        String leftUserId,
        String rightUserId,
        String leftElementId,
        String rightElementId) {
      return new DifferenceFact(
          true,
          code,
          leftUserId,
          rightUserId,
          leftElementId,
          rightElementId,
          null,
          null);
    }

    static DifferenceFact relation(
        String code,
        String leftUserId,
        String rightUserId,
        RelationInfo leftRelation,
        RelationInfo rightRelation) {
      return new DifferenceFact(
          false,
          code,
          leftUserId,
          rightUserId,
          null,
          null,
          leftRelation,
          rightRelation);
    }

    Set<String> participants() {
      Set<String> out = new LinkedHashSet<>();
      if (leftUserId != null && !leftUserId.isBlank()) {
        out.add(leftUserId);
      }
      if (rightUserId != null && !rightUserId.isBlank()) {
        out.add(rightUserId);
      }
      return out;
    }
  }

  private static final class VersionInfo {
    String userId;
    String draftId;
    String submissionId;
    final Set<String> elementIds = new LinkedHashSet<>();
    final List<RelationInfo> relations = new ArrayList<>();
  }

  private static final class RelationInfo {
    String relationId;
    String signatureType;
    List<String> signatureOperands = List.of();
  }
}
