package cn.edu.nju.legalargument.proposition;

import cn.edu.nju.legalargument.core.TextInterval;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PropositionPlatformFreezeTest {
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-19T00:00:00Z"),
      ZoneOffset.UTC);
  private static final PropositionWorkspace.Actor ACTOR =
      new PropositionWorkspace.Actor("adjudicator", Set.of("PROPOSITION_ADJUDICATOR"));

  @Test
  void freshPlatformFactsAreCheckedAndFailureDoesNotChangeDomainSnapshot() {
    var workspace = workspace();
    var before = workspace.snapshot();
    var stale = assertThrows(PropositionViolation.class, () ->
        workspace.freezeForPlatform(ACTOR, command("key", "old-digest"),
            prerequisites("fresh-digest", 2)));
    assertEquals("BASE_CHANGED", stale.code());
    assertEquals(before, workspace.snapshot());

    var incomplete = assertThrows(PropositionViolation.class, () ->
        workspace.freezeForPlatform(ACTOR, command("key", "fresh-digest"),
            prerequisites("fresh-digest", 1)));
    assertEquals("STAGE_CLOSED", incomplete.code());
    assertEquals(before, workspace.snapshot());

    var result = workspace.freezeForPlatform(ACTOR, command("key", "fresh-digest"),
        prerequisites("fresh-digest", 2));
    assertFalse(result.replayed());
    assertEquals(result.result().pRev(), result.version().pRev());
    assertEquals("PENDING_RELATION_ANNOTATION", result.result().state());
    assertEquals("fresh-digest", workspace.snapshot().prerequisites().submissionDigest());
    assertEquals(List.of("s1", "s2"), result.version().sourceSubmissionIds());
    assertEquals("2026-12-19T00:00:00Z", result.version().frozenAt());
    assertEquals(1, workspace.snapshot().versions().size());
    assertEquals(1, workspace.snapshot().receipts().size());
    assertEquals(1, workspace.snapshot().transitions().size());
    assertEquals(1, workspace.snapshot().audits().size());
  }

  @Test
  void replayReturnsOriginalVersionAndDoesNotPublishAgain() {
    var workspace = workspace();
    var command = command("key", "old-digest");
    var outcome = workspace.freezeForPlatform(ACTOR, command, prerequisites("old-digest", 2));
    var frozen = workspace.snapshot();
    var replay = workspace.freezeForPlatform(ACTOR, command, prerequisites("changed", 1));
    assertTrue(replay.replayed());
    assertEquals(outcome.result(), replay.result());
    assertEquals(outcome.version(), replay.version());
    assertEquals(frozen, workspace.snapshot());

    var conflict = assertThrows(PropositionViolation.class, () ->
        workspace.freezeForPlatform(ACTOR, command("key", "changed"), prerequisites("changed", 2)));
    assertEquals("KEY_REUSED", conflict.code());
    assertEquals(frozen, workspace.snapshot());
  }

  private static PropositionWorkspace workspace() {
    String text = "甲事实。";
    var document = new PropositionWorkspace.Document("w", "t", "d1", "g1", "c1", text,
        List.of(new TextInterval(0, 4)), Set.of("SF"));
    var element = new PropositionElement("p1", 1, 0, 4, "SF",
        PropositionWorkspace.hash(text), Set.of(), List.of());
    var decision = new PropositionWorkspace.DecisionDraft("dec", "统一裁定", List.of("指南 §4.2"));
    return new PropositionWorkspace(document, "PENDING_PROPOSITION_ADJUDICATION", null, 1,
        List.of(element), prerequisites("old-digest", 2), decision, List.of(), List.of(), CLOCK);
  }

  private static PropositionWorkspace.Prerequisites prerequisites(String digest, int submitted) {
    return new PropositionWorkspace.Prerequisites(submitted, 2, 2, "rel-adj", digest,
        List.of("a", "b"), List.of("s1", "s2"), Set.of(), false, true, 0, Set.of(), true);
  }

  private static PropositionWorkspace.FreezeCommand command(String key, String digest) {
    return new PropositionWorkspace.FreezeCommand(key, 1,
        new PropositionWorkspace.FreezePayload(true, digest, "统一裁定", List.of("指南 §4.2")));
  }
}
