package cn.edu.nju.legalargument.platform.web;

import cn.edu.nju.legalargument.platform.kernel.Actor;
import cn.edu.nju.legalargument.platform.kernel.PlatformKernel;
import cn.edu.nju.legalargument.platform.kernel.PlatformStore;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 任务分配候选人目录（v1.33，契约只追加）：供任务创建/草稿配置与人员分配按既有账号下拉选择。
 *
 * <p>只读，不写审计或回执；认证后按 CONFIGURE_ASSIGNMENT 角色矩阵放行（当前仅 TASK_CREATOR）；
 * 仅返回启用且持标注/裁定角色的账号 userId 与业务角色代码，不含口令、密码哈希、系统权限或账号生命周期字段。
 */
@RestController
@RequestMapping("/api/v1/annotation")
public class PlatformActorDirectoryController {

  private static final Set<String> ASSIGNABLE_ROLES =
      Set.of(
          PlatformKernel.PROPOSITION_ANNOTATOR_ROLE,
          PlatformKernel.PROPOSITION_ADJUDICATOR_ROLE,
          PlatformKernel.RELATION_ANNOTATOR_ROLE,
          PlatformKernel.RELATION_ADJUDICATOR_ROLE);

  private final PlatformKernel kernel;
  private final PlatformStore store;

  public PlatformActorDirectoryController(PlatformKernel kernel, PlatformStore store) {
    this.kernel = kernel;
    this.store = store;
  }

  @GetMapping("/actors")
  public ResponseEntity<?> listAssignableActors(
      @RequestHeader(value = "X-Actor-Id", required = false) String actorHeader) {
    Actor actor = kernel.authenticate(actorHeader);
    kernel.requireRoleScope(actor, "CONFIGURE_ASSIGNMENT");
    List<Map<String, Object>> actors =
        store.actors().stream()
            .filter(Actor::enabled)
            .filter(candidate -> candidate.roles().stream().anyMatch(ASSIGNABLE_ROLES::contains))
            .map(PlatformActorDirectoryController::actorEntry)
            .toList();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("actors", actors);
    body.put("total", actors.size());
    return kernel.jsonOk(body);
  }

  private static Map<String, Object> actorEntry(Actor actor) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("userId", actor.id());
    entry.put("roles", actor.roles().stream().sorted(Comparator.naturalOrder()).toList());
    return entry;
  }
}
