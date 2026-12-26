package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeElement;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeRelation;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.GraphBridge;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService.LearningObjectGrant;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService.PublishedExample;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphLayout;
import cn.edu.nju.legalargument.relationrender.ArgumentGraphSvg;
import cn.edu.nju.legalargument.relationrender.LearningService;
import cn.edu.nju.legalargument.relationrender.RelationValidator;
import cn.edu.nju.legalargument.relationrender.RenderInput;
import cn.edu.nju.legalargument.relationrender.RenderInputProjection;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 教学 F9 学习示例受控发布与对象授予管理入口（v1.31，FR-F9-05、issue #122）。
 *
 * <p>发布仅消费当前教师任课班级标准集的已审定快照，由平台生成正式 rRev=R-01、正式关系 ID 与表达式，
 * 绝不沿用候选 relationId；学习示例访问权仍须独立对象授予。所有命令先完成全部校验再写入，拒绝零副作用。
 */
@RestController
@RequestMapping("/api/v1/teaching/learning-admin")
public class PlatformLearningAdminController {

  private static final String ACTION_PUBLISH = "PUBLISH_LEARNING_EXAMPLE";
  private static final String ACTION_GRANT = "GRANT_LEARNING_OBJECT";
  private static final String ACTION_REVOKE = "REVOKE_LEARNING_OBJECT";
  private static final String R_REV = "R-01";
  private static final int MAX_EXAMPLE_ID = 64;
  private static final int MAX_STANDARD_SET_ID = 128;
  private static final int MAX_S_REV = 128;
  private static final int MAX_DOC_ID = 80;
  private static final int MAX_D_REV = 64;
  private static final int MAX_G_REV = 64;
  private static final int MAX_C_REV = 128;
  private static final int MAX_P_REV = 64;
  private static final int MAX_TITLE = 200;
  private static final int MAX_CASE_NO = 100;
  private static final int MAX_SUBJECT = 128;
  private static final int MAX_CLASS_ID = 128;
  private static final int MAX_EXPIRES_AT = 64;
  private static final int MAX_REASON = 500;

  private static final Set<String> VERSION_FIELDS =
      Set.of(
          "exampleId",
          "standardSetId",
          "sRev",
          "docId",
          "dRev",
          "gRev",
          "cRev",
          "pRev",
          "rRev");
  private static final Set<String> PUBLISH_FIELDS =
      Set.of(
          "exampleId",
          "standardSetId",
          "sRev",
          "docId",
          "dRev",
          "gRev",
          "cRev",
          "pRev",
          "reasoningText",
          "reasoningRange",
          "title",
          "caseNo");
  private static final Set<String> RANGE_FIELDS = Set.of("start16", "end16");
  private static final Set<String> GRANT_FIELDS =
      Set.of("subject", "version", "classId", "expiresAt", "reason");
  private static final Set<String> REVOKE_FIELDS = Set.of("reason");

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final PlatformLearningService learning;
  private final TeachingPracticeFacade practice;

  public PlatformLearningAdminController(
      PlatformKernel kernel,
      PlatformStore store,
      PlatformLearningService learning,
      TeachingPracticeFacade practice) {
    this.kernel = kernel;
    this.store = store;
    this.learning = learning;
    this.practice = practice;
  }

