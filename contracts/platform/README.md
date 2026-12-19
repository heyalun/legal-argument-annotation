# contracts/platform/ — 平台域契约 v1.6（甲：何亚伦）

**状态：v1 已签收（丙 修源 2026-12-19，issue #2）；v1.1~v1.3 复核通过；v1.4（定稿前回退三步链）与 v1.5（提交归集与轮次推进）已获丙复核认可（2026-12-19，24 条机读用例静态核对一致）；v1.6 按丙复核 v1.4/v1.5 时的两条实现意见修订——提交按有效标注员去重、个人草稿仅本人可见可写且已提交只读、T09 重新冻结生成新 pRev 与回退申请记录 workItemRevision——补 NC-25~29（共 29 条），待丙复核。** 本目录对所有人与所有 AI 只读；只有 owner（甲）能改，改动走 PR + 契约测试。

本域把四份基线里「横切所有阶段」的公共约束落成机读文件：7 类角色、11 项操作权限矩阵、8 状态与 9 条迁移、两处门禁与只读锁、统一判定顺序、错误码表、请求头约定、审计与状态迁移 Schema、两库隔离、核心实体与不变量。教学 F9–F13 的细粒度（T/Q/S/L/D/A/B/V/F）权限矩阵不在 v1 范围，由教学域契约按本文档的判定顺序补齐（见 P-02，已确认按领域补齐）。

- **起草**：甲（何亚伦），四域契约 v1 统一起草，避免词表对不齐
- **签收人**：按分工方案 V2.0 交叉签收——platform 由丙（修源）签收；input 由丁、proposition 由甲、relation-render 由乙签收（详见 `../SIGNOFF.md`）
- **签收结果**：丙（修源）2026-12-19 签收 v1（issue #2），附 3 条边界意见：第 1 项（`gates.json` 判定顺序：幂等回执查询前移）、第 2 项（`states.json`：`ADJUDICATION_DRAFT` 适用状态补齐 + 用例）由甲纳入 v1.1；第 3 项（`consistency.json` 权重为 0 时除零）归丙在命题域修订。v1.1 复核通过（丙 2026-12-19）；v1.2（T03 三条 routes、NC-17、P-06）复核通过（丙 2026-12-19，同意 P-06 口径，附轮次口径细化与 T04 m=0 边界建议，乙/丁附议）→ 甲出 v1.3 补齐；**v1.3 复核通过（丙 2026-12-19：T04 m=0 独立失败出口、T03 轮次口径、NC-18/19 与 P-06 记录一致，19 条机读用例静态核对通过；input 侧 v1.3 同步归乙）**；v1.4/v1.5 复核认可（丙 2026-12-19：回退三步链路由、审计筛选、T05/T07 AUTO/MANUAL 推进与 NC-20~24 一致），并提出两条实现意见（提交按有效标注员去重 + 个人草稿可见性/只读；T09 后重新冻结生成新 pRev + 申请记录工作项修订号）→ 甲纳入 v1.6 并实现
- **签收后**：甲仍为平台域 owner；契约改动走本目录 + README 变更记录 + 契约测试

## 文件清单

