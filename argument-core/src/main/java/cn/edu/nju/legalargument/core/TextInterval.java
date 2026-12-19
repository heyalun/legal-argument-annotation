package cn.edu.nju.legalargument.core;

/**
 * 文本区间值对象。
 *
 * <p>坐标约定（{@code contracts/platform/api-conventions.json} → {@code base.interval}）：
 * UTF-16 代码单元、0 起始、半开区间 {@code [start16, end16)}，不得截断代理对。
 *
 * <p>本类为纯计算，无 Spring / HTTP / SQL 依赖（设计 V5.0 §2.8.3：共享库不读取任务、人员或成绩）。
 */
public record TextInterval(int start16, int end16) {

  public TextInterval {
    if (start16 < 0) {
      throw new IllegalArgumentException("start16 不得为负：" + start16);
    }
    if (end16 < start16) {
      throw new IllegalArgumentException("end16 不得小于 start16：[" + start16 + ", " + end16 + ")");
    }
  }

  /** 区间长度，单位为 UTF-16 代码单元。 */
  public int length16() {
    return end16 - start16;
  }

  /** 判断两个区间是否重叠（半开区间：端点相接不算重叠；空区间不与任何区间重叠）。 */
  public boolean overlaps(TextInterval other) {
    if (this.length16() == 0 || other.length16() == 0) {
      return false;
    }
    return this.start16 < other.end16 && other.start16 < this.end16;
  }
}
