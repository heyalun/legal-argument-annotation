package cn.edu.nju.legalargument.relationrender;

import cn.edu.nju.legalargument.relationrender.RelationValidator.*;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** 新增关系的纯值投影。表达式仅供内部展示，稳定引用仍由操作数保存。 */
public final class RelationNormalizer {
  private RelationNormalizer() {}

  public sealed interface Result permits Normalized, Rejected {}

  /** 校验通过不代表警告已经人工确认，也不代表已经保存。 */
  public record Normalized(Relation relation, String expression, List<Warning> warnings,
                           int depth) implements Result {
    public Normalized {
      warnings = List.copyOf(warnings);
    }
  }

  public record Rejected(RelationValidator.Rejected rejection) implements Result {}

  public static Result normalize(Context context, Relation candidate) {
    return switch (RelationValidator.validateCreate(context, candidate)) {
      case RelationValidator.Rejected failure -> new Rejected(failure);
      case Accepted accepted -> {
        Projection projection = new Projection(context);
        Relation ordered = projection.order(candidate);
        yield new Normalized(ordered, projection.expression(ordered),
            accepted.warnings(), accepted.depth());
      }
      case Pending pending -> throw new IllegalStateException("新增关系校验尚未完成");
    };
  }

  /** 平台持久化的 J/I 顺序。与下方仅用于展示的混排保序策略分开。 */
  static Comparator<Operand> storedOrder(Map<String, Integer> numbers) {
    return Comparator.comparing(Operand::kind)
        .thenComparingInt(op -> op.kind() == OperandKind.PROPOSITION ? numbers.get(op.id()) : 0)
        .thenComparing(op -> op.kind() == OperandKind.RELATION ? op.id() : "");
  }

  /** 只在本次调用的文书和冻结版本内解析引用。 */
  private static final class Projection {
    private final Map<String, Integer> numbers = new HashMap<>();
    private final Map<String, Relation> history = new HashMap<>();

    Projection(Context context) {
      for (Proposition p : context.propositions()) {
        if (context.scope().equals(p.scope())) numbers.put(p.id(), p.displayNo());
      }
      for (Relation r : context.existing()) {
        if (context.scope().equals(r.scope())) history.put(r.id(), r);
      }
    }

    Relation order(Relation relation) {
      var operands = new ArrayList<>(relation.operands());
      operands.sort(Comparator.comparingInt(Operand::ordinal));
      // 暂定展示顺序：混排和纯关系组沿用位次，命题显示号并列时稳定保序。
      if ((relation.kind() == RelationKind.J || relation.kind() == RelationKind.I)
          && operands.stream().allMatch(op -> op.kind() == OperandKind.PROPOSITION)) {
        operands.sort(storedOrder(numbers));
        for (int i = 0; i < operands.size(); i++) {
          Operand op = operands.get(i);
          operands.set(i, new Operand(op.role(), op.kind(), op.id(), i + 1));
        }
      }
      return new Relation(relation.id(), relation.scope(), relation.kind(), operands,
          relation.exceptionReason());
    }

    // validateCreate 已检查引用与环。历史关系只做展示排序，不重新按新增规则校验。
    String expression(Relation ordered) {
      var text = new StringJoiner(", ", ordered.kind().name() + "(", ")");
      for (Operand op : ordered.operands()) {
        text.add(switch (op.kind()) {
          case PROPOSITION -> "p" + numbers.get(op.id());
          case RELATION -> expression(order(history.get(op.id())));
        });
      }
      return text.toString();
    }
  }
}