| 文件 | 内容 | 主要基线来源 |
|---|---|---|
| `roles.json` | 7 类角色（code / 中文名 / 侧别 / 摘要）+ 角色规则 R-ROLE-01~06 | SRS FR-F14-01/02/04/07/09；UC V1.1 §2.1–2.2、BR01 |
| `permissions.json` | 标注侧 5 角色 × 11 操作权限矩阵；可见性规则 V-01~06；教学 2 角色范围摘要 | SRS FR-F14-03~07、FR-F14-10；UC V1.1 §2.2；设计 §6.3 |
| `states.json` | 8 主状态、4 个子标记（`ADJUDICATION_DRAFT` 适用 4 个裁定/标注状态，含首份提交可起草的待要素标注、待关系标注）、9 条迁移 T01–T09（守卫 / 效果 / 来源 / T03 三条放行 routes、T04 含 m=0 零分母失败出口）、状态机规则（含争议升级轮次口径） | SRS FR-F15-01~11、FR-F3-09~11、FR-F5-07/08、FR-F7-08~12；设计表 3-1/3-5、§3.2、§3.7.1、§3.7.3、§7.1、§10.4.2、附录 A；UC V1.1 §2.3、BR04、UC17 1a、UC09 1a |
| `gates.json` | 判定顺序（7 步：认证 → 可见性 → 幂等回执 → 写权限 → 状态门禁 → 版本 → 载荷）、两处门禁 G1/G2、只读锁 L1/L2、解除门禁两条路径 U1/U2、拒绝文案规则 | SRS FR-F14-10、FR-F15-04~09/12、CR-03/07、QR-06；设计表 6-5、§6.6.2、§6.7.1、§6.7.2；UC V1.1 UC17 1a/5d、UC09 1a、BR04 |
| `errors.json` | 错误码表（服务端 13 个 + 客户端 1 个）、错误响应外壳、`details` 结构 | 设计表 6-5、§6.7.2/6.7.3；SRS IF-UI-05、QR-12 |
| `api-conventions.json` | `/api/v1/annotation|teaching`、请求头（Idempotency-Key / If-Match / ETag / X-Correlation-Id）、响应约定、平台层路由清单、只读资源 | 设计 §6.4~6.7、§2.9.2；SRS FR-F2-10、IF-SW-03 |
| `isolation.json` | 两库隔离 ISO-01~08：物理隔离、凭据隔离、各自审计/发件箱、跨域无外键、复用 `argument-core`、验证方式 | SRS FR-F16-06/07、CR-08、GR-10/11；设计 §2.7.1、§6.2、§6.6.2；AGENTS.md §2 |
| `data-model.json` | ID/版本/请求标识约定（U/P/R、gRev/dRev/cRev/pRev/rRev/finalId…）、正式库 11 组实体、教学库 8 组实体、不变量 INV-01~11（v1.6 增 INV-10 草稿可见性/提交去重、INV-11 新 pRev 与回退修订号）、实体归属默认落点 | 设计表 6-2/6-3、§6.1–6.2、§6.6；UC V1.1 §2.1、BR03/BR13 |
| `audit-event.schema.json` | 审计事件 JSON Schema（draft 2020-12）：四项必备要素 + 五类强制审计类别 + 版本/关联字段 | SRS FR-F16-01~04；设计 §2.9.2、§6.1.2；IF-SW-05 |
| `state-transition.schema.json` | 状态变更版本记录 Schema：变更前后状态、触发人、时间、触发原因、状态修订号 | SRS FR-F15-11、CR-04；设计 §6.1.2 |
| `negative-cases.json` | 29 条机读用例：23 条负向（含门禁 / 越权 / 不可见 / 跳步 / 版本冲突 / 幂等键 / 只读资源 / 首份提交后未全员提交不得冻结或定稿 / 差异率超阈值且未升级颗粒度争议不得放行 / m=0 不得通过 / 已定稿后申请回退 / 未审批执行 / 换基准审批失效 / 未齐备不得人工确认推进 / 非本裁定者不得确认推进 / 他人草稿不可见 / 已提交草稿只读）+ 1 条幂等重放 + 1 条正向（NC-19，与 NC-17 配对）+ 1 条同人去重（NC-25，kind=DEDUPE）+ 1 条重新冻结（NC-29，kind=REFREEZE）；v1.4 增 NC-20~22、v1.5 增 NC-23/24、v1.6 增 NC-25~29 | 见各条 `sources` |
| `samples/*.json` | `audit-event.freeze.sample.json`、`state-transition.freeze.sample.json`、`work-item.sample.json` | 同上 |

## 速查（实现时先看这九条）

1. **判定顺序**（`gates.json` → `decisionOrder`，7 步，fail closed）：认证 401 `UNAUTHENTICATED` → 可见性（含回执读取资格）404 `NOT_VISIBLE` → 幂等回执（缺键 400 `IDEMPOTENCY_KEY_REQUIRED`；同键同摘要直接重放原回执、不再走后续步骤；同键异摘要 409 `KEY_REUSED`）→ 写权限 403 `SCOPE_DENIED` → 状态门禁 409 `STAGE_CLOSED` → 版本（缺 If-Match 428 `PRECONDITION_REQUIRED`；过期 412 `REV_CONFLICT`；基准 409 `BASE_CHANGED`）→ 载荷 422/413。依据设计 §6.7.2：回执查询先于写权限、门禁、版本与载荷校验；冻结成功后的同键重放返回原回执，不因当前状态或版本变化返回 409/412。
2. **两道门禁**（G1 冻结：无 pRev 不得进关系标注，409「命题集尚未冻结，关系标注未开放」；G2 定稿：未定稿不得导出，409「关系轮尚未定稿，暂不可导出」）；门禁按状态判定不按角色，优先于角色权限；只有 U1 解冻、U2 定稿两条解除路径，无管理员旁路。
3. **只读锁**：冻结后命题（序号、边界、类型）对所有角色含裁定者只读（L1）；定稿后关系只读（L2）；数据库层同步拒绝 UPDATE/DELETE，不靠应用层判断。
4. **权限三层缺一不可**：角色上限（`permissions.json` 矩阵）∩ 任务/轮次分配或有效授予 ∩ 状态门禁与版本。兼任不扩权。
5. **导出**：仅 `TASK_CREATOR`、`PROPOSITION_ADJUDICATOR`、`RELATION_ADJUDICATOR`；须已定稿；须携 gRev/pRev/rRev（及 finalId）；留痕不改状态。
6. **首份提交即可起草**：首份可靠提交后裁定者即可查看并起草；子标记 `ADJUDICATION_DRAFT` 可设于待要素标注 / 待命题裁定 / 待关系标注 / 待关系裁定，主状态不变、不视为跳步；全员提交并满足推进条件（含人工确认）前不得冻结 / 定稿（BR04、UC17 1a/5a、UC09 1a/5a）。
7. **切割放行三道合法依据**（`states.json` T03 `routes`，与 `input/cut-consistency.json` v1.2 同口径）：① `PASS_DIFF_RATE`（待切割校验）：SRS 差异率 ≤ 任务阈值且统一切割版已确定；② `PASS_SINGLE_RESULT`（待切割校验）：单份合法切割，报告标「单份，无一致性数据」（FR-F3-11）；③ `PASS_PROPORTION_DISPUTE`（待对齐）：差异率超标、多轮重切仍未收敛并正式升级「颗粒度争议」，由命题裁定者确定基准切割并留痕，基准切割即统一切割版，按设计表 3-5「确认争议」进入要素标注（FR-F3-10）。升级门槛（v1.3 细化）：校验轮次 ≥2 以**两次独立、有效的已完成校验报告**为准（至少一次实际重切、各轮报告均超阈值），同一报告的重复请求或幂等重放不累计轮次，分母无效（m=0）的报告不计入。**未升级颗粒度争议时，裁定者按四项原则确定的统一版（UNIFIED_BY_ADJUDICATOR）仅作对齐/重切基准，差异率仍超阈值不得从待对齐放行（主状态保持 `CUT_ALIGNING`，NC-17）**；争议出口也不得再以重新校验无限循环。**m=0 零分母**（v1.3 补）：多份有效切割而中位分母 m=0 时 d/m 不可定义，走 T04 自动校验不通过进入 `CUT_ALIGNING`（提示先完成切割，不计算差异率、不放行，NC-18），该报告不计入争议升级轮次。

