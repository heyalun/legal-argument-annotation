package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RelationSignaturesTest {
  private final Scope first = new Scope("doc", "v1");
  private final Scope second = new Scope("doc", "v2");

  private Relation row(Scope scope, String id, RelationKind kind, String a, String b) {
    var members = kind == J || kind == I;
    return new Relation(id, scope, kind, List.of(
        operand(a, members ? Role.MEMBER : Role.SOURCE, 1),
        operand(b, members ? Role.MEMBER : Role.TARGET, 2)), null);
  }

  private Operand operand(String id, Role role, int ordinal) {
    return new Operand(role, id.startsWith("@") ? OperandKind.RELATION : OperandKind.PROPOSITION,
        id, ordinal);
  }

  private Context draft(Relation... rows) {
    var scope = rows[0].scope();
    var props = new ArrayList<Proposition>();
    for (String id : List.of("a", "b", "c", "d", "x", "a,b", "b,c", "M(a,b)")) {
      props.add(new Proposition(id, scope, "SF", props.size() + 1));
    }
    return new Context(scope, props, List.of(rows));
  }

  private RelationSignatures.Signature sign(Relation... rows) {
    return RelationSignatures.sameVersion(List.of(draft(rows))).getFirst().getFirst().signature();
  }

  @ParameterizedTest
  @EnumSource(RelationKind.class)
  void onlyGroupsIgnoreOrder(RelationKind kind) {
    var ab = sign(row(first, "r", kind, "a", "b"));
    var ba = sign(row(first, "r", kind, "b", "a"));
    assertEquals(kind == J || kind == I, ab.equals(ba));
  }

  @Test void nestedGroupsUseStructure() {
    var m = row(first, "@1", M, "a", "b");
    var n = row(first, "@2", M, "c", "d");
    var renamed = row(first, "@3", M, "a", "b");
    assertEquals(sign(row(first, "r", J, "@1", "c"), m),
        sign(row(first, "s", J, "c", "@3"), renamed));
    assertEquals(sign(row(first, "r", J, "@1", "@2"), m, n),
        sign(row(first, "s", J, "@2", "@3"), n, renamed));
    assertNotEquals(sign(row(first, "r", J, "@1", "c"), m),
        sign(row(first, "r", J, "a", "@1"), row(first, "@1", M, "b", "c")));
    assertNotEquals(sign(row(first, "r", J, "@1", "c"), m),
        sign(row(first, "r", J, "M(a,b)", "c")));
  }

  @Test void boundariesAndTypesSurvive() {
    var parent = row(first, "r", S, "@j", "d");
    assertNotEquals(sign(parent, row(first, "@j", J, "a,b", "c")),
        sign(parent, row(first, "@j", J, "a", "b,c")));
    assertNotEquals(sign(row(first, "r", S, "a", "b")), sign(row(first, "r", A, "a", "b")));
  }

  @Test void alignedKeysRetainOriginalReferences() {
    var other = row(second, "s", S, "x", "b");
    var pair = List.of(draft(row(first, "r", S, "a", "b")), draft(other));
    var result = RelationSignatures.aligned(pair, Map.of(first, Map.of("a", "1", "b", "2"),
        second, Map.of("x", "1", "b", "2")));
    assertEquals(result.getFirst().getFirst().signature(), result.getLast().getFirst().signature());
    assertEquals(other, result.getLast().getFirst().original());
  }

  @Test void identicalIdsNeverBridgeVersionsImplicitly() {
    var other = row(second, "r", S, "a", "b");
    var pair = List.of(draft(row(first, "r", S, "a", "b")), draft(other));
    var mismatch = assertThrows(RelationSignatures.Incomparable.class,
        () -> RelationSignatures.sameVersion(pair));
    assertEquals(other, mismatch.original());
    var missing = assertThrows(RelationSignatures.Incomparable.class,
        () -> RelationSignatures.aligned(pair, Map.of(first, Map.of("a", "1", "b", "2"),
            second, Map.of("a", "1"))));
    assertEquals(other, missing.original());
    assertEquals(other.operands().getLast(), missing.operand());
    assertEquals(1, missing.index());
  }

  @Test void absentEvidenceAndBlankKeysStopAtSource() {
    var original = row(first, "r", S, "a", "b");
    var drafts = List.of(draft(original));
    var absent = assertThrows(RelationSignatures.Incomparable.class,
        () -> RelationSignatures.aligned(drafts, Map.of()));
    assertEquals(first, absent.scope());
    assertEquals(original, absent.original());
    var blank = assertThrows(RelationSignatures.Incomparable.class,
        () -> RelationSignatures.aligned(drafts, Map.of(first, Map.of("a", " ", "b", "2"))));
    assertEquals(original.operands().getFirst(), blank.operand());
  }

  @Test void differentDocumentsCannotShareKeys() {
    var foreign = new Scope("other", "v1");
    var drafts = List.of(draft(row(first, "r", S, "a", "b")),
        draft(row(foreign, "r", S, "a", "b")));
    var keys = Map.of("a", "1", "b", "2");
    assertThrows(RelationSignatures.Incomparable.class,
        () -> RelationSignatures.aligned(drafts, Map.of(first, keys, foreign, keys)));
  }

  @Test void storageOrderDoesNotReverseRoles() {
    var original = row(first, "r", S, "a", "b");
    assertEquals(sign(original), sign(new Relation("s", first, S, original.operands().reversed(), null)));
  }

  @Test void brokenGraphsStop() {
    var root = row(first, "@r", S, "@j", "b");
    assertThrows(RelationSignatures.Incomparable.class, () -> sign(root));
    assertThrows(RelationSignatures.Incomparable.class,
        () -> sign(root, row(first, "@j", J, "@r", "c")));
  }
}