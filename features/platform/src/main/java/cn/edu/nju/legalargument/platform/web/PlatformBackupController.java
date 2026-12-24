package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.db.PlatformBackupService;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 平台整场备份与恢复入口（v1.28，FR-F16-08、UC31；R-ROLE-08、V-12）。
 *
 * <p>GET /system/backup 为只读 JSON 附件备份（须系统权限 BACKUP_RESTORE）；
 * POST /system/restore 须同一系统权限、Idempotency-Key、confirm=true 与 expectedStateSha256 全局版本前置，
 * 校验通过后恢复并读回核验，失败回滚保留原可靠状态与失败审计。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformBackupController {

  private static final String ACTION_RESTORE = "SYSTEM_RESTORE";
  private static final String SYSTEM_OBJECT = "system";
  private static final MediaType JSON_UTF8 =
      MediaType.parseMediaType("application/json;charset=UTF-8");
  private static final DateTimeFormatter FILE_TS =
      DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

  private final PlatformKernel kernel;
  private final PlatformBackupService backupService;

  public PlatformBackupController(PlatformKernel kernel, PlatformBackupService backupService) {
    this.kernel = kernel;
    this.backupService = backupService;
  }

  @GetMapping("/system/backup")
  public ResponseEntity<Map<String, Object>> createBackup(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    kernel.requireBackupRestore(actor);
    Map<String, Object> envelope = backupService.createBackup(actor.id());
    String filename = "system-backup-" + FILE_TS.format(Instant.now()) + ".json";
    return ResponseEntity.ok()
        .contentType(JSON_UTF8)
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
        .header("X-Backup-Sha256", String.valueOf(envelope.get("stateSha256")))
        .body(envelope);
  }

  @PostMapping("/system/restore")
  public ResponseEntity<?> restore(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    String action = ACTION_RESTORE;
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    Receipt prior = kernel.checkIdempotency(actor, action, SYSTEM_OBJECT, idemKey, requestHash);
    if (prior != null) {
      return kernel.replay(prior);
    }
    kernel.requireBackupRestore(actor);
    JsonNode payload = kernel.validatePayload(rawBody);
    if (payload == null || !payload.isObject()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  null,
                  SYSTEM_OBJECT,
                  "恢复请求体应为 JSON 对象",
                  "{confirm,expectedStateSha256,backup}")));
    }
    JsonNode expectedNode = payload.get("expectedStateSha256");
    if (expectedNode == null
        || !expectedNode.isTextual()
        || expectedNode.asText().isBlank()) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "expectedStateSha256",
                  SYSTEM_OBJECT,
                  "expectedStateSha256 应为当前全场状态摘要（非空字符串）",
                  "GET /api/v1/annotation/system/backup 的 stateSha256")));
    }
    String expected = expectedNode.asText().trim();
    String currentSha = backupService.currentStateSha256();
    if (!currentSha.equals(expected)) {
      throw new ApiException(
          "REV_CONFLICT",
          List.of(
              new ErrorResponse.Detail(
                  "expectedStateSha256",
                  SYSTEM_OBJECT,
                  "当前全场状态摘要与请求前置不一致（可能已有更新写入），拒绝覆盖",
                  currentSha)),
          "全场状态已变化：请重新获取完整备份并确认最新状态摘要后再恢复。");
    }
    JsonNode confirmNode = payload.get("confirm");
    if (confirmNode == null || !confirmNode.isBoolean() || !confirmNode.asBoolean()) {
      throw new ApiException(
          "VALIDATION_FAILED",
          List.of(
              new ErrorResponse.Detail(
                  "confirm",
                  SYSTEM_OBJECT,
                  "恢复须显式确认：confirm 仅接受布尔 true",
                  "true")));
    }
    JsonNode backupNode = payload.get("backup");
    if (backupNode == null) {
      throw new ApiException(
          "INVALID_OPERAND",
          List.of(
              new ErrorResponse.Detail(
                  "backup",
                  SYSTEM_OBJECT,
                  "缺少完整备份对象 backup",
                  "备份 envelope")));
    }
    Map<String, Object> response = backupService.restore(backupNode, expected, actor.id());
    long revision = sequenceOf(response.get("counts"));
    kernel.recordSuccess(actor, action, SYSTEM_OBJECT, idemKey, requestHash, 200, response, revision);
    return kernel.jsonOk(response);
  }

  private static long sequenceOf(Object counts) {
    if (counts instanceof Map<?, ?> map && map.get("sequence") instanceof Number number) {
      return number.longValue();
    }
    return 0;
  }
}