8. **定稿前回退三步链**（`gates.json` U1、`states.json` T09、P-04；v1.4 细化路由，v1.6 补修订号与新 pRev）：关系裁定者 `POST /works/{w}/reopen-requests` 提交申请（记原因、目标工作项、原 pRev、影响预览与申请提交时工作项修订号 `workItemRevision`，返回申请号，不改主状态）→ 任务创建者 `POST .../reopen-requests/{reqId}/approve` 审批（审批只对原 pRev 与该申请有效）→ 命题裁定者 `POST .../reopen-requests/{reqId}/execute` 建立新稿（T09：主状态回待命题裁定 + `PROPOSITION_REVISION_FLAG`；旧 pRev 归档保留历史；清空活跃 pRev/关系基准指针与关系轮提交归集；受影响关系置待复核）。已定稿不能走回退（NC-20）；未审批不得执行（NC-21）；执行前基准已变 → 审批失效 409 `BASE_CHANGED`（NC-22）。**重新冻结必须生成新 pRev**（sequence 递增、不复用归档的旧 pRev，NC-29）。
9. **个人草稿提交归集与轮次推进**（`states.json` T05/T07、FR-F15-03/07、BR04；v1.5 细化，v1.6 去重与只读）：`POST /works/{w}/submissions`（body 含 `draftId`，须本人草稿 + If-Match）提交个人修订：首份可靠提交设置子标记 `ADJUDICATION_DRAFT`（主状态不变）；**提交人数按「工作项 + 轮次（关系轮绑定当前 pRev）+ 有效标注员」去重归集**——同一标注员多份草稿/不同幂等键只计 1 人，补交保留提交草稿历史但不增加人数、不触发 AUTO 推进（NC-25）；全部有效标注员提交后——`advanceMode=AUTO` 立即走 T05/T07 推进至待裁定；`advanceMode=MANUAL`（默认）保持当前状态，由对应轮次裁定者 `POST /works/{w}/advance-confirm` 确认后推进（未齐备 409，NC-23；非本裁定者 403，NC-24）。**个人草稿仅所有者本人可见可写**（同轮标注员互不可见，他人访问与不存在同 404 `NOT_VISIBLE`，NC-26）；**已提交（`submitted=true`）的草稿只读**，再保存/新增关系 → 409 `STAGE_CLOSED`（NC-27/28）。零关系提交同样须人工确认（T07/T08）。

## 契约约定（基线未写死，由本契约补，签收确认）

