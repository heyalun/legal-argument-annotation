package cn.edu.nju.legalargument.platform.kernel;

import java.util.Set;

/**
 * 已认证主体：用户 ID、持有的 7 类角色之一或多类（contracts/platform/roles.json）、
 * 教学侧学生另带班级 ID（可见性 V-01）；v1.16 起另带系统权限（如 AUDIT_READ，按 R-ROLE-05 单列，
 * 不入七类业务角色，也不因业务角色自动获得）。
 */
public record Actor(
    String id, Set<String> roles, String classId, Set<String> systemPermissions) {

  public Actor {
    roles = roles == null ? Set.of() : Set.copyOf(roles);
    systemPermissions = systemPermissions == null ? Set.of() : Set.copyOf(systemPermissions);
  }

  /** 兼容旧构造：不带系统权限（业务角色主体默认无 AUDIT_READ）。 */
  public Actor(String id, Set<String> roles, String classId) {
    this(id, roles, classId, Set.of());
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }

  public boolean hasSystemPermission(String permission) {
    return permission != null && systemPermissions.contains(permission);
  }
}
