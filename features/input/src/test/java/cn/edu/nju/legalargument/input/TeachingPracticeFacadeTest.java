package cn.edu.nju.legalargument.input;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 教学侧 F10/F11 纯 Java 门面单测（15 码闭集、UTF-16/SHA-256、提交锁定、学生隔离、If-Match）。 */
class TeachingPracticeFacadeTest {

  private static final String REASONING =
      "本案争议焦点为被告是否应支付报酬。原告提交欠条，被告尚欠劳务报酬一万元。";

  @Test
  @DisplayName("F10/F11 全链路：创建未公开标准 → 发布练习 → 领取 → 草稿保存 → 提交锁定 → 锁定拒写 409 → 公开标准")
  void fullF10F11LifecycleAndLocking() {
    InMemoryTeachingPracticeFacade facade = new InMemoryTeachingPracticeFacade();
    Instant t0 = Instant.parse("2026-12-25T08:00:00Z");

    var stdRes =
        facade.createStandardSet(
            new TeachingPracticeFacade.CreateStandardSetRequest(
                "set_demo_01",
                "CLASS_A",
                "劳务合同练习标准",
                "gRev-v1.2",
                false,
                "u_teacher",
                t0,
                List.of(
                    new TeachingPracticeFacade.StandardEntryInput(
                        "sRev_demo_01",
                        "q_1",
                        REASONING,
                        List.of(
                            new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null),
                            new TeachingPracticeFacade.ElementInput("p_2", 2, 17, 24, "SF", null, null),
                            new TeachingPracticeFacade.ElementInput("p_3", 3, 24, 36, "SM", null, null)),
                        List.of(
                            new TeachingPracticeFacade.RelationInput(
                                "r_1",
                                "S",
                                1,
                                null,
                                List.of(
                                    new TeachingPracticeFacade.PracticeOperand("SOURCE", "PROPOSITION", "p_2", 1),
                                    new TeachingPracticeFacade.PracticeOperand("TARGET", "PROPOSITION", "p_3", 2))))))));
    assertTrue(stdRes.ok(), stdRes.message());
    assertFalse(stdRes.data().published());
    assertEquals("REASONING_LOCAL", stdRes.data().coordinateBasis());
    assertEquals(64, stdRes.data().standards().get(0).elements().get(0).quoteHash().length());