| 项 | 内容 |
|---|---|
| 角色 / 状态 / 子标记 / 操作 / 错误码的英文 code | 基线只给中文名或散见表述；本目录统一给出机器编码，四域与实现只引用不另造 |
| 401 / 400 / 405 / 428 / 500 状态码与 `KEY_REUSED` 用 409 | 设计表 6-5 只列 403/404/409/412/413/422/503；按 IF-UI-05 与 QR-12「唯一错误码」补齐，见 `errors.json` 各条 `basis` |
| 错误响应外壳 `{error:{code,message,correlationId,details}}` | 设计未给 JSON 外壳；文案与 details 规则满足 IF-UI-05 |
| 判定顺序「先鉴权、再门禁」的 403/404 与 409 先后 | FR-F14-10 只规定门禁优先于角色权限；本契约定为任一步失败即拒，步骤顺序见 `gates.json` |
| 权限矩阵逐格 ALLOW/DENY | FR-F14-03 未给机读表（其引用的 UC「表 1」已被用例 V1.1 §2.2 的资格表替代）；按 FR-F14-03/07/15 与 §2.2 落格，见 `permissions.json.derivationNote` |
| `availableActions` 字段名、`work-item.sample.json` 字段 | 取自设计 §6.7.1 与表 6-2 的最小投影，供四域对齐；正式结构以各域契约为准 |
| `data-model.json` 的 `ownerDomain` 落点 | 按 AGENTS.md 目录归属给出的默认归属，签收时确认 |
| `422 VALIDATION_FAILED` 领域校验未通过 | 由输入域 I-05 提出、2026-12-18 确认补充：字段本身合法但业务规则校验不通过（版本重名、案号重复、发布缺项、兼任未记录、取消必备子类未确认等）用此码；字段/操作数本身不合法仍用 `422 INVALID_OPERAND` |
| 切割放行 `T03` 三条 routes 与颗粒度争议升级门槛 | 基线 FR-F3-10 只写「多轮重切仍未收敛时升级颗粒度争议，转由命题裁定者确定基准切割，不得无限循环」，设计表 3-1/3-5 允许「确认争议：待切割校验或待对齐 → 待要素标注」但未写机读条件。本契约定义（v1.2，v1.3 细化）：`PASS_DIFF_RATE` / `PASS_SINGLE_RESULT` / `PASS_PROPORTION_DISPUTE` 三条放行依据；争议升级门槛为校验轮次 ≥2 且各轮报告均超阈值并已尝试重切——轮次以两次独立、有效的已完成校验报告为准（至少一次实际重切），同一报告重复请求或幂等重放不累计，分母无效（m=0）的报告不计入；须由命题裁定者确定基准切割并留痕（升级原因、轮次、各轮报告、基准切割版本、裁定者）；未升级争议的统一版不作放行依据（NC-17）；满足门槛的争议放行有正向验收 NC-19 |
| 跨域用例 `NC-17`/`NC-18`/`NC-19` 的路径 | 设计表 6-4 未单列切割推进路由，路径按 T03 的 action `CUT_VERIFY_PASS` 命名（`POST /works/{w}/cut-verify-pass`），仅约束 T03/T04 守卫与拒绝/放行语义，具体路由由 input 域切割校验接口实现映射 |
| 零分母（m=0）失败出口（v1.3） | 设计 §7.1 与 FR-F3-11 只写「多份结果且中位分母 m=0 自动校验不通过」，未写平台状态迁移落点。本契约定义：T04 守卫覆盖 m=0（d/m 不可定义，不得以「差异率 > 阈值」数值口径比较），自动校验不通过进入 `CUT_ALIGNING` 并提示先完成切割；m=0 报告不计算差异率、不满足任何 PASS 路径、不计入 P-06 争议升级轮次（NC-18） |
| 定稿前回退三步链路由与操作映射（v1.4） | 设计表 6-4 只给通用 `POST /works/{w}/{action}`（action ∈ freeze / finalize / reopen-requests）与「返回申请号」，未列审批与执行的路由；P-04 已确认三步链（关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿）。本契约细化：`POST /works/{w}/reopen-requests`（提交，操作 `ADJUDICATE_RELATION`）、`POST .../reopen-requests/{reqId}/approve`（审批，操作 `CONFIGURE_ASSIGNMENT` 由任务创建者执行）、`POST .../reopen-requests/{reqId}/execute`（执行 T09，操作 `ADJUDICATE_PROPOSITION`）；执行前复核审批状态与原 pRev（不同 → 409 `BASE_CHANGED`，设计 §3.7.3）；审计动作 `REOPEN_REQUEST` / `APPROVE_ROLLBACK` / `UNFREEZE`（FR-F16-02） |
| 提交归集与人工确认推进路由（v1.5） | 设计表 6-4 只列 `POST /works/{w}/submissions`（生成回执）与通用 `{action}`，未写「人工确认后推进」（FR-F15-07 默认）的入口。本契约细化：`POST /works/{w}/submissions`（body 含 `draftId`，操作按草稿 `ANNOTATE_PROPOSITION` / `ANNOTATE_RELATION`；须本人草稿；首份可靠提交设 `ADJUDICATION_DRAFT`；AUTO 模式全部提交即走 T05/T07）；`POST /works/{w}/advance-confirm`（人工确认推进：待要素标注由命题裁定者确认 T05、待关系标注由关系裁定者确认 T07，操作 `ADJUDICATE_PROPOSITION` / `ADJUDICATE_RELATION`；须全部有效标注员已提交，否则 409 `STAGE_CLOSED`（NC-23）；非本裁定者 403（NC-24））；审计动作 `SUBMIT_DRAFT` / `ALL_PROPOSITION_SUBMISSIONS_IN` / `ALL_RELATION_SUBMISSIONS_IN` |
| 个人草稿可见性与已提交只读（v1.6） | FR-F4-10「同轮标注员互不可见彼此结果」与 FR-F6-12 只写原则，未写路由级行为。本契约定义：个人草稿仅所有者本人可见可写，他人访问（保存/新增关系/提交）与不存在同为 404 `NOT_VISIBLE` 不泄露存在性（NC-26）；`submitted=true` 的草稿只读，再保存或新增关系 → 409 `STAGE_CLOSED` 并报三项（NC-27/28）；对应不变量 INV-10 |
| 提交归集去重与重新冻结 pRev（v1.6） | FR-F15-03 只写「全部有效标注员均已提交」，未定义同人多份草稿的计数；设计 §3.7.3 要求回退申请记录申请时修订号、重冻结用新版本。本契约定义：提交人数按「工作项 + 轮次（关系轮绑定当前 pRev）+ 有效标注员」去重归集，补交保留提交草稿历史但不增加人数、不触发 AUTO 推进（NC-25）；T09 后由 T06 生成新稳定 pRev（sequence 单调递增、不复用 `archivedPRev`，NC-29）；`ReopenRequest.workItemRevision` 记录申请时工作项修订号；对应不变量 INV-10/INV-11 |

