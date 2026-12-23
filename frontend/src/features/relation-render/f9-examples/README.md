# F9 合成教学文书与候选关系快照

三段原合成示例（venue / parcel / notice）保持原样，仅用于只读教学预览；另接入三篇来自
`features/input/src/test/resources/demo/` 的去敏文书及其固定冻结 `pRev`（`demo-01/02/03`），
按冻结稳定 ID 生成**供人工审定的关系候选快照**与预览图。现状基线：`features/input/src/test/resources/demo/`
来自 main `0b8ed16`（含 PR #67 `462725a` 对 `demo-02` 的 `p_demo02_0003→SM-C` 修正）；
本模块不改乙（input）的样本、不改契约、不接平台路由、不伪造正式 `rRev`/`finalId`、授权、审定结论或教学发布。

## 预览与检查

在 `frontend` 下运行 `npm ci`、`npm run dev -- --host 127.0.0.1`：

- 原合成示例预览：<http://127.0.0.1:5173/src/features/relation-render/f9-examples/>（仍为 3 篇，`check.mjs` 回归不变）
- 学习中心（6 篇：原 3 篇在前，候选 demo 三篇在后）：<http://127.0.0.1:5173/src/features/relation-render/study/>
- 候选示例页显示“候选关系快照（非正式定稿，待人工审定）”，可展开“关系候选与依据”查看表达式、依据、待人工审定项与缺口；
  原文↔图示双向定位与“还是不懂”类型页逐处定位沿用原组件。

类型检查与定向检查（截图写入当前目录，请勿提交）：

```powershell
cd frontend
npx tsc --noEmit
node src/features/relation-render/f9-examples/check.mjs "$env:TEMP/f9-check/node_modules/playwright-core/index.mjs"
# 在仓库根目录或任意临时目录运行（需 Vite 已启动，Python Playwright + Edge）
python frontend/src/features/relation-render/study/check.py
python frontend/src/features/relation-render/study/check-demo.py --shots .
```

`check.py` 覆盖原回归（夹具同句多命中、切篇、无图节点、零命中、模拟撤权/授权空目录、只读无写请求）；
`check-demo.py` 覆盖三篇真实候选示例的切篇、同句多命中（demo-01 SF p10/p11）、非命题 IS 定位、
SM-C 跨篇定位、零命中（GM-O）、关系候选折叠面板、宽窄屏（1366 / 390）与只读。

## 数据与重建

- `candidates.json`：**人工维护的候选关系快照与依据**（每篇版本绑定、关系操作数/表达式/指南依据/待审定说明、reviewItems、gaps）。
- `build-demo.mjs`：只读校验三篇源样本并生成前端数据与 Java 输入：
  - 规范化 CRLF→LF 后校验 `documentContentHash`、`reasoningRange`、要素区间连续覆盖与不截断 UTF-16 代理对、
    36/36 `quoteHash`（小写 64 位 SHA-256）、15 码闭集、非命题禁入、关系操作数/方向/表达式与覆盖；
  - 写出 `demo-data.json`（前端只读数据）与 `demo-cases.tsv`（领域校验/渲染输入）。
- `GenerateCandidates.java`：读取 `demo-cases.tsv`，逐条调用真实 `RelationNormalizer`/`RelationValidator.validateCreate`
  （必须 Accepted 且零警告，表达式由领域计算并与 `candidates.json` 核对），用真实 `RenderInputProjection.project`
  （**非** `projectFormal`：`finalized=false`，`preview=true`、`exportReady=false`、`rRev=null`、`finalId=null`，
  对应 `layout-rules.json` 预览规则）→ `ArgumentGraphLayout` → `ArgumentGraphSvg` 生成 `demo-01/02/03.svg`。
- `Generate.java`：原三段合成示例的离线生成器（保持原行为，只用受信任本地 SVG）。

