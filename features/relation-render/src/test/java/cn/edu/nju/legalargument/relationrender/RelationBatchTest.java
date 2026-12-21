package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationBatch.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class RelationBatchTest {
  private final Scope scope = new Scope("doc", "p1");

  private Version version(String id, Source... rows) {
    return new Version(id, scope, List.of(new Proposition("a", scope, "SF", 1),
        new Proposition("b", scope, "SF", 2)), List.of(rows));
  }

  private Source row(String id, String target) {
    var relation = new Relation(id, scope, RelationKind.S, List.of(
        new Operand(Role.SOURCE, OperandKind.PROPOSITION, "a", 1),
        new Operand(Role.TARGET, OperandKind.PROPOSITION, target, 2)), null);
    return new Source(id, "原文 " + id, relation, null);
  }

  private Source bad(String id) {
    return new Source(id, " 旧式(？)  ", null, "无法解析 " + id);
  }

  @Test void collectsEveryParserFailureAcrossVersions() {
    var result = prepare(List.of(version("L", bad("1"), bad("2")), version("R", bad("1")),
        version("T", row("3", "b"), bad("4"))));
    assertEquals(List.of("L","L","R","T"), result.failures().stream().map(Failure::versionId).toList());
    var last = result.failures().getLast();
    assertEquals(scope, last.scope());
    assertEquals("4", last.source().relationId());
    assertEquals(" 旧式(？)  ", last.source().expression());
    assertEquals("无法解析 4", last.reason());
    assertThrows(IllegalStateException.class, result::ready);
  }

  @Test void thirdVersionAloneBlocksAndCorrectedRetryRetainsMembers() {
    var left = version("L", row("1","b"));
    var right = version("R");
    var blocked = prepare(List.of(left, right, version("T", bad("1"))));
    assertThrows(IllegalStateException.class, blocked::ready);
    var ready = prepare(List.of(left, right, version("T", row("1","b")))).ready();
    assertTrue(ready.get("R").isEmpty());
    var third = ready.get("T").getFirst();
    assertEquals("T", third.versionId());
    assertEquals("原文 1", third.source().expression());
    assertEquals("b", third.source().relation().operands().getLast().id());
    assertEquals(List.of("Pa","Pb"), third.signature().operands());
  }

  @Test void separatesAlignmentFromParsingEvenWithSameIds() {
    var result = aligned(List.of(version("L", bad("0"), row("1","b")), version("R", row("1","b"))),
        Map.of(scope, Map.of("a","A")));
    assertEquals(1, result.failures().size());
    assertEquals(2, result.unaligned().size());
    assertEquals("b", result.unaligned().getFirst().operand().id());
    assertThrows(IllegalStateException.class, result::ready);
  }

  @Test void collectsIndependentDanglingEndpoints() {
    var result = prepare(List.of(version("L", row("1","x"), row("2","y")), version("R", row("3","z"))));
    assertEquals(3, result.failures().size());
    assertThrows(IllegalStateException.class, result::ready);
  }

  @Test void differentFrozenVersionsNeverMatchByBareId() {
    var other = new Version("R", new Scope("doc","p2"), List.of(), List.of());
    var result = prepare(List.of(version("L"), other));
    assertFalse(result.unaligned().isEmpty());
    assertThrows(IllegalStateException.class, result::ready);
  }

  @Test void duplicateVersionsCannotOverwriteEachOther() {
    assertThrows(IllegalArgumentException.class, () -> prepare(List.of(version("V"), version("V"))));
  }

  @Test void locatesAllOriginalsWithoutResolvingTie() {
    var batch = prepare(List.of(version("A", row("1","b")), version("B"),
        version("C", row("2","b")), version("D")));
    var key = batch.ready().get("A").getFirst().signature();
    var presence = batch.locate(key, List.of("C","A"), List.of("B","D"), null);
    assertNull(presence.majorityPresent());
    assertEquals(List.of("B","D"), presence.absentVersionIds());
    assertEquals(List.of("C","A"), presence.presentVersionIds());
    assertEquals(List.of("2","1"), presence.matches().stream().map(r -> r.source().relationId()).toList());
    assertThrows(IllegalArgumentException.class,
        () -> batch.locate(key, List.of("A"), List.of("B","C","D"), false));
  }

  private List<Difference> differences(int count) {
    var item = prepare(List.of(version("L", row("1","b")))).ready().get("L").getFirst();
    return IntStream.range(0,count).mapToObj(i -> new Difference(
        i % 2 == 0 ? "RELATION_MISSING_OR_EXTRA" : "RELATION_TYPE_MISMATCH",
        item, i % 2 == 0 ? null : item, count-i)).toList();
  }

  @Test void fiftyStayFlat() {
    var rows = differences(50);
    var view = display(rows);
    assertTrue(view.groups().isEmpty());
    assertEquals(rows, view.expanded());
  }

  @Test void fiftyOneExpandTwentyGloballyByExplicitRank() {
    var view = display(differences(51));
    assertEquals(2, view.groups().size());
    assertEquals(51, view.groups().values().stream().mapToInt(List::size).sum());
    assertEquals(IntStream.rangeClosed(1,20).boxed().toList(),
        view.expanded().stream().map(Difference::rank).toList());
  }
}
