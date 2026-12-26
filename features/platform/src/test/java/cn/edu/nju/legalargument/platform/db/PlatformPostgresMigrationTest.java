package cn.edu.nju.legalargument.platform.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.platform.isolation.IsolationGuard;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * 真实 PostgreSQL 16（内嵌实例，不依赖 Docker）上的迁移与数据库层约束验证：
 *
 * <ul>
 *   <li>正式/教学迁移目录按侧别应用到各自独立数据库，重复执行幂等，跨侧误连 fail closed；
 *   <li>通知 DEADLINE_APPROACHING 唯一约束 (recipient_id, task_id, kind)（INV-19/INV-20）；
 *   <li>审计/回执/通知/冻结快照/定稿子表只追加，冻结及定稿快照只读（INV-03/INV-04、IF-SW-05、设计 §6.8.1）；
 *   <li>复合外键、唯一约束、操作数恰填一项、提交后锁定等数据库可直接拒绝的非法状态（设计表 6-7）。
 * </ul>
 */
class PlatformPostgresMigrationTest {

  private static EmbeddedPostgres postgres;

  @BeforeAll
  static void startPostgres() throws Exception {
    postgres = EmbeddedPostgres.builder().setRegisterShutdownHook(false).start();
  }

  @AfterAll
  static void stopPostgres() throws Exception {
    if (postgres != null) {
      postgres.close();
    }
  }

  @BeforeEach
  void recreateDatabases() throws Exception {
    try (Connection admin = postgres.getPostgresDatabase().getConnection();
        Statement st = admin.createStatement()) {
      st.execute("DROP DATABASE IF EXISTS la_formal WITH (FORCE)");
      st.execute("DROP DATABASE IF EXISTS la_teaching WITH (FORCE)");
      st.execute("CREATE DATABASE la_formal");
      st.execute("CREATE DATABASE la_teaching");
    }
  }

  private static Connection connect(String database) throws SQLException {
    return postgres.getDatabase("postgres", database).getConnection();
  }

  private static void exec(Connection connection, String sql) throws SQLException {
    try (Statement st = connection.createStatement()) {
      st.execute(sql);
    }
  }

  private static SQLException fails(Connection connection, String sql) {
    return assertThrows(SQLException.class, () -> exec(connection, sql), "应被数据库拒绝：" + sql);
  }

  private static void failsWith(Connection connection, String sql, String fragment) {
    SQLException e = fails(connection, sql);
    if ("foreign key".equals(fragment)) {
      // PostgreSQL 错误文案随区域设置本地化，外键违例按 SQLState 23503 判定
      assertEquals("23503", e.getSQLState(), "应违反外键：" + e.getMessage());
      return;
    }
    String message = String.valueOf(e.getMessage());
    assertTrue(message.contains(fragment), "错误信息应包含「" + fragment + "」，实际：" + message);
  }

  private static boolean tableExists(Connection connection, String table) throws SQLException {
    try (PreparedStatement ps =
        connection.prepareStatement(
            "SELECT 1 FROM information_schema.tables WHERE table_schema = 'public' AND table_name = ?")) {
      ps.setString(1, table);
      try (ResultSet rs = ps.executeQuery()) {
        return rs.next();
      }
    }
  }

  private static String queryString(Connection connection, String sql) throws SQLException {
    try (Statement st = connection.createStatement();
        ResultSet rs = st.executeQuery(sql)) {
      assertTrue(rs.next(), "查询应有结果：" + sql);
      return rs.getString(1);
    }
  }

  private static void migrate(Connection connection, String side) throws SQLException {
    MigrationRunner.migrate(side, connection);
  }

  private static void seedFormalSpine(Connection c) throws SQLException {
    exec(
        c,
        """
        INSERT INTO file_blob(hash, size_bytes)
        VALUES (repeat('a', 64), 1), (repeat('b', 64), 1);
        INSERT INTO guide_revision(g_rev, status, content_hash, created_by)
        VALUES ('G1', 'PUBLISHED', repeat('a', 64), 'u_creator');
        INSERT INTO guide_label_type(g_rev, type_code) VALUES ('G1', 'SF'), ('G1', 'SM');
        INSERT INTO document(doc_id, case_no, title)
        VALUES ('doc1', '(2026)苏01民初1号', '测试文书');
        INSERT INTO document_revision(d_rev, doc_id, content_hash, reasoning_start_u16, reasoning_end_u16)
        VALUES ('d1', 'doc1', repeat('a', 64), 0, 10);
        UPDATE document SET active_d_rev = 'd1' WHERE doc_id = 'doc1';
        INSERT INTO task(task_id, name, guide_revision_id, created_by)
        VALUES ('t1', '任务一', 'G1', 'u_creator');
        INSERT INTO work_item(work_id, task_id, doc_id, d_rev, g_rev, status)
        VALUES ('w1', 't1', 'doc1', 'd1', 'G1', 'PENDING_CUT');
        """);
  }

