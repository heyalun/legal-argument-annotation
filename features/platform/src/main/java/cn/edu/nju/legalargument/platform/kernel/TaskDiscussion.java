package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/** Immutable task messages. Never serialize a Task as a discussion API response. */
public record TaskDiscussion(
    String id,
    Kind kind,
    String workId,
    String roundRef,
    String title,
    Message first,
    Quote quote,
    List<Message> replies,
    Message resolution,
    String acceptedReplyId) {

  public enum Kind { NOTICE, FEEDBACK, CUT, PROPOSITION, RELATION, REVIEW }

  public record Quote(String dRev, int start16, int end16, String text) {}

  public record Message(String id, String author, String role, String text, String at) {}

  public TaskDiscussion {
    replies = List.copyOf(replies);
  }

  public int revision() {
    return 1 + replies.size() + (resolution == null ? 0 : 1);
  }

  public String etag() {
    return "\"" + revision() + "\"";
  }

  TaskDiscussion reply(Message message) {
    var next = new ArrayList<>(replies);
    next.add(message);
    return new TaskDiscussion(id, kind, workId, roundRef, title, first, quote, next, null, null);
  }

  TaskDiscussion resolve(Message message, String accepted) {
    return new TaskDiscussion(id, kind, workId, roundRef, title, first, quote, replies, message, accepted);
  }
}
