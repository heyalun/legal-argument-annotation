package cn.edu.nju.legalargument.platform.kernel;

/**
 * 教学班级成员（设计表 6-3 Member；教学库 class_member，active=false 表示已退出/失效）。
 *
 * <p>v1.27：externallyInitialized 标识外部受信任初始化/直接写入的成员基线；由授予接口首次创建的成员为
 * false，最后一条有效授予撤回时其 active 归零，而外部初始化成员的基线 active 不被授予撤回改写。
 */
public record ClassMember(
    String groupId, String userId, boolean active, boolean externallyInitialized) {

  public ClassMember(String groupId, String userId, boolean active) {
    this(groupId, userId, active, true);
  }
}
