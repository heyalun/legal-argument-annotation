package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.proposition.PropositionElement;
import cn.edu.nju.legalargument.proposition.PropositionViolation;
import cn.edu.nju.legalargument.proposition.PropositionWorkspace;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 正式命题写入桥接：仅对经平台开通的个人草稿（formalContext）解析结构化载荷并调用命题域，
 * 使草稿保存、提交与裁定统一草稿落在 PropositionBinding 上；无结构化字段的旧原始载荷保持原行为。
 */
public final class PropositionWriteBridge {

  private PropositionWriteBridge() {}

  public record DraftPayload(
      List<PropositionElement> elements,
      boolean decisionBearing,
      String reason,
      List<String> guideClauses) {}

  public static DraftPayload parse(JsonNode payload, String workId) {
    if (payload == null || !payload.isObject()) {
      return null;
    }
    boolean elementsBearing = payload.has("elements");
    boolean decisionBearing = payload.has("reason") || payload.has("guideClauses");
    if (!elementsBearing && !decisionBearing) {
      return null;
    }
    List<PropositionElement> elements =
        elementsBearing ? parseElements(payload.get("elements"), workId) : null;
    String reason = null;
    List<String> guideClauses = List.of();
    if (decisionBearing) {
      if (!payload.has("reason") || !payload.has("guideClauses")) {
        throw validation("reason/guideClauses", workId, "裁定理由与指南依据须成对提交");
      }
      JsonNode reasonNode = payload.get("reason");
      if (reasonNode == null || !reasonNode.isTextual()) {
        throw validation("reason", workId, "裁定理由须为字符串");
      }
      reason = reasonNode.asText();
      List<String> clauses = new ArrayList<>();
      JsonNode clausesNode = payload.get("guideClauses");
      if (clausesNode != null && clausesNode.isArray()) {
        for (int i = 0; i < clausesNode.size(); i++) {
          JsonNode item = clausesNode.get(i);
          if (item == null || !item.isTextual()) {
            throw validation("guideClauses[" + i + "]", workId, "指南依据须为非空字符串");
          }
          clauses.add(item.asText());
        }
      } else {
        throw validation("guideClauses", workId, "指南依据须为字符串数组");
      }
      guideClauses = List.copyOf(clauses);
    }
    return new DraftPayload(elements, decisionBearing, reason, guideClauses);
  }

  private static List<PropositionElement> parseElements(JsonNode node, String workId) {
    if (node == null || !node.isArray()) {
      throw validation("elements", workId, "命题要素须为数组");
    }
    List<PropositionElement> elements = new ArrayList<>();
    for (int i = 0; i < node.size(); i++) {
      JsonNode item = node.get(i);
      String prefix = "elements[" + i + "]";
      if (item == null || !item.isObject()) {
        throw validation(prefix, workId, "命题要素须为对象");
      }
      String elementId = text(item, "elementId", prefix + ".elementId", workId);
      int displayNo = integer(item, "displayNo", prefix + ".displayNo", workId);
      int start16 = integer(item, "start16", prefix + ".start16", workId);
      int end16 = integer(item, "end16", prefix + ".end16", workId);
      String typeCode = text(item, "typeCode", prefix + ".typeCode", workId);
      String quoteHash = "";
      if (item.has("quoteHash") && !item.get("quoteHash").isNull()) {
        if (!item.get("quoteHash").isTextual()) {
          throw validation(prefix + ".quoteHash", workId, "引文哈希须为字符串");
        }
        quoteHash = item.get("quoteHash").asText();
      }
      Set<String> flags = new LinkedHashSet<>();
      if (item.has("flags") && !item.get("flags").isNull()) {
        JsonNode flagsNode = item.get("flags");
        if (!flagsNode.isArray()) {
          throw validation(prefix + ".flags", workId, "要素标记须为字符串数组");
        }
        for (int j = 0; j < flagsNode.size(); j++) {
          JsonNode flag = flagsNode.get(j);
          if (flag == null || !flag.isTextual()) {
            throw validation(prefix + ".flags[" + j + "]", workId, "要素标记须为字符串");
          }
          flags.add(flag.asText());
        }
      }
      List<String> sourceSubmissionIds = new ArrayList<>();
      if (item.has("sourceRefs") && item.get("sourceRefs").isObject()) {
        JsonNode refs = item.get("sourceRefs").get("fromSubmissionIds");
        if (refs != null && refs.isArray()) {
          for (int j = 0; j < refs.size(); j++) {
            JsonNode ref = refs.get(j);
            if (ref == null || !ref.isTextual()) {
              throw validation(
                  prefix + ".sourceRefs.fromSubmissionIds[" + j + "]",
                  workId,
                  "来源提交 ID 须为字符串");
            }
            sourceSubmissionIds.add(ref.asText());
          }
        }
      }
      elements.add(
          new PropositionElement(
              elementId,
              displayNo,
              start16,
              end16,
              typeCode,
              quoteHash,
              flags,
              sourceSubmissionIds));
    }
    return elements;
  }

  private static String text(JsonNode node, String field, String path, String workId) {
    JsonNode value = node.get(field);
    if (value == null || !value.isTextual()) {
      throw validation(path, workId, "字段须为字符串");
    }
    return value.asText();
  }

