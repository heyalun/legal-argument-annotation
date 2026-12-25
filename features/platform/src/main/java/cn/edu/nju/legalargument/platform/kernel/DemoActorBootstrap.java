package cn.edu.nju.legalargument.platform.kernel;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地联调演示主体：仅当显式传入 {@code --la.demo.seed-actors=true} 时注册到内存目录，
 * 默认不生效；不改变正式认证（{@code X-Actor-Id}）与角色判定语义。
 */
@Component
@ConditionalOnProperty(name = "la.demo.seed-actors", havingValue = "true")
public class DemoActorBootstrap implements CommandLineRunner {

  private final PlatformStore store;

  public DemoActorBootstrap(PlatformStore store) {
    this.store = store;
  }

  @Override
  public void run(String... args) {
    register("u_creator", List.of("TASK_CREATOR"), Set.of("AUDIT_READ"), null);
    register("u_ann1", List.of("PROPOSITION_ANNOTATOR"), Set.of(), null);
    register("u_ann2", List.of("PROPOSITION_ANNOTATOR"), Set.of(), null);
    register("u_adj", List.of("PROPOSITION_ADJUDICATOR"), Set.of(), null);
    register("u_rel1", List.of("RELATION_ANNOTATOR"), Set.of(), null);
    register("u_rel2", List.of("RELATION_ANNOTATOR"), Set.of(), null);
    register("u_rel_adj", List.of("RELATION_ADJUDICATOR"), Set.of(), null);
    register("u_teacher", List.of("TEACHER"), Set.of(), null);
    register("u_student", List.of("STUDENT"), Set.of(), "CLASS_A");
    register(
        "u_admin",
        List.of(),
        Set.of("AUDIT_READ", "BACKUP_RESTORE", "ACCOUNT_MANAGE"),
        null);
    if (store.classGroup("CLASS_A") == null) {
      store.putClassGroup(new ClassGroup("CLASS_A", "演示班级", "u_teacher"));
    }
    if (store.classMember("CLASS_A", "u_student") == null) {
      store.putClassMember(new ClassMember("CLASS_A", "u_student", true));
    }
  }

  private void register(
      String id, List<String> roles, Set<String> systemPermissions, String classId) {
    if (store.findActor(id).isPresent()) {
      return;
    }
    store.putActor(new Actor(id, new LinkedHashSet<>(roles), classId, systemPermissions));
  }
}
