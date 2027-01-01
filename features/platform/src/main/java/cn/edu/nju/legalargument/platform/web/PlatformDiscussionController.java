package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.TaskDiscussions;
import cn.edu.nju.legalargument.platform.kernel.TaskDiscussions.Action;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformDiscussionController {
  private final TaskDiscussions discussions;

  public PlatformDiscussionController(TaskDiscussions discussions) {
    this.discussions = discussions;
  }

  @GetMapping("/discussion-counts")
  public ResponseEntity<?> counts(@RequestHeader(value = "X-Actor-Id", required = false) String actor) {
    return privateBody(discussions.counts(actor));
  }

  @GetMapping("/tasks/{taskId}/discussions")
  public ResponseEntity<?> board(@RequestHeader(value = "X-Actor-Id", required = false) String actor,
      @PathVariable String taskId) {
    return privateBody(discussions.board(actor, taskId));
  }

  @GetMapping("/tasks/{taskId}/discussion-source/{workId}")
  public ResponseEntity<?> source(@RequestHeader(value = "X-Actor-Id", required = false) String actor,
      @PathVariable String taskId, @PathVariable String workId) {
    return privateBody(discussions.source(actor, taskId, workId));
  }

  @PostMapping("/tasks/{taskId}/discussions")
  public ResponseEntity<?> start(HttpServletRequest request, @PathVariable String taskId,
      @RequestBody(required = false) String body) {
    return write(request, taskId, null, Action.START_DISCUSSION, body);
  }

  @PostMapping("/tasks/{taskId}/discussions/{topicId}/replies")
  public ResponseEntity<?> reply(HttpServletRequest request, @PathVariable String taskId,
      @PathVariable String topicId, @RequestBody(required = false) String body) {
    return write(request, taskId, topicId, Action.REPLY_DISCUSSION, body);
  }

  @PostMapping("/tasks/{taskId}/discussions/{topicId}/resolve")
  public ResponseEntity<?> resolve(HttpServletRequest request, @PathVariable String taskId,
      @PathVariable String topicId, @RequestBody(required = false) String body) {
    return write(request, taskId, topicId, Action.RESOLVE_DISCUSSION, body);
  }

  private ResponseEntity<?> write(HttpServletRequest request, String taskId, String topicId,
      Action action, String body) {
    return discussions.write(request.getHeader("X-Actor-Id"), taskId, topicId, action,
        request.getHeader("If-Match"), request.getHeader("Idempotency-Key"), request.getRequestURI(), body);
  }

  private static ResponseEntity<?> privateBody(Object body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
  }
}
