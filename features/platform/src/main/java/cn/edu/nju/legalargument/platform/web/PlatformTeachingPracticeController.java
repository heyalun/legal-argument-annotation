package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.core.TextInterval;
import cn.edu.nju.legalargument.input.InputOutcome;
import cn.edu.nju.legalargument.input.InputPlatformFacade.FacadeResult;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AnswerRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AssignmentRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.AttemptRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ComparisonParameters;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateReleaseRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.CreateStandardSetRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.ElementInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeElement;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeOperand;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeQuestion;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeRelation;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.PracticeReleaseRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.QuestionInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.RelationInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SaveAnswerRequest;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntry;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardEntryInput;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.StandardSetRecord;
import cn.edu.nju.legalargument.input.TeachingPracticeFacade.SubmitAttemptRequest;
import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.teaching.PlatformTeachingComparisonService;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 教学侧 F10（练习发布与标准标注）与 F11（学生领取、独立作答与提交锁定）HTTP 路由接入（issue #123）。
 *
 * <p>权限与隔离口径：
 * <ul>
 *   <li>全部挂在 {@code /api/v1/teaching/...}，不读取正式库工作项或任务；
 *   <li>对象级授权（V-01/V-02/V-05）：教师仅限本人任课班级且持当前 {@code TEACHER} 角色；
 *       学生仅限当前有效所在班级（{@code classId} 一致且 {@code isActiveClassMember} 为真）且持 {@code STUDENT} 角色；
 *       兼任其他正式角色不扩权；撤权后立即生效（{@code 404 NOT_VISIBLE}）；
 *   <li>学生隔离：同练习学生作答互不可见（{@code 404 NOT_VISIBLE}）；标准未公开时学生禁止读取（{@code 403 SCOPE_DENIED}）；
 *   <li>写命令强制 {@code Idempotency-Key}，版本变更强制 {@code If-Match}，拒绝零副作用。
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/teaching")
public class PlatformTeachingPracticeController {

  private final PlatformKernel kernel;
  private final PlatformStore store;
  private final TeachingPracticeFacade practice;
  private final PlatformTeachingComparisonService comparisons;

  public PlatformTeachingPracticeController(
      PlatformKernel kernel,
      PlatformStore store,
      TeachingPracticeFacade practice,
      PlatformTeachingComparisonService comparisons) {
    this.kernel = kernel;
    this.store = store;
    this.practice = practice;
    this.comparisons = comparisons;
  }

  // ==================== 1. 班级与练习目录（按对象授权裁剪） ====================

  @GetMapping("/classes")
  public ResponseEntity<?> listVisibleClasses(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    List<Map<String, Object>> items = new ArrayList<>();
    for (ClassGroup g : store.listClassGroups()) {
      boolean isTeacher =
          actor.hasRole(PlatformKernel.TEACHER_ROLE) && Objects.equals(g.teacherId(), actor.id());
      boolean isStudent =
          actor.hasRole(PlatformKernel.STUDENT_ROLE)
              && Objects.equals(actor.classId(), g.groupId())
              && store.isActiveClassMember(g.groupId(), actor.id());
      if (!isTeacher && !isStudent) {
        continue;
      }
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("groupId", g.groupId());
      row.put("name", g.name());
      row.put("teacherId", g.teacherId());
      row.put("roleInClass", isTeacher ? "TEACHER" : "STUDENT");
      items.add(row);
    }
    return kernel.jsonOk(
        Map.of(
            "actorId", actor.id(),
            "roles", List.copyOf(actor.roles()),
            "classes", items));
  }

  @GetMapping("/releases")
  public ResponseEntity<?> listVisibleReleases(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    List<Map<String, Object>> items = new ArrayList<>();
    for (Release rel : store.listReleases()) {
      if (!kernel.teachingReleaseVisibleTo(actor, rel)) {
        continue;
      }
      PracticeReleaseRecord detail = practice.findRelease(rel.id()).orElse(null);
      if (detail != null) {
        items.add(releaseView(detail, actor));
      } else {
        Map<String, Object> minimal = new LinkedHashMap<>();
        minimal.put("releaseId", rel.id());
        minimal.put("classId", rel.classId());
        minimal.put("title", rel.title());
        minimal.put("coordinateBasis", TeachingPracticeFacade.COORDINATE_BASIS_REASONING_LOCAL);
        minimal.put("questions", List.of());
        minimal.put("standardPublic", false);
        items.add(minimal);
      }
    }
    return kernel.jsonOk(Map.of("releases", items));
  }

  @GetMapping("/releases/{releaseId}/detail")
  public ResponseEntity<?> getReleaseDetail(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release rel = kernel.visibleTeachingRelease(actor, releaseId);
    PracticeReleaseRecord detail = practice.findRelease(rel.id()).orElse(null);
    if (detail == null) {
      return kernel.jsonOk(
          Map.of(
              "releaseId", rel.id(),
              "classId", rel.classId(),
              "title", rel.title(),
              "coordinateBasis", TeachingPracticeFacade.COORDINATE_BASIS_REASONING_LOCAL,
              "questions", List.of(),
              "standardPublic", false));
    }
    return kernel.jsonOk(releaseView(detail, actor));
  }

  // ==================== 2. F10 教师端：标准集创建、公开与练习发布 ====================

