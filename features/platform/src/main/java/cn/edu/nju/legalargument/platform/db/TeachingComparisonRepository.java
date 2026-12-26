package cn.edu.nju.legalargument.platform.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 教学 F12/F13 比对报告与作业状态持久化（教学库独立表）。
 *
 * <p>成功报告本体写入不可变的 {@code comparison}（V1 append-only 触发器和 V4 版本唯一索引），
 * 排队/运行/失败等生成状态与输入指纹写入可变的 {@code comparison_job}；已发布差异讲解写入
 * {@code comparison_feedback}。未配置教学库时服务保持纯内存模式。
 */
public final class TeachingComparisonRepository {

  public static final String JOB_TABLE = "comparison_job";
  public static final String FEEDBACK_TABLE = "comparison_feedback";

  @FunctionalInterface
  public interface ConnectionProvider {
    Connection open() throws SQLException;
  }

  public record JobRow(
      String attemptId,
      String questionId,
      String standardSetId,
      String sRev,
      String algorithm,
      String algorithmVersion,
      String paramsDigest,
      String reportId,
      String status,
      String failureReason,
      String fingerprint,
      String payload) {}

  public record FeedbackRow(
      String attemptId, String questionId, String reportId, String explanations, String publishedAt) {}

  private final ConnectionProvider connections;

  public TeachingComparisonRepository(ConnectionProvider connections) {
    this.connections = connections;
  }