    var relRes =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_demo_01",
                "CLASS_A",
                "劳务合同论证练习",
                "tRev_1",
                "gRev-v1.2",
                "set_demo_01",
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_AND_RELATIONS",
                null,
                List.of("u_student"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_demo_01",
                        "dRev-1",
                        "gRev-v1.2",
                        "请标出争议焦点、事实、规范与支持关系",
                        new TextInterval(100, 100 + REASONING.length()),
                        REASONING)),
                "u_teacher",
                t0));
    assertTrue(relRes.ok(), relRes.message());

    // 学生领取（幂等）
    var claim1 = facade.claimAssignment("rel_demo_01", "u_student", t0);
    var claim2 = facade.claimAssignment("rel_demo_01", "u_student", t0);
    assertTrue(claim1.ok());
    assertEquals(claim1.data().assignmentId(), claim2.data().assignmentId());

    // 开通草稿
    var attRes = facade.openOrGetDraftAttempt(claim1.data().assignmentId(), "u_student", t0);
    assertTrue(attRes.ok());
    assertTrue(attRes.data().draft());
    assertEquals("\"1\"", attRes.data().etag());

    // 缺少 If-Match → 428；错误 If-Match → 412
    var missingEtag =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                attRes.data().attemptId(),
                "q_1",
                "u_student",
                null,
                List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                List.of(),
                t0));
    assertEquals(428, missingEtag.httpStatus());
    assertEquals("PRECONDITION_REQUIRED", missingEtag.errorCode());

    var wrongEtag =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                attRes.data().attemptId(),
                "q_1",
                "u_student",
                "\"99\"",
                List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                List.of(),
                t0));
    assertEquals(412, wrongEtag.httpStatus());
    assertEquals("REV_CONFLICT", wrongEtag.errorCode());

    // 正确保存草稿
    var saved =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                attRes.data().attemptId(),
                "q_1",
                "u_student",
                attRes.data().etag(),
                List.of(
                    new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null),
                    new TeachingPracticeFacade.ElementInput("p_2", 2, 17, 24, "SF", null, null)),
                List.of(),
                t0));
    assertTrue(saved.ok(), saved.message());
    assertEquals("\"2\"", saved.data().etag());

    // 他人无法修改或提交该作答 → 404 NOT_VISIBLE
    var otherWrite =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                attRes.data().attemptId(),
                "q_1",
                "u_student_other",
                saved.data().etag(),
                List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                List.of(),
                t0));
    assertEquals(404, otherWrite.httpStatus());
    assertEquals("NOT_VISIBLE", otherWrite.errorCode());

    // 提交锁定
    var submitted =
        facade.submitAttempt(
            new TeachingPracticeFacade.SubmitAttemptRequest(
                attRes.data().attemptId(), "u_student", saved.data().etag(), t0));
    assertTrue(submitted.ok(), submitted.message());
    assertFalse(submitted.data().draft());
    assertNotNull(submitted.data().submittedAt());

    // 锁定后再次修改或重提 → 409 STAGE_CLOSED，零副作用
    var afterLock =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                attRes.data().attemptId(),
                "q_1",
                "u_student",
                submitted.data().etag(),
                List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                List.of(),
                t0));
    assertEquals(409, afterLock.httpStatus());
    assertEquals("STAGE_CLOSED", afterLock.errorCode());
    assertEquals(submitted.data().revision(), facade.findAttempt(attRes.data().attemptId()).orElseThrow().revision());

    // 超过 maxAttempts=1 无法再开草稿 → 409 STAGE_CLOSED
    var secondAttempt = facade.openOrGetDraftAttempt(claim1.data().assignmentId(), "u_student", t0);
    assertEquals(409, secondAttempt.httpStatus());
    assertEquals("STAGE_CLOSED", secondAttempt.errorCode());

    // 公开标准（If-Match）
    var pub = facade.publishStandardSet("set_demo_01", "u_teacher", stdRes.data().etag(), t0);
    assertTrue(pub.ok(), pub.message());
    assertTrue(pub.data().published());
  }

  @Test
  @DisplayName("拒绝 GM-C / Non 与非命题 IS 作关系端点（422 INVALID_OPERAND，零副作用）")
  void rejectsGmCAndNonPropositionRelationEndpoint() {
    InMemoryTeachingPracticeFacade facade = new InMemoryTeachingPracticeFacade();
    Instant t0 = Instant.parse("2026-12-25T08:00:00Z");

    var gmc =
        facade.createStandardSet(
            new TeachingPracticeFacade.CreateStandardSetRequest(
                "set_bad_1",
                "CLASS_A",
                "非法编码测试",
                "gRev-v1.2",
                false,
                "u_teacher",
                t0,
                List.of(
                    new TeachingPracticeFacade.StandardEntryInput(
                        "s_bad_1",
                        "q_1",
                        REASONING,
                        List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "GM-C", null, null)),
                        List.of()))));
    assertEquals(422, gmc.httpStatus());
    assertEquals("INVALID_OPERAND", gmc.errorCode());
    assertTrue(facade.findStandardSet("set_bad_1").isEmpty());

    var nonPropRel =
        facade.createStandardSet(
            new TeachingPracticeFacade.CreateStandardSetRequest(
                "set_bad_2",
                "CLASS_A",
                "非命题关系端点测试",
                "gRev-v1.2",
                false,
                "u_teacher",
                t0,
                List.of(
                    new TeachingPracticeFacade.StandardEntryInput(
                        "s_bad_2",
                        "q_1",
                        REASONING,
                        List.of(
                            new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null),
                            new TeachingPracticeFacade.ElementInput("p_2", 2, 17, 24, "SF", null, null)),
                        List.of(
                            new TeachingPracticeFacade.RelationInput(
                                "r_1",
                                "S",
                                1,
                                null,
                                List.of(
                                    new TeachingPracticeFacade.PracticeOperand("SOURCE", "PROPOSITION", "p_1", 1),
                                    new TeachingPracticeFacade.PracticeOperand("TARGET", "PROPOSITION", "p_2", 2))))))));
    assertEquals(422, nonPropRel.httpStatus());
    assertEquals("INVALID_OPERAND", nonPropRel.errorCode());
    assertTrue(facade.findStandardSet("set_bad_2").isEmpty());
  }

  @Test
  @DisplayName("契约守卫：contracts/input/teaching-practice.json 格式合法且错误码全部来自平台冻结集")
  void teachingPracticeContractIsValidAndReusesFrozenErrorCodes() throws Exception {
    java.nio.file.Path contractPath = java.nio.file.Path.of("contracts/input/teaching-practice.json");
    if (!java.nio.file.Files.exists(contractPath)) {
      contractPath = java.nio.file.Path.of("../../contracts/input/teaching-practice.json");
    }
    String json = java.nio.file.Files.readString(contractPath, java.nio.charset.StandardCharsets.UTF_8);
    assertTrue(json.contains("\"apiPrefix\": \"/api/v1/teaching\""));
    assertTrue(json.contains("\"standardSetId\": \"standard_set.set_rev\""));
    assertTrue(json.contains("\"sRev\": \"standard.s_rev\""));
    assertTrue(json.contains("\"coordinateBasis\": \"REASONING_LOCAL\""));
    assertTrue(json.contains("\"ELEMENTS_ONLY\""));
    assertTrue(json.contains("\"MULTI_LATEST\""));
    for (String code :
        List.of(
            "UNAUTHENTICATED",
            "SCOPE_DENIED",
            "NOT_VISIBLE",
            "STAGE_CLOSED",
            "REV_CONFLICT",
            "PRECONDITION_REQUIRED",
            "INVALID_OPERAND",
            "VALIDATION_FAILED")) {
      assertTrue(json.contains("\"" + code + "\""), "契约应声明平台错误码 " + code);
    }
  }

  @Test
  @DisplayName("FR-F11-01/03：过截止时间拒绝领取/作答（409 STAGE_CLOSED），ELEMENTS_ONLY 拒绝提交关系（422）")
  void enforcesDeadlineExpiryAndElementsOnlyScope() {
    InMemoryTeachingPracticeFacade facade = new InMemoryTeachingPracticeFacade();
    Instant t0 = Instant.parse("2026-12-25T08:00:00Z");
    Instant deadline = Instant.parse("2026-12-25T10:00:00Z");

    var relRes =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_eo_1",
                "CLASS_A",
                "仅要素限时练习",
                "tRev_eo",
                "gRev-v1.2",
                null,
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_ONLY",
                deadline.toString(),
                List.of("u_student", "u_student_late"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_eo_1",
                        "dRev-1",
                        "gRev-v1.2",
                        "仅标注要素",
                        new TextInterval(0, REASONING.length()),
                        REASONING)),
                "u_teacher",
                t0));
    assertTrue(relRes.ok(), relRes.message());
    assertEquals("ELEMENTS_ONLY", relRes.data().annotationScope());

    // 截止前正常领取与开通草稿
    var claim = facade.claimAssignment("rel_eo_1", "u_student", t0);
    assertTrue(claim.ok());
    var att = facade.openOrGetDraftAttempt(claim.data().assignmentId(), "u_student", t0);
    assertTrue(att.ok());

    // ELEMENTS_ONLY 练习附带关系 → 422 VALIDATION_FAILED
    var badRel =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                att.data().attemptId(),
                "q_1",
                "u_student",
                att.data().etag(),
                List.of(
                    new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "SF", null, null),
                    new TeachingPracticeFacade.ElementInput("p_2", 2, 17, 24, "SM", null, null)),
                List.of(
                    new TeachingPracticeFacade.RelationInput(
                        "r_1",
                        "S",
                        1,
                        null,
                        List.of(
                            new TeachingPracticeFacade.PracticeOperand("SOURCE", "PROPOSITION", "p_1", 1),
                            new TeachingPracticeFacade.PracticeOperand("TARGET", "PROPOSITION", "p_2", 2)))),
                t0));
    assertEquals(422, badRel.httpStatus());
    assertEquals("VALIDATION_FAILED", badRel.errorCode());

    // 截止后保存与领取 → 409 STAGE_CLOSED
    Instant afterDeadline = Instant.parse("2026-12-25T10:00:01Z");
    var lateSave =
        facade.saveAnswer(
            new TeachingPracticeFacade.SaveAnswerRequest(
                att.data().attemptId(),
                "q_1",
                "u_student",
                att.data().etag(),
                List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                List.of(),
                afterDeadline));
    assertEquals(409, lateSave.httpStatus());
    assertEquals("STAGE_CLOSED", lateSave.errorCode());

    var lateClaim = facade.claimAssignment("rel_eo_1", "u_student_late", afterDeadline);
    assertEquals(409, lateClaim.httpStatus());
    assertEquals("STAGE_CLOSED", lateClaim.errorCode());

    // 非受众学生领取 → 403 SCOPE_DENIED 且不写入布置
    var outOfAudience = facade.claimAssignment("rel_eo_1", "u_student_outside", t0);
    assertEquals(403, outOfAudience.httpStatus());
    assertEquals("SCOPE_DENIED", outOfAudience.errorCode());
    assertTrue(facade.findAssignmentByReleaseAndStudent("rel_eo_1", "u_student_outside").isEmpty());
  }

  @Test
  @DisplayName("PR #127 复审：发布固定受众快照拒绝非受众同班学生领取（403 SCOPE_DENIED，零副作用）")
  void enforcesFixedAudienceSnapshotOnClaim() {
    InMemoryTeachingPracticeFacade facade = new InMemoryTeachingPracticeFacade();
    Instant t0 = Instant.parse("2026-12-25T08:00:00Z");

    var relRes =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_subset_facade",
                "CLASS_A",
                "子集受众练习",
                "tRev_sub",
                "gRev-v1.2",
                null,
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_AND_RELATIONS",
                null,
                List.of("u_student_a1"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_sub",
                        "dRev-1",
                        "gRev-v1.2",
                        "prompt",
                        new TextInterval(0, REASONING.length()),
                        REASONING)),
                "u_teacher",
                t0));
    assertTrue(relRes.ok(), relRes.message());
    assertTrue(relRes.data().audienceSnapshotFixed());
    assertEquals(List.of("u_student_a1"), relRes.data().audienceStudentIds());

    var denied = facade.claimAssignment("rel_subset_facade", "u_student_a2", t0);
    assertEquals(403, denied.httpStatus());
    assertEquals("SCOPE_DENIED", denied.errorCode());
    assertTrue(facade.listAssignmentsByRelease("rel_subset_facade").isEmpty());

    var allowed = facade.claimAssignment("rel_subset_facade", "u_student_a1", t0);
    assertTrue(allowed.ok(), allowed.message());
    assertEquals(1, facade.listAssignmentsByRelease("rel_subset_facade").size());
  }

  @Test
  @DisplayName("PR #127 复核项 4：拒绝 reasoningRange 长度与理由文本不匹配或绑定标准原文摘要/gRev 不一致")
  void rejectsInvalidReasoningRangeLengthAndMismatchedStandardHashOrGRev() {
    InMemoryTeachingPracticeFacade facade = new InMemoryTeachingPracticeFacade();
    Instant t0 = Instant.parse("2026-12-25T08:00:00Z");

    var stdRes =
        facade.createStandardSet(
            new TeachingPracticeFacade.CreateStandardSetRequest(
                "set_align_1",
                "CLASS_A",
                "对齐校验标准",
                "gRev-v1.2",
                false,
                "u_teacher",
                t0,
                List.of(
                    new TeachingPracticeFacade.StandardEntryInput(
                        "sRev_align_1",
                        "q_1",
                        REASONING,
                        List.of(new TeachingPracticeFacade.ElementInput("p_1", 1, 0, 17, "IS", null, null)),
                        List.of()))));
    assertTrue(stdRes.ok());

    // 1. reasoningRange=[100,101) 长度 1 ≠ 36 → 422 INVALID_OPERAND
    var badRange =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_bad_range",
                "CLASS_A",
                "错区间练习",
                "tRev_br",
                "gRev-v1.2",
                "set_align_1",
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_AND_RELATIONS",
                null,
                List.of("u_student"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_1",
                        "dRev-1",
                        "gRev-v1.2",
                        "prompt",
                        new TextInterval(100, 101),
                        REASONING)),
                "u_teacher",
                t0));
    assertEquals(422, badRange.httpStatus());
    assertEquals("INVALID_OPERAND", badRange.errorCode());
    assertTrue(facade.findRelease("rel_bad_range").isEmpty());

    // 2. 首字不同导致 contentHash 不同 → 422 VALIDATION_FAILED
    String alteredReasoning = "该" + REASONING.substring(1);
    var badHash =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_bad_hash",
                "CLASS_A",
                "错文本练习",
                "tRev_bh",
                "gRev-v1.2",
                "set_align_1",
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_AND_RELATIONS",
                null,
                List.of("u_student"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_1",
                        "dRev-1",
                        "gRev-v1.2",
                        "prompt",
                        new TextInterval(100, 100 + alteredReasoning.length()),
                        alteredReasoning)),
                "u_teacher",
                t0));
    assertEquals(422, badHash.httpStatus());
    assertEquals("VALIDATION_FAILED", badHash.errorCode());
    assertTrue(facade.findRelease("rel_bad_hash").isEmpty());

    // 3. gRev 不一致 → 422 VALIDATION_FAILED
    var badGRev =
        facade.createRelease(
            new TeachingPracticeFacade.CreateReleaseRequest(
                "rel_bad_grev",
                "CLASS_A",
                "错指南练习",
                "tRev_bg",
                "gRev-v1.9",
                "set_align_1",
                "v1",
                "SINGLE",
                1,
                "ELEMENTS_AND_RELATIONS",
                null,
                List.of("u_student"),
                List.of(
                    new TeachingPracticeFacade.QuestionInput(
                        "q_1",
                        "第一题",
                        "doc_1",
                        "dRev-1",
                        "gRev-v1.9",
                        "prompt",
                        new TextInterval(100, 100 + REASONING.length()),
                        REASONING)),
                "u_teacher",
                t0));
    assertEquals(422, badGRev.httpStatus());
    assertEquals("VALIDATION_FAILED", badGRev.errorCode());
    assertTrue(facade.findRelease("rel_bad_grev").isEmpty());
  }
}