## 待确认（P 编号；不改基线，只登记）

| 编号 | 事项 | 结论 / 当前处理 | 状态 | 影响 |
|---|---|---|---|---|
| P-01 | 管理员/受信任管理人员在基线中承担建账号（FR-F14-09）、查审计（FR-F16-04）、全场备份恢复（UC31），但 FR-F14-01 只列 7 类角色 | **按暂定处理（2026-12-18 确认）**：不设为第 8 个业务角色；按运维/系统权限单列，不计入标注权限矩阵。若日后要设角色，须改 FR-F14-01 与 `permissions.json`/`roles.json` | 暂定（已确认） | `roles.json` R-ROLE-05、`permissions.json` |
| P-02 | 教学侧 T/Q/S/L/D/A/B/V/F 对象级权限矩阵不在本契约 v1 内 | `permissions.json.teaching` 只给教师/学生角色级范围，细则按领域补齐：**甲**维护统一权限矩阵与公共授权口径；**乙**补 F10/F11 的发布、标准及作答权限；**丙**补 F12/F13 的比对、评价及学情权限；**丁**补 F9 的学习入口权限；跨对象规则统一复核，细粒度授权按用例 V1.1 §2.2 校验实际对象、授予依据及状态 | 已确认（丙 2026-12-19） | F9–F13 |
| P-03 | 定稿前回退/解冻后目标状态：设计 §3.7.3 写「主状态放回待命题裁定」；SR-F15-08 只写出口「待复核」；FR-F15-10 又把「待复核」列为非正常态 | **已确认（2026-12-18）**：T09 目标 = `PENDING_PROPOSITION_ADJUDICATION`（待命题裁定）+ 子标记 `PROPOSITION_REVISION_FLAG`；关系迁移后受影响关系置 `PENDING_REVIEW`（待复核，不占据主状态） | 已确认 | `states.json` T09、F5/F7/F15 |
| P-04 | 解冻审批链：FR-F15-12 写「由裁定者解冻命题」；设计表 3-1 与 FR-F7-12 写「关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿」 | **已确认（2026-12-18）**：按三步链执行——关系裁定者申请 → 任务创建者审批 → 命题裁定者建立新稿；SRS FR-F15-12 的「由裁定者解冻」为概括表述，不另设单人直解通道 | 已确认 | `gates.json` U1、`states.json` T09 |
| P-05 | FR-F15-10 把「裁定中」列为非正常态，但 FR-F15-01 的 8 状态无此值 | **已确认（2026-12-19）**：以子标记 `ADJUDICATION_DRAFT`（裁定草稿）表达，保留 8 个主状态（设计 §3.7.1）；v1.1 补齐 appliesToStates = 待要素标注 / 待命题裁定 / 待关系标注 / 待关系裁定（首份可靠提交即可起草）；若要独立状态须改 FR-F15-01 的 8 状态封闭枚举 | 已确认（丙 2026-12-19） | `states.json` subFlags、T05/T07 |
| P-06 | 切割放行跨域口径：丙 2026-12-19 复核 01e91a0 时指出，平台 T03 允许「多轮重切仍超阈值升级颗粒度争议，由命题裁定者确认基准切割」后从 `CUT_ALIGNING` 直接进入待要素标注，而 input v1.1 的 `gateAuthority` 写放行只看 SRS 差异率、`UNIFIED_BY_ADJUDICATOR` 不是放行出口 → 平台已放行、输入域仍阻断；且若争议确认后仍要求 ≤ 阈值将无限循环 | **已按基线裁定（2026-12-19）**：回查设计表 3-1（「超阈值进入待对齐，可重切或升级争议，由命题裁定者确认基准……满足条件才开放要素标注」）、表 3-5（「通过切割或确认争议：待切割校验或待对齐进入待要素标注」）与 FR-F3-10（「不得无限循环」），保留 `CUT_ALIGNING → PENDING_ELEMENT_ANNOTATION` 路径，但收紧为仅 `routes.PASS_PROPORTION_DISPUTE`（正式升级颗粒度争议 + 命题裁定者确定基准切割并留痕）可用；未升级争议时裁定者的统一版仅作对齐/重切基准，差异率超阈值不放行（NC-17）。input v1.2 的 `gateAuthority`、`PROPORTION_DISPUTE`、`UNIFIED_BY_ADJUDICATOR`、`proportionDisputeRule` 同步同一口径；两域不得单侧再改 | **v1.2 已复核通过（丙 2026-12-19，同意 P-06 口径）；乙 2026-12-19 确认、丁 2026-12-19 签收 input v1.2 时同意；v1.3 补 T04 m=0 失败出口（NC-18）、轮次细化（两次独立有效报告、幂等重放不累计、m=0 报告不计入）与配对正向验收 NC-19，已复核通过（丙 2026-12-19）；input 侧同步归乙** | `states.json` T03/`routes`/T04、`negative-cases.json` NC-17/18/19、input `cut-consistency.json` |

