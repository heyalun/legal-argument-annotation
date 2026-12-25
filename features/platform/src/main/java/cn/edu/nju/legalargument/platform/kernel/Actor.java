package cn.edu.nju.legalargument.platform.kernel;

import java.util.Set;

/**
 * 已认证主体：用户 ID、持有的 7 类角色之一或多类（contracts/platform/roles.json）、
 * 教学侧学生另带班级 ID（可见性 V-01）；v1.16 起另带系统权限（如 AUDIT_READ，按 R-ROLE-05 单列，
 * 不入七类业务角色，也不因业务角色自动获得）。
 *
 * <p>v1.29（FR-F14-09）：主体目录同时承载管理员创建与维护的账号字段——启用状态（默认 true，
 * 停用即认证 401）、加盐密码哈希与密码更新时间、创建/更新审计字段及递增修订号（ETag）。
 */
public record Actor(
    String id,
    Set<String> roles,
    String classId,
    Set<String> systemPermissions,
    Boolean active,
    String passwordHash,
    String passwordUpdatedAt,
    String createdAt,
    String createdBy,
    String updatedAt,
    String updatedBy,
    long revision) {

  public Actor {
    roles = roles == null ? Set.of() : Set.copyOf(roles);
    systemPermissions = systemPermissions == null ? Set.of() : Set.copyOf(systemPermissions);
    active = active == null || active;
    if (revision <= 0) {
      revision = 1;
    }
  }

  /** 兼容旧构造：不带系统权限（业务角色主体默认无 AUDIT_READ）。 */
  public Actor(String id, Set<String> roles, String classId) {
    this(id, roles, classId, Set.of());
  }

  /** 兼容旧构造：不带账号生命周期字段（启用状态默认 true，修订号从 1 起）。 */
  public Actor(String id, Set<String> roles, String classId, Set<String> systemPermissions) {
    this(id, roles, classId, systemPermissions, true, null, null, null, null, null, null, 1);
  }

  public boolean hasRole(String role) {
    return roles.contains(role);
  }

  public boolean hasSystemPermission(String permission) {
    return permission != null && systemPermissions.contains(permission);
  }

  /** 账号是否启用；停用账号在下一次认证即 401 UNAUTHENTICATED（FR-F14-09、R-ROLE-09）。 */
  public boolean enabled() {
    return Boolean.TRUE.equals(active);
  }

  public String etag() {
    return "\"" + revision + "\"";
  }
}
