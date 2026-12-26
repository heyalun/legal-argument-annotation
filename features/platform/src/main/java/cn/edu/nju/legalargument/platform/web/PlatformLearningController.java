package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService;
import cn.edu.nju.legalargument.relationrender.LearningService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 教学 F9 学习中心平台接线（contracts/relation-render/learning.json，/api/v1/teaching/learning）。
 *
 * <p>仅接受会话认证（X-Actor-Id）确定主体；拒绝查询参数与请求体中的额外主体/角色/班级/授予字段。
 * 所有成功与错误响应禁止缓存；内容写删一律 405；进度 PUT 必须携带 Idempotency-Key。
 */
@RestController
@RequestMapping("/api/v1/teaching/learning")
public class PlatformLearningController {

  private static final Set<String> ENTRY_PARAMS = Set.of("gRev");
  private static final Set<String> EXAMPLES_PARAMS = Set.of("gRev", "typeCode");
  private static final Set<String> SEARCH_PARAMS = Set.of("gRev", "q");
  private static final Set<String> OCCURRENCES_PARAMS = Set.of("gRev", "typeCode");
  private static final Set<String> PROGRESS_BODY_FIELDS =
      Set.of("gRev", "entryKey", "version", "itemId");
  private static final List<String> VERSION_FIELDS =
      List.of(
          "exampleId", "standardSetId", "sRev", "docId", "dRev", "gRev", "cRev", "pRev", "rRev");

  private final PlatformKernel kernel;
  private final PlatformLearningService learning;
  private final ObjectMapper mapper;

  public PlatformLearningController(
      PlatformKernel kernel, PlatformLearningService learning, ObjectMapper mapper) {
    this.kernel = kernel;
    this.learning = learning;
    this.mapper = mapper;
  }

  @GetMapping("/entries")
  public ResponseEntity<?> entries(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, ENTRY_PARAMS);
    return ok(learning.entries(actor, gRev));
  }

  @GetMapping("/examples")
  public ResponseEntity<?> examples(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      @RequestParam(value = "typeCode", required = false) String typeCode,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, EXAMPLES_PARAMS);
    return ok(learning.examples(actor, gRev, blankToNull(typeCode)));
  }

  @GetMapping("/search")
  public ResponseEntity<?> search(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      @RequestParam(value = "q", required = false) String q,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, SEARCH_PARAMS);
    return ok(learning.search(actor, gRev, q));
  }

  @GetMapping("/examples/{exampleId}")
  public ResponseEntity<?> detail(
      @PathVariable String exampleId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, ENTRY_PARAMS);
    return ok(learning.detail(actor, gRev, exampleId));
  }

  @GetMapping("/examples/{exampleId}/occurrences")
  public ResponseEntity<?> occurrences(
      @PathVariable String exampleId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      @RequestParam(value = "typeCode", required = false) String typeCode,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, OCCURRENCES_PARAMS);
    if (typeCode == null || typeCode.isBlank()) {
      throw new ApiException("INVALID_OPERAND");
    }
    return ok(learning.occurrences(actor, gRev, exampleId, typeCode.trim()));
  }

  @GetMapping("/progress")
  public ResponseEntity<?> progress(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestParam(value = "gRev", required = false) String gRev,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, ENTRY_PARAMS);
    return ok(learning.progress(actor, gRev));
  }

  @PutMapping("/progress")
  public ResponseEntity<?> saveProgress(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    onlyParams(request, Set.of());
    LearningService.Progress progress = parseProgress(rawBody);
    learning.saveProgress(actor, progress, idempotencyKey);
    return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
  }

  @RequestMapping(
      value = "/**",
      method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE, RequestMethod.PATCH})
  public ResponseEntity<?> rejectWrite() {
    throw new ApiException("METHOD_NOT_ALLOWED");
  }

  private LearningService.Progress parseProgress(String rawBody) {
    if (rawBody == null || rawBody.isBlank()) {
      throw new ApiException("INVALID_OPERAND");
    }
    JsonNode root;
    try {
      root = mapper.readTree(rawBody);
    } catch (Exception e) {
      throw new ApiException("INVALID_OPERAND");
    }
    if (root == null || !root.isObject()) {
      throw new ApiException("INVALID_OPERAND");
    }
    Iterator<String> names = root.fieldNames();
    while (names.hasNext()) {
      if (!PROGRESS_BODY_FIELDS.contains(names.next())) {
        throw new ApiException("INVALID_OPERAND");
      }
    }
    String gRev = requiredText(root, "gRev");
    String entryKey = requiredText(root, "entryKey");
    LearningService.Version version = parseVersion(root.get("version"));
    String itemId = optionalText(root, "itemId");
    if (version == null && itemId != null) {
      throw new ApiException("INVALID_OPERAND");
    }
    return new LearningService.Progress(gRev, entryKey, version, itemId);
  }

  private LearningService.Version parseVersion(JsonNode node) {
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isObject() || node.size() != VERSION_FIELDS.size()) {
      throw new ApiException("INVALID_OPERAND");
    }
    Map<String, String> values = new LinkedHashMap<>();
    Iterator<String> names = node.fieldNames();
    while (names.hasNext()) {
      String name = names.next();
      if (!VERSION_FIELDS.contains(name)) {
        throw new ApiException("INVALID_OPERAND");
      }
      JsonNode value = node.get(name);
      if (value == null || !value.isTextual() || value.asText().isBlank()) {
        throw new ApiException("INVALID_OPERAND");
      }
      values.put(name, value.asText());
    }
    if (values.size() != VERSION_FIELDS.size()) {
      throw new ApiException("INVALID_OPERAND");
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

  private static String requiredText(JsonNode root, String field) {
    JsonNode node = root.get(field);
    if (node == null || !node.isTextual() || node.asText().isBlank()) {
      throw new ApiException("INVALID_OPERAND");
    }
    return node.asText();
  }

  private static String optionalText(JsonNode root, String field) {
    if (!root.has(field)) {
      return null;
    }
    JsonNode node = root.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isTextual() || node.asText().isBlank()) {
      throw new ApiException("INVALID_OPERAND");
    }
    return node.asText();
  }

  private static void onlyParams(HttpServletRequest request, Set<String> allowed) {
    for (String name : request.getParameterMap().keySet()) {
      if (!allowed.contains(name)) {
        throw new ApiException("INVALID_OPERAND");
      }
    }
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value;
  }

  private static ResponseEntity<?> ok(Object body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
  }
}