  private static void seedTeachingSpine(Connection c) throws SQLException {
    exec(
        c,
        """
        INSERT INTO class_group(group_id, name, teacher_id) VALUES ('g1', '班级一', 'u_t');
        INSERT INTO class_member(group_id, user_id) VALUES ('g1', 'u_s');
        INSERT INTO material_copy(copy_id, material_kind, source_ref, content_hash, snapshot)
        VALUES ('copy1', 'GUIDE', 'G1', repeat('c', 64), '{}'::jsonb);
        INSERT INTO guide_copy(g_rev, copy_id, source_g_rev, content_hash, snapshot)
        VALUES ('TG1', 'copy1', 'G1', repeat('c', 64), '{}'::jsonb);
        INSERT INTO content_revision(t_rev, copy_id, g_rev) VALUES ('T1', 'copy1', 'TG1');
        INSERT INTO knowledge_point(k_id, name) VALUES ('K1', '要点一');
        INSERT INTO question(t_rev, q_id, copy_id, g_rev, start_u16, end_u16, prompt)
        VALUES ('T1', 'Q1', 'copy1', 'TG1', 0, 10, '标注');
        INSERT INTO question_knowledge(t_rev, q_id, k_id) VALUES ('T1', 'Q1', 'K1');
        INSERT INTO standard(s_rev, t_rev, q_id) VALUES ('S1', 'T1', 'Q1');
        INSERT INTO standard_element(s_rev, element_id, display_no, start_u16, end_u16, type_code, quote_hash)
        VALUES ('S1', 'SE1', 1, 0, 4, 'SF', repeat('c', 64));
        INSERT INTO standard_relation(s_rev, relation_id, kind, seq, signature, expression)
        VALUES ('S1', 'SR1', 'S', 1, 'sigs1', 'S(p1, p2)');
        INSERT INTO standard_operand(s_rev, relation_id, ordinal, role, element_id)
        VALUES ('S1', 'SR1', 1, 'SOURCE', 'SE1');
        INSERT INTO standard_set(set_rev, group_id, created_by) VALUES ('SET1', 'g1', 'u_t');
        INSERT INTO standard_binding(set_rev, q_id, s_rev) VALUES ('SET1', 'Q1', 'S1');
        INSERT INTO release_batch(l_id, t_rev, published_at, attempt_policy_version, audience, standard_set_rev, created_by)
        VALUES ('L1', 'T1', now(), 'v1', '{}'::jsonb, 'SET1', 'u_t');
        INSERT INTO assignment(d_id, l_id, student_id) VALUES ('D1', 'L1', 'u_s');
        INSERT INTO attempt(a_id, d_id, ordinal) VALUES ('A1', 'D1', 1);
        INSERT INTO answer(a_id, q_id, content, answer_hash)
        VALUES ('A1', 'Q1', '{}'::jsonb, repeat('d', 64));
        INSERT INTO answer_element(a_id, q_id, element_id, display_no, start_u16, end_u16, type_code, quote_hash)
        VALUES ('A1', 'Q1', 'AE1', 1, 0, 4, 'SF', repeat('d', 64));
        """);
  }

  @Test
  void migrationsApplyOnceToIndependentDatabasesAndRejectCrossWiring() throws Exception {
    try (Connection formal = connect("la_formal");
        Connection teaching = connect("la_teaching")) {
      MigrationRunner.Result first = MigrationRunner.migrate("FORMAL", formal);
      assertEquals("FORMAL", first.side());
      assertEquals(List.of(1, 2), first.appliedNow());
      assertTrue(first.changed());
      MigrationRunner.Result rerun = MigrationRunner.migrate("FORMAL", formal);
      assertTrue(rerun.appliedNow().isEmpty());
      assertEquals(List.of(1, 2), rerun.alreadyApplied());
      assertFalse(rerun.changed());

      MigrationRunner.Result teachingResult = MigrationRunner.migrate("TEACHING", teaching);
      assertEquals(List.of(1, 2, 3, 4, 5, 6), teachingResult.appliedNow());

      assertTrue(tableExists(formal, "work_item"));
      assertTrue(tableExists(formal, "frozen_version"));
      assertTrue(tableExists(formal, "notification"));
      assertFalse(tableExists(formal, "attempt"));
      assertFalse(tableExists(formal, "release_batch"));
      assertTrue(tableExists(teaching, "attempt"));
      assertTrue(tableExists(teaching, "answer"));
      assertTrue(tableExists(teaching, "release_batch"));
      assertTrue(tableExists(teaching, "class_member_grant"));
      assertFalse(tableExists(teaching, "work_item"));
      assertFalse(tableExists(teaching, "notification"));
      assertFalse(tableExists(teaching, "frozen_version"));

      assertEquals(
          "FORMAL",
          queryString(formal, "SELECT side FROM platform_database_meta WHERE singleton"));
      assertEquals(
          "TEACHING",
          queryString(teaching, "SELECT side FROM platform_database_meta WHERE singleton"));
      String expectedChecksum =
          MigrationCatalog.scriptsFor("FORMAL").get(0).checksum();
      assertEquals(
          expectedChecksum,
          queryString(formal, "SELECT checksum FROM platform_schema_migration WHERE version = 1"));

      IllegalStateException formalIntoTeaching =
          assertThrows(
              IllegalStateException.class, () -> MigrationRunner.migrate("TEACHING", formal));
      assertTrue(formalIntoTeaching.getMessage().contains("FORMAL"), formalIntoTeaching.getMessage());
      assertTrue(formalIntoTeaching.getMessage().contains("TEACHING"), formalIntoTeaching.getMessage());
      assertFalse(tableExists(formal, "attempt"));

      IllegalStateException teachingIntoFormal =
          assertThrows(
              IllegalStateException.class, () -> MigrationRunner.migrate("FORMAL", teaching));
      assertTrue(teachingIntoFormal.getMessage().contains("ISO-01"), teachingIntoFormal.getMessage());
      assertFalse(tableExists(teaching, "work_item"));
    }
  }

