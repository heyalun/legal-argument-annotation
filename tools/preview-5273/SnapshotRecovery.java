package cn.edu.nju.legalargument.platform.db;

import cn.edu.nju.legalargument.platform.PlatformApplication;
import cn.edu.nju.legalargument.platform.db.PreviewDatabase.Snapshot;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/** Offline maintenance only. There is deliberately no restore HTTP endpoint. */
public final class SnapshotRecovery {
  private final DurablePreview preview;
  private final String slot = PreviewDatabase.slot();
  private final Path latestFile = Path.of("backups", slot + "-latest.json.gz");

  private SnapshotRecovery(DurablePreview preview) {
    this.preview = preview;
  }

  public static void main(String[] args) throws Exception {
    if (Boolean.getBoolean("preview.initialize") || System.getProperty("preview.repairBinding") != null)
      throw new IllegalArgumentException("Maintenance cannot initialize or repair bindings");
    if (!(args.length == 1 && args[0].equals("list"))
        && !(args.length == 4 && args[0].equals("restore")))
      throw new IllegalArgumentException("Use list or restore <head> <candidate> <catalog-id>");
    try (var context = new SpringApplicationBuilder(PlatformApplication.class)
             .web(WebApplicationType.NONE).bannerMode(Banner.Mode.OFF).logStartupInfo(false)
             .run("--logging.level.root=ERROR");
         Connection db = PreviewDatabase.connect()) {
      new SnapshotRecovery(context.getBean(DurablePreview.class)).run(db, args);
    }
  }

  private boolean valid(byte[] bytes) {
    try {
      preview.loadChecked(bytes);
      return true;
    } catch (IOException | RuntimeException invalid) {
      return false;
    }
  }

  // Never offer an arbitrary file as the newest version. It needs independent evidence
  // from this exact database row, including when only its checksum column was damaged.
  private byte[] matchingBackup(Snapshot head) {
    if (!Files.isRegularFile(latestFile, LinkOption.NOFOLLOW_LINKS)) return null;
    try (var gzip = new GZIPInputStream(Files.newInputStream(latestFile))) {
      byte[] bytes = gzip.readAllBytes();
      if ((PreviewDatabase.checksum(bytes).equals(head.sha()) || Arrays.equals(bytes, head.bytes()))
          && valid(bytes)) return bytes;
    } catch (IOException ignored) {
      // A broken local copy must not suppress the usable database history.
    }
    return null;
  }

  private void run(Connection db, String[] args) throws Exception {
    boolean restore = args[0].equals("restore");
    if (restore) PreviewDatabase.acquire(db, slot);
    db.setReadOnly(!restore);
    db.setAutoCommit(false);
    try {
      if (restore) {
        try (Statement q = db.createStatement()) {
          q.execute("set local lock_timeout='3s'");
          q.execute("lock table preview_state in share row exclusive mode");
        }
      }
      List<Snapshot> history = new ArrayList<>();
      try (PreparedStatement q = db.prepareStatement(
          "select rev,payload,sha,saved_at from preview_state where slot=? order by rev desc")) {
        q.setString(1, slot);
        try (ResultSet rows = q.executeQuery()) {
          while (rows.next()) history.add(Snapshot.read(rows));
        }
      }
      if (history.isEmpty()) throw new IOException("Empty slot. No changes made.");
      Snapshot head = history.get(0);
      Map<String, byte[]> choices = new LinkedHashMap<>();
      StringBuilder catalog = new StringBuilder(slot).append('\n');
      for (Snapshot row : history) {
        boolean ok = row.intact() && valid(row.bytes());
        if (ok) choices.put(Long.toString(row.revision()), row.bytes());
        System.out.println("SNAPSHOT " + row.revision() + " " + row.time() + " " + (ok ? "OK" : "INVALID"));
        catalog.append(row.revision()).append(' ').append(row.time()).append(' ')
            .append(PreviewDatabase.checksum(row.bytes())).append(' ')
            .append(Base64.getEncoder().encodeToString(row.sha().getBytes(StandardCharsets.UTF_8))).append('\n');
      }
      boolean healthy = choices.containsKey(Long.toString(head.revision()));
      if (!healthy) {
        byte[] backup = matchingBackup(head);
        if (backup != null) {
          choices.put("latest", backup);
          catalog.append("latest ").append(PreviewDatabase.checksum(backup)).append('\n');
          System.out.println("MATCHING_BACKUP latest");
        }
      }
      String id = PreviewDatabase.checksum(catalog.toString().getBytes(StandardCharsets.UTF_8));
      System.out.println("CATALOG " + slot + " " + head.revision() + " " + id);
      if (!restore) { db.rollback(); return; }
      if (healthy) throw new IOException("Healthy latest revision. Recovery refused.");
      if (!args[1].equals(Long.toString(head.revision())) || !args[3].equals(id))
        throw new IOException("History changed. Inspect again.");
      byte[] chosen = choices.get(args[2]);
      if (chosen == null) throw new IOException("Unverified candidate. No changes made.");

      Path archive = preserve(history, catalog, args[2]);
      long revision = Math.addExact(head.revision(), 1);
      // Append, never overwrite the broken row or prune another version during recovery.
      PreviewDatabase.insert(db, slot, revision, chosen);
      Snapshot written = PreviewDatabase.latest(db, slot);
      if (written == null || written.revision() != revision || !written.intact()
          || !Arrays.equals(chosen, written.bytes()) || !valid(written.bytes()))
        throw new IOException("Read-back validation failed");
      db.commit();
      System.out.println("RECOVERED " + slot + " " + revision + " " + archive);
    } catch (Exception failure) {
      try { db.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
      throw failure;
    }
  }

  private Path preserve(List<Snapshot> history, StringBuilder catalog, String source) throws IOException {
    Path dir = Files.createTempDirectory(Files.createDirectories(Path.of("recovery")), slot + "-");
    for (Snapshot row : history) {
      Path file = dir.resolve("rev-" + row.revision() + ".json.gz");
      try (var gzip = new GZIPOutputStream(Files.newOutputStream(file, StandardOpenOption.CREATE_NEW))) {
        gzip.write(row.bytes());
      }
      force(file);
      try (var input = new GZIPInputStream(Files.newInputStream(file))) {
        if (!Arrays.equals(input.readAllBytes(), row.bytes())) throw new IOException("Archive mismatch");
      }
    }
    for (Path file : List.of(latestFile, Path.of("backups", slot + "-" + LocalDate.now() + ".json.gz"))) {
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
          throw new IOException("Unexpected backup file");
        Path copy = Files.copy(file, dir.resolve(file.getFileName()));
        force(copy);
        if (Files.mismatch(file, copy) != -1) throw new IOException("Backup changed");
      }
    }
    force(Files.writeString(dir.resolve("manifest.txt"), catalog + "selected " + source + " " + Instant.now() + "\n",
        StandardOpenOption.CREATE_NEW));
    return dir;
  }

  private static void force(Path file) throws IOException {
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) { channel.force(true); }
  }
}