```powershell
# 1) 校验源样本/候选并生成 demo-data.json、demo-cases.tsv
node frontend/src/features/relation-render/f9-examples/build-demo.mjs

# 2) 领域校验 + 候选预览 SVG（仓库根目录，JDK 21+）
$f = 'frontend/src/features/relation-render/f9-examples'
javac -encoding UTF-8 -d "$env:TEMP/f9-classes" -sourcepath features/relation-render/src/main/java "$f/GenerateCandidates.java"
java -cp "$env:TEMP/f9-classes" GenerateCandidates $f

# 3) 原合成示例 SVG（如需重建）
javac -encoding UTF-8 -d "$env:TEMP/f9-classes" -sourcepath features/relation-render/src/main/java "$f/Generate.java"
java -cp "$env:TEMP/f9-classes" Generate $f
```

指南或字典更新时需人工复核样例与类型名后重新运行上述命令；`demo-data.json` 内的要素文本、
局部 UTF-16 区间、`quoteHash` 与 `candidates.json` 同步由 `build-demo.mjs` 校验，不得手改生成物。

## 三篇版本 / 覆盖清单

| 文书 | 绑定（docId / workId / taskId） | dRev / gRev / cRev | pRev（seq / status / frozenAt） | 要素（冻结） | 候选关系（本模块 `rc_*`） | 类型覆盖（要素数） | 缺口 / 待审定 |
|---|---|---|---|---|---|---|---|
| demo-01 普通民事判决书（`(2026)苏0106民初9001号`） | `doc_demo_01` / `w_demo_01` / `t_demo_01` | `dRev-demo-01` / `gRev-v1.2` / `cRev-demo01-unified` | `P-01`（1 / ACTIVE / 2026-12-22T03:00:00Z） | 16/16 哈希通过；局部 `[0,331)`，全文 `[310,641)` | 12 条：S×6、M×3、J×2、A×1 | IS 1、GM-L 3、SM-C 1、SM 6、SF 5 | 指南 §7.3 表 10 适配 p7–p16（r01–r10）；新增 p5/p6 的 r11–r12 为候选结构；无 I 候选 |
| demo-02 参考案例（`2026-07-2-109-001`） | `doc_demo_02` / `w_demo_02` / `t_demo_02` | `dRev-demo-02` / `gRev-v1.2` / `cRev-demo02-unified` | `P-01`（1 / ACTIVE / 2026-12-23T03:00:00Z） | 10/10 哈希通过；局部 `[0,243)`，全文 `[194,437)` | 6 条：M×2、S×4 | IS 1、GM-L 3、SM-C 1、SM 4、SF 1 | p5 反对解释、缺第 734 条一般规范命题、M(p8,p9) 是否保留待审定；无 A/J/I 候选 |
| demo-03 指导性案例（`指导案例901号`） | `doc_demo_03` / `w_demo_03` / `t_demo_03` | `dRev-demo-03` / `gRev-v1.2` / `cRev-demo03-unified` | `P-01`（1 / ACTIVE / 2026-12-23T03:15:00Z） | 10/10 哈希通过；局部 `[0,344)`，全文 `[195,539)` | 6 条：M×2、J×2、S×2 | IS 1、SM-C 1、GM-I 1、SF 3、SM 2、GF 1、GM-L 1 | 匹配侧/J(p8,p9) 结构待审定；未建 A（p8 反驳隐含推论而非 p7 命题）；无 I 候选 |

合计：3 篇、36 要素（36/36 `quoteHash` 与全文哈希校验通过）、24 条候选关系（S 12 / A 1 / J 4 / M 7 / I 0），
非命题关系端点 0，`iGroups=0`，24/24 通过领域 `RelationNormalizer` 且零警告。
三篇合计覆盖 15 码中的 7 类（IS、SM-C、SM、SF、GF、GM-L、GM-I），满足 FR-F9-05 要求的
SF/GF/SM/GM-L/GM-I 与 S/A/J/M；**缺口**：其余 8 类（AS、SS、JG、JD、Non-O、GM-U、GM-M、GM-O）三篇未出现，
关系 I 未出现（均不强行凑覆盖；FR-F9-05 不要求 I）。

## 待人工审定的语义（摘要，详见 `candidates.json` 各篇 `reviewItems` / 关系 `reviewNote`）

