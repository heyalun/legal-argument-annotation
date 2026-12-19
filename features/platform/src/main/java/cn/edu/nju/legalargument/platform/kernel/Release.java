package cn.edu.nju.legalargument.platform.kernel;

/** 教学侧练习发布（可见性 V-01：学生仅可访问所在班级的练习）。 */
public record Release(String id, String classId, String title) {}