  @Test
  void tamperedChecksumOrNewerAppliedVersionFailsClosed() throws Exception {
    try (Connection formal = connect("la_formal")) {
      migrate(formal, "FORMAL");
      exec(
          formal,
          "UPDATE platform_schema_migration SET checksum = repeat('0', 64) WHERE version = 1");
      IllegalStateException tampered =
          assertThrows(IllegalStateException.class, () -> MigrationRunner.migrate("FORMAL", formal));
      assertTrue(tampered.getMessage().contains("校验和"), tampered.getMessage());
      assertTrue(tampered.getMessage().contains("V1"), tampered.getMessage());

      exec(
          formal,
          "UPDATE platform_schema_migration SET checksum = '"
              + MigrationCatalog.scriptsFor("FORMAL").get(0).checksum()
              + "' WHERE version = 1");
      exec(
          formal,
          """
          INSERT INTO platform_schema_migration(version, description, script, checksum, side)
          VALUES (99, 'future', 'db/migration/formal/V99__future.sql', repeat('f', 64), 'FORMAL')
          """);
      IllegalStateException future =
          assertThrows(IllegalStateException.class, () -> MigrationRunner.migrate("FORMAL", formal));
      assertTrue(future.getMessage().contains("禁止降级"), future.getMessage());
    }
  }

  @Test
  void deadlineNotificationDedupeAndAppendOnlyTablesEnforced() throws Exception {
    try (Connection formal = connect("la_formal")) {
      migrate(formal, "FORMAL");
      exec(
          formal,
          "INSERT INTO task(task_id, name, created_by) VALUES ('t1', '任务一', 'u_c'), ('t2', '任务二', 'u_c')");
      String deadline =
          "INSERT INTO notification(notification_id, recipient_id, kind, task_id, message) VALUES ";
      exec(
          formal,
          deadline + "('n1', 'u_1', 'DEADLINE_APPROACHING', 't1', '临近截止')");
      failsWith(
          formal,
          deadline + "('n2', 'u_1', 'DEADLINE_APPROACHING', 't1', '重复提醒')",
          "notification_deadline_dedupe_uq");
      exec(
          formal,
          deadline + "('n3', 'u_2', 'DEADLINE_APPROACHING', 't1', '另一接收人')");
      exec(
          formal,
          deadline + "('n4', 'u_1', 'DEADLINE_APPROACHING', 't2', '另一任务')");
      exec(
          formal,
          deadline + "('n5', 'u_1', 'TASK_ASSIGNED', 't1', '分配')");
      exec(
          formal,
          deadline + "('n6', 'u_1', 'TASK_ASSIGNED', 't1', '再次分配')");
      exec(
          formal,
          deadline + "('n7', 'u_1', 'STAGE_ADVANCED', 't1', '阶段推进')");
      exec(
          formal,
          deadline + "('n8', 'u_1', 'STAGE_ADVANCED', 't1', '再次推进')");
      failsWith(
          formal,
          deadline + "('n9', 'u_1', 'UNKNOWN_KIND', 't1', '非法类别')",
          "notification_kind_check");
      assertEquals(
          "5",
          queryString(
              formal,
              "SELECT count(*) FROM notification WHERE recipient_id = 'u_1' AND task_id = 't1'"));

      failsWith(formal, "UPDATE notification SET message = 'x' WHERE notification_id = 'n1'", "append-only");
      failsWith(formal, "DELETE FROM notification WHERE notification_id = 'n1'", "append-only");

      exec(
          formal,
          "INSERT INTO audit_event(event_id, occurred_at, action, target_id) VALUES ('ev1', now(), 'FINALIZE', 'w1')");
      failsWith(formal, "UPDATE audit_event SET action = 'X' WHERE event_id = 'ev1'", "append-only");
      failsWith(formal, "DELETE FROM audit_event WHERE event_id = 'ev1'", "append-only");

      exec(
          formal,
          """
          INSERT INTO receipt(actor_id, target_scope, action, idempotency_key, request_hash, response_status)
          VALUES ('u_1', 'FORMAL:w1:d1', 'ADD_RELATION', 'k1', 'hash1', 200)
          """);
      failsWith(formal, "UPDATE receipt SET request_hash = 'h2' WHERE idempotency_key = 'k1'", "append-only");
      failsWith(formal, "DELETE FROM receipt WHERE idempotency_key = 'k1'", "append-only");
      failsWith(
          formal,
          """
          INSERT INTO receipt(actor_id, target_scope, action, idempotency_key, request_hash)
          VALUES ('u_1', 'FORMAL:w1:d1', 'ADD_RELATION', 'k1', 'hash2')
          """,
          "receipt_pkey");
    }
  }

