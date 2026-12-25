package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.api.ApiException;
import cn.edu.nju.legalargument.platform.api.ErrorResponse;
import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.AdjudicationRecord;
import cn.edu.nju.legalargument.platform.kernel.AuditEvent;
import cn.edu.nju.legalargument.platform.kernel.ClassGroup;
import cn.edu.nju.legalargument.platform.kernel.ClassMember;
import cn.edu.nju.legalargument.platform.kernel.CompareReport;
import cn.edu.nju.legalargument.platform.kernel.Draft;
import cn.edu.nju.legalargument.platform.kernel.ExportJob;
import cn.edu.nju.legalargument.platform.kernel.FinalSnapshot;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.PropositionBinding;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.ReopenRequest;
import cn.edu.nju.legalargument.platform.kernel.Release;
import cn.edu.nju.legalargument.platform.kernel.Task;
import cn.edu.nju.legalargument.platform.kernel.TeachingGrant;
import cn.edu.nju.legalargument.platform.kernel.TransitionRecord;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 平台整场备份与恢复（v1.28，FR-F16-08、UC31、设计 §8.5.2/§8.6.3）。
 *
 * <p>备份为运行态全量的可校验 envelope（迁移清单 / counts / 规范化 stateSha256 / state）；
 * 恢复按「同侧 + 迁移前缀兼容 + 摘要与计数一致 + 映射键与引用闭合」校验后整体恢复业务状态，
 * 审计日志与状态变更版本记录只追加合并（备份 ∪ 当前，按 id 去重，备份顺序在前）；
 * 读回核验失败时回滚恢复前可靠状态并追加失败审计，返回 503 WRITE_UNAVAILABLE。
 */
@Component
public class PlatformBackupService {

  public static final String BACKUP_FORMAT = "legal-argument-platform-backup";
  public static final String FORMAT_VERSION = "1.0";
  public static final String CONTRACT_VERSION = "v1.29";

  private static final String ACTION_RESTORE = "SYSTEM_RESTORE";
  private static final String ACTION_RESTORE_FAILED = "SYSTEM_RESTORE_FAILED";
  private static final String SYSTEM_OBJECT = "system";

  private static final List<String> MAP_FIELDS =
      List.of(
          "actors",
          "tasks",
          "works",
          "drafts",
          "propositionBindings",
          "releases",
          "classGroups",
          "classMembers",
          "grants",
          "reopenRequests",
          "exportJobs",
          "finalSnapshots",
          "compareReports");
  private static final List<String> LIST_FIELDS =
      List.of(
          "receipts",
          "adjudicationRecords",
          "auditEvents",
          "transitions",
          "notifications");
  private static final List<String> COUNT_FIELDS =
      List.of(
          "actors",
          "tasks",
          "works",
          "drafts",
          "propositionBindings",
          "releases",
          "classGroups",
          "classMembers",
          "grants",
          "receipts",
          "reopenRequests",
          "exportJobs",
          "finalSnapshots",
          "compareReports",
          "adjudicationRecords",
          "auditEvents",
          "transitions",
          "notifications");
  private static final Pattern EVT_ID = Pattern.compile("^evt_(\\d+)$");

  private final PlatformStore store;
  private final PlatformStateCodec codec;
  private final IsolationGuard isolationGuard;
  private final PlatformStatePersistence persistence;
  private final ObjectMapper mapper;
  private final Consumer<PlatformStore.State> applier;

  @Autowired
  public PlatformBackupService(
      PlatformStore store,
      PlatformStateCodec codec,
      IsolationGuard isolationGuard,
      PlatformStatePersistence persistence,
      ObjectMapper mapper) {
    this(store, codec, isolationGuard, persistence, mapper, null);
  }

  PlatformBackupService(
      PlatformStore store,
      PlatformStateCodec codec,
      IsolationGuard isolationGuard,
      PlatformStatePersistence persistence,
      ObjectMapper mapper,
      Consumer<PlatformStore.State> applier) {
    this.store = store;
    this.codec = codec;
    this.isolationGuard = isolationGuard;
    this.persistence = persistence;
    this.mapper = mapper;
    this.applier = applier == null ? store::restoreState : applier;
  }