  /** 按报告身份读取全部生成状态；成功报告同时带回 comparison.payload。 */
  public List<JobRow> loadJobs() throws SQLException {
    String sql =
        "SELECT j.a_id, j.q_id, j.set_rev, j.s_rev, j.algorithm, j.algorithm_version, "
            + "trim(j.params_digest), j.report_id, j.status, j.failure_reason, "
            + "trim(j.fingerprint), c.payload::text "
            + "FROM "
            + JOB_TABLE
            + " j LEFT JOIN comparison c ON c.report_id = j.report_id "
            + "ORDER BY j.updated_at, j.a_id, j.q_id, trim(j.params_digest)";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<JobRow> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(
            new JobRow(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getString(6),
                rs.getString(7),
                rs.getString(8),
                rs.getString(9),
                rs.getString(10),
                rs.getString(11),
                rs.getString(12)));
      }
      return rows;
    }
  }

  private static final String UPSERT_JOB_SQL =
      "INSERT INTO "
          + JOB_TABLE
          + " (a_id, q_id, set_rev, s_rev, algorithm, algorithm_version, params_digest, "
          + "report_id, status, failure_reason, fingerprint, updated_at) "
          + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now()) "
          + "ON CONFLICT (a_id, q_id, set_rev, s_rev, algorithm, algorithm_version, params_digest) "
          + "DO UPDATE SET report_id = EXCLUDED.report_id, status = EXCLUDED.status, "
          + "failure_reason = EXCLUDED.failure_reason, fingerprint = EXCLUDED.fingerprint, "
          + "updated_at = now()";

  private static final String INSERT_REPORT_SQL =
      "INSERT INTO comparison(report_id, a_id, set_rev, standard_bindings, algorithm, "
          + "algorithm_version, params, q_id, s_rev, params_digest, payload) "
          + "VALUES (?, ?, ?, '{}'::jsonb, ?, ?, CAST(? AS jsonb), ?, ?, ?, CAST(? AS jsonb)) "
          + "ON CONFLICT DO NOTHING";

  public void saveJob(
      String attemptId,
      String questionId,
      String standardSetId,
      String sRev,
      String algorithm,
      String algorithmVersion,
      String paramsDigest,
      String reportId,
      String status,
      String failureReason,
      String fingerprint)
      throws SQLException {
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(UPSERT_JOB_SQL)) {
      bindJob(
          ps,
          attemptId,
          questionId,
          standardSetId,
          sRev,
          algorithm,
          algorithmVersion,
          paramsDigest,
          reportId,
          status,
          failureReason,
          fingerprint);
      ps.executeUpdate();
    }
  }

  /** 在同一事务中写入不可变报告正文并置作业 SUCCEEDED；任一步失败整体回滚。 */
  public void saveSucceeded(
      String reportId,
      String attemptId,
      String standardSetId,
      String questionId,
      String sRev,
      String algorithm,
      String algorithmVersion,
      String paramsDigest,
      String paramsJson,
      String payloadJson,
      String fingerprint)
      throws SQLException {
    try (Connection connection = connections.open()) {
      connection.setAutoCommit(false);
      try {
        try (PreparedStatement reportPs = connection.prepareStatement(INSERT_REPORT_SQL)) {
          reportPs.setString(1, reportId);
          reportPs.setString(2, attemptId);
          reportPs.setString(3, standardSetId);
          reportPs.setString(4, algorithm);
          reportPs.setString(5, algorithmVersion);
          reportPs.setString(6, paramsJson);
          reportPs.setString(7, questionId);
          reportPs.setString(8, sRev);
          reportPs.setString(9, paramsDigest);
          reportPs.setString(10, payloadJson);
          reportPs.executeUpdate();
        }
        try (PreparedStatement jobPs = connection.prepareStatement(UPSERT_JOB_SQL)) {
          bindJob(
              jobPs,
              attemptId,
              questionId,
              standardSetId,
              sRev,
              algorithm,
              algorithmVersion,
              paramsDigest,
              reportId,
              "SUCCEEDED",
              null,
              fingerprint);
          jobPs.executeUpdate();
        }
        connection.commit();
      } catch (SQLException | RuntimeException e) {
        try {
          connection.rollback();
        } catch (SQLException rollbackFailure) {
          e.addSuppressed(rollbackFailure);
        }
        throw e;
      }
    }
  }

  private static void bindJob(
      PreparedStatement ps,
      String attemptId,
      String questionId,
      String standardSetId,
      String sRev,
      String algorithm,
      String algorithmVersion,
      String paramsDigest,
      String reportId,
      String status,
      String failureReason,
      String fingerprint)
      throws SQLException {
    ps.setString(1, attemptId);
    ps.setString(2, questionId);
    ps.setString(3, standardSetId);
    ps.setString(4, sRev);
    ps.setString(5, algorithm);
    ps.setString(6, algorithmVersion);
    ps.setString(7, paramsDigest);
    ps.setString(8, reportId);
    ps.setString(9, status);
    ps.setString(10, failureReason);
    ps.setString(11, fingerprint);
  }

  public List<FeedbackRow> loadFeedback() throws SQLException {
    String sql =
        "SELECT attempt_id, q_id, report_id, explanations::text, published_at FROM "
            + FEEDBACK_TABLE
            + " ORDER BY published_at, attempt_id, q_id, report_id";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      List<FeedbackRow> rows = new ArrayList<>();
      while (rs.next()) {
        rows.add(
            new FeedbackRow(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5)));
      }
      return rows;
    }
  }

  public void saveFeedback(
      String attemptId,
      String questionId,
      String reportId,
      String explanationsJson,
      String publishedAt)
      throws SQLException {
    String sql =
        "INSERT INTO "
            + FEEDBACK_TABLE
            + " (attempt_id, q_id, report_id, explanations, published_at) "
            + "VALUES (?, ?, ?, CAST(? AS jsonb), ?) "
            + "ON CONFLICT (attempt_id, q_id, report_id) DO UPDATE SET "
            + "explanations = EXCLUDED.explanations, published_at = EXCLUDED.published_at";
    try (Connection connection = connections.open();
        PreparedStatement ps = connection.prepareStatement(sql)) {
      ps.setString(1, attemptId);
      ps.setString(2, questionId);
      ps.setString(3, reportId);
      ps.setString(4, explanationsJson);
      ps.setString(5, publishedAt);
      ps.executeUpdate();
    }
  }
}