  @Test
  void formalConstraintsRejectIllegalStatesDirectly() throws Exception {
    try (Connection c = connect("la_formal")) {
      migrate(c, "FORMAL");
      seedFormalSpine(c);

      failsWith(c, "UPDATE document SET active_d_rev = 'missing' WHERE doc_id = 'doc1'", "foreign key");
      exec(
          c,
          """
          INSERT INTO document(doc_id, case_no, title) VALUES ('doc2', '(2026)苏01民初2号', '测试文书二');
          INSERT INTO document_revision(d_rev, doc_id, content_hash) VALUES ('d2', 'doc2', repeat('a', 64));
          INSERT INTO task(task_id, name, guide_revision_id, created_by) VALUES ('t2', '任务二', 'G1', 'u_creator');
          """);
      failsWith(
          c,
          "INSERT INTO work_item(work_id, task_id, doc_id, d_rev, g_rev, status) VALUES ('w_bad', 't2', 'doc2', 'd1', 'G1', 'PENDING_CUT')",
          "foreign key");
      failsWith(
          c,
          "INSERT INTO work_item(work_id, task_id, doc_id, d_rev, g_rev, status) VALUES ('w_dup', 't1', 'doc1', 'd1', 'G1', 'PENDING_CUT')",
          "work_item_task_id_doc_id_key");
      failsWith(
          c,
          "INSERT INTO work_item(work_id, task_id, doc_id, d_rev, g_rev, status) VALUES ('w_bad_status', 't1', 'doc1', 'd1', 'G1', 'DONE')",
          "work_item_status_check");

      exec(
          c,
          """
          INSERT INTO cut_revision(c_rev, work_id, d_rev, g_rev, owner_id, purpose, is_snapshot)
          VALUES ('c_draft', 'w1', 'd1', 'G1', 'u_1', 'DRAFT', false),
                 ('c_snap', 'w1', 'd1', 'G1', 'u_1', 'FROZEN', true);
          INSERT INTO cut_segment(c_rev, ordinal, start_u16, end_u16) VALUES ('c_draft', 1, 0, 4);
          UPDATE cut_segment SET end_u16 = 5 WHERE c_rev = 'c_draft' AND ordinal = 1;
          UPDATE cut_revision SET row_version = 2 WHERE c_rev = 'c_draft';
          """);
      failsWith(c, "INSERT INTO cut_segment(c_rev, ordinal, start_u16, end_u16) VALUES ('c_snap', 1, 0, 4)", "snapshot");
      failsWith(c, "UPDATE cut_revision SET row_version = 3 WHERE c_rev = 'c_snap'", "snapshot");
      failsWith(c, "DELETE FROM cut_revision WHERE c_rev = 'c_snap'", "snapshot");
      failsWith(
          c,
          "INSERT INTO cut_segment(c_rev, ordinal, start_u16, end_u16) VALUES ('c_draft', 2, 5, 5)",
          "cut_segment_check");

      exec(
          c,
          """
          INSERT INTO element_revision(p_or_draft_rev, work_id, d_rev, g_rev, owner_id, purpose, is_snapshot)
          VALUES ('e_draft', 'w1', 'd1', 'G1', 'u_1', 'DRAFT', false),
                 ('e_snap', 'w1', 'd1', 'G1', 'u_1', 'FROZEN', true);
          INSERT INTO element(p_or_draft_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash)
          VALUES ('e_draft', 'el1', 'G1', 0, 4, 1, 'SF', repeat('b', 64));
          UPDATE element SET reason = '补充' WHERE p_or_draft_rev = 'e_draft' AND element_id = 'el1';
          """);
      failsWith(
          c,
          "INSERT INTO element(p_or_draft_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash) VALUES ('e_snap', 'el1', 'G1', 0, 4, 1, 'SF', repeat('b', 64))",
          "snapshot");
      failsWith(
          c,
          "INSERT INTO element(p_or_draft_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash) VALUES ('e_draft', 'el_bad', 'G1', 0, 4, 2, 'GM-C', repeat('b', 64))",
          "foreign key");
      failsWith(
          c,
          "INSERT INTO element(p_or_draft_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash) VALUES ('e_draft', 'el_dup', 'G1', 0, 4, 1, 'SF', repeat('b', 64))",
          "element_p_or_draft_rev_display_no_key");

      exec(
          c,
          """
          INSERT INTO role_assignment(assignment_id, work_id, round_code, duty, user_id)
          VALUES ('ra1', 'w1', 'RELATION', 'ADJUDICATOR', 'u_adj');
          """);
      failsWith(
          c,
          "INSERT INTO role_assignment(assignment_id, work_id, round_code, duty, user_id) VALUES ('ra2', 'w1', 'RELATION', 'ADJUDICATOR', 'u_adj2')",
          "role_assignment_single_adjudicator_uq");
      exec(
          c,
          "INSERT INTO role_assignment(assignment_id, work_id, round_code, duty, user_id) VALUES ('ra3', 'w1', 'RELATION', 'ANNOTATOR', 'u_a1')");
      failsWith(
          c,
          "INSERT INTO role_assignment(assignment_id, work_id, round_code, duty, user_id) VALUES ('ra4', 'w1', 'RELATION', 'ANNOTATOR', 'u_a1')",
          "role_assignment_active_uq");

      exec(
          c,
          """
          INSERT INTO frozen_version(p_rev, work_id, task_id, doc_id, d_rev, g_rev, c_rev, sequence, status,
            frozen_at, adjudicator_id, participant_ids, source_submission_ids, schema_version)
          VALUES ('p1', 'w1', 't1', 'doc1', 'd1', 'G1', 'c_snap', 1, 'ACTIVE', now(), 'u_adj', '[]', '[]', '1.0');
          INSERT INTO frozen_element(p_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash)
          VALUES ('p1', 'p1e1', 'G1', 0, 4, 1, 'SF', repeat('b', 64));
          """);
      failsWith(
          c,
          """
          INSERT INTO frozen_version(p_rev, work_id, task_id, doc_id, d_rev, g_rev, c_rev, sequence, status,
            frozen_at, adjudicator_id, participant_ids, source_submission_ids, schema_version)
          VALUES ('p2', 'w1', 't1', 'doc1', 'd1', 'G1', 'c_snap', 2, 'ACTIVE', now(), 'u_adj', '[]', '[]', '1.0')
          """,
          "frozen_version_active_uq");
      failsWith(
          c,
          "INSERT INTO frozen_element(p_rev, element_id, g_rev, start_u16, end_u16, display_no, type_code, quote_hash) VALUES ('p1', 'p1e2', 'G1', 0, 4, 2, 'GM-C', repeat('b', 64))",
          "foreign key");
      failsWith(c, "UPDATE frozen_version SET reason = 'x' WHERE p_rev = 'p1'", "append-only");
      failsWith(c, "DELETE FROM frozen_version WHERE p_rev = 'p1'", "append-only");
      failsWith(c, "UPDATE work_item SET active_p_rev = 'p_missing' WHERE work_id = 'w1'", "foreign key");
      exec(c, "UPDATE work_item SET active_p_rev = 'p1' WHERE work_id = 'w1'");

      exec(
          c,
          """
          INSERT INTO relation_draft(draft_id, work_id, owner_id, kind, operation, bound_p_rev)
          VALUES ('dr1', 'w1', 'u_adj', 'RELATION', 'ADJUDICATE_RELATION', 'p1');
          """);
      failsWith(
          c,
          "INSERT INTO relation_draft(draft_id, work_id, owner_id, kind, bound_p_rev) VALUES ('dr_bad', 'w1', 'u_adj', 'RELATION', 'pX')",
          "foreign key");
      exec(
          c,
          """
          INSERT INTO relation_revision(r_rev, work_id, p_rev, d_rev, g_rev, created_by)
          VALUES ('r1', 'w1', 'p1', 'd1', 'G1', 'u_adj');
          INSERT INTO relation(r_rev, relation_id, kind, seq, signature, expression)
          VALUES ('r1', 'R-01', 'S', 1, 'sig1', 'S(p1, p1)'),
                 ('r1', 'R-02', 'I', 2, 'sig2', 'I(p1)');
          INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev, element_id)
          VALUES ('r1', 'R-01', 1, 'SOURCE', 'p1', 'p1e1');
          INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev, child_relation_id)
          VALUES ('r1', 'R-02', 1, 'MEMBER', 'p1', 'R-01');
          """);
      failsWith(
          c,
          "INSERT INTO relation(r_rev, relation_id, kind, seq, signature) VALUES ('r1', 'R-03', 'X', 3, 'sig3')",
          "relation_kind_check");
      failsWith(
          c,
          "INSERT INTO relation(r_rev, relation_id, kind, seq, signature) VALUES ('r1', 'R-04', 'S', 1, 'sig4')",
          "relation_r_rev_seq_key");
      failsWith(
          c,
          "INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev, element_id, child_relation_id) VALUES ('r1', 'R-01', 2, 'TARGET', 'p1', 'p1e1', 'R-02')",
          "operand_check");
      failsWith(
          c,
          "INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev) VALUES ('r1', 'R-01', 2, 'TARGET', 'p1')",
          "operand_check");
      failsWith(
          c,
          "INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev, child_relation_id) VALUES ('r1', 'R-01', 2, 'TARGET', 'p1', 'R-99')",
          "foreign key");
      failsWith(
          c,
          "INSERT INTO operand(r_rev, relation_id, ordinal, role, p_rev, element_id) VALUES ('r1', 'R-01', 2, 'TARGET', 'p1', 'p_missing')",
          "foreign key");
      failsWith(c, "UPDATE relation SET expression = 'X' WHERE relation_id = 'R-01'", "append-only");
      failsWith(c, "DELETE FROM operand WHERE relation_id = 'R-01'", "append-only");
    }
  }

