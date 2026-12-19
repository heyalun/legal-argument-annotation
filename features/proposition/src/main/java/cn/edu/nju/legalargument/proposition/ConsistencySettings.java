package cn.edu.nju.legalargument.proposition;

import java.math.BigDecimal;
import java.util.Objects;

/** Teaching-side weight configuration, separate from formal annotation workspaces. */
public final class ConsistencySettings {
  private ConsistencyCalculator.Weights weights;

  public ConsistencySettings(ConsistencyCalculator.Weights initial) {
    this.weights = Objects.requireNonNull(initial);
  }

  public synchronized ConsistencyCalculator.Weights weights() {
    return weights;
  }

  public synchronized ConsistencyCalculator.Weights configure(
      PropositionWorkspace.Actor actor, BigDecimal element, BigDecimal relation) {
    actor.require("TEACHER");
    ConsistencyCalculator.Weights validated = new ConsistencyCalculator.Weights(element, relation);
    weights = validated;
    return weights;
  }
}
