package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationBatch.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CrossVersionRelationsTest {
  private final Scope a = new Scope("doc", "pa"), b = new Scope("doc", "pb");
  private final Map<String, String> left = Map.of("a1", "k2", "a2", "k10");
  private final Map<String, String> right = Map.of("b1", "k2", "b2", "k10");
  private final Map<String, Integer> nos = Map.of("k2", 2, "k10", 10);

  private Version version(Scope s, Source... rows) {
    String prefix = s == a ? "a" : "b";
    return new Version(prefix, s, IntStream.rangeClosed(1, 6).mapToObj(i ->
        new Proposition(prefix + i, s, i >= 5 ? "GF" : "SF", s == a ? i : 7 - i)).toList(), List.of(rows));
  }

  private Source row(Scope s, String id, RelationKind kind, String... ids) {
    var ops = IntStream.range(0, ids.length).mapToObj(i -> new Operand(
        group(kind) ? Role.MEMBER : i == 0 ? Role.SOURCE : Role.TARGET,
        ids[i].startsWith("R") ? OperandKind.RELATION : OperandKind.PROPOSITION, ids[i], i + 1)).toList();
    return new Source(id, kind + "(" + String.join(",", ids) + ")", new Relation(id, s, kind, ops, null), null);
  }

  private final Version l = version(a, row(a, "RA", S, "a1", "a2"), row(a, "RX", S, "a1", "a3"));
  private final Version r = version(b, row(b, "RB", S, "b1", "b2"));

  @Test void comparableSubset() {
    var strict = aligned(List.of(l, r), Map.of(a, left, b, right));
    assertThrows(IllegalStateException.class, strict::ready);
    assertThrows(IllegalStateException.class, prepare(List.of(l, r))::ready);
    var ready = CrossVersionRelations.inspect(l, r, left, right, nos).ready();
    assertEquals(List.of("RA"), ready.left().stream().map(x -> x.source().relationId()).toList());
    assertEquals("RB", ready.right().getFirst().source().relationId());
    assertEquals(ready.left().getFirst().signature(), ready.right().getFirst().signature());
    assertEquals(1, ready.excluded().size());
    var x = ready.excluded().getFirst();
    assertEquals("RX", x.source().relationId());
    assertEquals("S(a1,a3)", x.source().expression());
    assertEquals(a, x.scope());
    assertEquals(List.of("a3"), x.unmatchedIds());
    assertEquals("上游未对齐", x.reason());
  }

  @Test void missingEvidenceIsDifferentFromZeroMatches() {
    assertThrows(IllegalArgumentException.class, () -> CrossVersionRelations.inspect(l,r,null,right,nos));
    assertThrows(IllegalArgumentException.class, () -> CrossVersionRelations.inspect(l,r,left,Map.of(),nos));
    assertThrows(IllegalArgumentException.class, () -> CrossVersionRelations.inspect(l,r,left,right,Map.of()));
    var empty = CrossVersionRelations.inspect(l,r,Map.of(),Map.of(),Map.of()).ready();
    assertTrue(empty.left().isEmpty() && empty.right().isEmpty());
    assertEquals(3, empty.excluded().size());
    var missing = new Version("b", null, r.propositions(), r.rows());
    assertThrows(IllegalStateException.class,
        () -> CrossVersionRelations.inspect(l,missing,left,right,nos).ready());
  }

  @Test void sharedDiamondAndSameIdAcrossVersions() {
    var v = version(a, row(a,"RO",J,"RM","RN"), row(a,"RM",M,"RJ","a5"),
        row(a,"RN",M,"RJ","a6"), row(a,"RJ",J,"a3","a4"), l.rows().getFirst());
    var other = version(b, row(b,"RJ",J,"b3","b4"));
    var data = CrossVersionRelations.inspect(v,other,left,right,nos).ready();
    assertEquals(1, data.left().size());
    assertEquals(5, data.excluded().size());
    var outer = data.excluded().stream().filter(x -> x.source().relationId().equals("RO")).findFirst().orElseThrow();
    assertEquals(List.of("RM","RN"), outer.childIds());
    assertEquals(List.of("a3","a4","a5","a6"), outer.unmatchedIds());
    var reverse = new Version(v.id(),a,v.propositions(),v.rows().reversed());
    assertEquals(data.excluded(), CrossVersionRelations.inspect(reverse,other,left,right,nos).ready().excluded());
  }

  @Test void invalidUnmatchedRowsBlockBothSidesUntilRetry() {
    var bad = version(a, new Source("R","?",null,"解析失败"),row(a,"RX",S,"a1","absent"));
    var invalid = version(b,row(b,"R",M,"b5","b3"));
    var result = CrossVersionRelations.inspect(bad,invalid,left,right,nos);
    assertEquals(List.of("a","a","b"), result.failures().stream().map(Failure::versionId).toList());
    assertThrows(IllegalStateException.class, result::ready);
    assertEquals(1, CrossVersionRelations.inspect(l,r,left,right,nos).ready().excluded().size());
  }

  @Test void commonNumericOrderAndDirectedRoles() {
    for (var kind : List.of(J,I,S,A)) {
      var data = CrossVersionRelations.inspect(version(a,row(a,"R",kind,"a1","a2")),
          version(b,row(b,"R",kind,"b2","b1")),left,right,nos).ready();
      var sig = data.left().getFirst().signature();
      assertEquals(List.of("Pk2","Pk10"), sig.operands());
      assertEquals(group(kind), sig.equals(data.right().getFirst().signature()));
    }
  }

  @Test void nestedMembersUseStructureInsteadOfLocalIds() {
    var data = CrossVersionRelations.inspect(
        version(a,row(a,"RJ",J,"RX","RY"),row(a,"RX",M,"a1","a5"),row(a,"RY",M,"a2","a5")),
        version(b,row(b,"RJ",J,"RX","RY"),row(b,"RY",M,"b1","b5"),row(b,"RX",M,"b2","b5")),
        Map.of("a1","k2","a2","k10","a5","g"),Map.of("b1","k2","b2","k10","b5","g"),
        Map.of("k2",2,"k10",10,"g",12)).ready();
    assertEquals(data.left().getFirst().signature(), data.right().getFirst().signature());
    assertEquals(List.of("Pk2","Pg"), data.left().get(1).signature().operands());
  }
}
