package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 正式多方比对入口（v1.18；FR-F5-01/02/03/14、FR-F7-01/02/04、设计 §7.2.1）：
 * 两个 POST 均为只读派生，不要求 Idempotency-Key / If-Match，不写状态、审计、回执或任何持久化。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformCompareController {

  private final PlatformKernel kernel;
  private final PlatformStore store;

  public PlatformCompareController(PlatformKernel kernel, PlatformStore store) {
    this.kernel = kernel;
    this.store = store;
  }

  @PostMapping("/works/{workId}/proposition-compare")
  public ResponseEntity<?> comparePropositions(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    return kernel.jsonOk(CompareBridge.comparePropositions(kernel, store, actor, work));
  }

  @PostMapping("/works/{workId}/relation-compare")
  public ResponseEntity<?> compareRelations(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    return kernel.jsonOk(CompareBridge.compareRelations(kernel, store, actor, work));
  }
}