## 签收记录

| 域（owner） | 版本 | 起草 | 签收人 | 签收日期 | 结论 / 备注 |
|---|---|---|---|---|---|
| platform/（甲） | v1 → v1.6 | 甲（何亚伦） | 丙（修源） | 2026-12-19 | 已签收 v1（丙 2026-12-19，issue #2；P-02、P-05 已确认）；v1.1 复核通过（丙 2026-12-19：判定顺序、ADJUDICATION_DRAFT、NC-15/16、16 条用例静态核对一致）；v1.2 复核通过（丙 2026-12-19：T03 三条 routes、NC-17、P-06 口径；附轮次细化与 T04 m=0 建议）；v1.3 复核通过（丙 2026-12-19：T04/T03、NC-18/19、P-06 记录一致，19 条机读用例静态核对通过）；**v1.4/v1.5 复核认可（丙 2026-12-19：回退三步链路由、审计筛选、T05/T07 AUTO/MANUAL、NC-20~24 一致），并提两条实现意见（提交去重 + 草稿可见性/只读；重冻结新 pRev + 申请修订号）；v1.6 据此补契约与 NC-25~29（29 条），待丙复核** |
| input/（乙） | v1 → v1.2 | 甲（何亚伦） | 丁（王贵晨） | 2026-12-19 | **已签收 v1.2（丁 2026-12-19，issue #2）**：原 5 项异议均已解决；同意 I-04（按文书类型必填 + caseNo 统一主键）、I-06（关系轮人员可暂缺、冻结前补齐）、I-07（未绑定/已绑定覆盖分层）；同意 P-06 三条路径跨域口径；附议 T04 m=0 作为后续完善项。签收后归乙独占 |
| proposition/（丙） | v1 → v1.1 | 甲（何亚伦） | 甲（何亚伦） | 2026-12-19 | 已认领（丙 2026-12-19）；Q-01~Q-04 已确认；**v1.1（Q-05：单维可比有效权重归一为 1、两维均不可比 overallRate=null、8 算例）已由甲 2026-12-19 复核通过并合并 PR #3（`c1b59e6`）** |
| relation-render/（丁） | v1 | 甲（何亚伦） | 乙（徐凡） | 2026-12-19 | 已签收（乙）：核对 v1 与 19 条用例无异议；同意 RR-01~RR-03、D-04 按 v1（issue #2） |

## 变更记录