  @PostMapping("/examples")
  public ResponseEntity<?> publishExample(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String collection = "learning-admin/examples";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, ACTION_PUBLISH, collection, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTeacherRole(actor, ACTION_PUBLISH, collection);
    JsonNode payload = kernel.validatePayload(rawBody);
    PublishInput input = parsePublish(payload);
    StandardSetRecord set = requireTeacherStandardSet(actor, input.standardSetId(), ACTION_PUBLISH);
    StandardEntry entry = requireStandardEntry(set, input.sRev());
    validatePublishSemantics(input, set, entry);

    String title = input.title() == null ? set.title() : input.title();
    if (title == null || title.isBlank() || title.length() > MAX_TITLE) {
      throw validationFailed(
          "title", input.exampleId(), "title 须非空白且不超过 " + MAX_TITLE + " 字符", "<= " + MAX_TITLE);
    }
    String caseNo = input.caseNo() == null ? title : input.caseNo();
    if (caseNo.isBlank() || caseNo.length() > MAX_CASE_NO) {
      throw validationFailed(
          "caseNo", input.exampleId(), "caseNo 须非空白且不超过 " + MAX_CASE_NO + " 字符", "<= " + MAX_CASE_NO);
    }

    LearningService.Example example = buildFormalExample(input, set, entry, title, caseNo);
    PublishedExample existing =
        learning.publishedExamples().stream()
            .filter(p -> p.example().version().exampleId().equals(input.exampleId()))
            .findFirst()
            .orElse(null);
    if (existing != null
        && !Objects.equals(
            existing.example().version().standardSetId(), set.standardSetId())) {
      throw new ApiException(
          "REV_CONFLICT",
          List.of(
              new ErrorResponse.Detail(
                  "exampleId",
                  input.exampleId(),
                  "exampleId 已属于其他标准集的已发布学习示例，不得跨标准集覆盖",
                  existing.example().version().standardSetId())),
          "exampleId 已属于其他标准集，不能覆盖");
    }
    Map<String, Object> before = existing == null ? null : publishedExampleView(existing);
    PublishedExample published = learning.publishExample(example, actor.id());
    Map<String, Object> after = publishedExampleView(published);
    kernel.recordAudit(
        actor,
        ACTION_PUBLISH,
        input.exampleId(),
        "发布正式学习示例 " + input.exampleId() + "（rRev=" + R_REV + "，标准集 " + set.standardSetId() + "）",
        "OTHER",
        before,
        after);
    kernel.recordSuccess(actor, ACTION_PUBLISH, collection, idemKey, requestHash, 200, after, 1L);
    return noStoreOk(after);
  }

  @PostMapping("/grants")
  public ResponseEntity<?> createGrant(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String collection = "learning-admin/grants";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, ACTION_GRANT, collection, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTeacherRole(actor, ACTION_GRANT, collection);
    JsonNode payload = kernel.validatePayload(rawBody);
    GrantInput input = parseGrant(payload);
    if (input.classId() != null) {
      kernel.requireTaughtClass(actor, input.classId(), ACTION_GRANT);
    }
    StandardSetRecord set =
        requireTeacherStandardSet(actor, input.version().standardSetId(), ACTION_GRANT);
    PublishedExample published =
        learning.publishedExamples().stream()
            .filter(p -> p.example().version().equals(input.version()))
            .findFirst()
            .orElse(null);
    if (published == null) {
      throw validationFailed(
          "version",
          input.version().exampleId(),
          "version 未精确匹配当前已发布学习示例",
          null);
    }
    if (input.classId() != null) {
      if (!Objects.equals(input.classId(), set.classId())) {
        throw validationFailed(
            "classId", input.classId(), "目标班级与示例标准集所属班级不一致", set.classId());
      }
      validateClassGrantee(input.classId(), input.subject());
    } else if (!Objects.equals(input.subject(), actor.id())) {
      throw validationFailed(
          "subject", input.subject(), "个人授予仅允许受权人为当前主体本人", actor.id());
    }
    if (input.expiresAt() != null) {
      try {
        Instant.parse(input.expiresAt());
      } catch (DateTimeParseException e) {
        throw invalidOperand(
            "expiresAt", "expiresAt 须为合法 UTC ISO-8601 时间", "ISO-8601 instant");
      }
    }
    LearningObjectGrant grant =
        learning.grantObject(
            input.subject(),
            input.classId(),
            input.version(),
            actor.id(),
            input.expiresAt(),
            input.reason());
    Map<String, Object> view = grantView(grant);
    kernel.recordAudit(
        actor,
        ACTION_GRANT,
        grant.grantId(),
        "授予学习示例对象访问权（" + grant.subject() + " / " + grant.version().exampleId() + "）",
        "PERSONNEL_CHANGE",
        null,
        view);
    kernel.recordSuccess(
        actor, ACTION_GRANT, collection, idemKey, requestHash, 200, view, grant.revision());
    return noStoreOk(view);
  }

