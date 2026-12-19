package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/**
 * 切割校验上下文（工作项在 T02→T03/T04 判定时读取；来源 contracts/platform/states.json T03/T04 与
 * contracts/input/cut-consistency.json）。平台层只做状态守卫与放行判定，差异率计算归输入域。
 */
public class CutContext {

  /** 有效切割结果份数（单份合法切割按 FR-F3-11 通过）。 */
  public int cutCount = 2;

  /** 中位分母 m：null 表示未指定（按有效处理）；0 表示零分母（d/m 不可定义，T04 自动校验不通过）。 */
  public Integer medianDenominator;

  public double diffRate = 0.0;
  public double threshold = 0.10;
  public int verifyRounds = 1;
  public boolean proportionDisputeRaised = false;
  public boolean recutPerformed = false;

  /** 各轮独立、有效、已完成的校验报告 ID（v1.3：同一报告重复请求或幂等重放不累计）。 */
  public List<String> independentReports = new ArrayList<>();

  /** 未升级争议时裁定者按四项原则确定的统一版（UNIFIED_BY_ADJUDICATOR，仅对齐/重切基准，非放行依据）。 */
  public String adjudicatorUnifiedCut;

  /** 正式升级颗粒度争议后命题裁定者确认的基准切割（基准切割即统一切割版）。 */
  public String adjudicatorBenchmarkCut;
}
