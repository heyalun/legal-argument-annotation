package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.CompareBridge;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import cn.edu.nju.legalargument.platform.kernel.Receipt;
import cn.edu.nju.legalargument.platform.kernel.RequestHasher;
import cn.edu.nju.legalargument.platform.kernel.WorkItem;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 正式多方比对入口（v1.18 只读派生；v1.19 新增比对报告保存与回读）：
 * 只读比对不要求 Idempotency-Key / If-Match，不写状态、审计、回执或任何持久化；
 * 报告保存（POST ...-compare-reports）要求 Idempotency-Key，写 1 条不可变 CompareReport、OTHER 审计与回执；
 * 报告回读仅对应轮次当前有效裁定者可见。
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

  @PostMapping("/works/{workId}/proposition-compare-reports")
  public ResponseEntity<?> savePropositionReport(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "PROPOSITION_COMPARE_REPORT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    synchronized (store.compareReportLock()) {
      Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireWriteScope(actor, work, "ADJUDICATE_PROPOSITION");
      kernel.requireNotArchived(work);
      Map<String, Object> resp =
          CompareBridge.savePropositionReport(kernel, store, actor, work, rawBody);
      Map<String, Object> auditAfter = new LinkedHashMap<>();
      auditAfter.put("reportId", resp.get("reportId"));
      auditAfter.put("algorithmVersion", resp.get("algorithmVersion"));
      auditAfter.put("submissionSetDigest", resp.get("submissionSetDigest"));
      auditAfter.put("versionCount", ((List<?>) resp.get("versions")).size());
      kernel.recordAudit(
          actor,
          action,
          workId,
          "保存命题轮正式比对报告（设计 §7.5.1/§7.5.3）",
          "OTHER",
          null,
          auditAfter);
      kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
      return kernel.jsonOk(resp);
    }
  }

  @PostMapping("/works/{workId}/relation-compare-reports")
  public ResponseEntity<?> saveRelationReport(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader,
      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
      @RequestBody(required = false) String rawBody,
      HttpServletRequest request) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    String action = "RELATION_COMPARE_REPORT";
    String requestHash = RequestHasher.hash("POST", request.getRequestURI(), rawBody);
    synchronized (store.compareReportLock()) {
      Receipt prior = kernel.checkIdempotency(actor, action, workId, idemKey, requestHash);
      if (prior != null) {
        return kernel.replay(prior);
      }
      kernel.requireWriteScope(actor, work, "ADJUDICATE_RELATION");
      kernel.requireNotArchived(work);
      Map<String, Object> resp =
          CompareBridge.saveRelationReport(kernel, store, actor, work, rawBody);
      Map<String, Object> auditAfter = new LinkedHashMap<>();
      auditAfter.put("reportId", resp.get("reportId"));
      auditAfter.put("algorithmVersion", resp.get("algorithmVersion"));
      auditAfter.put("submissionSetDigest", resp.get("submissionSetDigest"));
      auditAfter.put("versionCount", ((List<?>) resp.get("versions")).size());
      kernel.recordAudit(
          actor,
          action,
          workId,
          "保存关系轮正式比对报告（设计 §7.2.1/§7.5.1/§7.5.3）",
          "OTHER",
          null,
          auditAfter);
      kernel.recordSuccess(actor, action, workId, idemKey, requestHash, 200, resp, work.revision);
      return kernel.jsonOk(resp);
    }
  }

  @GetMapping("/works/{workId}/proposition-compare-reports")
  public ResponseEntity<?> listPropositionReports(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    return kernel.jsonOk(CompareBridge.listPropositionReports(kernel, store, actor, work));
  }

  @GetMapping("/works/{workId}/relation-compare-reports")
  public ResponseEntity<?> listRelationReports(
      @PathVariable String workId,
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    WorkItem work = kernel.visibleWork(actor, workId);
    return kernel.jsonOk(CompareBridge.listRelationReports(kernel, store, actor, work));
  }
}
