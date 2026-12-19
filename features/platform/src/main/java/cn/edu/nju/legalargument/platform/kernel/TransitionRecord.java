package cn.edu.nju.legalargument.platform.kernel;

/** 状态变更版本记录（FR-F15-11、state-transition.schema.json；只追加）。 */
public record TransitionRecord(
    String transitionId, String action, String fromState, String toState, String actor, String reason) {}
