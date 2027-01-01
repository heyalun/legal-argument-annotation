package cn.edu.nju.legalargument.platform.kernel;

import static cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Kind.*;

import cn.edu.nju.legalargument.platform.kernel.TaskDiscussion.Kind;
import java.util.Objects;

/** One projection for menu actions, counters, reads and writes. No access via the publication roster. */
final class DiscussionPolicy {
  private final PlatformKernel kernel;
  private final Actor actor;
  private final WorkItem work;
  private final boolean owner;
  private final boolean proposition;
  private final boolean relation;
  private final boolean propositionJudge;
  private final boolean relationJudge;
  private final Kind phase;
  private final boolean ready;

  DiscussionPolicy(PlatformKernel kernel, Actor actor, WorkItem work, boolean owner) {
    this.kernel = kernel;
    this.actor = actor;
    this.work = work;
    this.owner = owner;
    propositionJudge = kernel.hasEffectiveOperation(actor, work, "ADJUDICATE_PROPOSITION");
    relationJudge = kernel.hasEffectiveOperation(actor, work, "ADJUDICATE_RELATION");
    proposition = propositionJudge || kernel.hasEffectiveOperation(actor, work, "ANNOTATE_PROPOSITION");
    relation = relationJudge || kernel.hasEffectiveOperation(actor, work, "ANNOTATE_RELATION");
    phase = switch (work.state) {
      case "CUT_ALIGNING" -> CUT;
      case "PENDING_PROPOSITION_ADJUDICATION" -> PROPOSITION;
      case "PENDING_RELATION_ADJUDICATION" -> RELATION;
      case "FINALIZED" -> REVIEW;
      default -> null;
    };
    ready = phase == CUT || phase == REVIEW || (phase == PROPOSITION && collected(true))
        || (phase == RELATION && work.activePRev != null && collected(false));
  }

  private boolean collected(boolean prop) {
    int required = kernel.effectiveRequired(work, prop);
    return required > 0 && kernel.effectiveSubmitted(work, prop) == required;
  }

  boolean participant() {
    return owner || proposition || relation;
  }

  boolean independentAuthor() {
    // A creator who is also marking cannot use task-wide announcements to share answers.
    return (kernel.hasEffectiveOperation(actor, work, "ANNOTATE_PROPOSITION")
            && (kernel.isEarlyState(work.state) || work.state.equals("PENDING_ELEMENT_ANNOTATION")
                || phase == PROPOSITION && !ready))
        || (kernel.hasEffectiveOperation(actor, work, "ANNOTATE_RELATION")
            && (work.state.equals("PENDING_RELATION_ANNOTATION") || phase == RELATION && !ready));
  }

  Kind canStart() {
    if (!ready) return null;
    return switch (phase) {
      case CUT -> proposition ? CUT : null;
      case PROPOSITION -> propositionJudge ? PROPOSITION : null;
      case RELATION -> relationJudge ? RELATION : null;
      case REVIEW -> participant() ? REVIEW : null;
      default -> null;
    };
  }

  String role(Kind kind) {
    if (kind == NOTICE || kind == FEEDBACK && owner) return "任务创建者";
    if (kind == RELATION || kind != CUT && kind != PROPOSITION && !proposition && relation)
      return relationJudge ? "关系裁定者" : "关系标注员";
    if (proposition) return propositionJudge ? "命题裁定者" : "命题标注员";
    return "任务创建者";
  }

  String roundRef(Kind kind) {
    return switch (kind) {
      case CUT -> work.dRev + "/" + work.cut.verifyRounds;
      case PROPOSITION -> work.unifiedCutVersion + "/" + work.pRevSequence;
      case RELATION -> work.activePRev;
      case REVIEW -> work.finalId;
      default -> null;
    };
  }

  boolean visible(TaskDiscussion topic) {
    // Reopening a round or adding a marker must never reveal the previous discussion early.
    boolean finalized = phase == REVIEW;
    return switch (topic.kind()) {
      case NOTICE -> false;
      case FEEDBACK -> owner || actor.id().equals(topic.first().author());
      case CUT -> (proposition || owner) && (phase == CUT || !kernel.isEarlyState(work.state));
      case PROPOSITION -> (proposition || owner)
          && (phase == PROPOSITION && ready || finalized || phase == RELATION
              || work.state.equals("PENDING_RELATION_ANNOTATION"));
      case RELATION -> (relation || owner) && (finalized || phase == RELATION && ready
          && Objects.equals(topic.roundRef(), work.activePRev));
      case REVIEW -> finalized && Objects.equals(topic.roundRef(), work.finalId);
    };
  }

  boolean current(TaskDiscussion topic) {
    return topic.kind() == FEEDBACK || ready && topic.kind() == phase
        && Objects.equals(topic.roundRef(), roundRef(phase));
  }

  boolean canReply(TaskDiscussion topic) {
    if (!current(topic)) return false;
    return switch (topic.kind()) {
      case CUT, PROPOSITION -> proposition;
      case RELATION -> relation;
      case REVIEW -> participant();
      default -> false;
    };
  }

  boolean canResolve(TaskDiscussion topic) {
    if (!current(topic)) return false;
    return switch (topic.kind()) {
      case FEEDBACK -> owner;
      case CUT, PROPOSITION -> propositionJudge;
      case RELATION -> relationJudge;
      case REVIEW -> owner || propositionJudge || relationJudge || actor.id().equals(topic.first().author());
      default -> false;
    };
  }
}