  @GetMapping("/standard-sets")
  public ResponseEntity<?> listStandardSets(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    List<Map<String, Object>> items = new ArrayList<>();
    for (ClassGroup g : store.listClassGroups()) {
      boolean isTeacher =
          actor.hasRole(PlatformKernel.TEACHER_ROLE) && Objects.equals(g.teacherId(), actor.id());
      boolean isStudent =
          actor.hasRole(PlatformKernel.STUDENT_ROLE)
              && Objects.equals(actor.classId(), g.groupId())
              && store.isActiveClassMember(g.groupId(), actor.id());
      if (!isTeacher && !isStudent) {
        continue;
      }
      for (StandardSetRecord set : practice.listStandardSetsByClass(g.groupId())) {
        if (isTeacher
            || (set.published()
                && hasStudentSubmittedForStandardSet(actor.id(), g.groupId(), set.standardSetId()))) {
          items.add(standardSetView(set));
        }
      }
    }
    return kernel.jsonOk(Map.of("standardSets", items));
  }

  @PostMapping("/standard-sets")
  public ResponseEntity<?> createStandardSet(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "TEACHING_CREATE_STANDARD_SET";
    String scope = "standard-sets";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, scope, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    requireObject(payload);
    String classId = requiredText(payload, "classId");
    kernel.requireTaughtClass(actor, classId, action);

    CreateStandardSetRequest req = parseCreateStandardSet(payload, classId, actor.id());
    FacadeResult<StandardSetRecord> result = practice.createStandardSet(req);
    if (!result.ok()) {
      throw toApiException(result);
    }
    if (result.data().published()) {
      comparisons.onStandardPublished(result.data());
    }
    Map<String, Object> view = standardSetView(result.data());
    kernel.recordAudit(
        actor,
        action,
        result.data().standardSetId(),
        "创建教学标准集 " + result.data().standardSetId() + "（班级 " + classId + "）",
        "OTHER",
        null,
        view);
    kernel.recordSuccess(
        actor, action, scope, idemKey, requestHash, 200, view, result.data().revision());
    return kernel.jsonOk(view);
  }

