package cn.edu.nju.legalargument.platform.db;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;

/** Local PostgreSQL only. The advisory lock lives for exactly one JDBC session. */
final class PreviewDatabase {
  private PreviewDatabase() {}

  static String slot() {
    String value = System.getProperty("preview.slot", "main");
    return switch (value) {
      case "main", "check", "bindingtest" -> value;
      default -> throw new IllegalArgumentException("Unknown preview slot");
    };
  }

  static String checksum(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static Connection connect() throws SQLException, IOException {
    int port = Integer.parseInt(System.getProperty("preview.dbPort", "55473"));
    if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid PostgreSQL port");
    String password = Objects.requireNonNull(System.getenv("PREVIEW_DB_PASSWORD"), "Missing preview credential");
    Connection connection = DriverManager.getConnection(
        "jdbc:postgresql://127.0.0.1:" + port + "/postgres?connectTimeout=3&socketTimeout=15&tcpKeepAlive=true",
        "preview", password);
    try (Statement query = connection.createStatement();
         ResultSet result = query.executeQuery("select current_setting('data_directory'), pg_is_in_recovery()")) {
      String expected = System.getProperty("preview.data");
      if (!result.next() || result.getBoolean(2)
          || (expected != null && !Files.isSameFile(Path.of(expected), Path.of(result.getString(1))))) {
        throw new SQLException("Wrong database or read-only replica");
      }
      return connection;
    } catch (SQLException | IOException | RuntimeException failure) {
      connection.close();
      throw failure;
    }
  }

  static void acquire(Connection db, String slot) throws SQLException {
    try (PreparedStatement query = db.prepareStatement("select pg_try_advisory_lock(?)")) {
      query.setLong(1, slot.equals("main") ? 527301 : 527302);
      try (ResultSet rows = query.executeQuery()) {
        if (!rows.next() || !rows.getBoolean(1)) {
          throw new SQLException("PREVIEW_IN_USE: another server owns this slot");
        }
      }
    }
  }

  record Snapshot(long revision, byte[] bytes, String sha, Instant time) {
    static Snapshot read(ResultSet rows) throws SQLException {
      return new Snapshot(rows.getLong("rev"), rows.getBytes("payload"), rows.getString("sha"),
          rows.getTimestamp("saved_at").toInstant());
    }

    boolean intact() {
      return revision > 0 && checksum(bytes).equals(sha);
    }
  }

  static Snapshot latest(Connection db, String slot) throws SQLException {
    try (PreparedStatement query = db.prepareStatement(
        "select rev,payload,sha,saved_at from preview_state where slot=? order by rev desc limit 1")) {
      query.setString(1, slot);
      try (ResultSet rows = query.executeQuery()) {
        return rows.next() ? Snapshot.read(rows) : null;
      }
    }
  }

  static void insert(Connection db, String slot, long revision, byte[] bytes) throws SQLException {
    try (PreparedStatement query = db.prepareStatement(
        "insert into preview_state(slot,rev,payload,sha) values(?,?,?,?)")) {
      query.setString(1, slot);
      query.setLong(2, revision);
      query.setBytes(3, bytes);
      query.setString(4, checksum(bytes));
      if (query.executeUpdate() != 1) throw new SQLException("Snapshot not written");
    }
  }

  /** Used by the launcher before it trusts an already-occupied HTTP port. */
  public static void main(String[] args) throws Exception {
    try (Connection db = connect(); Statement query = db.createStatement();
         ResultSet rows = query.executeQuery("select 1")) {
      if (!rows.next() || rows.getInt(1) != 1) throw new SQLException("Database probe failed");
      System.out.println("PREVIEW_DATABASE_OK");
    }
  }
}