  @Test
  void teachingConstraintsEnforceDraftSubmissionLockAndReportUniqueness() throws Exception {
    try (Connection c = connect("la_teaching")) {
      migrate(c, "TEACHING");
      seedTeachingSpine(c);

      failsWith(c, "UPDATE guide_copy SET source_g_rev = 'X' WHERE g_rev = 'TG1'", "append-only");
      failsWith(c, "UPDATE content_revision SET published = true WHERE t_rev = 'T1'", "append-only");
      failsWith(
          c,
          "INSERT INTO assignment(d_id, l_id, student_id) VALUES ('D2', 'L1', 'u_s')",
          "assignment_l_id_student_id_key");
      failsWith(
          c,
          "INSERT INTO attempt(a_id, d_id, ordinal) VALUES ('A2', 'D1', 2)",
          "attempt_active_draft_uq");
      failsWith(
          c,
          "INSERT INTO standard_operand(s_rev, relation_id, ordinal, role, element_id, child_relation_id) VALUES ('S1', 'SR1', 2, 'TARGET', 'SE1', 'SR1')",
          "standard_operand_check");

      exec(
          c,
          """
          INSERT INTO answer_relation(a_id, q_id, relation_id, kind, seq, signature, expression)
          VALUES ('A1', 'Q1', 'AR1', 'S', 1, 'siga', 'S(p1, p1)');
          INSERT INTO answer_operand(a_id, q_id, relation_id, ordinal, role, element_id)
          VALUES ('A1', 'Q1', 'AR1', 1, 'SOURCE', 'AE1');
          UPDATE answer_element SET reason = '补充' WHERE a_id = 'A1' AND q_id = 'Q1' AND element_id = 'AE1';
          """);
      failsWith(
          c,
          "INSERT INTO answer_operand(a_id, q_id, relation_id, ordinal, role, element_id, child_relation_id) VALUES ('A1', 'Q1', 'AR1', 2, 'TARGET', 'AE1', 'AR1')",
          "answer_operand_check");
      exec(c, "UPDATE attempt SET draft = false, submitted_at = now() WHERE a_id = 'A1'");
      failsWith(c, "UPDATE attempt SET submitted_at = now() WHERE a_id = 'A1'", "submitted attempt");
      failsWith(c, "DELETE FROM attempt WHERE a_id = 'A1'", "submitted attempt");
      failsWith(
          c,
          "UPDATE answer SET content = '{\"x\":1}'::jsonb WHERE a_id = 'A1' AND q_id = 'Q1'",
          "locks its answers");
      failsWith(
          c,
          "INSERT INTO answer_element(a_id, q_id, element_id, display_no, start_u16, end_u16, type_code, quote_hash) VALUES ('A1', 'Q1', 'AE2', 2, 4, 8, 'SM', repeat('d', 64))",
          "locks its answers");
      failsWith(c, "DELETE FROM answer_element WHERE a_id = 'A1' AND q_id = 'Q1'", "locks its answers");

      exec(
          c,
          """
          INSERT INTO comparison(report_id, a_id, set_rev, algorithm, algorithm_version, params)
          VALUES ('RPT1', 'A1', 'SET1', 'DIFF', '1.0', '{}'::jsonb),
                 ('RPT2', 'A1', 'SET1', 'DIFF', '2.0', '{}'::jsonb);
          INSERT INTO diff(diff_id, report_id, q_id, diff_type) VALUES ('DF1', 'RPT1', 'Q1', 'CUT');
          INSERT INTO diff_locator(diff_id, locator_seq, side, locator_kind, start_u16, end_u16)
          VALUES ('DF1', 1, 'ANSWER', 'INTERVAL', 0, 4);
          INSERT INTO diff_locator(diff_id, locator_seq, side, locator_kind, node_id)
          VALUES ('DF1', 2, 'STANDARD', 'NODE', 'SE1');
          """);
      failsWith(
          c,
          "INSERT INTO comparison(report_id, a_id, set_rev, algorithm, algorithm_version, params) VALUES ('RPT_DUP', 'A1', 'SET1', 'DIFF', '1.0', '{}'::jsonb)",
          "comparison_version_uq");
      exec(
          c,
          """
          INSERT INTO comparison(report_id, a_id, set_rev, q_id, s_rev, algorithm, algorithm_version, params, params_digest)
          VALUES ('RPT_VERSIONED_1', 'A1', 'SET1', 'Q1', 'S1', 'TEACHING_CONSISTENCY', 'consistency-v1.2', '{}'::jsonb, repeat('a', 64)),
                 ('RPT_VERSIONED_2', 'A1', 'SET1', 'Q1', 'S1', 'TEACHING_CONSISTENCY', 'consistency-v1.2', '{}'::jsonb, repeat('b', 64));
          """);
      failsWith(
          c,
          "INSERT INTO comparison(report_id, a_id, set_rev, q_id, s_rev, algorithm, algorithm_version, params, params_digest) VALUES ('RPT_VERSIONED_DUP', 'A1', 'SET1', 'Q1', 'S1', 'TEACHING_CONSISTENCY', 'consistency-v1.2', '{}'::jsonb, repeat('a', 64))",
          "comparison_version_uq");
      failsWith(
          c,
          "INSERT INTO diff_locator(diff_id, locator_seq, side, locator_kind, start_u16) VALUES ('DF1', 3, 'ANSWER', 'INTERVAL', 0)",
          "diff_locator_check");
      failsWith(
          c,
          "INSERT INTO diff_locator(diff_id, locator_seq, side, locator_kind) VALUES ('DF1', 3, 'ANSWER', 'NODE')",
          "diff_locator_check");
      failsWith(c, "UPDATE comparison SET algorithm = 'X' WHERE report_id = 'RPT1'", "append-only");
      failsWith(c, "DELETE FROM diff WHERE diff_id = 'DF1'", "append-only");
      failsWith(
          c,
          "INSERT INTO diff(diff_id, report_id, q_id, diff_type) VALUES ('DF_ORPHAN', 'RPT_MISSING', 'Q1', 'CUT')",
          "foreign key");

      exec(
          c,
          """
          INSERT INTO evaluation(e_id, a_id, q_id, is_current, evaluator_id)
          VALUES ('E1', 'A1', 'Q1', true, 'u_t'),
                 ('E_OLD', 'A1', 'Q1', false, 'u_t');
          INSERT INTO evaluation_item(e_id, k_id) VALUES ('E1', 'K1');
          INSERT INTO released_feedback(feedback_id, e_id, k_id, content, published_by)
          VALUES ('FB1', 'E1', 'K1', '{"text":"ok"}'::jsonb, 'u_t');
          """);
      failsWith(
          c,
          "INSERT INTO evaluation(e_id, a_id, q_id, is_current, evaluator_id) VALUES ('E2', 'A1', 'Q1', true, 'u_t')",
          "evaluation_current_uq");
      failsWith(
          c,
          "INSERT INTO released_feedback(feedback_id, e_id, k_id, content, published_by) VALUES ('FB2', 'E1', 'K1', '{}'::jsonb, 'u_t')",
          "released_feedback_e_id_k_id_key");
      failsWith(c, "UPDATE released_feedback SET content = '{}'::jsonb WHERE feedback_id = 'FB1'", "append-only");

      exec(
          c,
          "INSERT INTO audit_event(event_id, occurred_at, action, target_id) VALUES ('tev1', now(), 'SUBMIT', 'A1')");
      failsWith(c, "UPDATE audit_event SET action = 'X' WHERE event_id = 'tev1'", "append-only");
      failsWith(c, "DELETE FROM audit_event WHERE event_id = 'tev1'", "append-only");

      exec(
          c,
          """
          INSERT INTO class_member_grant(grant_id, group_id, user_id, scope, granted_by, granted_at)
          VALUES ('G1', 'g1', 'u_s', 'CLASS_MEMBER', 'u_t', now());
          UPDATE class_member_grant
          SET active = false, revoked_by = 'u_t', revoked_at = now(), revision = 2
          WHERE grant_id = 'G1';
          """);
      failsWith(
          c,
          "INSERT INTO class_member_grant(grant_id, group_id, user_id, scope, granted_by, granted_at) VALUES ('G2', 'g1', 'u_s', 'OTHER', 'u_t', now())",
          "class_member_grant_scope_check");
      failsWith(
          c,
          "INSERT INTO class_member_grant(grant_id, group_id, user_id, scope, granted_by, granted_at, active) VALUES ('G3', 'g1', 'u_s', 'CLASS_MEMBER', 'u_t', now(), false)",
          "class_member_grant_check");
      failsWith(
          c,
          "INSERT INTO class_member_grant(grant_id, group_id, user_id, scope, granted_by, granted_at) VALUES ('G4', 'missing', 'u_s', 'CLASS_MEMBER', 'u_t', now())",
          "foreign key");
    }
  }