  /** 导出整场备份 envelope（只读，不写审计/回执/状态）。 */
  public synchronized Map<String, Object> createBackup(String actorId) {
    PlatformStore.State state = store.exportState();
    JsonNode stateNode = codec.encodeNode(state);
    String sha = canonicalStateSha256(stateNode);
    String side = isolationGuard.side();

    Map<String, Object> envelope = new LinkedHashMap<>();
    envelope.put("format", BACKUP_FORMAT);
    envelope.put("formatVersion", FORMAT_VERSION);
    envelope.put("contractVersion", CONTRACT_VERSION);
    envelope.put("side", side);
    List<Map<String, Object>> migrations = new ArrayList<>();
    for (MigrationCatalog.Script script : MigrationCatalog.scriptsFor(side)) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("version", script.version());
      m.put("description", script.description());
      m.put("checksum", script.checksum());
      migrations.add(m);
    }
    envelope.put("migrations", migrations);
    envelope.put("createdAt", Instant.now().toString());
    envelope.put("createdBy", actorId);
    envelope.put("counts", counts(stateNode));
    envelope.put("stateSha256", sha);
    envelope.put("state", stateNode);
    return envelope;
  }

  /** 当前全场状态摘要（与备份 envelope.stateSha256 同口径，供恢复版本前置校验）。 */
  public synchronized String currentStateSha256() {
    return canonicalStateSha256(codec.encodeNode(store.exportState()));
  }

  /**
   * 校验备份 envelope 并返回反序列化后的 State（不应用）；结构缺失/类型错误 422 INVALID_OPERAND，
   * 语义不兼容/损坏/引用不闭合 422 VALIDATION_FAILED，details 定位字段。
   */
  public PlatformStore.State validateBackup(JsonNode backup) {
    if (backup == null || !backup.isObject()) {
      throw invalid("backup", "恢复请求须携带完整备份对象", "{format,formatVersion,side,migrations,counts,stateSha256,state}");
    }
    String format = requireText(backup, "format", "backup");
    String formatVersion = requireText(backup, "formatVersion", "backup");
    String contractVersion = requireText(backup, "contractVersion", "backup");
    String backupSide = requireText(backup, "side", "backup");
    String createdAt = requireText(backup, "createdAt", "backup");
    String createdBy = requireText(backup, "createdBy", "backup");
    String expectedSha = requireText(backup, "stateSha256", "backup");

    JsonNode migrationsNode = requireArray(backup, "migrations", "backup");
    List<MigrationView> migrations = new ArrayList<>();
    for (int i = 0; i < migrationsNode.size(); i++) {
      JsonNode m = migrationsNode.get(i);
      String pfx = "backup.migrations[" + i + "]";
      if (m == null || !m.isObject()) {
        throw invalid(pfx, "迁移条目应为对象", "{version,description,checksum}");
      }
      JsonNode versionNode = m.get("version");
      if (versionNode == null
          || !versionNode.isIntegralNumber()
          || !versionNode.canConvertToInt()
          || versionNode.asInt() < 1) {
        throw invalid(pfx + ".version", "迁移版本应为正整数", "1..N");
      }
      migrations.add(
          new MigrationView(
              versionNode.asInt(),
              requireText(m, "description", pfx),
              requireText(m, "checksum", pfx)));
    }

    JsonNode countsNode = backup.get("counts");
    if (countsNode == null || !countsNode.isObject()) {
      throw invalid("backup.counts", "counts 应为对象", "见契约 counts 字段");
    }
    for (String field : COUNT_FIELDS) {
      requireCount(countsNode, field, "backup.counts");
    }
    requireCount(countsNode, "sequence", "backup.counts");

    JsonNode stateNode = backup.get("state");
    if (stateNode == null || !stateNode.isObject()) {
      throw invalid("backup.state", "state 应为运行态全量 JSON 对象", "PlatformStore.State");
    }
    for (String field : MAP_FIELDS) {
      JsonNode n = stateNode.get(field);
      if (n == null || !n.isObject()) {
        throw invalid("backup.state." + field, "运行态字段应为对象", "{}");
      }
    }
    for (String field : LIST_FIELDS) {
      JsonNode n = stateNode.get(field);
      if (n == null || !n.isArray()) {
        throw invalid("backup.state." + field, "运行态字段应为数组", "[]");
      }
    }
    JsonNode seqNode = stateNode.get("sequence");
    if (seqNode == null
        || !seqNode.isIntegralNumber()
        || !seqNode.canConvertToLong()
        || seqNode.asLong() < 0) {
      throw invalid("backup.state.sequence", "运行态序号应为非负整数", ">=0");
    }

    List<ErrorResponse.Detail> errors = new ArrayList<>();
    String currentSide = isolationGuard.side();
    if (!BACKUP_FORMAT.equals(format)) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.format", SYSTEM_OBJECT, "备份格式标识不匹配", BACKUP_FORMAT));
    }
    if (!FORMAT_VERSION.equals(formatVersion)) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.formatVersion", SYSTEM_OBJECT, "不支持的备份格式版本", FORMAT_VERSION));
    }
    if (!currentSide.equals(backupSide)) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.side", SYSTEM_OBJECT, "备份部署侧别与当前部署不一致，禁止跨侧恢复", currentSide));
    }
    List<MigrationCatalog.Script> currentMigrations = MigrationCatalog.scriptsFor(currentSide);
    if (migrations.size() > currentMigrations.size()) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.migrations",
              SYSTEM_OBJECT,
              "备份使用的迁移版本高于当前部署，无法安全恢复",
              String.valueOf(currentMigrations.size())));
    } else {
      for (int i = 0; i < migrations.size(); i++) {
        MigrationView saved = migrations.get(i);
        MigrationCatalog.Script current = currentMigrations.get(i);
        if (saved.version() != current.version() || !saved.checksum().equals(current.checksum())) {
          errors.add(
              new ErrorResponse.Detail(
                  "backup.migrations[" + i + "]",
                  SYSTEM_OBJECT,
                  "备份迁移记录与当前部署不一致（版本或校验和变化）",
                  "V" + current.version() + ":" + current.checksum()));
        }
      }
    }

    Map<String, Object> actualCounts = counts(stateNode);
    for (String field : COUNT_FIELDS) {
      long declared = countsNode.get(field).asLong();
      long actual = ((Number) actualCounts.get(field)).longValue();
      if (declared != actual) {
        errors.add(
            new ErrorResponse.Detail(
                "backup.counts." + field,
                SYSTEM_OBJECT,
                "counts 声明与 state 内容不一致",
                String.valueOf(actual)));
      }
    }
    long declaredSeq = countsNode.get("sequence").asLong();
    long actualSeq = stateNode.get("sequence").asLong();
    if (declaredSeq != actualSeq) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.counts.sequence",
              SYSTEM_OBJECT,
              "counts 声明的序号与 state.sequence 不一致",
              String.valueOf(actualSeq)));
    }

    String computedSha = canonicalStateSha256(stateNode);
    if (!computedSha.equals(expectedSha)) {
      errors.add(
          new ErrorResponse.Detail(
              "backup.stateSha256",
              SYSTEM_OBJECT,
              "备份状态摘要与 state 内容不一致（备份可能损坏或被篡改）",
              computedSha));
    }
    if (!errors.isEmpty()) {
      throw invalidBackup(errors, "备份内容校验未通过，未执行恢复。");
    }

    PlatformStore.State decoded;
    try {
      decoded = codec.decodeNode(stateNode);
    } catch (RuntimeException e) {
      throw invalidBackup(
          List.of(
              new ErrorResponse.Detail(
                  "backup.state", SYSTEM_OBJECT, "state 无法反序列化为运行态：" + e.getMessage(), null)),
          "备份状态无法还原，未执行恢复。");
    }
    if (decoded == null) {
      throw invalidBackup(
          List.of(new ErrorResponse.Detail("backup.state", SYSTEM_OBJECT, "state 为空", null)),
          "备份状态为空，未执行恢复。");
    }
    validateClosure(decoded, errors);
    if (!errors.isEmpty()) {
      throw invalidBackup(errors, "备份引用完整性校验未通过，未执行恢复。");
    }
    // 元信息供调用方（成功审计 / 响应）使用。
    return decoded;
  }

  /**
   * 校验全局状态前置并执行恢复（原子临界区内完成应用与读回核验）。
   * 成功写入 SYSTEM_RESTORE 审计并返回响应视图；读回失败回滚、追加 SYSTEM_RESTORE_FAILED 审计并 503。
   */
  public synchronized Map<String, Object> restore(
      JsonNode backup, String expectedStateSha256, String actorId) {
    PlatformStore.State before = store.exportState();
    String beforeSha = canonicalStateSha256(codec.encodeNode(before));
    if (!beforeSha.equals(expectedStateSha256)) {
      throw new ApiException(
          "REV_CONFLICT",
          List.of(
              new ErrorResponse.Detail(
                  "expectedStateSha256",
                  SYSTEM_OBJECT,
                  "当前全场状态摘要与请求前置不一致（可能已有更新写入），拒绝覆盖",
                  beforeSha)),
          "全场状态已变化：请重新获取完整备份并确认最新状态摘要后再恢复。");
    }

    PlatformStore.State decoded = validateBackup(backup);
    String backupSha = backup.get("stateSha256").asText();
    String backupCreatedAt = backup.get("createdAt").asText();
    String backupCreatedBy = backup.get("createdBy").asText();
    String backupFormatVersion = backup.get("formatVersion").asText();
    String backupContractVersion = backup.get("contractVersion").asText();
    String side = isolationGuard.side();

    List<AuditEvent> mergedAudit = mergeAudits(decoded.auditEvents(), before.auditEvents());
    List<TransitionRecord> mergedTransitions =
        mergeTransitions(decoded.transitions(), before.transitions());
    long seqBase = Math.max(decoded.sequence(), before.sequence());
    seqBase = Math.max(seqBase, maxEventIdSuffix(mergedAudit));
    PlatformStore.State candidate =
        new PlatformStore.State(
            decoded.actors(),
            decoded.tasks(),
            decoded.works(),
            decoded.drafts(),
            decoded.propositionBindings(),
            decoded.releases(),
            decoded.classGroups(),
            decoded.classMembers(),
            decoded.grants(),
            decoded.receipts(),
            decoded.reopenRequests(),
            decoded.exportJobs(),
            decoded.finalSnapshots(),
            decoded.compareReports(),
            decoded.adjudicationRecords(),
            mergedAudit,
            mergedTransitions,
            decoded.notifications(),
            seqBase);

    PlatformStore.State rollback = codec.decodeNode(codec.encodeNode(before));
    // 应用前独立编码候选状态，避免与 store 共享对象引用导致读回比对失效。
    JsonNode expectedNode = normalizeForHash(codec.encodeNode(candidate));
    try {
      applier.accept(candidate);
      verifyReadback(expectedNode, before);
    } catch (RuntimeException e) {
      rollbackAndAuditFailure(rollback, actorId, beforeSha, e);
      throw new ApiException(
          "WRITE_UNAVAILABLE",
          List.of(
              new ErrorResponse.Detail(
                  "backup.state",
                  SYSTEM_OBJECT,
                  "恢复后读回核验未通过：" + safeMessage(e),
                  "已回滚并保留恢复前可靠状态，请重试或改用可信备份")),
          "恢复未完成：读回核验未通过，已回滚并保留恢复前可靠状态与失败审计事件。");
    }

    Map<String, Object> auditBefore = new LinkedHashMap<>();
    auditBefore.put("stateSha256", beforeSha);
    auditBefore.put("counts", counts(codec.encodeNode(before)));
    Map<String, Object> auditAfter = new LinkedHashMap<>();
    auditAfter.put("stateSha256", backupSha);
    auditAfter.put("counts", counts(backup.get("state")));
    auditAfter.put("backupCreatedAt", backupCreatedAt);
    auditAfter.put("backupCreatedBy", backupCreatedBy);
    auditAfter.put("side", side);
    String restoredAt = Instant.now().toString();
    String eventId = store.nextId("evt");
    store.appendAudit(
        new AuditEvent(
            eventId,
            actorId,
            ACTION_RESTORE,
            SYSTEM_OBJECT,
            "从完整备份恢复全场进度（备份创建者 "
                + backupCreatedBy
                + "，备份时间 "
                + backupCreatedAt
                + "，侧别 "
                + side
                + "）；审计日志与状态变更版本记录只追加合并，恢复前日志保留",
            restoredAt,
            "OTHER",
            auditBefore,
            auditAfter));

    Map<String, Object> backupInfo = new LinkedHashMap<>();
    backupInfo.put("formatVersion", backupFormatVersion);
    backupInfo.put("contractVersion", backupContractVersion);
    backupInfo.put("createdAt", backupCreatedAt);
    backupInfo.put("createdBy", backupCreatedBy);
    backupInfo.put("side", side);
    backupInfo.put("stateSha256", backupSha);

    Map<String, Object> response = new LinkedHashMap<>();
    response.put("restored", true);
    response.put("side", side);
    response.put("backup", backupInfo);
    response.put("previousStateSha256", beforeSha);
    response.put("restoredAt", restoredAt);
    response.put("auditEventId", eventId);
    response.put("counts", counts(codec.encodeNode(store.exportState())));
    return response;
  }

  /** 规范化 state JSON 的 SHA-256 十六进制（对象键排序；receipts 与 adjudicationRecords 集合顺序归一）。 */
  public String canonicalStateSha256(JsonNode stateNode) {
    ObjectNode normalized = normalizeForHash(stateNode);
    return sha256(canonicalJson(normalized));
  }

  private ObjectNode normalizeForHash(JsonNode stateNode) {
    ObjectNode copy = stateNode.deepCopy();
    sortArrayField(copy, "receipts");
    sortArrayField(copy, "adjudicationRecords");
    return copy;
  }

  private void sortArrayField(ObjectNode node, String field) {
    JsonNode arr = node.get(field);
    if (arr == null || !arr.isArray()) {
      return;
    }
    List<JsonNode> items = new ArrayList<>();
    for (JsonNode item : arr) {
      items.add(item);
    }
    items.sort(Comparator.comparing(this::canonicalJson));
    ArrayNode sorted = mapper.createArrayNode();
    for (JsonNode item : items) {
      sorted.add(item);
    }
    node.set(field, sorted);
  }

  private String canonicalJson(JsonNode node) {
    StringBuilder sb = new StringBuilder();
    writeCanonical(node, sb);
    return sb.toString();
  }

  private void writeCanonical(JsonNode node, StringBuilder sb) {
    if (node == null || node.isNull() || node.isMissingNode()) {
      sb.append("null");
      return;
    }
    if (node.isObject()) {
      List<String> names = new ArrayList<>();
      node.fieldNames().forEachRemaining(names::add);
      Collections.sort(names);
      sb.append('{');
      boolean first = true;
      for (String name : names) {
        if (!first) {
          sb.append(',');
        }
        first = false;
        sb.append(quote(name)).append(':');
        writeCanonical(node.get(name), sb);
      }
      sb.append('}');
      return;
    }
    if (node.isArray()) {
      sb.append('[');
      for (int i = 0; i < node.size(); i++) {
        if (i > 0) {
          sb.append(',');
        }
        writeCanonical(node.get(i), sb);
      }
      sb.append(']');
      return;
    }
    try {
      sb.append(mapper.writeValueAsString(node));
    } catch (Exception e) {
      throw new IllegalStateException("规范化备份 JSON 失败：" + e.getMessage(), e);
    }
  }

  private String quote(String value) {
    try {
      return mapper.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalStateException("规范化备份字段名失败：" + e.getMessage(), e);
    }
  }

  private static String sha256(String content) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of()
          .formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 不可用", e);
    }
  }

  private static Map<String, Object> counts(JsonNode stateNode) {
    Map<String, Object> counts = new LinkedHashMap<>();
    for (String field : COUNT_FIELDS) {
      JsonNode n = stateNode.get(field);
      counts.put(field, n == null ? 0 : n.size());
    }
    JsonNode seq = stateNode.get("sequence");
    counts.put("sequence", seq == null ? 0L : seq.asLong());
    return counts;
  }

  private void verifyReadback(JsonNode expectedNode, PlatformStore.State before) {
    PlatformStore.State after = store.exportState();
    JsonNode afterNode = normalizeForHash(codec.encodeNode(after));
    ObjectNode afterBusiness = ((ObjectNode) afterNode).deepCopy();
    ObjectNode candidateBusiness = ((ObjectNode) expectedNode).deepCopy();
    JsonNode afterAudits = afterBusiness.remove("auditEvents");
    JsonNode candidateAudits = candidateBusiness.remove("auditEvents");
    afterBusiness.remove("sequence");
    candidateBusiness.remove("sequence");
    if (!canonicalJson(afterBusiness).equals(canonicalJson(candidateBusiness))) {
      throw new IllegalStateException("恢复后重读的业务状态与候选状态不一致");
    }
    if (!canonicalJson(afterAudits).equals(canonicalJson(candidateAudits))) {
      throw new IllegalStateException("恢复后重读的审计日志与合并结果不一致");
    }
    Set<String> afterAuditIds = new LinkedHashSet<>();
    for (AuditEvent event : after.auditEvents()) {
      if (event != null && event.id() != null) {
        afterAuditIds.add(event.id());
      }
    }
    for (AuditEvent event : before.auditEvents()) {
      if (event != null && event.id() != null && !afterAuditIds.contains(event.id())) {
        throw new IllegalStateException("恢复后丢失恢复前审计事件：" + event.id());
      }
    }
  }

  private void rollbackAndAuditFailure(
      PlatformStore.State rollback, String actorId, String beforeSha, RuntimeException cause) {
    store.restoreState(rollback);
    Map<String, Object> beforeSummary = new LinkedHashMap<>();
    beforeSummary.put("stateSha256", beforeSha);
    beforeSummary.put("counts", counts(codec.encodeNode(rollback)));
    String reason = safeMessage(cause);
    store.appendAudit(
        new AuditEvent(
            store.nextId("evt"),
            actorId,
            ACTION_RESTORE_FAILED,
            SYSTEM_OBJECT,
            "恢复读回核验未通过，已回滚并保留恢复前可靠状态：" + reason,
            Instant.now().toString(),
            "OTHER",
            beforeSummary,
            null));
    if (persistence != null && persistence.active()) {
      try {
        persistence.persist();
      } catch (RuntimeException ignored) {
        // 保留原始恢复失败语义；数据库落库失败不覆盖 503 WRITE_UNAVAILABLE。
      }
    }
  }

  private static String safeMessage(Throwable e) {
    if (e == null) {
      return "未知错误";
    }
    String message = e.getMessage();
    return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
  }

  private static List<AuditEvent> mergeAudits(
      List<AuditEvent> backupAudits, List<AuditEvent> currentAudits) {
    Map<String, AuditEvent> byId = new LinkedHashMap<>();
    if (backupAudits != null) {
      for (AuditEvent event : backupAudits) {
        if (event != null && event.id() != null) {
          byId.putIfAbsent(event.id(), event);
        }
      }
    }
    if (currentAudits != null) {
      for (AuditEvent event : currentAudits) {
        if (event != null && event.id() != null) {
          byId.putIfAbsent(event.id(), event);
        }
      }
    }
    return new ArrayList<>(byId.values());
  }

  private static List<TransitionRecord> mergeTransitions(
      List<TransitionRecord> backupTransitions, List<TransitionRecord> currentTransitions) {
    Map<String, TransitionRecord> byId = new LinkedHashMap<>();
    if (backupTransitions != null) {
      for (TransitionRecord record : backupTransitions) {
        if (record != null && record.transitionId() != null) {
          byId.putIfAbsent(record.transitionId(), record);
        }
      }
    }
    if (currentTransitions != null) {
      for (TransitionRecord record : currentTransitions) {
        if (record != null && record.transitionId() != null) {
          byId.putIfAbsent(record.transitionId(), record);
        }
      }
    }
    return new ArrayList<>(byId.values());
  }

  private static long maxEventIdSuffix(List<AuditEvent> audits) {
    long max = 0;
    for (AuditEvent event : audits) {
      if (event == null || event.id() == null) {
        continue;
      }
      Matcher matcher = EVT_ID.matcher(event.id());
      if (matcher.matches()) {
        try {
          max = Math.max(max, Long.parseLong(matcher.group(1)));
        } catch (NumberFormatException ignored) {
          // 超大数字后缀按非规范事件 ID 处理。
        }
      }
    }
    return max;
  }

  // ---------- 引用闭合校验 ----------

  private void validateClosure(PlatformStore.State s, List<ErrorResponse.Detail> errors) {
    Map<String, Task> tasks = s.tasks();
    Map<String, WorkItem> works = s.works();
    Map<String, ClassGroup> groups = s.classGroups();
    Map<String, FinalSnapshot> finals = s.finalSnapshots();

    s.actors()
        .forEach(
            (k, v) -> {
              if (v == null) {
                add(errors, "backup.state.actors." + k, "主体记录为空");
              } else if (!Objects.equals(k, v.id())) {
                addKey(errors, "backup.state.actors", k);
              }
            });
    s.tasks()
        .forEach(
            (k, t) -> {
              if (t == null) {
                add(errors, "backup.state.tasks." + k, "任务记录为空");
                return;
              }
              if (!Objects.equals(k, t.id)) {
                addKey(errors, "backup.state.tasks", k);
              }
              if (t.workIds != null) {
                for (String wid : t.workIds) {
                  if (wid == null || !works.containsKey(wid)) {
                    add(
                        errors,
                        "backup.state.tasks." + k + ".workIds",
                        "任务引用的工作项不存在：" + wid);
                  }
                }
              }
            });
    s.works()
        .forEach(
            (k, w) -> {
              if (w == null) {
                add(errors, "backup.state.works." + k, "工作项记录为空");
                return;
              }
              if (!Objects.equals(k, w.id)) {
                addKey(errors, "backup.state.works", k);
              }
              if (w.taskId != null && !tasks.containsKey(w.taskId)) {
                add(
                    errors,
                    "backup.state.works." + k + ".taskId",
                    "工作项引用的任务不存在：" + w.taskId);
              }
              if (w.finalId != null) {
                FinalSnapshot snapshot = finals.get(w.finalId);
                if (snapshot == null) {
                  add(
                      errors,
                      "backup.state.works." + k + ".finalId",
                      "工作项引用的定稿快照不存在：" + w.finalId);
                } else {
                  if (!Objects.equals(snapshot.workId, w.id)) {
                    add(
                        errors,
                        "backup.state.works." + k + ".finalId",
                        "定稿快照 workId 与工作项不一致：" + snapshot.workId);
                  }
                  if (!Objects.equals(snapshot.pRev, w.activePRev)) {
                    add(
                        errors,
                        "backup.state.works." + k + ".activePRev",
                        "定稿快照 pRev 与工作项活跃 pRev 不一致：" + snapshot.pRev);
                  }
                  if (!Objects.equals(snapshot.rRev, w.rRev)) {
                    add(
                        errors,
                        "backup.state.works." + k + ".rRev",
                        "定稿快照 rRev 与工作项 rRev 不一致：" + snapshot.rRev);
                  }
                }
              }
            });
    s.drafts()
        .forEach(
            (k, d) -> {
              if (d == null) {
                add(errors, "backup.state.drafts." + k, "草稿记录为空");
                return;
              }
              if (!Objects.equals(k, d.id)) {
                addKey(errors, "backup.state.drafts", k);
              }
              if (d.workId != null && !works.containsKey(d.workId)) {
                add(
                    errors,
                    "backup.state.drafts." + k + ".workId",
                    "草稿引用的工作项不存在：" + d.workId);
              }
            });
    s.propositionBindings()
        .forEach(
            (k, b) -> {
              if (b == null) {
                add(errors, "backup.state.propositionBindings." + k, "命题绑定记录为空");
                return;
              }
              if (!Objects.equals(k, b.workId)) {
                addKey(errors, "backup.state.propositionBindings", k);
              }
              if (!works.containsKey(k)) {
                add(
                    errors,
                    "backup.state.propositionBindings." + k,
                    "命题绑定引用的工作项不存在：" + k);
              }
              if (b.taskId != null && !tasks.containsKey(b.taskId)) {
                add(
                    errors,
                    "backup.state.propositionBindings." + k + ".taskId",
                    "命题绑定引用的任务不存在：" + b.taskId);
              }
            });
    s.releases()
        .forEach(
            (k, r) -> {
              if (r == null) {
                add(errors, "backup.state.releases." + k, "教学练习记录为空");
              } else if (!Objects.equals(k, r.id())) {
                addKey(errors, "backup.state.releases", k);
              }
            });
    s.classGroups()
        .forEach(
            (k, g) -> {
              if (g == null) {
                add(errors, "backup.state.classGroups." + k, "班级记录为空");
              } else if (!Objects.equals(k, g.groupId())) {
                addKey(errors, "backup.state.classGroups", k);
              }
            });
    s.classMembers()
        .forEach(
            (k, m) -> {
              if (m == null) {
                add(errors, "backup.state.classMembers." + k, "班级成员记录为空");
                return;
              }
              if (!Objects.equals(k, m.groupId() + "|" + m.userId())) {
                addKey(errors, "backup.state.classMembers", k);
              }
              if (!groups.containsKey(m.groupId())) {
                add(
                    errors,
                    "backup.state.classMembers." + k + ".groupId",
                    "班级成员引用的班级不存在：" + m.groupId());
              }
            });
    s.grants()
        .forEach(
            (k, g) -> {
              if (g == null) {
                add(errors, "backup.state.grants." + k, "授予记录为空");
                return;
              }
              if (!Objects.equals(k, g.grantId())) {
                addKey(errors, "backup.state.grants", k);
              }
              if (!groups.containsKey(g.groupId())) {
                add(
                    errors,
                    "backup.state.grants." + k + ".groupId",
                    "授予记录引用的班级不存在：" + g.groupId());
              }
            });
    s.reopenRequests()
        .forEach(
            (k, r) -> {
              if (r == null) {
                add(errors, "backup.state.reopenRequests." + k, "重开申请记录为空");
                return;
              }
              if (!Objects.equals(k, r.id)) {
                addKey(errors, "backup.state.reopenRequests", k);
              }
              if (r.workId == null || !works.containsKey(r.workId)) {
                add(
                    errors,
                    "backup.state.reopenRequests." + k + ".workId",
                    "重开申请引用的工作项不存在：" + r.workId);
              }
            });
    s.exportJobs()
        .forEach(
            (k, j) -> {
              if (j == null) {
                add(errors, "backup.state.exportJobs." + k, "导出作业记录为空");
                return;
              }
              if (!Objects.equals(k, j.jobId)) {
                addKey(errors, "backup.state.exportJobs", k);
              }
              if (j.workId != null && !works.containsKey(j.workId)) {
                add(
                    errors,
                    "backup.state.exportJobs." + k + ".workId",
                    "导出作业引用的工作项不存在：" + j.workId);
              }
              if (j.finalId != null && !finals.containsKey(j.finalId)) {
                add(
                    errors,
                    "backup.state.exportJobs." + k + ".finalId",
                    "导出作业引用的定稿快照不存在：" + j.finalId);
              }
            });
    s.finalSnapshots()
        .forEach(
            (k, f) -> {
              if (f == null) {
                add(errors, "backup.state.finalSnapshots." + k, "定稿快照记录为空");
                return;
              }
              if (!Objects.equals(k, f.finalId)) {
                addKey(errors, "backup.state.finalSnapshots", k);
              }
              if (f.workId == null || !works.containsKey(f.workId)) {
                add(
                    errors,
                    "backup.state.finalSnapshots." + k + ".workId",
                    "定稿快照引用的工作项不存在：" + f.workId);
              }
            });
    s.compareReports()
        .forEach(
            (k, c) -> {
              if (c == null) {
                add(errors, "backup.state.compareReports." + k, "比对报告记录为空");
                return;
              }
              if (!Objects.equals(k, c.reportId)) {
                addKey(errors, "backup.state.compareReports", k);
              }
              if (c.workId == null || !works.containsKey(c.workId)) {
                add(
                    errors,
                    "backup.state.compareReports." + k + ".workId",
                    "比对报告引用的工作项不存在：" + c.workId);
              }
            });

    Set<String> receiptKeys = new LinkedHashSet<>();
    if (s.receipts() != null) {
      for (int i = 0; i < s.receipts().size(); i++) {
        Receipt receipt = s.receipts().get(i);
        if (receipt == null) {
          add(errors, "backup.state.receipts[" + i + "]", "回执记录为空");
          continue;
        }
        String key =
            Receipt.mapKey(receipt.principal(), receipt.action(), receipt.objectId(), receipt.key());
        if (!receiptKeys.add(key)) {
          add(errors, "backup.state.receipts[" + i + "]", "回执映射键重复：" + key);
        }
      }
    }
    if (s.adjudicationRecords() != null) {
      Set<String> recordKeys = new LinkedHashSet<>();
      for (int i = 0; i < s.adjudicationRecords().size(); i++) {
        AdjudicationRecord record = s.adjudicationRecords().get(i);
        if (record == null) {
          add(errors, "backup.state.adjudicationRecords[" + i + "]", "认定记录为空");
          continue;
        }
        if (record.workId == null || !works.containsKey(record.workId)) {
          add(
              errors,
              "backup.state.adjudicationRecords[" + i + "].workId",
              "认定记录引用的工作项不存在：" + record.workId);
        }
        String key = record.workId + "|" + record.round + "|" + record.adjudicatorId;
        if (!recordKeys.add(key)) {
          add(errors, "backup.state.adjudicationRecords[" + i + "]", "认定记录映射键重复：" + key);
        }
      }
    }
    if (s.auditEvents() != null) {
      Set<String> auditIds = new LinkedHashSet<>();
      for (int i = 0; i < s.auditEvents().size(); i++) {
        AuditEvent event = s.auditEvents().get(i);
        if (event == null || event.id() == null || event.id().isBlank()) {
          add(errors, "backup.state.auditEvents[" + i + "]", "审计事件缺少稳定 ID");
        } else if (!auditIds.add(event.id())) {
          add(errors, "backup.state.auditEvents[" + i + "]", "审计事件 ID 重复：" + event.id());
        }
      }
    }
    if (s.transitions() != null) {
      Set<String> transitionIds = new LinkedHashSet<>();
      for (int i = 0; i < s.transitions().size(); i++) {
        TransitionRecord record = s.transitions().get(i);
        if (record == null || record.transitionId() == null || record.transitionId().isBlank()) {
          add(errors, "backup.state.transitions[" + i + "]", "状态变更版本记录缺少稳定 ID");
        } else if (!transitionIds.add(record.transitionId())) {
          add(
              errors,
              "backup.state.transitions[" + i + "]",
              "状态变更版本记录 ID 重复：" + record.transitionId());
        }
      }
    }
  }

  private static void addKey(
      List<ErrorResponse.Detail> errors, String collectionPath, String key) {
    add(errors, collectionPath + "." + key, "映射键与实体稳定 ID 不一致");
  }

  private static void add(List<ErrorResponse.Detail> errors, String field, String reason) {
    errors.add(new ErrorResponse.Detail(field, SYSTEM_OBJECT, reason, null));
  }

  private static String requireText(JsonNode obj, String field, String parentPath) {
    JsonNode n = obj.get(field);
    if (n == null || !n.isTextual() || n.asText().isBlank()) {
      throw invalid(parentPath + "." + field, field + " 应为非空字符串", field);
    }
    return n.asText();
  }

  private static JsonNode requireArray(JsonNode obj, String field, String parentPath) {
    JsonNode n = obj.get(field);
    if (n == null || !n.isArray()) {
      throw invalid(parentPath + "." + field, field + " 应为数组", field + "[]");
    }
    return n;
  }

  private static void requireCount(JsonNode countsNode, String field, String parentPath) {
    JsonNode n = countsNode.get(field);
    if (n == null
        || !n.isIntegralNumber()
        || !n.canConvertToLong()
        || n.asLong() < 0) {
      throw invalid(parentPath + "." + field, field + " 应为非负整数", ">=0");
    }
  }

  private static ApiException invalid(String field, String reason, String expected) {
    return new ApiException(
        "INVALID_OPERAND",
        List.of(new ErrorResponse.Detail(field, SYSTEM_OBJECT, reason, expected)),
        "恢复请求载荷不合法：" + reason);
  }

  private static ApiException invalidBackup(
      List<ErrorResponse.Detail> errors, String message) {
    return new ApiException("VALIDATION_FAILED", errors, message);
  }

  private record MigrationView(int version, String description, String checksum) {}
}