| 版本 | 日期 | 修改人 | 变更 | 影响 FR / UC |
|---|---|---|---|---|
| v1 | 2026-12-18 | 甲（何亚伦） | 首版：7 角色 / 11 操作矩阵 / 8 状态 + 9 迁移 / 2 门禁 / 只读锁 / 判定顺序 / 错误码 / 请求头 / 审计与迁移 Schema / 两库隔离 / 数据模型 / 14 条用例 | F14–F16、F2、F3、F5、F7、IF-UI-05、QR-06/07/12、IF-SW-05 |
| v1 修订 | 2026-12-18 | 甲（何亚伦） | 按确认更新待确认项：P-01 管理员按暂定处理（不设第 8 角色）；P-03 回退/解冻后主状态 = 待命题裁定；P-04 解冻按三步链。同步 roles/states/gates/permissions 的 resolvedQuestions | P-01/P-03/P-04 |
| v1 修订 | 2026-12-18 | 甲（何亚伦） | 按输入域 I-05 补充错误码 `422 VALIDATION_FAILED`（领域校验未通过）；输入域 17 条用例中 9 条由 `INVALID_OPERAND` 改为该码 | QR-12、IF-UI-05 |
| v1.1 | 2026-12-19 | 甲（何亚伦） | 按丙 2026-12-19 签收意见修订：① `gates.json` decisionOrder 由 6 步改 7 步——认证 → 可见性（含回执读取资格）→ **幂等回执查询**（缺键 400 `IDEMPOTENCY_KEY_REQUIRED`；同键同摘要直接重放原回执，不再进入后续步骤；异摘要 409 `KEY_REUSED`）→ 写权限 403 → 状态门禁 409 → 版本（缺 If-Match 428 / 过期 412 / 基准 409）→ 载荷（422/413，补 422 `VALIDATION_FAILED`）；依据设计 §6.7.2、UC17 5d、NC-14、NC-P-07。② `states.json`：`ADJUDICATION_DRAFT` 的 appliesToStates 补 `PENDING_ELEMENT_ANNOTATION`、`PENDING_RELATION_ANNOTATION`（首份可靠提交即可起草，主状态不变）；`negative-cases.json` 增 NC-15、NC-16（首份提交后未全员不得冻结 / 定稿，BR04、UC17 1a、UC09 1a），共 16 条。③ P-02、P-05 标记已确认。全部平台 JSON 的 contractVersion 升 v1.1 | FR-F2-10、FR-F15-03/09、FR-F5-07/08、FR-F7-08、F14、F15；UC17 1a/5a/5d、UC09 1a/5a；设计 §6.7.2、§3.7.1 |
| v1.2 | 2026-12-19 | 甲（何亚伦） | 按丙 2026-12-19 复核 01e91a0 提出的 T03 跨域冲突修订（P-06）：① `states.json` T03 由三条混合守卫改为结构化 `routes`（`PASS_DIFF_RATE` / `PASS_SINGLE_RESULT` / `PASS_PROPORTION_DISPUTE`）：保留 `CUT_ALIGNING → PENDING_ELEMENT_ANNOTATION`（设计表 3-5「确认争议」、FR-F3-10），但仅限差异率超标且多轮重切（校验轮次 ≥2）仍未收敛、正式升级颗粒度争议且命题裁定者确定基准切割并留痕；未升级争议时裁定者按四项原则确定的统一版（UNIFIED_BY_ADJUDICATOR）仅为对齐/重切基准，差异率超阈值不得从 `CUT_ALIGNING` 放行；争议出口不得再以重新校验无限循环。`CUT_ALIGNING` 含义与 stateMachineRules 同步；登记 P-06。② `negative-cases.json` 增 NC-17（跨域守卫：差异率仍超阈值且未升级争议，裁定者确认统一版后请求进入要素标注 → 409 `STAGE_CLOSED`，主状态保持 `CUT_ALIGNING`），共 17 条。③ 同批修订 `contracts/input/cut-consistency.json` v1.2（甲代起草，input 尚未签收）：`gateAuthority` 改两类合法依据（常规差异率 / FR-F3-10 争议出口）、`PROPORTION_DISPUTE` 明确升级条件与放行效果、`UNIFIED_BY_ADJUDICATOR` 补非放行说明、新增 `proportionDisputeRule`；全部 platform / input JSON 的 contractVersion 升 v1.2 | FR-F3-09/10/11、FR-F15-02；设计表 3-1/3-5、§3.2、§7.1、§10.4.2 |
| v1.3 | 2026-12-19 | 甲（何亚伦） | 按丙 2026-12-19 复核 v1.2 的建议（乙、丁附议）修订：① `states.json` T04 补 m=0 零分母失败出口（多份有效切割且中位分母 m=0 时 d/m 不可定义，自动校验不通过进入 `CUT_ALIGNING`、提示先完成切割，不得以「差异率 > 阈值」数值口径比较、不放行，报告标注中位分母为 0）；② T03 守卫 / `routes.PASS_PROPORTION_DISPUTE` / stateMachineRules 细化升级轮次口径：校验轮次 ≥2 以两次独立、有效的已完成校验报告为准（至少一次实际重切、各轮均超阈值），同一报告重复请求或幂等重放不累计轮次，m=0 报告不计入升级轮次；③ `negative-cases.json` 增 NC-18（m=0 请求校验通过 → 409 `STAGE_CLOSED`，主状态保持 `CUT_VERIFYING`，随后按 T04 进入待对齐）与 NC-19（与 NC-17 配对的正向验收：满足门槛 + 正式升级 + 确认有效基准 → 200 进入 `PENDING_ELEMENT_ANNOTATION`，统一版与依据可追溯），共 19 条；P-06 状态更新（v1.2 已复核通过）；全部 platform JSON 升 v1.3。input 侧「两次独立有效报告」与「m=0 报告不计入轮次」的同步修订归乙（input owner）在 input 域 PR 中完成 | FR-F3-09/10/11；设计表 3-1/3-5、§7.1；UC05 |
| v1.4 | 2026-12-19 | 甲（何亚伦） | 补定稿前回退三步链（U1/T09、P-04）的可执行契约：① `api-conventions.json` `pathsInScope` 增三条路由——`POST /works/{w}/reopen-requests`（关系裁定者提交，记原因、目标工作项、原 pRev、影响预览，返回申请号，不改主状态）、`POST .../reopen-requests/{reqId}/approve`（任务创建者审批，只对原 pRev 与该申请有效）、`POST .../reopen-requests/{reqId}/execute`（命题裁定者建立新稿，执行 T09）；`GET /audit-events` 沿用并明确筛选字段 actor / objectId / action / from / to（UTC ISO-8601，from 含 to 不含）。② `negative-cases.json` 增 NC-20（已定稿后申请回退 → 409 `STAGE_CLOSED`，FR-F7-11、设计 §3.7.3）、NC-21（未审批即执行回退 → 409 `STAGE_CLOSED`，主状态保持待关系标注）、NC-22（审批后基准已变 → 409 `BASE_CHANGED`，审批失效），共 22 条。③ 契约约定表增「定稿前回退三步链路由与操作映射」；速查增第 8 条；全部 platform JSON 升 v1.4。实现：`ReopenRequest` 模型、三步命令、审计时间字段与筛选查询；测试：`PlatformReopenFlowTest`（三步链 + 角色限制）、`PlatformAuditQueryTest`、契约用例 22 条全绿 | FR-F7-11/12、FR-F15-12、FR-F16-02/04；设计表 3-1、表 6-4、§3.7.3；UC09/UC21 |
| v1.5 | 2026-12-19 | 甲（何亚伦） | 补个人草稿提交归集与轮次推进（T05/T07、FR-F15-03/07、BR04）的可执行契约：① `api-conventions.json` `pathsInScope` 明确 `POST /works/{w}/submissions`（body 含 `draftId`；首份可靠提交设 `ADJUDICATION_DRAFT`；AUTO 全部提交即走 T05/T07；MANUAL 等待人工确认）并新增 `POST /works/{w}/advance-confirm`（人工确认推进：待要素标注由命题裁定者确认 T05、待关系标注由关系裁定者确认 T07；须全部有效标注员已提交）；② `states.json` T05/T07 增 `note` 说明触发方式；③ `negative-cases.json` 增 NC-23（命题轮未全部提交时请求人工确认推进 → 409 `STAGE_CLOSED`，主状态保持待要素标注）、NC-24（命题标注员尝试确认推进 → 403 `SCOPE_DENIED`，兼任不扩权），共 24 条；④ 契约约定表增「提交归集与人工确认推进路由」；速查增第 9 条；全部 platform JSON 升 v1.5。实现：`WorkItem.advanceMode`、`POST /works/{w}/submissions`、`POST /works/{w}/advance-confirm`；测试：`PlatformSubmissionFlowTest`（AUTO 自动推进 + 幂等重放、MANUAL 人工确认、关系轮 T07）、契约用例 24 条全绿 | FR-F15-03/07、BR04；设计 §2.5、表 3-5、表 6-4；UC17 1a、UC09 1a |
| v1.6 | 2026-12-19 | 甲（何亚伦） | 按丙 2026-12-19 复核 v1.4/v1.5 提出的两条实现意见修订：① **提交归集按有效标注员去重**：`api-conventions.json` 明确 `submissions` 只可本人草稿、按「工作项 + 轮次（关系轮绑当前 pRev）+ 有效标注员」归集最新可靠提交，同一标注员多份草稿/不同幂等键只计 1 人、补交保留提交草稿历史不增加人数、不触发 AUTO 推进；个人草稿保存/新增关系/提交仅所有者本人可见可写（他人访问 → 404 `NOT_VISIBLE` 不泄露存在性），已提交（`submitted=true`）草稿只读（再写 → 409 `STAGE_CLOSED`）；`states.json` T05/T07 守卫与 note 同步；`negative-cases.json` 增 **NC-25**（同人第二份草稿提交后仍 1/2、AUTO 不推进，kind=DEDUPE）、**NC-26**（他人草稿 404）、**NC-27**（已提交命题草稿再保存 409）、**NC-28**（已提交关系草稿再新增关系 409）。② **T09 后重新冻结生成新 pRev**：`states.json` T06/T09 明确每次冻结新稳定 pRev（sequence 递增、不复用 `archivedPRev`）、旧 pRev 保留历史、关系轮提交随 pRev 重新归集；回退申请记录申请提交时 `workItemRevision`（设计 §3.7.3）；`negative-cases.json` 增 **NC-29**（T09 后重新冻结 pRev ≠ 旧 P-03、sequence 2，kind=REFREEZE），共 **29 条**。③ `data-model.json` 增 INV-10/INV-11；契约约定表增两行；速查第 8/9 条更新；全部 platform JSON 升 v1.6。实现与测试见 `features/platform/README.md`（platform 43 条全绿） | FR-F4-10、FR-F6-12、FR-F15-03/07、FR-F5-11；设计 §3.7.3、§6.7.2；UC12/18；INV-10/11 |