- **demo-01**：p5（SM-C 合同约定）+ p6（SM 约定效力）为冻结切分相对指南 §7.3 表 10 新增要素；候选 r11/r12 采用
  `M(p5,p2)+S(…,p6)`，是否改为 `S(p5,p6)`、将 p5 并入 p7/p8 的 J 匹配 p3、或让 p6 另支持 p9 待人工审定；
  表 10 R5 原文 `J(P8,P6)` 按规范化为 `J(p9,p11)`，请确认展示顺序。
- **demo-02**：r03 `S(M(p3,p2),p5)` 的“未超过部分仍有效”系反对解释；r04/r05 因冻结集缺少“期满继续使用→原合同继续有效/不定期”
  的一般规范命题（民法典第七百三十四条仅在关联索引）只能以 p6 直接支持 p7/p8；r06 `M(p8,p9)` 仅表达不定期属性对应，
  p9/p10 无个案结论且不建关系。
- **demo-03**：第一段 `M(J(p2,p4),p3)+S(…,p5)`（NT-01）与替代结构（仅 p4 匹配 p3、p2 另支持 p5 或分列 M）待审定；
  第二段**不建 A**：`p7`（系统显示“本人签收”）与 `p8`（监控显示直接入柜）可同时为真，p8 攻击的是 p6+p7 推出
  “本人亲自签收”的隐含推论，而冻结集无该结论命题；p10 为 p8+p9 支持的否定结论，按指南 §5.1.4 不误标 A；
  `J(p8,p9)+S(…,p10)` 与两条独立 S 的取舍待审定。

## 给乙（F10）的未发送交接说明

> 状态：**未发送**（仅随本单交付供人工确认后转交；本模块未对外发消息、未推送、未合并）。
> 本模块为 F9 只读学习预览，不包含 F10 发布接口实现或授权/进度写入。

1. **可复用绑定**：三篇均绑定真实 `docId/workId/taskId/dRev/gRev/cRev/pRev(P-01, seq 1, ACTIVE, frozenAt)`
   与稳定 `elementId`（`p_demoNN_NNNN`）；坐标统一为**裁判理由局部 UTF-16 半开区间 `[start16,end16)`**，
   `reasoningRange` 取 `*-gold-cut.json` 的 `documentReasoningRange`（全文 `[310,641)` / `[194,437)` / `[195,539)`）；
   全文展示按 `reasoningRange.start16 + start16/end16` 换算且不再二次相减（#62 口径），边界不得截断代理对。
2. **F10 发布准入建议**：若 F10 后续把三篇纳入教学示例/标准标注包，须等**人工审定**上述关系候选语义后再发布；
   将 `standardSetId=standard_set.set_rev`、`sRev=standard.s_rev`（#62 甲/丙/乙确认）与这里的 `docId/dRev/gRev/cRev/pRev`
   绑定并记录来源版本；`rRev/finalId` 目前**不存在**（禁止用候选占用正式版本号），待正式关系裁定/定稿流程产生后再补。
   不要将本模块的 `rc_demoXX_NN` 当作正式关系 ID，发布时由平台/教学侧重新分配正式 ID 并保留映射。
3. **关系候选与校验**：24 条候选已按真实领域 `RelationNormalizer`/`RelationValidator.validateCreate` 校验（零警告），
   表达式由领域计算并经 `GenerateCandidates.java` 复算；预览 SVG 由 `RenderInputProjection.project`（`finalized=false`，
   `preview=true`、`exportReady=false`、`rRev/finalId=null`）与正式布局/SVG 渲染器生成，未走 `projectFormal`，
   不授予导出/发布/授权能力。
4. **待办/缺口**：人工审定 `candidates.json` 中各篇 `reviewItems`（demo-01 p5/p6；demo-02 p5 推论、第 734 条规范缺失、
   M(p8,p9)；demo-03 匹配侧与 J/I 结构、无 A）；15 码仅覆盖 7 类，其余 8 类与关系 I 需后续材料补充；
   demo-02 缺一般规范命题须由命题/输入域按流程补齐，不在本模块修改冻结样本。
5. **依据文件**：`candidates.json`、`demo-data.json`、`demo-01/02/03.svg`、`build-demo.mjs`、`GenerateCandidates.java`、
   `study/check-demo.py`；源样本只读引用 `features/input/src/test/resources/demo/demo-0{1,2,3}-*`（main `0b8ed16`）。
