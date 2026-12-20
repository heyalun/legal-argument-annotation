# features/relation-render — 关系与渲染域（owner：丁 / 王贵晨）

- **职责**：结论 → 结构正确的图：五类关系文法与嵌套、关系标注、关系集定稿、渲染输入投影、布局规则、导出规范（SVG / PNG / PDF / CSV / JSON 基线）。
- **契约**：`contracts/relation-render/` v1 已由乙签收，详见 `contracts/SIGNOFF.md`。
- **边界**：只依赖 `argument-core`；不导入 `features/input` / `features/proposition`；领域层不引用 HTTP 与 SQL 实现。

## F6 领域入口

PR #11 已合入主线。`RelationValidator` 提供创建校验、引用环检测与删除依赖检查。候选关系不放入已有集合。上下文使用服务端核验的文书 ID 和当前冻结版本，操作数保留稳定 ID。拒绝结果提供错误类别与定位信息。结构通过后仍须按警告类型判断是否需要人工确认。

本分支新增 `RelationNormalizer.normalize(context, candidate)`。它复用创建校验，返回有序操作数、展示表达式、警告及深度，或返回原拒绝信息。纯命题 J/I 按显示号升序，S/A/M 保留角色方向。混排和纯关系 J 暂按原位次展示；表达式文本不用于结构判重。平台 v1.11 自行生成已存表达式，尚未调用本入口。正式导出应读取已存表达式。

## 验证范围

- NC-R-01～10、12 覆盖领域校验。NC-R-11 按最长引用路径计关系节点，命题叶子不计。合法最长示例为 `A(po, S(J(M(J(p1, p2), pg), p3), p4))`，共五层。最内层 J 作为 M 来源只能含个别命题。合成六层图仅验证算法的非阻断提示，非法模板仍拒绝，详见 Issue #14。
- NC-R-13 的定稿锁和草稿写入由平台负责，见 Issue #12。领域测试不验证数据库事务。NC-R-14～19 随图示与导出推进。
- 渲染输入中 label 上限 200 字符，expression 上限 2000 字符。完整表达式可能超限。领域层不截断，跨域处置需协商。

仓库根执行 `./mvnw -B -pl features/relation-render -am test`。平台的冻结、草稿写入、回读与重放另用 `./mvnw -B test` 验证。
