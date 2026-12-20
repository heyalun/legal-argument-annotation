package cn.edu.nju.legalargument.proposition;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class RelationPresenceTest {
  private final RelationComparison comparison = new RelationComparison();

  @Test
  void twoVersionsTieAndDuplicateSignatureDoesNotCountTwice() {
    var versions = List.of(version("B"), version("A", "x", "duplicate"));
    var result = comparison.summarizePresence(versions);
    assertEquals(1, result.size());
    var presence = result.get(0);
    assertEquals(List.of("A"), presence.presentVersionIds());
    assertEquals(List.of("B"), presence.absentVersionIds());
    assertNull(presence.majorityPresent());
    assertEquals(result, comparison.summarizePresence(versions.reversed()));
  }

  @Test
  void strictMajorityAndFourWayTie() {
    var majority = comparison.summarizePresence(List.of(version("C"), version("B", "x"),
        version("A", "y"))).get(0);
    assertEquals(Boolean.TRUE, majority.majorityPresent());
    assertEquals(List.of("A", "B"), majority.presentVersionIds());

    var minority = comparison.summarizePresence(List.of(version("C"), version("B"),
        version("A", "x"))).get(0);
    assertEquals(Boolean.FALSE, minority.majorityPresent());
    var tie = comparison.summarizePresence(List.of(version("D"), version("C"),
        version("B", "x"), version("A", "y"))).get(0);
    assertNull(tie.majorityPresent());
    assertEquals(List.of("C", "D"), tie.absentVersionIds());

    assertEquals(List.of(), comparison.summarizePresence(List.of(version("B", "x"),
        version("A", "y"))));
  }

  private static RelationComparison.VersionRelations version(String id, String... relations) {
    var signature = new RelationComparison.Signature("S", List.of("1", "2"));
    return new RelationComparison.VersionRelations(id, java.util.Arrays.stream(relations)
        .map(r -> new RelationComparison.ParsedRelation(r, "S(1,2)", signature, null)).toList());
  }
}
