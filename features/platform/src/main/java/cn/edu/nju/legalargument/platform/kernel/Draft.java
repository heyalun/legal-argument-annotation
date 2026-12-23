package cn.edu.nju.legalargument.platform.kernel;

import java.util.ArrayList;
import java.util.List;

/** 个人草稿（命题轮或关系轮）；ETag 标识可写草稿的并发修订（设计 §6.6.1）。 */
public class Draft {

  public final String id;
  public final String workId;
  public String ownerId;
  /** PROPOSITION | RELATION */
  public final String kind;

  /** 写该草稿所需操作（permissions.json 的 annotationOperations 编码）。 */
  public String operation;

  public long revision = 1;
  public String content = "";
  public boolean submitted = false;
  /** 经 POST /drafts 正式开通的命题草稿：结构化 elements 保存/提交须绑定命题上下文并经领域校验。 */
  public boolean formalContext;

  /**
   * 提交成功时服务端持久化的真实提交 ID（v1.24）：供裁定认定记录引用来源提交（ADOPT_ANNOTATOR）与正式比对报告 versions[] 回显。
   */
  public String submissionId;

  /**
   * 关系草稿服务端绑定的基准 pRev（v1.7 / INV-12）：首次写入时绑定当时活跃 pRev；
   * 命题草稿为 null。旧 pRev 绑定草稿不得在新基准写入或提交（NC-30~32）。
   */
  public String boundPRev;

  /** 关系草稿已保存的关系内容（v1.11 / issue #12；只追加，按 seq 递增）。 */
  public final List<StoredRelation> relations = new ArrayList<>();

  /** 附图修订号（P-01）：每次成功新增关系在同一事务 +1，供客户端按 graphRevision 请求图示。 */
  public long graphRevision;

  /** 图示待刷新标记（P-01）：新增关系成功后置 true；新开通关系草稿初始即为待刷新。 */
  public boolean graphDirty;

  /**
   * 已成功刷新预览图示的修订号（v1.22，UC06/UC18）：仅 graph-refresh 成功后记录为当时 graphRevision，
   * 作为「当前修订已真实刷新」的证据；新增/删除关系或刷新前为空，不得以 graphDirty=false 代替。
   */
  public Long graphRefreshedRevision;

  /**
   * 图示人工核查状态（v1.22，UC06/UC18）：记录已核查的图示修订号、核查人与时间。
   * 任何关系结构修改（新增/删除）或重新刷新图示都会清空核查状态，使旧核查失效。
   */
  public Long graphReviewedRevision;

  public String graphReviewedBy;
  public String graphReviewedAt;

  public Draft(String id, String workId, String ownerId, String kind, String operation) {
    this.id = id;
    this.workId = workId;
    this.ownerId = ownerId;
    this.kind = kind;
    this.operation = operation;
  }

  public String etag() {
    return "\"" + revision + "\"";
  }
}
