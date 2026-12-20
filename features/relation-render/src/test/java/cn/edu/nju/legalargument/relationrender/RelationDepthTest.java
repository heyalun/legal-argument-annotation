package cn.edu.nju.legalargument.relationrender;

import static cn.edu.nju.legalargument.relationrender.RelationFixtures.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import static cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;

class RelationDepthTest {
  private final Relation j = relation("j", J, memberProp("P-01", 1), memberProp("P-03", 2));
  private final Relation m = relation("m", M, sourceRel("j"), targetProp("P-02"));
  private final Relation outer = relation("outer", J, memberRel("m", 1), memberProp("P-04", 2));
  private final Relation s = relation("s", S, sourceRel("outer"), targetProp("P-05"));
  private final Relation a = relation("a", A, sourceProp("P-06"), targetRel("s"));

  @Test
  void legalFiveLevelsCountRelationsOnly() {
    var result = assertInstanceOf(Accepted.class, validateCreate(context(s, outer, m, j), a));
    assertEquals(5, result.depth());
    assertEquals(List.of(), result.warnings());
    var leaf = relation("leaf", S, sourceProp("P-01"), targetProp("P-03"));
    assertEquals(1, assertInstanceOf(Accepted.class,
        validateCreate(context(a, s, outer, m, j,
            relation("unrelated", S, sourceRel("missing"), targetProp("P-03"))), leaf)).depth());
  }

  @Test
  void syntheticSixthLevelExercisesAlgorithmOnly() {
    // 人工 DAG 有两条共享内层的路径，A 不能合法充当 J 成员。
    var root = relation("root", J, memberRel("a", 1), memberRel("m", 2));
    var result = assessDepth(List.of(j, m, outer, s, a, root), root, List.of());
    assertEquals(6, result.depth());
    assertEquals(List.of(Warning.NESTING_TOO_DEEP), result.warnings());
    assertEquals("层级过深，建议拆分", result.warnings().getFirst().message());
    assertThrows(UnsupportedOperationException.class, () -> result.warnings().clear());
    assertEquals(ErrorCode.INVALID_OPERAND, assertInstanceOf(Rejected.class,
        validateCreate(context(a, s, outer, m, j), root)).errorCode());
  }
}
