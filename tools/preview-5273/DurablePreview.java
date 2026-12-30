package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.input.*;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.teaching.*;
import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import cn.edu.nju.legalargument.platform.kernel.AuthSessionStore;
import cn.edu.nju.legalargument.platform.db.PreviewDatabase.Snapshot;
import org.springframework.scheduling.annotation.Scheduled;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

// Local classroom preview only. All requests share one in-memory instance and one commit boundary.
@Component
@org.springframework.scheduling.annotation.EnableScheduling
// Reload (and revoke stale sessions) before the authentication filter resolves a token.
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class DurablePreview extends OncePerRequestFilter {
  private final PlatformStore platform;
  private final PlatformStateCodec codec;
  private final InMemoryInputPlatformFacade input;
  private final TeachingPracticeFacade practice;
  private final PlatformLearningService learning;
  private final PlatformTeachingComparisonService comparison;
  private final ObjectMapper json;
  private final Path backups = Path.of("backups");
  private final String slot = PreviewDatabase.slot();
  private final AuthSessionStore sessions;
  private boolean started;
  private boolean invalidSnapshot;
  private long revision;
  private byte[] committed;  // Exact database payload for backups, unaffected by collection ordering.
  private byte[] baseline;   // In-memory serialization used to detect changes.
  private Connection db;
  private long retryAt;
  private int retrySeconds = 1;

  @Override
  public synchronized void destroy() {
    started = false;
    disconnect();
  }

  private void disconnect() {
    if (db != null) {
      try { db.close(); } catch (SQLException ex) { logger.warn("Database close failed", ex); }
      db = null;
    }
  }

  @JsonAutoDetect(fieldVisibility=JsonAutoDetect.Visibility.ANY)
  private abstract static class CutFields {}

  public DurablePreview(PlatformStore store, PlatformStateCodec codec, InputPlatformFacade input,
      TeachingPracticeFacade practice, PlatformLearningService learning,
      PlatformTeachingComparisonService comparison, ObjectMapper mapper, AuthSessionStore sessions) {
    this.sessions=sessions;
    this.platform=store; this.codec=codec; this.input=(InMemoryInputPlatformFacade)input;
    this.practice=practice; this.learning=learning; this.comparison=comparison;
    json=mapper.copy().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    json.addMixIn(InMemoryInputPlatformFacade.WorkCutState.class,CutFields.class);
  }

  private byte[] dump() throws IOException {
    ObjectNode all=json.createObjectNode().put("version",1);
    all.set("platform",codec.encodeNode(platform.exportState()));
    all.set("input",json.valueToTree(input.localState()));
    all.set("practice",json.valueToTree(practice.exportState()));
    all.set("learning",json.valueToTree(learning.localState()));
    all.set("comparison",json.valueToTree(comparison.localState()));
    return json.writeValueAsBytes(all);
  }

  private void restore(byte[] bytes,boolean initial) throws IOException {
    JsonNode all=json.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(bytes);
    if(!all.path("version").isIntegralNumber() || all.path("version").asLong()!=1)
      throw new IOException("Unsupported snapshot");
    platform.restoreState(codec.decodeNode(all.required("platform")));
    input.loadLocal(json.treeToValue(all.required("input"), InMemoryInputPlatformFacade.LocalState.class));
    practice.restoreState(json.treeToValue(all.required("practice"),TeachingPracticeFacade.PracticeState.class));
    if(!initial || all.has("learning"))
      learning.loadLocal(json.treeToValue(all.required("learning"),PlatformLearningService.LearningState.class));
    if(!initial || all.has("comparison"))
      comparison.loadLocal(json.treeToValue(all.required("comparison"),PlatformTeachingComparisonService.LocalState.class));
    if(platform.actors().isEmpty())throw new IOException("Empty account directory");
  }

  /** Exercise the same typed loaders during startup, reconnect and offline recovery. */
  byte[] loadChecked(byte[] bytes) throws IOException {
    restore(bytes, false);
    byte[] normalized = dump();
    JsonNode source = json.readTree(bytes);
    JsonNode loaded = json.readTree(normalized);
    for (String section : List.of("platform", "input", "practice", "learning", "comparison")) {
      JsonNode actual = source.required(section);
      if (!actual.isObject()) throw new IOException("Missing snapshot section");
      for (var entry : loaded.required(section).properties()) {
        JsonNode field = actual.required(entry.getKey());
        if (field.isNull() || field.getNodeType() != entry.getValue().getNodeType()
            || field.size() != entry.getValue().size()) {
          throw new IOException("Incomplete snapshot section: " + section);
        }
      }
    }
    var state = input.localState();
    for (var doc : state.docsByKey().entrySet()) {
      String original = state.docFullTextsByKey().get(doc.getKey());
      if (original == null || !PreviewDatabase.checksum(original.getBytes(StandardCharsets.UTF_8))
          .equals(doc.getValue().contentHash())) throw new IOException("Document content mismatch");
    }
    return normalized;
  }

  @EventListener(ApplicationReadyEvent.class)
  public synchronized void boot(ApplicationReadyEvent event) throws Exception {
    if (event.getApplicationContext().getBean(PlatformDatabaseBootstrap.class).connected()) {
      throw new IllegalStateException("The local preview cannot be combined with a deployment database");
    }
    // Offline inspection has its own connection, no listening socket and no background writes.
    if (!(event.getApplicationContext() instanceof org.springframework.web.context.WebApplicationContext)) return;
    try {
      open();
      Snapshot head = PreviewDatabase.latest(db, slot);
      if (head != null) {
        loadHead(head);
      } else {
        if (!Boolean.getBoolean("preview.initialize"))
          throw new IOException("Missing database snapshot. Explicit import required.");
        Path path = Path.of(System.getProperty("preview.seed", "seed.json"));
        if (path.toString().endsWith(".gz")) {
          try (var decoded = new GZIPInputStream(Files.newInputStream(path))) {
            loadChecked(decoded.readAllBytes());
          }
        } else {
          restore(Files.readAllBytes(path), true);
        }
        save(loadChecked(dump()));
      }
      repairBinding(event);
      started = true;
      backupAfterCommit();
      logger.info("DURABLE_READY " + slot + " revision=" + revision);
    } catch (Exception failure) {
      disconnect();
      throw failure;
    }
  }

  private void open() throws Exception {
    db = PreviewDatabase.connect();
    PreviewDatabase.acquire(db, slot);
    if (!started && Boolean.getBoolean("preview.initialize")) {
      try (Statement q = db.createStatement()) {
        q.executeUpdate("create table if not exists preview_state (slot text not null, rev bigint not null, "
            + "payload bytea not null, sha text not null, saved_at timestamptz default now(), primary key(slot,rev))");
      }
    }
  }

  private void loadHead(Snapshot head) throws IOException {
    try {
      if (head == null || !head.intact() || head.revision() < revision
          || (head.revision() == revision && !Arrays.equals(head.bytes(), committed))) {
        throw new IOException("Missing, corrupt or regressed database snapshot");
      }
      byte[] loaded = loadChecked(head.bytes());
      if (started && head.revision() != revision) sessions.clear();
      revision = head.revision();
      committed = head.bytes();
      baseline = loaded;
      invalidSnapshot = false;
    } catch (IOException | RuntimeException failure) {
      invalidSnapshot = true;
      throw new IOException("SNAPSHOT_INVALID: " + slot + " - run Recover-Snapshot.ps1 to inspect history", failure);
    }
  }

  private void repairBinding(ApplicationReadyEvent event) throws Exception {
    String repair = System.getProperty("preview.repairBinding");
    if (repair != null && platform.propositionBinding(repair) == null) {
      var context = event.getApplicationContext();
      cn.edu.nju.legalargument.platform.web.PreviewBindingRecovery.repair(
          repair, platform, input,
          context.getBean(cn.edu.nju.legalargument.platform.kernel.PlatformKernel.class),
          context.getBean(cn.edu.nju.legalargument.platform.web.PlatformCommandController.class));
      restore(dump(),false);
      if(platform.propositionBinding(repair)==null) throw new IOException("Binding recovery failed");
      save(dump());
    }
  }

  private void verifyHead() throws SQLException, IOException {
    Snapshot head = PreviewDatabase.latest(db, slot);
    if (head == null || head.revision() != revision || !head.intact()
        || !Arrays.equals(head.bytes(), committed)) {
      invalidSnapshot = true;
      throw new IOException("SNAPSHOT_INVALID: database changed outside this session");
    }
  }

  private void save(byte[] bytes) throws SQLException, IOException {
    db.setAutoCommit(false);
    try {
      if (revision != 0) verifyHead();
      PreviewDatabase.insert(db, slot, revision + 1, bytes);
      try (PreparedStatement prune = db.prepareStatement("delete from preview_state where slot=? and rev<=?")) {
        prune.setString(1, slot);
        prune.setLong(2, revision + 1 - 20);
        prune.executeUpdate();
      }
      db.commit();
    } catch (SQLException | IOException | RuntimeException failure) {
      try { db.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
      throw failure;
    }
    revision++;
    committed = baseline = bytes;
    db.setAutoCommit(true);
  }

  // A failed COMMIT may already have reached the database. Never replay the HTTP command
  // or serve the old memory image: reacquire the lock and read the database first.
  private void offline(Exception failure) {
    disconnect();
    if (retrySeconds == 1 || invalidSnapshot && retrySeconds < 4)
      logger.warn("Preview unavailable (" + slot + "): " + failure.getClass().getSimpleName()
          + (invalidSnapshot ? " SNAPSHOT_INVALID; run Recover-Snapshot.ps1" : " - will reconnect"));
    retryAt = System.nanoTime() + Duration.ofSeconds(retrySeconds).toNanos();
    retrySeconds = Math.min(retrySeconds * 2, 12);
  }

  private boolean connected() {
    if (!started) return false;
    try {
      if (db != null && db.isValid(2)) return true;
      disconnect();
      if (System.nanoTime() - retryAt < 0) return false;
      open();
      loadHead(PreviewDatabase.latest(db, slot));
      retrySeconds = 1;
      retryAt = 0;
      backupAfterCommit();
      logger.info("DURABLE_RECONNECTED " + slot + " revision=" + revision);
      return true;
    } catch (Exception failure) {
      offline(failure);
      return false;
    }
  }

  @Scheduled(fixedDelay = 3000)
  public synchronized void checkConnection() {
    connected();
  }

  private void archive(String name) throws IOException {
    Path target=backups.resolve(slot+"-"+name+".json.gz");
    Path temp=Files.createTempFile(backups,"pending-",".tmp");
    try {
      try(var out=new GZIPOutputStream(Files.newOutputStream(temp))){out.write(committed);}
      try(var ch=FileChannel.open(temp, StandardOpenOption.WRITE)){ch.force(true);}
      Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
    } finally {Files.deleteIfExists(temp);}
  }

  @Scheduled(cron="0 5 0 * * *")
  public synchronized void dailyBackup() {
    if (!connected()) return;
    try { verifyHead(); } catch (Exception failure) { offline(failure); return; }
    backupAfterCommit();
  }

  private void backupAfterCommit() {
    try { backup(); }
    catch (IOException | RuntimeException failure) {
      logger.error("Backup unavailable; database snapshot is committed", failure);
    }
  }

  private void backup() throws IOException {
    Files.createDirectories(backups);
    archive("latest");
    archive(LocalDate.now().toString());
    try(var files=Files.newDirectoryStream(backups,slot+"-????-??-??.json.gz")){
      for(Path p:files){
        String date=p.getFileName().toString().substring(slot.length()+1,slot.length()+11);
        if(LocalDate.parse(date).isBefore(LocalDate.now().minusDays(29)))Files.deleteIfExists(p);
      }
    }
  }

  @Override protected boolean shouldNotFilter(HttpServletRequest req){
    return !req.getRequestURI().startsWith("/api/");
  }

  private void unavailable(HttpServletResponse res) throws IOException {
    res.reset();
    res.setStatus(503);
    res.setContentType("application/json;charset=UTF-8");
    res.setHeader("Cache-Control", "no-store");
    res.setHeader("Retry-After", Integer.toString(retrySeconds));
    res.setHeader("X-Preview-Store", slot);
    res.setHeader("X-Preview-State", invalidSnapshot ? "snapshot-invalid" : "reconnecting");
    String message = invalidSnapshot
        ? "数据快照校验未通过。请联系维护人员检查历史快照。"
        : "服务正在重连，请保留页面。恢复后请核对上次保存结果。";
    res.getWriter().write("{\"error\":{\"code\":\"WRITE_UNAVAILABLE\",\"message\":\"" + message + "\"}}");
  }

  @Override protected synchronized void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
        FilterChain chain) throws ServletException, IOException {
    if (!connected()) { unavailable(res); return; }
    var buffer = new ContentCachingResponseWrapper(res);
    try {
      if ("/api/v1/health".equals(req.getRequestURI())) {
        verifyHead();
        buffer.setHeader("X-Preview-Store", slot);
        buffer.setHeader("X-Preview-State", "ready");
        buffer.setHeader("Cache-Control", "no-store");
      }
      chain.doFilter(req, buffer);
      byte[] next = dump();
      if (!Arrays.equals(next, baseline)) {
        save(next);
        backupAfterCommit();
      }
    } catch (Exception failure) {
      offline(failure);
      unavailable(res);
      return;
    }
    buffer.copyBodyToResponse();
  }
}