  @Test
  void v4UpgradeKeepsLegacyComparisonRowsForDistinctStandardSets() throws Exception {
    try (Connection c = connect("la_teaching")) {
      exec(c, MigrationCatalog.scriptsFor("TEACHING").get(0).sql());
      seedTeachingSpine(c);
      exec(
          c,
          """
          INSERT INTO standard_set(set_rev) VALUES ('SET2');
          INSERT INTO comparison(report_id, a_id, set_rev, algorithm, algorithm_version, params)
          VALUES ('OLD1', 'A1', 'SET1', 'DIFF', '1.0', '{}'::jsonb),
                 ('OLD2', 'A1', 'SET2', 'DIFF', '1.0', '{}'::jsonb);
          """);
      String v4 =
          MigrationCatalog.scriptsFor("TEACHING").stream()
              .filter(script -> script.version() == 4)
              .findFirst()
              .orElseThrow()
              .sql();
      exec(c, v4);
      assertEquals("2", queryString(c, "SELECT count(*) FROM comparison"));
      assertEquals(
          "0", queryString(c, "SELECT count(*) FROM comparison WHERE q_id IS NOT NULL"));
      failsWith(
          c,
          """
          INSERT INTO comparison(report_id, a_id, set_rev, algorithm, algorithm_version, params)
          VALUES ('OLD3', 'A1', 'SET1', 'DIFF', '1.0', '{}'::jsonb)
          """,
          "comparison_version_uq");
      exec(
          c,
          """
          INSERT INTO comparison(report_id, a_id, set_rev, algorithm, algorithm_version, params)
          VALUES ('OLD4', 'A1', 'SET2', 'DIFF', '2.0', '{}'::jsonb)
          """);
      assertEquals("3", queryString(c, "SELECT count(*) FROM comparison"));
    }
  }