  private static int integer(JsonNode node, String field, String path, String workId) {
    JsonNode value = node.get(field);
    if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
      throw validation(path, workId, "字段须为整数");
    }
    return value.asInt();
  }

  private static PropositionViolation validation(String field, String objectId, String reason) {
    return new PropositionViolation(
        "VALIDATION_FAILED",
        "命题草稿载荷不合法",
        List.of(new PropositionViolation.Detail(field, objectId, reason, null)));
  }

  /** 保存命题草稿：标注员存个人草稿，裁定者存裁定依据与统一命题草稿，全部成功后才写回绑定。 */
  public static void saveDraft(
      PropositionBinding binding,
      WorkItem work,
      Actor actor,
      Draft draft,
      DraftPayload command,
      PropositionWorkspace.Prerequisites prerequisites,
      Clock clock) {
    boolean adjudicating = "ADJUDICATE_PROPOSITION".equals(draft.operation);
    if (adjudicating
        && command.elements() != null
        && !"PENDING_PROPOSITION_ADJUDICATION".equals(work.state)) {
      throw new PropositionViolation(
          "STAGE_CLOSED",
          "当前状态："
              + work.state
              + "；缺失的前置条件：待命题裁定阶段；可执行的下一步：全部标注员提交后再保存统一命题草稿",
          List.of(
              new PropositionViolation.Detail(
                  "operation",
                  draft.id,
                  "当前阶段不支持写入统一命题草稿",
                  "PENDING_PROPOSITION_ADJUDICATION")));
    }
    if (!adjudicating && command.decisionBearing()) {
      throw validation("reason", work.id, "仅命题裁定者可保存裁定依据");
    }
    PropositionWorkspace workspace =
        PropositionBridge.workspace(
            binding,
            adjudicating ? work.state : personalState(work.state),
            work.activePRev,
            prerequisites,
            adjudicating ? binding.personalDrafts : personalDraftsFor(binding, actor, draft),
            clock);
    PropositionWorkspace.Actor domainActor =
        new PropositionWorkspace.Actor(actor.id(), actor.roles());
    if (command.decisionBearing()) {
      workspace.saveDecision(
          domainActor,
          workspace.snapshot().revision(),
          command.reason(),
          command.guideClauses());
    }
    if (command.elements() != null) {
      long expectedRevision;
      if (adjudicating) {
        expectedRevision = workspace.snapshot().revision();
      } else {
        PropositionWorkspace.PersonalDraft personal =
            workspace.snapshot().personalDrafts().get(actor.id());
        expectedRevision = personal == null ? 1L : personal.rowVersion();
      }
      workspace.saveDraft(domainActor, expectedRevision, command.elements());
    }
    PropositionBridge.applySnapshot(binding, workspace.snapshot());
    if (!adjudicating) {
      PropositionWorkspace.PersonalDraft personal = binding.personalDrafts.get(actor.id());
      if (personal != null) {
        binding.personalDrafts.put(
            actor.id(),
            new PropositionWorkspace.PersonalDraft(
                draft.id,
                personal.ownerId(),
                personal.rowVersion(),
                personal.elements(),
                personal.submitted()));
      }
    }
  }

  private static String personalState(String state) {
    return "PENDING_PROPOSITION_ADJUDICATION".equals(state)
        ? "PENDING_ELEMENT_ANNOTATION"
        : state;
  }

  /**
   * 个人标注视图只暴露当前平台草稿对应的可写个人草稿：旧已提交草稿保留在不可变提交历史中，
   * 新平台草稿按新的个人草稿从修订号 1 开始，避免命中已提交锁定。
   */
  private static Map<String, PropositionWorkspace.PersonalDraft> personalDraftsFor(
      PropositionBinding binding, Actor actor, Draft draft) {
    Map<String, PropositionWorkspace.PersonalDraft> prior =
        new LinkedHashMap<>(binding.personalDrafts);
    PropositionWorkspace.PersonalDraft current = prior.get(actor.id());
    if (current != null && !draft.id.equals(current.draftId())) {
      prior.remove(actor.id());
    }
    return prior;
  }

  /** 提交本人已保存的正式命题草稿：由命题域复验区间、标签、引文哈希与未提交锁后落快照。 */
  public static void submitDraft(
      PropositionBinding binding,
      WorkItem work,
      Actor actor,
      Draft draft,
      PropositionWorkspace.Prerequisites prerequisites,
      Clock clock) {
    PropositionWorkspace workspace =
        PropositionBridge.workspace(
            binding, personalState(work.state), work.activePRev, prerequisites, clock);
    PropositionWorkspace.PersonalDraft personal =
        workspace.snapshot().personalDrafts().get(actor.id());
    if (personal == null || !draft.id.equals(personal.draftId())) {
      throw new PropositionViolation(
          "STAGE_CLOSED",
          "当前状态：" + work.state + "；缺失的前置条件：先保存本人正式命题草稿；可执行的下一步：保存草稿后再提交",
          List.of(
              new PropositionViolation.Detail(
                  "draftId", draft.id, "当前草稿未绑定正式命题上下文", "先 PUT 保存 elements")));
    }
    workspace.submitPersonalDraft(
        new PropositionWorkspace.Actor(actor.id(), actor.roles()), personal.rowVersion());
    PropositionBridge.applySnapshot(binding, workspace.snapshot());
  }
}
