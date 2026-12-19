package cn.edu.nju.legalargument.platform.kernel;

import java.util.Set;

/**
 * 已认证主体：用户 ID、持有的 7 类角色之一或多类（contracts/platform/roles.json），
 * 教学侧学生另带班级 ID（可见性 V-01）。
 */
public record Actor(String id, Set<String> roles, String classId) {

  public Actor {
    roles = roles == null ? Set.of() : Set.copyOf(roles);
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }
}
