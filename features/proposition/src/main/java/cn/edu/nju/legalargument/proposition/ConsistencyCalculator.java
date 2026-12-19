package cn.edu.nju.legalargument.proposition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/** Q-05 and FR-F12-04: pure calculation shared by formal and teaching comparisons. */
public final class ConsistencyCalculator {
  public static final String ALGORITHM_VERSION = "consistency-v1.1";
  private static final int SCALE = 4;

  public record Weights(BigDecimal element, BigDecimal relation) {
    public Weights {
      if (element == null || relation == null || !inRange(element) || !inRange(relation)
          || element.add(relation).compareTo(BigDecimal.ONE) != 0) {
        throw PropositionViolation.invalidOperand("weights", "两项权重均须在 [0,1] 内且和为 1");
      }
    }

    private static boolean inRange(BigDecimal value) {
      return value.signum() >= 0 && value.compareTo(BigDecimal.ONE) <= 0;
    }

    public static Weights defaults() {
      return new Weights(new BigDecimal("0.60"), new BigDecimal("0.40"));
    }
  }

  public record Counts(int comparable, int consistent) {
    public Counts {
      if (comparable < 0 || consistent < 0 || consistent > comparable) {
        throw PropositionViolation.invalidOperand("dimensions",
            "一致单位数须介于 0 与可比较单位数之间");
      }
    }

    BigDecimal score() {
      return comparable == 0 ? null : BigDecimal.valueOf(consistent)
          .divide(BigDecimal.valueOf(comparable), SCALE, RoundingMode.HALF_UP);
    }
  }

  public record Dimension(String dimension, int comparable, int consistent, BigDecimal score) {}

  public record Calculation(String algorithmVersion, Weights weights,
      List<Dimension> dimensions, BigDecimal overallRate) {
    public Calculation {
      dimensions = List.copyOf(dimensions);
    }
  }

  public Calculation calculate(Counts element, Counts relation, Weights weights) {
    Objects.requireNonNull(element, "element");
    Objects.requireNonNull(relation, "relation");
    Objects.requireNonNull(weights, "weights");
    BigDecimal elementScore = element.score();
    BigDecimal relationScore = relation.score();
    BigDecimal overall;
    if (element.comparable() == 0) {
      overall = relationScore;
    } else if (relation.comparable() == 0) {
      overall = elementScore;
    } else {
      // Use the original numerators and denominators; never weight rounded dimension scores.
      BigDecimal eDen = BigDecimal.valueOf(element.comparable());
      BigDecimal rDen = BigDecimal.valueOf(relation.comparable());
      BigDecimal numerator = weights.element().multiply(BigDecimal.valueOf(element.consistent()))
          .multiply(rDen)
          .add(weights.relation().multiply(BigDecimal.valueOf(relation.consistent())).multiply(eDen));
      overall = numerator.divide(eDen.multiply(rDen), SCALE, RoundingMode.HALF_UP);
    }

    return new Calculation(ALGORITHM_VERSION, weights,
        List.of(new Dimension("element", element.comparable(), element.consistent(), elementScore),
            new Dimension("relation", relation.comparable(), relation.consistent(), relationScore)),
        overall);
  }
}