  @GetMapping("/standard-sets/{standardSetId}")
  public ResponseEntity<?> getStandardSet(
      @PathVariable String standardSetId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    StandardSetRecord set = practice.findStandardSet(standardSetId).orElse(null);
    if (set == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    ClassGroup group = store.classGroup(set.classId());
    if (group == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    boolean isTeacher =
        actor.hasRole(PlatformKernel.TEACHER_ROLE) && Objects.equals(group.teacherId(), actor.id());
    if (isTeacher) {
      return kernel.jsonOk(standardSetView(set));
    }
    boolean isClassStudent =
        actor.hasRole(PlatformKernel.STUDENT_ROLE)
            && Objects.equals(actor.classId(), set.classId())
            && store.isActiveClassMember(set.classId(), actor.id());
    if (!isClassStudent) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!set.published()) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "standardSetId", standardSetId, "标准标注尚未公开，暂不可查看", "published=true")),
          "标准标注尚未公开，暂不可查看");
    }
    if (!hasStudentSubmittedForStandardSet(actor.id(), set.classId(), set.standardSetId())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "standardSetId",
                  standardSetId,
                  "须先完成本人作答提交后，方可查看已公开标准标注（BR09 / UC16）",
                  "submittedAttempt=true")),
          "须先完成本人作答提交后，方可查看已公开标准标注（BR09 / UC16）");
    }
    return kernel.jsonOk(standardSetView(set));
  }

  @PostMapping("/standard-sets/{standardSetId}/publish")
  public ResponseEntity<?> publishStandardSet(
      @PathVariable String standardSetId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    StandardSetRecord existing = practice.findStandardSet(standardSetId).orElse(null);
    if (existing == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    if (!isClassTeacher(actor, existing.classId())) {
      if (isActiveClassStudent(actor, existing.classId())) {
        throw new ApiException(
            "SCOPE_DENIED",
            List.of(new ErrorResponse.Detail("operation", standardSetId, "仅任课教师可公开标准标注", "TEACHER")),
            "仅任课教师可公开标准标注");
      }
      throw new ApiException("NOT_VISIBLE");
    }
    String action = "TEACHING_PUBLISH_STANDARD_SET";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, standardSetId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }

    Map<String, Object> before = standardSetView(existing);
    FacadeResult<StandardSetRecord> result =
        practice.publishStandardSet(standardSetId, actor.id(), ifMatch, Instant.now());
    if (!result.ok()) {
      throw toApiException(result);
    }
    comparisons.onStandardPublished(result.data());
    Map<String, Object> after = standardSetView(result.data());
    kernel.recordAudit(
        actor,
        action,
        standardSetId,
        "公开教学标准集 " + standardSetId,
        "OTHER",
        before,
        after);
    kernel.recordSuccess(
        actor, action, standardSetId, idemKey, requestHash, 200, after, result.data().revision());
    return kernel.jsonOk(after);
  }

  @PostMapping("/releases")
  public ResponseEntity<?> createRelease(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = "TEACHING_PUBLISH_RELEASE";
    String scope = "releases";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, scope, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    requireObject(payload);
    String classId = requiredText(payload, "classId");
    kernel.requireTaughtClass(actor, classId, action);

    List<String> audienceStudentIds = resolveAudienceSnapshot(payload, classId);
    CreateReleaseRequest req = parseCreateRelease(payload, classId, actor.id(), audienceStudentIds);
    FacadeResult<PracticeReleaseRecord> result = practice.createRelease(req);
    if (!result.ok()) {
      throw toApiException(result);
    }
    PracticeReleaseRecord created = result.data();
    // 同步登记至平台 store.releases，使既有 GET /api/v1/teaching/releases/{releaseId} 与权限体系完全同源
    store.putRelease(new Release(created.releaseId(), created.classId(), created.title()));

    Map<String, Object> view = releaseView(created, actor);
    kernel.recordAudit(
        actor,
        action,
        created.releaseId(),
        "发布教学练习 " + created.releaseId() + "（班级 " + created.classId() + "）",
        "OTHER",
        null,
        view);
    kernel.recordSuccess(
        actor, action, scope, idemKey, requestHash, 200, view, created.revision());
    return kernel.jsonOk(view);
  }

  @GetMapping("/releases/{releaseId}/assignments")
  public ResponseEntity<?> listReleaseAssignments(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release rel = kernel.visibleTeachingRelease(actor, releaseId);
    if (!isClassTeacher(actor, rel.classId())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("operation", releaseId, "仅本班任课教师可查看全班布置与提交汇总", "TEACHER")),
          "仅本班任课教师可查看全班布置与提交汇总");
    }
    PracticeReleaseRecord detail = practice.findRelease(releaseId).orElse(null);
    Map<String, AssignmentRecord> byStudent = new LinkedHashMap<>();
    for (AssignmentRecord a : practice.listAssignmentsByRelease(releaseId)) {
      byStudent.put(a.studentId(), a);
    }
    Set<String> allStudents = new LinkedHashSet<>();
    if (detail != null && detail.audienceSnapshotFixed()) {
      // 新发布：严格以发布时固定受众快照为唯一应交名单，不并入快照外成员，不改变应交分母
      allStudents.addAll(detail.audienceStudentIds());
    } else {
      // 历史无快照旧发布兼容分支
      if (detail != null && detail.audienceStudentIds() != null) {
        allStudents.addAll(detail.audienceStudentIds());
      }
      allStudents.addAll(byStudent.keySet());
    }

    List<Map<String, Object>> rows = new ArrayList<>();
    int claimedCount = 0;
    int submittedCount = 0;
    for (String studentId : allStudents) {
      AssignmentRecord asgn = byStudent.get(studentId);
      if (asgn != null) {
        claimedCount++;
      }
      // UC28 / BR09：教师端仅可见已提交锁定的快照，未提交草稿仅学生本人可读
      List<AttemptRecord> submittedAttempts =
          asgn == null
              ? List.of()
              : practice.listAttemptsByAssignment(asgn.assignmentId()).stream()
                  .filter(PlatformTeachingPracticeController::isSubmittedAttempt)
                  .toList();
      boolean hasSubmitted = !submittedAttempts.isEmpty();
      if (hasSubmitted) {
        submittedCount++;
      }
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("assignmentId", asgn == null ? null : asgn.assignmentId());
      row.put("releaseId", releaseId);
      row.put("classId", rel.classId());
      row.put("studentId", studentId);
      row.put("claimed", asgn != null);
      row.put("active", asgn != null && asgn.active());
      row.put("assignedAt", asgn == null ? (detail == null ? null : detail.publishedAt()) : asgn.assignedAt());
      row.put("submitted", hasSubmitted);
      row.put("submittedAttemptCount", submittedAttempts.size());
      row.put(
          "latestSubmittedAt",
          hasSubmitted ? submittedAttempts.get(submittedAttempts.size() - 1).submittedAt() : null);
      row.put(
          "attempts",
          submittedAttempts.stream().map(PlatformTeachingPracticeController::attemptView).toList());
      rows.add(row);
    }

    int assignedCount = allStudents.size();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("releaseId", releaseId);
    body.put("classId", rel.classId());
    body.put("audienceStudentIds", List.copyOf(allStudents));
    body.put("assignedCount", assignedCount);
    body.put("claimedCount", claimedCount);
    body.put("submittedCount", submittedCount);
    body.put("unsubmittedCount", assignedCount - submittedCount);
    body.put("assignments", rows);
    return kernel.jsonOk(body);
  }

  // ==================== 3. F11 学生端：领取、独立作答草稿与提交锁定 ====================

  @PostMapping("/releases/{releaseId}/assignments/claim")
  public ResponseEntity<?> claimAssignment(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    Release rel = kernel.visibleTeachingRelease(actor, releaseId);
    if (!isActiveClassStudent(actor, rel.classId())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("operation", releaseId, "仅本班有效学生可领取练习作答", "STUDENT")),
          "仅本班有效学生可领取练习作答");
    }
    PracticeReleaseRecord detail = practice.findRelease(releaseId).orElse(null);
    if (detail != null && !detail.allowsStudent(actor.id())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "audienceStudentIds",
                  releaseId,
                  "当前学生不在本次练习的发布受众名单内，不可领取作答",
                  "in release audience")),
          "当前学生不在本次练习的发布受众名单内，不可领取作答");
    }
    String action = "TEACHING_CLAIM_ASSIGNMENT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, releaseId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    FacadeResult<AssignmentRecord> res = practice.claimAssignment(releaseId, actor.id(), Instant.now());
    if (!res.ok()) {
      throw toApiException(res);
    }
    List<AttemptRecord> atts = practice.listAttemptsByAssignment(res.data().assignmentId());
    Map<String, Object> view = assignmentView(res.data(), atts);
    kernel.recordAudit(
        actor,
        action,
        res.data().assignmentId(),
        "学生领取练习 " + releaseId,
        "OTHER",
        null,
        view);
    kernel.recordSuccess(actor, action, releaseId, idemKey, requestHash, 200, view, 1);
    return kernel.jsonOk(view);
  }

  @GetMapping("/releases/{releaseId}/assignments/me")
  public ResponseEntity<?> getMyAssignment(
      @PathVariable String releaseId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    Release rel = kernel.visibleTeachingRelease(actor, releaseId);
    if (!isActiveClassStudent(actor, rel.classId())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(new ErrorResponse.Detail("operation", releaseId, "仅本班有效学生可查看本人布置", "STUDENT")),
          "仅本班有效学生可查看本人布置");
    }
    PracticeReleaseRecord detail = practice.findRelease(releaseId).orElse(null);
    if (detail != null && !detail.allowsStudent(actor.id())) {
      throw new ApiException(
          "SCOPE_DENIED",
          List.of(
              new ErrorResponse.Detail(
                  "audienceStudentIds",
                  releaseId,
                  "当前学生不在本次练习的发布受众名单内，不可查看或领取本人布置",
                  "in release audience")),
          "当前学生不在本次练习的发布受众名单内，不可查看或领取本人布置");
    }
    AssignmentRecord asgn =
        practice.findAssignmentByReleaseAndStudent(releaseId, actor.id()).orElse(null);
    if (asgn == null) {
      Map<String, Object> empty = new LinkedHashMap<>();
      empty.put("claimed", false);
      empty.put("releaseId", releaseId);
      empty.put("studentId", actor.id());
      empty.put("assignment", null);
      return kernel.jsonOk(empty);
    }
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("claimed", true);
    body.put("releaseId", releaseId);
    body.put("studentId", actor.id());
    body.put("assignment", assignmentView(asgn, practice.listAttemptsByAssignment(asgn.assignmentId())));
    return kernel.jsonOk(body);
  }

  @PostMapping("/assignments/{assignmentId}/attempts")
  public ResponseEntity<?> openDraftAttempt(
      @PathVariable String assignmentId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    AssignmentRecord asgn = requireOwnActiveAssignment(actor, assignmentId);
    String action = "TEACHING_OPEN_ATTEMPT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, assignmentId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    FacadeResult<AttemptRecord> res =
        practice.openOrGetDraftAttempt(asgn.assignmentId(), actor.id(), Instant.now());
    if (!res.ok()) {
      throw toApiException(res);
    }
    Map<String, Object> view = attemptView(res.data());
    kernel.recordSuccess(
        actor, action, assignmentId, idemKey, requestHash, 200, view, res.data().revision());
    return kernel.jsonOk(view);
  }

  @PutMapping("/attempts/{attemptId}/answers/{questionId}")
  public ResponseEntity<?> saveAnswer(
      @PathVariable String attemptId,
      @PathVariable String questionId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    AttemptRecord existing = requireOwnActiveAttempt(actor, attemptId);
    String action = "TEACHING_SAVE_ANSWER";
    String scope = attemptId + ":" + questionId;
    String requestHash = RequestHasher.hash("PUT", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, scope, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    JsonNode payload = kernel.validatePayload(rawBody);
    requireObject(payload);
    List<ElementInput> elements = parseElements(payload.get("elements"));
    List<RelationInput> relations = parseRelations(payload.get("relations"));
    FacadeResult<AttemptRecord> res =
        practice.saveAnswer(
            new SaveAnswerRequest(
                existing.attemptId(),
                questionId,
                actor.id(),
                ifMatch,
                elements,
                relations,
                Instant.now()));
    if (!res.ok()) {
      throw toApiException(res);
    }
    Map<String, Object> view = attemptView(res.data());
    kernel.recordSuccess(
        actor, action, scope, idemKey, requestHash, 200, view, res.data().revision());
    return kernel.jsonOk(view);
  }

  @PostMapping("/attempts/{attemptId}/submit")
  public ResponseEntity<?> submitAttempt(
      @PathVariable String attemptId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "If-Match", required = false) String ifMatch,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    AttemptRecord existing = requireOwnActiveAttempt(actor, attemptId);
    String action = "TEACHING_SUBMIT_ATTEMPT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, attemptId, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    Map<String, Object> before = attemptView(existing);
    FacadeResult<AttemptRecord> res =
        practice.submitAttempt(
            new SubmitAttemptRequest(existing.attemptId(), actor.id(), ifMatch, Instant.now()));
    if (!res.ok()) {
      throw toApiException(res);
    }
    comparisons.onAttemptSubmitted(res.data());
    Map<String, Object> after = attemptView(res.data());
    kernel.recordAudit(
        actor,
        action,
        attemptId,
        "学生提交并锁定教学作答 " + attemptId,
        "OTHER",
        before,
        after);
    kernel.recordSuccess(
        actor, action, attemptId, idemKey, requestHash, 200, after, res.data().revision());
    return kernel.jsonOk(after);
  }

  @GetMapping("/attempts/{attemptId}")
  public ResponseEntity<?> getAttempt(
      @PathVariable String attemptId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    AttemptRecord attempt = practice.findAttempt(attemptId).orElse(null);
    if (attempt == null) {
      throw new ApiException("NOT_VISIBLE");
    }
    // 学生本人（仍为本班有效成员）可读自己的草稿与已提交作答；
    // 任课教师仅可读已提交锁定的作答快照（未提交草稿仅本人可读，UC28 / BR09）；同班其他学生统一 404 NOT_VISIBLE
    if (Objects.equals(attempt.studentId(), actor.id())
        && isActiveClassStudent(actor, attempt.classId())) {
      return kernel.jsonOk(attemptView(attempt));
    }
    if (isClassTeacher(actor, attempt.classId()) && isSubmittedAttempt(attempt)) {
      return kernel.jsonOk(attemptView(attempt));
    }
    throw new ApiException("NOT_VISIBLE");
  }

  // ==================== 授权辅助 ====================

  private boolean isClassTeacher(Actor actor, String classId) {
    ClassGroup group = store.classGroup(classId);
    return group != null
        && actor.hasRole(PlatformKernel.TEACHER_ROLE)
        && Objects.equals(group.teacherId(), actor.id());
  }

  private boolean isActiveClassStudent(Actor actor, String classId) {
    return actor.hasRole(PlatformKernel.STUDENT_ROLE)
        && Objects.equals(actor.classId(), classId)
        && store.isActiveClassMember(classId, actor.id());
  }

  private static boolean isSubmittedAttempt(AttemptRecord att) {
    return att != null && !att.draft() && att.submittedAt() != null;
  }

  private boolean hasStudentSubmittedForRelease(String studentId, String releaseId) {
    AssignmentRecord asgn =
        practice.findAssignmentByReleaseAndStudent(releaseId, studentId).orElse(null);
    if (asgn == null) {
      return false;
    }
    return practice.listAttemptsByAssignment(asgn.assignmentId()).stream()
        .anyMatch(PlatformTeachingPracticeController::isSubmittedAttempt);
  }

  private boolean hasStudentSubmittedForStandardSet(
      String studentId, String classId, String standardSetId) {
    for (PracticeReleaseRecord rel : practice.listReleasesByClass(classId)) {
      if (Objects.equals(rel.standardSetId(), standardSetId)
          && hasStudentSubmittedForRelease(studentId, rel.releaseId())) {
        return true;
      }
    }
    return false;
  }

  private List<String> resolveAudienceSnapshot(JsonNode payload, String classId) {
    List<String> activeStudents =
        store.actors().stream()
            .filter(
                a ->
                    a.hasRole(PlatformKernel.STUDENT_ROLE)
                        && Objects.equals(a.classId(), classId)
                        && store.isActiveClassMember(classId, a.id()))
            .map(Actor::id)
            .toList();
    JsonNode node = payload.get("audienceStudentIds");
    if (node == null || node.isNull()) {
      return activeStudents;
    }
    if (!node.isArray()) {
      throw invalidOperand("audienceStudentIds", "audienceStudentIds 须为字符串数组", "string[]");
    }
    Set<String> activeSet = new LinkedHashSet<>(activeStudents);
    List<String> selected = new ArrayList<>();
    for (JsonNode item : node) {
      if (item == null || !item.isTextual() || item.asText().trim().isEmpty()) {
        throw invalidOperand("audienceStudentIds", "受众学生 ID 须为非空字符串", "non-blank string");
      }
      String sid = item.asText().trim();
      if (!activeSet.contains(sid)) {
        throw new ApiException(
            "VALIDATION_FAILED",
            List.of(
                new ErrorResponse.Detail(
                    "audienceStudentIds",
                    sid,
                    "受众学生须为目标班级当前有效学生成员",
                    classId)),
            "受众学生须为目标班级当前有效学生成员");
      }
      if (!selected.contains(sid)) {
        selected.add(sid);
      }
    }
    return List.copyOf(selected);
  }

  private AssignmentRecord requireOwnActiveAssignment(Actor actor, String assignmentId) {
    AssignmentRecord asgn = practice.findAssignment(assignmentId).orElse(null);
    if (asgn == null
        || !Objects.equals(asgn.studentId(), actor.id())
        || !isActiveClassStudent(actor, asgn.classId())) {
      throw new ApiException("NOT_VISIBLE");
    }
    return asgn;
  }

  private AttemptRecord requireOwnActiveAttempt(Actor actor, String attemptId) {
    AttemptRecord attempt = practice.findAttempt(attemptId).orElse(null);
    if (attempt == null
        || !Objects.equals(attempt.studentId(), actor.id())
        || !isActiveClassStudent(actor, attempt.classId())) {
      throw new ApiException("NOT_VISIBLE");
    }
    return attempt;
  }

  // ==================== 请求解析与视图投影 ====================

  private static CreateStandardSetRequest parseCreateStandardSet(
      JsonNode payload, String classId, String creatorId) {
    String setId = optionalText(payload, "standardSetId");
    String title = requiredText(payload, "title");
    String gRev = optionalText(payload, "gRev");
    boolean publishImmediately = payload.path("publishImmediately").asBoolean(false);
    JsonNode stdNodes = payload.get("standards");
    if (stdNodes == null || !stdNodes.isArray()) {
      throw invalidOperand("standards", "standards 必填且须为数组", "array");
    }
    List<StandardEntryInput> entries = new ArrayList<>();
    for (JsonNode n : stdNodes) {
      if (n == null || !n.isObject()) {
        throw invalidOperand("standards", "标准项须为对象", "object");
      }
      entries.add(
          new StandardEntryInput(
              optionalText(n, "sRev"),
              requiredText(n, "questionId"),
              requiredText(n, "reasoningText"),
              parseElements(n.get("elements")),
              parseRelations(n.get("relations"))));
    }
    return new CreateStandardSetRequest(
        setId, classId, title, gRev, publishImmediately, creatorId, Instant.now(), entries);
  }

  private static CreateReleaseRequest parseCreateRelease(
      JsonNode payload, String classId, String creatorId, List<String> audienceStudentIds) {
    String releaseId = optionalText(payload, "releaseId");
    String title = requiredText(payload, "title");
    String tRev = optionalText(payload, "tRev");
    String gRev = optionalText(payload, "gRev");
    String standardSetId = optionalText(payload, "standardSetId");
    String policy = optionalText(payload, "attemptPolicyVersion");
    String attemptPolicy = optionalText(payload, "attemptPolicy");
    int maxAttempts = payload.has("maxAttempts") ? payload.path("maxAttempts").asInt(1) : 1;
    String annotationScope = optionalText(payload, "annotationScope");
    String deadlineAt = optionalText(payload, "deadlineAt");
    ComparisonParameters comparisonParameters = parseComparisonParameters(payload);
    JsonNode qNodes = payload.get("questions");
    if (qNodes == null || !qNodes.isArray()) {
      throw invalidOperand("questions", "questions 必填且须为数组", "array");
    }
    List<QuestionInput> questions = new ArrayList<>();
    for (JsonNode n : qNodes) {
      if (n == null || !n.isObject()) {
        throw invalidOperand("questions", "题目项须为对象", "object");
      }
      String text = requiredText(n, "reasoningText");
      TextInterval range = null;
      JsonNode rNode = n.get("reasoningRange");
      if (rNode != null && rNode.isObject()) {
        int s = rNode.path("start16").asInt(-1);
        int e = rNode.path("end16").asInt(-1);
        range = new TextInterval(s, e);
      }
      questions.add(
          new QuestionInput(
              requiredText(n, "questionId"),
              optionalText(n, "title"),
              optionalText(n, "docId"),
              optionalText(n, "dRev"),
              optionalText(n, "gRev"),
              optionalText(n, "prompt"),
              range,
              text));
    }
    return new CreateReleaseRequest(
        releaseId,
        classId,
        title,
        tRev,
        gRev,
        standardSetId,
        policy,
        attemptPolicy,
        maxAttempts,
        annotationScope,
        deadlineAt,
        audienceStudentIds,
        questions,
        creatorId,
        Instant.now(),
        comparisonParameters);
  }

  private static ComparisonParameters parseComparisonParameters(JsonNode payload) {
    JsonNode node = payload.get("comparisonParameters");
    if (node == null || node.isNull()) {
      return ComparisonParameters.defaults();
    }
    if (!node.isObject()) {
      throw invalidOperand("comparisonParameters", "comparisonParameters 须为对象", "object");
    }
    BigDecimal element = ComparisonParameters.DEFAULT_ELEMENT_WEIGHT;
    BigDecimal relation = ComparisonParameters.DEFAULT_RELATION_WEIGHT;
    JsonNode weights = node.get("weights");
    if (weights != null && !weights.isNull()) {
      if (!weights.isObject()) {
        throw invalidOperand(
            "comparisonParameters.weights", "weights 须为对象 {element, relation}", "object");
      }
      element = optionalNumber(weights, "element", "comparisonParameters.weights.element", element);
      relation =
          optionalNumber(weights, "relation", "comparisonParameters.weights.relation", relation);
    }
    double threshold = ComparisonParameters.DEFAULT_ALIGNMENT_SCORE_THRESHOLD;
    JsonNode thresholdNode = node.get("alignmentScoreThreshold");
    if (thresholdNode != null && !thresholdNode.isNull()) {
      if (!thresholdNode.isNumber()) {
        throw invalidOperand(
            "comparisonParameters.alignmentScoreThreshold",
            "alignmentScoreThreshold 须为数值",
            "number in (0,1]");
      }
      threshold = thresholdNode.doubleValue();
    }
    int tolerance = ComparisonParameters.DEFAULT_BOUNDARY_TOLERANCE_CHARS;
    JsonNode toleranceNode = node.get("boundaryToleranceChars");
    if (toleranceNode != null && !toleranceNode.isNull()) {
      if (!toleranceNode.isIntegralNumber() || !toleranceNode.canConvertToInt()) {
        throw invalidOperand(
            "comparisonParameters.boundaryToleranceChars",
            "boundaryToleranceChars 须为非负整数",
            "integer >= 0");
      }
      tolerance = toleranceNode.intValue();
    }
    List<String> granularity = ComparisonParameters.DEFAULT_COUNTING_GRANULARITY;
    JsonNode granularityNode = node.get("countingGranularity");
    if (granularityNode != null && !granularityNode.isNull()) {
      if (!granularityNode.isArray()) {
        throw invalidOperand(
            "comparisonParameters.countingGranularity",
            "countingGranularity 须为字符串数组",
            "[\"element\",\"relation\"]");
      }
      List<String> parsed = new ArrayList<>();
      for (JsonNode item : granularityNode) {
        if (item == null || !item.isTextual()) {
          throw invalidOperand(
              "comparisonParameters.countingGranularity",
              "countingGranularity 元素须为字符串",
              "[\"element\",\"relation\"]");
        }
        parsed.add(item.asText().trim());
      }
      granularity = parsed;
    }
    return new ComparisonParameters(element, relation, threshold, tolerance, granularity);
  }

  private static BigDecimal optionalNumber(
      JsonNode node, String field, String displayField, BigDecimal fallback) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      return fallback;
    }
    if (!value.isNumber()) {
      throw invalidOperand(displayField, displayField + " 须为 [0,1] 数值", "number in [0,1]");
    }
    return value.decimalValue();
  }

  private static List<ElementInput> parseElements(JsonNode node) {
    if (node == null || !node.isArray()) {
      throw invalidOperand("elements", "elements 必填且须为数组", "array");
    }
    List<ElementInput> out = new ArrayList<>();
    for (JsonNode item : node) {
      if (item == null || !item.isObject()) {
        throw invalidOperand("elements", "要素项须为对象", "object");
      }
      out.add(
          new ElementInput(
              optionalText(item, "elementId"),
              item.path("displayNo").asInt(0),
              item.path("start16").asInt(-1),
              item.path("end16").asInt(-1),
              requiredText(item, "typeCode"),
              optionalText(item, "quoteHash"),
              optionalText(item, "reason")));
    }
    return out;
  }

  private static List<RelationInput> parseRelations(JsonNode node) {
    if (node == null || node.isNull()) {
      return List.of();
    }
    if (!node.isArray()) {
      throw invalidOperand("relations", "relations 须为数组", "array");
    }
    List<RelationInput> out = new ArrayList<>();
    for (JsonNode item : node) {
      if (item == null || !item.isObject()) {
        throw invalidOperand("relations", "关系项须为对象", "object");
      }
      List<PracticeOperand> ops = new ArrayList<>();
      JsonNode opNodes = item.get("operands");
      if (opNodes != null && opNodes.isArray()) {
        for (JsonNode op : opNodes) {
          ops.add(
              new PracticeOperand(
                  op.path("role").asText(""),
                  op.path("kind").asText(""),
                  op.path("id").asText(""),
                  op.path("ordinal").asInt(0)));
        }
      }
      out.add(
          new RelationInput(
              optionalText(item, "relationId"),
              requiredText(item, "kind"),
              item.path("seq").asInt(0),
              optionalText(item, "expression"),
              ops));
    }
    return out;
  }

  private Map<String, Object> releaseView(PracticeReleaseRecord rel, Actor actor) {
    StandardSetRecord stdSet =
        rel.standardSetId() == null ? null : practice.findStandardSet(rel.standardSetId()).orElse(null);
    boolean standardPublic = stdSet != null && stdSet.published();
    boolean isTeacher = isClassTeacher(actor, rel.classId());
    boolean studentSubmitted = !isTeacher && hasStudentSubmittedForRelease(actor.id(), rel.releaseId());

    Map<String, Object> view = new LinkedHashMap<>();
    view.put("releaseId", rel.releaseId());
    view.put("classId", rel.classId());
    view.put("title", rel.title());
    view.put("tRev", rel.tRev());
    view.put("gRev", rel.gRev());
    view.put("standardSetId", rel.standardSetId());
    view.put("sRevs", stdSet == null ? List.of() : stdSet.standards().stream().map(StandardEntry::sRev).toList());
    view.put("standardPublic", standardPublic);
    view.put("studentSubmitted", studentSubmitted);
    view.put("standardReadable", stdSet != null && (isTeacher || (standardPublic && studentSubmitted)));
    view.put("attemptPolicyVersion", rel.attemptPolicyVersion());
    view.put("attemptPolicy", rel.attemptPolicy());
    view.put("maxAttempts", rel.maxAttempts());
    view.put("annotationScope", rel.annotationScope());
    view.put("deadlineAt", rel.deadlineAt());
    view.put("comparisonParameters", comparisonParametersView(rel.comparisonParameters()));
    view.put("assignedCount", rel.audienceStudentIds() == null ? 0 : rel.audienceStudentIds().size());
    if (isTeacher) {
      view.put("audienceStudentIds", rel.audienceStudentIds() == null ? List.of() : rel.audienceStudentIds());
    }
    view.put("coordinateBasis", rel.coordinateBasis());
    view.put("createdBy", rel.createdBy());
    view.put("publishedAt", rel.publishedAt());
    view.put("revision", rel.revision());
    view.put("etag", rel.etag());
    List<Map<String, Object>> qViews = new ArrayList<>();
    for (PracticeQuestion q : rel.questions()) {
      Map<String, Object> qm = new LinkedHashMap<>();
      qm.put("questionId", q.questionId());
      qm.put("title", q.title());
      qm.put("docId", q.docId());
      qm.put("dRev", q.dRev());
      qm.put("gRev", q.gRev());
      qm.put("prompt", q.prompt());
      qm.put("reasoningRange", Map.of("start16", q.reasoningRange().start16(), "end16", q.reasoningRange().end16()));
      qm.put("reasoningText", q.reasoningText());
      qm.put("contentHash", q.contentHash());
      qViews.add(qm);
    }
    view.put("questions", qViews);
    return view;
  }

  private static Map<String, Object> comparisonParametersView(ComparisonParameters params) {
    ComparisonParameters effective =
        params == null ? ComparisonParameters.defaults() : params;
    Map<String, Object> weights = new LinkedHashMap<>();
    weights.put("element", effective.elementWeight());
    weights.put("relation", effective.relationWeight());
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("weights", weights);
    view.put("alignmentScoreThreshold", effective.alignmentScoreThreshold());
    view.put("boundaryToleranceChars", effective.boundaryToleranceChars());
    view.put("countingGranularity", effective.countingGranularity());
    return view;
  }

  private static Map<String, Object> standardSetView(StandardSetRecord set) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("standardSetId", set.standardSetId());
    view.put("classId", set.classId());
    view.put("title", set.title());
    view.put("gRev", set.gRev());
    view.put("coordinateBasis", set.coordinateBasis());
    view.put("published", set.published());
    view.put("publishedAt", set.publishedAt());
    view.put("publishedBy", set.publishedBy());
    view.put("createdBy", set.createdBy());
    view.put("createdAt", set.createdAt());
    view.put("revision", set.revision());
    view.put("etag", set.etag());
    List<Map<String, Object>> stdList = new ArrayList<>();
    for (StandardEntry s : set.standards()) {
      Map<String, Object> sm = new LinkedHashMap<>();
      sm.put("sRev", s.sRev());
      sm.put("questionId", s.questionId());
      sm.put("contentHash", s.contentHash());
      sm.put("elements", elementsView(s.elements()));
      sm.put("relations", relationsView(s.relations()));
      stdList.add(sm);
    }
    view.put("standards", stdList);
    return view;
  }

  private static Map<String, Object> assignmentView(
      AssignmentRecord asgn, List<AttemptRecord> attempts) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("assignmentId", asgn.assignmentId());
    view.put("releaseId", asgn.releaseId());
    view.put("classId", asgn.classId());
    view.put("studentId", asgn.studentId());
    view.put("active", asgn.active());
    view.put("assignedAt", asgn.assignedAt());
    view.put("attempts", attempts.stream().map(PlatformTeachingPracticeController::attemptView).toList());
    return view;
  }

  private static Map<String, Object> attemptView(AttemptRecord att) {
    Map<String, Object> view = new LinkedHashMap<>();
    view.put("attemptId", att.attemptId());
    view.put("assignmentId", att.assignmentId());
    view.put("releaseId", att.releaseId());
    view.put("classId", att.classId());
    view.put("studentId", att.studentId());
    view.put("ordinal", att.ordinal());
    view.put("draft", att.draft());
    view.put("locked", !att.draft() && att.submittedAt() != null);
    view.put("createdAt", att.createdAt());
    view.put("submittedAt", att.submittedAt());
    view.put("revision", att.revision());
    view.put("etag", att.etag());
    Map<String, Object> answers = new LinkedHashMap<>();
    for (var entry : att.answers().entrySet()) {
      AnswerRecord ans = entry.getValue();
      Map<String, Object> am = new LinkedHashMap<>();
      am.put("questionId", ans.questionId());
      am.put("answerHash", ans.answerHash());
      am.put("updatedAt", ans.updatedAt());
      am.put("elements", elementsView(ans.elements()));
      am.put("relations", relationsView(ans.relations()));
      answers.put(entry.getKey(), am);
    }
    view.put("answers", answers);
    return view;
  }

  private static List<Map<String, Object>> elementsView(List<PracticeElement> elements) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (PracticeElement e : elements) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("elementId", e.elementId());
      m.put("displayNo", e.displayNo());
      m.put("start16", e.start16());
      m.put("end16", e.end16());
      m.put("typeCode", e.typeCode());
      m.put("quoteHash", e.quoteHash());
      m.put("quote", e.quote());
      m.put("reason", e.reason());
      out.add(m);
    }
    return out;
  }

  private static List<Map<String, Object>> relationsView(List<PracticeRelation> relations) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (PracticeRelation r : relations) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("relationId", r.relationId());
      m.put("kind", r.kind());
      m.put("seq", r.seq());
      m.put("expression", r.expression());
      List<Map<String, Object>> ops = new ArrayList<>();
      for (PracticeOperand op : r.operands()) {
        ops.add(
            Map.of(
                "role", op.role(),
                "kind", op.kind(),
                "id", op.id(),
                "ordinal", op.ordinal()));
      }
      m.put("operands", ops);
      out.add(m);
    }
    return out;
  }

  private static ApiException toApiException(FacadeResult<?> res) {
    List<ErrorResponse.Detail> details = new ArrayList<>();
    for (InputOutcome.Detail d : res.details()) {
      details.add(new ErrorResponse.Detail(d.field(), d.objectId(), d.reason(), d.expected()));
    }
    return new ApiException(res.errorCode(), details, res.message());
  }

  private static void requireObject(JsonNode payload) {
    if (payload == null || !payload.isObject()) {
      throw invalidOperand("body", "请求体须为 JSON 对象", "object");
    }
  }

  private static String requiredText(JsonNode node, String field) {
    JsonNode v = node.get(field);
    if (v == null || !v.isTextual() || v.asText().trim().isEmpty()) {
      throw invalidOperand(field, field + " 必填且不能为空白", "non-blank string");
    }
    return v.asText().trim();
  }

  private static String optionalText(JsonNode node, String field) {
    JsonNode v = node.get(field);
    if (v == null || v.isNull()) {
      return null;
    }
    if (!v.isTextual()) {
      throw invalidOperand(field, field + " 须为字符串", "string");
    }
    String s = v.asText().trim();
    return s.isEmpty() ? null : s;
  }

  private static ApiException invalidOperand(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND", List.of(new ErrorResponse.Detail(field, null, reason, expected)));
  }
}
