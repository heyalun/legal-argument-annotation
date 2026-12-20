package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.Context;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Operand;
import cn.edu.nju.legalargument.relationrender.RelationValidator.OperandKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Proposition;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Relation;
import cn.edu.nju.legalargument.relationrender.RelationValidator.RelationKind;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Role;
import cn.edu.nju.legalargument.relationrender.RelationValidator.Scope;
import java.util.List;

/** 同文同版上下文与操作数夹具；只构造数据，不复制被测校验逻辑。 */
final class RelationFixtures {

  static final String DOC_ID = "d_2026_001";
  static final String P_REV = "P-03";
  static final Scope SCOPE = new Scope(DOC_ID, P_REV);
  static final Scope OTHER_DOC_SCOPE = new Scope("d_2026_002", P_REV);
  static final Scope OTHER_REV_SCOPE = new Scope(DOC_ID, "P-04");

  static final Proposition P01 = new Proposition("P-01", SCOPE, "SF", 1);
  static final Proposition P02 = new Proposition("P-02", SCOPE, "GM-L", 2);
  static final Proposition P03 = new Proposition("P-03", SCOPE, "SF", 3);
  static final Proposition P04 = new Proposition("P-04", SCOPE, "SM", 4);
  static final Proposition P05 = new Proposition("P-05", SCOPE, "SM", 5);
  static final Proposition P06 = new Proposition("P-06", SCOPE, "GM-I", 6);
  static final Proposition P21_CROSS_DOC = new Proposition("P-21", OTHER_DOC_SCOPE, "SF", 1);
  static final Proposition P31_CROSS_REV = new Proposition("P-31", OTHER_REV_SCOPE, "SF", 1);
  static final Proposition N01_NON_PROPOSITION = new Proposition("N-01", SCOPE, "JG", 7);

  static final List<Proposition> PROPOSITIONS = List.of(
      P01, P02, P03, P04, P05, P06, P21_CROSS_DOC, P31_CROSS_REV, N01_NON_PROPOSITION);

  private RelationFixtures() {}

  static Context context(Relation... existing) {
    return new Context(SCOPE, PROPOSITIONS, List.of(existing));
  }

  static Context copy(Context context) {
    return new Context(
        context.scope(), List.copyOf(context.propositions()), List.copyOf(context.existing()));
  }

  static Relation copy(Relation relation) {
    return new Relation(
        relation.id(),
        relation.scope(),
        relation.kind(),
        List.copyOf(relation.operands()),
        relation.exceptionReason());
  }

  static Operand sourceProp(String id) {
    return new Operand(Role.SOURCE, OperandKind.PROPOSITION, id, 1);
  }

  static Operand targetProp(String id) {
    return new Operand(Role.TARGET, OperandKind.PROPOSITION, id, 2);
  }

  static Operand sourceRel(String id) {
    return new Operand(Role.SOURCE, OperandKind.RELATION, id, 1);
  }

  static Operand targetRel(String id) {
    return new Operand(Role.TARGET, OperandKind.RELATION, id, 2);
  }

  static Operand memberProp(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.PROPOSITION, id, ordinal);
  }

  static Operand memberRel(String id, int ordinal) {
    return new Operand(Role.MEMBER, OperandKind.RELATION, id, ordinal);
  }

  static Relation relation(String id, RelationKind kind, Operand... operands) {
    return new Relation(id, SCOPE, kind, List.of(operands), null);
  }

  static Relation relation(String id, RelationKind kind, String exceptionReason, Operand... operands) {
    return new Relation(id, SCOPE, kind, List.of(operands), exceptionReason);
  }
}