  @PostMapping("/grants/{grantId}/revoke")
  public ResponseEntity<?> revokeGrant(
      @PathVariable String grantId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    LearningObjectGrant existing = learning.objectGrant(grantId).orElse(null);
    if (existing == null || !Objects.equals(existing.grantedBy(), actor.id())) {
      throw new ApiException("NOT_VISIBLE");
    }
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, ACTION_REVOKE, grantId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireTeacherRole(actor, ACTION_REVOKE, grantId);
    if (!existing.active()) {
      throw new ApiException(
          "STAGE_CLOSED",
          List.of(new ErrorResponse.Detail("grantId", grantId, "该授予已撤回，不能重复撤回", "active")),
          "该授予已撤回，不能重复撤回");
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    String revocationReason = parseRevokeReason(payload);
    Map<String, Object> before = grantView(existing);
    LearningObjectGrant revoked = learning.revokeObject(grantId, actor.id(), revocationReason);
    Map<String, Object> after = grantView(revoked);
    kernel.recordAudit(
        actor,
        ACTION_REVOKE,
        grantId,
        "撤回学习示例对象授予（仅影响本条授予 " + existing.subject() + "）",
        "PERSONNEL_CHANGE",
        before,
        after);
    kernel.recordSuccess(
        actor, ACTION_REVOKE, grantId, idemKey, requestHash, 200, after, revoked.revision());
    return noStoreOk(after);
  }

  private StandardSetRecord requireTeacherStandardSet(Actor actor, String standardSetId, String action) {
    StandardSetRecord set = practice.findStandardSet(standardSetId).orElse(null);
    if (set == null) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "standardSetId",
                  standardSetId,
                  "仅标准集所属班级任课教师可操作该标准集的学习示例",
                  action)));
    }
    kernel.requireTaughtClass(actor, set.classId(), action);
    return set;
  }

  private static StandardEntry requireStandardEntry(StandardSetRecord set, String sRev) {
    List<StandardEntry> matches =
        set.standards().stream().filter(s -> Objects.equals(s.sRev(), sRev)).toList();
    if (matches.isEmpty()) {
      throw validationFailed("sRev", set.standardSetId(), "sRev 在标准集中不存在", sRev);
    }
    if (matches.size() > 1) {
      throw validationFailed("sRev", set.standardSetId(), "sRev 在标准集中不唯一", sRev);
    }
    return matches.get(0);
  }

  private static void validatePublishSemantics(
      PublishInput input, StandardSetRecord set, StandardEntry entry) {
    if (!Objects.equals(set.gRev(), input.gRev())) {
      throw validationFailed("gRev", set.standardSetId(), "gRev 与标准集不一致", set.gRev());
    }
    if (!sha256Hex(input.reasoningText()).equals(entry.contentHash())) {
      throw validationFailed(
          "reasoningText",
          entry.sRev(),
          "reasoningText 摘要与标准集 contentHash 不一致",
          entry.contentHash());
    }
    int textLength = input.reasoningText().length();
    if (input.range().end16() - input.range().start16() != textLength) {
      throw validationFailed(
          "reasoningRange",
          entry.sRev(),
          "reasoningRange 长度须等于 reasoningText 的 UTF-16 长度",
          String.valueOf(textLength));
    }
    for (PracticeElement element : entry.elements()) {
      if (element.start16() < 0
          || element.end16() <= element.start16()
          || element.end16() > textLength) {
        throw validationFailed(
            "elements",
            element.elementId(),
            "标准要素区间超出 reasoningText 范围",
            "[0, " + textLength + "]");
      }
      String quote = input.reasoningText().substring(element.start16(), element.end16());
      if (!sha256Hex(quote).equals(element.quoteHash())) {
        throw validationFailed(
            "elements",
            element.elementId(),
            "标准要素 quoteHash 与 reasoningText 切片不一致",
            element.quoteHash());
      }
    }
  }

  private LearningService.Example buildFormalExample(
      PublishInput input,
      StandardSetRecord set,
      StandardEntry entry,
      String title,
      String caseNo) {
    RelationValidator.Scope scope = new RelationValidator.Scope(input.docId(), input.pRev());
    Map<String, Integer> displayNos = new LinkedHashMap<>();
    List<RelationValidator.Proposition> propositions = new ArrayList<>();
    for (PracticeElement element : entry.elements()) {
      displayNos.put(element.elementId(), element.displayNo());
      propositions.add(
          new RelationValidator.Proposition(
              element.elementId(), scope, element.typeCode(), element.displayNo()));
    }

    List<PracticeRelation> sortedRelations = new ArrayList<>(entry.relations());
    sortedRelations.sort(Comparator.comparingInt(PracticeRelation::seq));
    Map<String, String> formalIds = new LinkedHashMap<>();
    int relationIndex = 0;
    for (PracticeRelation relation : sortedRelations) {
      formalIds.put(relation.relationId(), String.format("R-%02d", ++relationIndex));
    }
    List<RelationValidator.Relation> existing = new ArrayList<>();
    Map<String, String> expressions = new LinkedHashMap<>();
    List<RenderInputProjection.RelationEntry> relationEntries = new ArrayList<>();
    for (PracticeRelation relation : sortedRelations) {
      String formalId = formalIds.get(relation.relationId());
      RelationValidator.RelationKind kind = parseRelationKind(relation.kind(), relation.relationId());
      List<RelationValidator.Operand> rawOperands = new ArrayList<>();
      for (PracticeOperand operand : relation.operands()) {
        RelationValidator.Role role = parseOperandRole(operand.role(), relation.relationId());
        RelationValidator.OperandKind operandKind =
            parseOperandKind(operand.kind(), relation.relationId());
        String targetId =
            operandKind == RelationValidator.OperandKind.PROPOSITION
                ? operand.id()
                : formalIds.get(operand.id());
        if (targetId == null) {
          throw validationFailed(
              "operands",
              relation.relationId(),
              "嵌套关系引用未定义的内层关系：" + operand.id(),
              null);
        }
        rawOperands.add(
            new RelationValidator.Operand(role, operandKind, targetId, operand.ordinal()));
      }
      List<RelationValidator.Operand> canonical =
          canonicalizeOperands(kind, rawOperands, displayNos);
      RelationValidator.Relation candidate =
          new RelationValidator.Relation(formalId, scope, kind, canonical, null);
      RelationValidator.Result verdict =
          RelationValidator.validateCreate(
              new RelationValidator.Context(scope, propositions, existing), candidate);
      if (verdict instanceof RelationValidator.Rejected rejected) {
        throw relationRejected(rejected);
      }
      if (!(verdict instanceof RelationValidator.Accepted)) {
        throw new ApiException(
            "VALIDATION_FAILED",
            List.of(
                new ErrorResponse.Detail(
                    "relation", formalId, "关系结构校验尚未完成，不能发布", null)));
      }
      String expression =
          buildExpression(kind.name(), canonical, displayNos, expressions);
      existing.add(candidate);
      expressions.put(formalId, expression);
      relationEntries.add(new RenderInputProjection.RelationEntry(candidate, expression));
    }

    List<PracticeElement> orderedElements = new ArrayList<>(entry.elements());
    orderedElements.sort(
        Comparator.comparingInt(PracticeElement::start16)
            .thenComparingInt(PracticeElement::displayNo)
            .thenComparing(PracticeElement::elementId));
    List<RenderInputProjection.Element> renderElements = new ArrayList<>();
    int sourceOrder = 0;
    for (PracticeElement element : orderedElements) {
      renderElements.add(
          new RenderInputProjection.Element(
              element.elementId(),
              scope,
              element.typeCode(),
              element.displayNo(),
              ++sourceOrder));
    }
    String finalId = "final_" + sha256Hex(input.exampleId()).substring(0, 16);
    String generatedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    RenderInputProjection.Snapshot snapshot =
        new RenderInputProjection.Snapshot(
            input.exampleId(),
            caseNo,
            scope,
            input.gRev(),
            input.dRev(),
            R_REV,
            finalId,
            true,
            generatedAt,
            renderElements,
            relationEntries);
    RenderInputProjection.Result projected = RenderInputProjection.projectFormal(snapshot);
    if (projected instanceof RenderInputProjection.Rejected rejected) {
      throw projectionRejected(rejected);
    }
    RenderInput renderInput = ((RenderInputProjection.Projected) projected).input();
    ArgumentGraphLayout.LayoutResult layout =
        ArgumentGraphLayout.layout(
            renderInput,
            new ArgumentGraphLayout.LayoutConfig(
                GraphBridge.VIEWPORT_WIDTH, GraphBridge.VIEWPORT_HEIGHT));
    ArgumentGraphSvg.Layer layer = ArgumentGraphSvg.render(renderInput, layout);
    String svg = renderSvg(kernel, renderInput, snapshot, input, layer, generatedAt);

    LearningService.Version version =
        new LearningService.Version(
            input.exampleId(),
            set.standardSetId(),
            input.sRev(),
            input.docId(),
            input.dRev(),
            input.gRev(),
            input.cRev(),
            input.pRev(),
            R_REV);
    List<LearningService.Item> items = new ArrayList<>();
    for (PracticeElement element : entry.elements()) {
      items.add(
          new LearningService.Item(
              element.elementId(),
              element.typeCode(),
              element.start16(),
              element.end16(),
              element.quoteHash()));
    }
    try {
      return new LearningService.Example(
          version,
          title,
          "REASONING_LOCAL",
          new LearningService.Range(input.range().start16(), input.range().end16()),
          input.reasoningText(),
          items,
          svg);
    } catch (IllegalArgumentException e) {
      throw validationFailed(
          "reasoningText",
          entry.sRev(),
          "学习示例字段校验失败" + (e.getMessage() == null ? "" : "：" + e.getMessage()),
          null);
    }
  }

  private static List<RelationValidator.Operand> canonicalizeOperands(
      RelationValidator.RelationKind kind,
      List<RelationValidator.Operand> operands,
      Map<String, Integer> displayNos) {
    List<RelationValidator.Operand> ordered = new ArrayList<>(operands);
    if (kind == RelationValidator.RelationKind.J || kind == RelationValidator.RelationKind.I) {
      ordered.sort(
          (a, b) -> {
            boolean aProposition = a.kind() == RelationValidator.OperandKind.PROPOSITION;
            boolean bProposition = b.kind() == RelationValidator.OperandKind.PROPOSITION;
            if (aProposition && bProposition) {
              return Integer.compare(
                  displayNos.getOrDefault(a.id(), Integer.MAX_VALUE),
                  displayNos.getOrDefault(b.id(), Integer.MAX_VALUE));
            }
            if (aProposition != bProposition) {
              return aProposition ? -1 : 1;
            }
            return a.id().compareTo(b.id());
          });
    } else {
      ordered.sort(Comparator.comparingInt(RelationValidator.Operand::ordinal));
    }
    List<RelationValidator.Operand> renumbered = new ArrayList<>();
    for (int i = 0; i < ordered.size(); i++) {
      RelationValidator.Operand operand = ordered.get(i);
      renumbered.add(
          new RelationValidator.Operand(
              operand.role(), operand.kind(), operand.id(), i + 1));
    }
    return renumbered;
  }

  private static String buildExpression(
      String kind,
      List<RelationValidator.Operand> operands,
      Map<String, Integer> displayNos,
      Map<String, String> expressions) {
    List<String> parts = new ArrayList<>();
    for (RelationValidator.Operand operand : operands) {
      if (operand.kind() == RelationValidator.OperandKind.PROPOSITION) {
        Integer displayNo = displayNos.get(operand.id());
        parts.add(displayNo == null ? operand.id() : "p" + displayNo);
      } else {
        parts.add(expressions.getOrDefault(operand.id(), operand.id()));
      }
    }
    return kind + "(" + String.join(", ", parts) + ")";
  }

  private static RelationValidator.RelationKind parseRelationKind(String value, String relationId) {
    try {
      return RelationValidator.RelationKind.valueOf(value);
    } catch (RuntimeException e) {
      throw validationFailed("kind", relationId, "关系类型非法：" + value, "S|A|J|M|I");
    }
  }

  private static RelationValidator.Role parseOperandRole(String value, String relationId) {
    try {
      return RelationValidator.Role.valueOf(value);
    } catch (RuntimeException e) {
      throw validationFailed("role", relationId, "操作数角色非法：" + value, "SOURCE|TARGET|MEMBER");
    }
  }

  private static RelationValidator.OperandKind parseOperandKind(String value, String relationId) {
    try {
      return RelationValidator.OperandKind.valueOf(value);
    } catch (RuntimeException e) {
      throw validationFailed("kind", relationId, "操作数类别非法：" + value, "PROPOSITION|RELATION");
    }
  }

  private static String renderSvg(
      PlatformKernel kernel,
      RenderInput input,
      RenderInputProjection.Snapshot snapshot,
      PublishInput publish,
      ArgumentGraphSvg.Layer layer,
      String generatedAt) {
    Map<String, Object> meta = new LinkedHashMap<>();
    meta.put("caseNo", snapshot.caseNo());
    meta.put("gRev", snapshot.gRev());
    meta.put("pRev", input.meta().pRev());
    meta.put("rRev", input.meta().rRev());
    meta.put("finalId", input.meta().finalId());
    meta.put("dRev", snapshot.dRev());
    meta.put("standardSetId", publish.standardSetId());
    meta.put("sRev", publish.sRev());
    meta.put("generatedAt", generatedAt);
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
    sb.append("<metadata>").append(xml(kernel.toJson(meta))).append("</metadata>\n");
    sb.append("<rect width=\"100%\" height=\"100%\" fill=\"#ffffff\"/>\n");
    sb.append(layer.svg());
    sb.append("</svg>\n");
    return sb.toString();
  }

  private static ApiException relationRejected(RelationValidator.Rejected rejected) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    details.add(
        new ErrorResponse.Detail(
            "relationId", rejected.relationId(), rejected.message(), null));
    if (rejected.operand() != null) {
      details.add(
          new ErrorResponse.Detail(
              "operand", rejected.relationId(), String.valueOf(rejected.operand()), null));
    }
    if (!rejected.path().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "path", rejected.relationId(), String.join(" -> ", rejected.path()), null));
    }
    if (!rejected.direct().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "directDependents", rejected.relationId(), String.valueOf(rejected.direct()), null));
    }
    if (!rejected.transitive().isEmpty()) {
      details.add(
          new ErrorResponse.Detail(
              "transitiveDependents",
              rejected.relationId(),
              String.valueOf(rejected.transitive()),
              null));
    }
    return new ApiException("VALIDATION_FAILED", details, rejected.message());
  }

  private static ApiException projectionRejected(RenderInputProjection.Rejected rejected) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (RenderInputProjection.Issue issue : rejected.issues()) {
      details.add(
          new ErrorResponse.Detail(
              issue.kind().name(), issue.targetId(), issue.message(), null));
    }
    String message =
        rejected.issues().isEmpty() ? "正式图示投影校验未通过" : rejected.issues().get(0).message();
    return new ApiException("VALIDATION_FAILED", details, message);
  }

  private void validateClassGrantee(String classId, String subject) {
    Actor target = store.findActor(subject).orElse(null);
    if (target == null
        || !target.enabled()
        || !target.hasRole(PlatformKernel.STUDENT_ROLE)
        || !Objects.equals(target.classId(), classId)
        || !store.isActiveClassMember(classId, subject)) {
      throw validationFailed(
          "subject",
          subject,
          "班级授予受权人须为启用账号、持 STUDENT、classId 与目标班级一致且有效在班成员",
          classId);
    }
  }

  private static PublishInput parsePublish(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, PUBLISH_FIELDS);
    String exampleId = requiredText(payload, "exampleId", MAX_EXAMPLE_ID);
    String standardSetId = requiredText(payload, "standardSetId", MAX_STANDARD_SET_ID);
    String sRev = requiredText(payload, "sRev", MAX_S_REV);
    String docId = requiredText(payload, "docId", MAX_DOC_ID);
    String dRev = requiredText(payload, "dRev", MAX_D_REV);
    String gRev = requiredText(payload, "gRev", MAX_G_REV);
    String cRev = requiredText(payload, "cRev", MAX_C_REV);
    String pRev = requiredText(payload, "pRev", MAX_P_REV);
    String reasoningText = requiredRawText(payload, "reasoningText");
    RangeInput range = parseRange(payload.get("reasoningRange"));
    String title = optionalText(payload, "title", MAX_TITLE);
    String caseNo = optionalText(payload, "caseNo", MAX_CASE_NO);
    return new PublishInput(
        exampleId,
        standardSetId,
        sRev,
        docId,
        dRev,
        gRev,
        cRev,
        pRev,
        reasoningText,
        range,
        title,
        caseNo);
  }

  private static RangeInput parseRange(JsonNode node) {
    if (node == null || !node.isObject()) {
      throw invalidOperand("reasoningRange", "reasoningRange 必填且须为对象", "object");
    }
    checkKnownFields(node, RANGE_FIELDS);
    JsonNode startNode = node.get("start16");
    JsonNode endNode = node.get("end16");
    if (startNode == null || !startNode.isIntegralNumber() || !startNode.canConvertToInt()) {
      throw invalidOperand("reasoningRange.start16", "start16 须为整数", "integer >= 0");
    }
    if (endNode == null || !endNode.isIntegralNumber() || !endNode.canConvertToInt()) {
      throw invalidOperand("reasoningRange.end16", "end16 须为整数", "integer > start16");
    }
    int start16 = startNode.intValue();
    int end16 = endNode.intValue();
    if (start16 < 0) {
      throw invalidOperand("reasoningRange.start16", "start16 须 >= 0", "integer >= 0");
    }
    if (end16 <= start16) {
      throw invalidOperand("reasoningRange.end16", "end16 须大于 start16", "integer > start16");
    }
    return new RangeInput(start16, end16);
  }

  private static GrantInput parseGrant(JsonNode payload) {
    requireObject(payload);
    checkKnownFields(payload, GRANT_FIELDS);
    String subject = requiredText(payload, "subject", MAX_SUBJECT);
    LearningService.Version version = parseVersion(payload.get("version"));
    String classId = optionalText(payload, "classId", MAX_CLASS_ID);
    String expiresAt = optionalText(payload, "expiresAt", MAX_EXPIRES_AT);
    String reason = optionalText(payload, "reason", MAX_REASON);
    return new GrantInput(subject, version, classId, expiresAt, reason);
  }

  private static LearningService.Version parseVersion(JsonNode node) {
    if (node == null || !node.isObject() || node.size() != VERSION_FIELDS.size()) {
      throw invalidOperand("version", "version 须恰好包含 9 个非空字符串字段", "9 fields");
    }
    Map<String, String> values = new LinkedHashMap<>();
    Iterator<String> names = node.fieldNames();
    while (names.hasNext()) {
      String name = names.next();
      if (!VERSION_FIELDS.contains(name)) {
        throw invalidOperand("version." + name, "未知版本字段：" + name, "9 fields");
      }
      JsonNode value = node.get(name);
      if (value == null || !value.isTextual() || value.asText().isBlank()) {
        throw invalidOperand("version." + name, name + " 须为非空白字符串", "non-blank string");
      }
      values.put(name, value.asText());
    }
    if (values.size() != VERSION_FIELDS.size()) {
      throw invalidOperand("version", "version 须恰好包含 9 个非空字符串字段", "9 fields");
    }
    return new LearningService.Version(
        values.get("exampleId"),
        values.get("standardSetId"),
        values.get("sRev"),
        values.get("docId"),
        values.get("dRev"),
        values.get("gRev"),
        values.get("cRev"),
        values.get("pRev"),
        values.get("rRev"));
  }

  private static String parseRevokeReason(JsonNode payload) {
    if (payload == null) {
      return null;
    }
    requireObject(payload);
    checkKnownFields(payload, REVOKE_FIELDS);
    return optionalText(payload, "reason", MAX_REASON);
  }

  private static void requireObject(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw invalidOperand("body", "请求体须为 JSON 对象", "object");
    }
  }

  private static void checkKnownFields(JsonNode payload, Set<String> known) {
    Iterator<String> names = payload.fieldNames();
    while (names.hasNext()) {
      String field = names.next();
      if (!known.contains(field)) {
        throw invalidOperand(field, "未知字段：" + field, "contract");
      }
    }
  }

  private static String requiredText(JsonNode payload, String field, int maxLength) {
    JsonNode node = payload.get(field);
    if (node == null || !node.isTextual()) {
      throw invalidOperand(field, field + " 必填且须为字符串", "non-blank string");
    }
    String value = node.asText().trim();
    if (value.isEmpty() || value.isBlank() || value.length() > maxLength) {
      throw invalidOperand(
          field,
          field + " 须为非空白且不超过 " + maxLength + " 字符的字符串",
          "non-blank string");
    }
    return value;
  }

  private static String requiredRawText(JsonNode payload, String field) {
    JsonNode node = payload.get(field);
    if (node == null || !node.isTextual() || node.asText().isBlank()) {
      throw invalidOperand(field, field + " 必填且须为非空白字符串", "non-blank string");
    }
    return node.asText();
  }

  private static String optionalText(JsonNode payload, String field, int maxLength) {
    if (!payload.has(field) || payload.get(field).isNull()) {
      return null;
    }
    JsonNode node = payload.get(field);
    if (!node.isTextual()) {
      throw invalidOperand(field, field + " 须为字符串", "non-blank string");
    }
    String value = node.asText().trim();
    if (value.isEmpty() || value.isBlank() || value.length() > maxLength) {
      throw invalidOperand(
          field,
          field + " 须为非空白且不超过 " + maxLength + " 字符的字符串",
          "non-blank string");
    }
    return value;
  }

  private static ApiException invalidOperand(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }

  private static ApiException validationFailed(
      String field, String objectId, String reason, String expected) {
    return new ApiException(
        "VALIDATION_FAILED",
        List.of(new ErrorResponse.Detail(field, objectId, reason, expected)));
  }

  private static ResponseEntity<?> noStoreOk(Object body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
  }

  private static Map<String, Object> publishedExampleView(PublishedExample published) {
    LearningService.Example example = published.example();
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("exampleId", example.version().exampleId());
    view.put("title", example.title());
    view.put("coordinateBasis", example.coordinateBasis());
    Map<String, Object> range = new LinkedHashMap<>();
    range.put("start16", example.reasoningRange().start16());
    range.put("end16", example.reasoningRange().end16());
    view.put("reasoningRange", range);
    view.put("reasoningText", example.reasoningText());
    view.put("version", versionView(example.version()));
    view.put("rRev", example.version().rRev());
    view.put("itemCount", example.items().size());
    view.put("svg", example.svg());
    view.put("publishedBy", published.publishedBy());
    view.put("publishedAt", published.publishedAt());
    return view;
  }

  private static Map<String, Object> grantView(LearningObjectGrant grant) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("grantId", grant.grantId());
    view.put("subject", grant.subject());
    view.put("classId", grant.classId());
    view.put("version", versionView(grant.version()));
    view.put("grantedBy", grant.grantedBy());
    view.put("grantedAt", grant.grantedAt());
    view.put("active", grant.active());
    view.put("revokedBy", grant.revokedBy());
    view.put("revokedAt", grant.revokedAt());
    view.put("expiresAt", grant.expiresAt());
    view.put("reason", grant.reason());
    view.put("revocationReason", grant.revocationReason());
    view.put("revision", grant.revision());
    view.put("etag", grant.etag());
    return view;
  }

  private static Map<String, Object> versionView(LearningService.Version version) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("exampleId", version.exampleId());
    view.put("standardSetId", version.standardSetId());
    view.put("sRev", version.sRev());
    view.put("docId", version.docId());
    view.put("dRev", version.dRev());
    view.put("gRev", version.gRev());
    view.put("cRev", version.cRev());
    view.put("pRev", version.pRev());
    view.put("rRev", version.rRev());
    return view;
  }

  private static String xml(String value) {
    return value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;");
  }

  private static String sha256Hex(String text) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private record PublishInput(
      String exampleId,
      String standardSetId,
      String sRev,
      String docId,
      String dRev,
      String gRev,
      String cRev,
      String pRev,
      String reasoningText,
      RangeInput range,
      String title,
      String caseNo) {}

  private record RangeInput(int start16, int end16) {}

  private record GrantInput(
      String subject,
      LearningService.Version version,
      String classId,
      String expiresAt,
      String reason) {}
}
