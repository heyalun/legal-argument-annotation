package cn.edu.nju.legalargument.platform.kernel;

import cn.edu.nju.legalargument.platform.teaching.PlatformLearningService;
import cn.edu.nju.legalargument.relationrender.LearningService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地联调演示主体：仅当显式传入 {@code --la.demo.seed-actors=true} 时注册到内存目录，
 * 默认不生效；v1.32 起为演示账号写入默认口令哈希（{@code la.demo.default-password}，默认
 * {@code Demo@1234}），演示账号经 {@code POST /api/v1/auth/login} 登录，不再依赖 X-Actor-Id 骨架头。
 */
@Component
@ConditionalOnProperty(name = "la.demo.seed-actors", havingValue = "true")
public class DemoActorBootstrap implements CommandLineRunner {

  private final PlatformStore store;
  private final PlatformLearningService learning;
  private final String defaultPassword;

  public DemoActorBootstrap(
      PlatformStore store,
      PlatformLearningService learning,
      @Value("${la.demo.default-password:Demo@1234}") String defaultPassword) {
    this.store = store;
    this.learning = learning;
    this.defaultPassword = defaultPassword;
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
    seedLearningDemo();
  }

  /** 仅本地联调用：发布一条合成示例并授予演示学生；不代表任何待审定候选正式发布。 */
  private void seedLearningDemo() {
    if (learning.publishedExamples().stream()
        .anyMatch(p -> p.example().version().exampleId().equals("demo_synthetic_01"))) {
      return;
    }
    try {
      String text = "本案争议焦点为合同是否成立。合同成立。应当付款。";
      int first = text.indexOf("。") + 1;
      int second = text.indexOf("。", first) + 1;
      LearningService.Version version =
          new LearningService.Version(
              "demo_synthetic_01",
              "demo_standard_set",
              "sRev_demo_1",
              "doc_demo_synthetic",
              "dRev_demo_1",
              "gRev-v1.2",
              "cRev_demo_1",
              "pRev_demo_1",
              "rRev_demo_1");
      List<LearningService.Item> items =
          List.of(
              item(text, "p_demo_1", "IS", 0, first),
              item(text, "p_demo_2", "SF", first, second),
              item(text, "p_demo_3", "GF", second, text.length()));
      LearningService.Example example =
          new LearningService.Example(
              version,
              "联调合成示例（非正式候选）",
              "REASONING_LOCAL",
              new LearningService.Range(0, text.length()),
              text,
              items,
              "<svg data-origin=\"p_demo_1\"></svg>");
      learning.publishExample(example, "u_teacher");
      boolean granted =
          learning.objectGrants().stream()
              .anyMatch(
                  g ->
                      g.subject().equals("u_student")
                          && g.classId() != null
                          && g.classId().equals("CLASS_A")
                          && g.version().equals(version)
                          && g.active());
      if (!granted) {
        learning.grantObject(
            "u_student", "CLASS_A", version, "u_teacher", null, "本地联调合成示例（非正式候选）");
      }
    } catch (Exception e) {
      throw new IllegalStateException("演示学习中心种子失败", e);
    }
  }

  private static LearningService.Item item(
      String text, String id, String typeCode, int start, int end) throws Exception {
    String quote = text.substring(start, end);
    String hash =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(quote.getBytes(StandardCharsets.UTF_8)));
    return new LearningService.Item(id, typeCode, start, end, hash);
  }

  private void register(
      String id, List<String> roles, Set<String> systemPermissions, String classId) {
    String now = Instant.now().toString();
    Optional<Actor> existing = store.findActor(id);
    if (existing.isPresent()) {
      Actor actor = existing.get();
      if (actor.passwordHash() == null || actor.passwordHash().isBlank()) {
        store.putActor(
            new Actor(
                actor.id(),
                actor.roles(),
                actor.classId(),
                actor.systemPermissions(),
                actor.active(),
                PasswordHasher.hash(defaultPassword),
                now,
                actor.createdAt(),
                actor.createdBy(),
                now,
                "system",
                actor.revision()));
      }
      return;
    }
    store.putActor(
        new Actor(
            id,
            new LinkedHashSet<>(roles),
            classId,
            systemPermissions,
            true,
            PasswordHasher.hash(defaultPassword),
            now,
            now,
            "system",
            now,
            "system",
            1));
  }
}