  @Test
  void bootstrapMigratesOwnSideDatabaseOnStartup() throws Exception {
    MockEnvironment formalEnv =
        new MockEnvironment()
            .withProperty("la.deployment.side", "FORMAL")
            .withProperty("FORMAL_DB_URL", postgres.getJdbcUrl("postgres", "la_formal"))
            .withProperty("FORMAL_DB_USER", "postgres")
            .withProperty("FORMAL_DB_PASSWORD", "postgres");
    PlatformDatabaseBootstrap formalBootstrap =
        new PlatformDatabaseBootstrap(new IsolationGuard(formalEnv), formalEnv);
    assertEquals("FORMAL", formalBootstrap.side());
    assertEquals("CONNECTED", formalBootstrap.status());
    assertEquals("CONNECTED", formalBootstrap.formalDatabaseStatus());
    assertEquals("NOT_CONFIGURED", formalBootstrap.teachingDatabaseStatus());

    MockEnvironment teachingEnv =
        new MockEnvironment()
            .withProperty("la.deployment.side", "TEACHING")
            .withProperty("TEACHING_DB_URL", postgres.getJdbcUrl("postgres", "la_teaching"))
            .withProperty("TEACHING_DB_USER", "postgres")
            .withProperty("TEACHING_DB_PASSWORD", "postgres");
    PlatformDatabaseBootstrap teachingBootstrap =
        new PlatformDatabaseBootstrap(new IsolationGuard(teachingEnv), teachingEnv);
    assertEquals("TEACHING", teachingBootstrap.side());
    assertEquals("CONNECTED", teachingBootstrap.teachingDatabaseStatus());
    assertEquals("NOT_CONFIGURED", teachingBootstrap.formalDatabaseStatus());

    try (Connection formal = connect("la_formal");
        Connection teaching = connect("la_teaching")) {
      assertTrue(tableExists(formal, "work_item"));
      assertTrue(tableExists(teaching, "attempt"));
      assertFalse(tableExists(teaching, "work_item"));
      assertEquals(
          "FORMAL",
          queryString(formal, "SELECT side FROM platform_database_meta WHERE singleton"));
      assertEquals(
          "TEACHING",
          queryString(teaching, "SELECT side FROM platform_database_meta WHERE singleton"));
    }
  }

