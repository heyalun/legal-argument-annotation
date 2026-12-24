package cn.edu.nju.legalargument.platform.kernel;

/** 教学班级成员（设计表 6-3 Member；教学库 class_member，active=false 表示已退出/失效）。 */
public record ClassMember(String groupId, String userId, boolean active) {}
