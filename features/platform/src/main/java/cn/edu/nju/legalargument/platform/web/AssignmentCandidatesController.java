package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/annotation")
public class AssignmentCandidatesController {
  private final PlatformKernel kernel;
  private final PlatformStore store;

  public AssignmentCandidatesController(PlatformKernel kernel, PlatformStore store) {
    this.kernel = kernel;
    this.store = store;
  }

  @GetMapping("/works/{workId}/assignment-candidates")
  public ResponseEntity<?> candidates(
      @PathVariable("workId") String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    var actor = kernel.authenticate(actorHeader);
    var work = kernel.visibleWork(actor, workId);
    kernel.requireWriteScope(actor, work, "CONFIGURE_ASSIGNMENT");
    kernel.requireNotArchived(work);
    if ("FINALIZED".equals(work.state)) {
      throw kernel.rejectStage(work, "工作项未定稿", "已定稿的工作项不可变更人员");
    }
    List<Actor> active = store.actors().stream().filter(Actor::enabled).toList();
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of(
        "PROPOSITION", round(active, true, kernel.propositionRoundStarted(work)),
        "RELATION", round(active, false, kernel.relationRoundStarted(work))));
  }

  private static Map<String,Object> round(List<Actor> active, boolean proposition, boolean started) {
    return Map.of("started", started,
        "annotators", ids(active, PlatformKernel.annotatorRole(proposition)),
        "adjudicators", ids(active, PlatformKernel.adjudicatorRole(proposition)));
  }

  private static List<String> ids(List<Actor> active, String role) {
    return active.stream().filter(a -> a.hasRole(role)).map(Actor::id).sorted().toList();
  }
}