  @Test
  void migrationScriptsCoverContractEnums() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    JsonNode taskConfig;
    try (var in =
        new org.springframework.core.io.ClassPathResource("contracts/input/task-config.schema.json")
            .getInputStream()) {
      taskConfig = mapper.readTree(in);
    }
    List<String> labelCodes = new ArrayList<>();
    taskConfig
        .path("properties")
        .path("enabledLabelCodes")
        .path("items")
        .path("enum")
        .forEach(node -> labelCodes.add(node.asText()));
    JsonNode states;
    try (var in =
        new org.springframework.core.io.ClassPathResource("contracts/platform/states.json")
            .getInputStream()) {
      states = mapper.readTree(in);
    }
    assertNotNull(states.path("states"));
    String formalSql = MigrationCatalog.scriptsFor("FORMAL").get(0).sql();
    String teachingSql = MigrationCatalog.scriptsFor("TEACHING").get(0).sql();
    for (String code : labelCodes) {
      assertTrue(formalSql.contains("'" + code + "'"), "正式迁移缺少标签编码 " + code);
      assertTrue(teachingSql.contains("'" + code + "'"), "教学迁移缺少标签编码 " + code);
    }
    for (JsonNode state : states.path("states")) {
      assertTrue(formalSql.contains("'" + state.asText() + "'"), "正式迁移缺少状态 " + state.asText());
    }
    assertEquals(15, labelCodes.size());
  }
}
