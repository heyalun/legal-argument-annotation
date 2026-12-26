# 法律论证标注与教学支持系统

《软件工程（二）》课程项目。对裁判文书「裁判理由」部分做法律论证结构化标注（命题类型 + 关系类型）与论证图示，支持多人独立标注、分轮裁定、结果导出；另含教学支持模式。

> **动手前先读**：`AGENTS.md`（规则）→ `STATUS.md`（当前阶段、每人下一步、顺序）→ 你域的 `features/<域>/README.md` 与 `contracts/<域>/README.md`。

## 远程仓库

- 地址：<https://github.com/heyalun/legal-argument-annotation.git>（**公开库**，默认分支 `main`；可直接 clone，要推送需被加为 Collaborator，走 HTTPS + PAT，不配 SSH，用 NO_REPLY 邮箱提交）
- 克隆：`git clone https://github.com/heyalun/legal-argument-annotation.git`；已有本地仓库的补一条远程即可：`git remote add origin https://github.com/heyalun/legal-argument-annotation.git`
- 本机 git 走 HTTPS 若报 `CRYPT_E_NO_REVOCATION_CHECK`，改用 openssl 后端并指系统根证书 PEM；提交邮箱统一用 noreply 地址，PAT 不要写进 `.git/config` 或提交。

## 基线文档（以仓库根目录这四份为准）

| 文档 | 文件 | 版本 / 规模 |
|---|---|---|
| 软件需求规格说明 v4.0（需求唯一来源，编号 `FR-Fn-*`） | `法律论证标注与教学支持系统_软件需求规格说明.docx`（PDF 预览：`原型/法律论证标注与教学支持系统_软件需求规格说明_v4.0.pdf`） | 16 特性 / 245 条需求（183 FR + 19 IF + 12 PR + 10 CR + 12 QR + 9 OR）；附录 A/B 体系定义、附录 C 待确认 Q1–Q20、附录 D 数据字典、附录 E 追溯 |
| 完整设计文档 V5.0 | `法律论证标注与教学支持系统_完整设计文档.pdf` | 47 页；模块边界、稳定 ID（U/P/R）与版本（gRev/dRev/pRev/rRev、FinalSnapshot）、`/api/v1` 合同、ADR-01~03、技术基线 TypeScript + Java + PostgreSQL + SVG |
| 完整用例文档 V1.1 整合版 | `法律论证标注与教学支持系统_完整用例文档.docx` | 31 个用例（UC01–UC32，UC13 缺号）、角色权限矩阵、六阶段可见条件、BR01–BR13、§8 验收走查 |
| 标注指南 v1.2 修订版（语义唯一准绳，GR-1；旧版 PDF 已废止） | `v1.2 中文裁判文书说理部分法律论证结构标注与图示指南（修订版）.docx` | 六类非命题 IS / AS / SS / JG / JD / Non-O；命题 SF/GF/SM/SM-C/GM-L/I/U/M/O；五类关系 S/A/J/M/I 与嵌套；图示符号；颗粒度（句号 + 分号初切、句内逗号分子句）；一致性控制（双人 80% → 裁定者统一） |
| 四人分工方案 V2.0（2026-12-18，面向 vibe coding） | `法律论证标注与教学支持系统_四人分工方案.docx` | 分工按「语义域 + 独占契约文件 + 交叉签收」 |
| 高保真原型 v3.0（交互参照，非需求来源） | `原型/裁判文书论证结构标注系统_高保真原型_v3.0.html` | — |

> `原型/` 目录下另有旧版副本与历史过程稿，仅作留存；与根目录四份基线冲突时，一律以根目录四份基线为准。

## 四份基线在分工与仓库里的落点

| 基线文档 | 在分工里怎么用 | 仓库落点 |
|---|---|---|
| 软件需求规格说明 v4.0 | 需求唯一来源：契约文件逐条标 `FR-Fn-*`；签收用例从 FR 与附录写；甲 F14–F16、乙 F1–F3 + F10/F11、丙 F4/F5 + F12/F13、丁 F6–F8 + F9 | `contracts/*/` 条款来源列；交叉签收用例 |
| 完整设计文档 V5.0 | 骨架、技术栈与接口的母版：模块边界（Preparation / Annotation / Output / Teaching / Identity·Infrastructure + 共享 `argument-core`）、数据模式、`/api/v1/annotation` 与 `/api/v1/teaching`、ADR-01~03 | `AGENTS.md` 技术栈与目录；`contracts/platform/`、`contracts/proposition/`、`contracts/relation-render/`；不得另起一套 |
| 完整用例文档 V1.1 | 黑盒验收依据：按 UC 步骤与 §8 走查；权限矩阵落进平台契约；教学侧按 UC14–UC29 验收 | 交叉签收用例；`contracts/platform/` 权限矩阵 |
| 标注指南 v1.2 修订版 | 语义源头：六类非命题与命题标签字典、关系文法、图示样式、切分与颗粒度规则（句号 + 分号初切）；代码与 AI 不得自造编码（如 GM-C） | `contracts/input/`、`contracts/proposition/`、`contracts/relation-render/` |

基线之间已知的差异（不擅自裁决，统一登记在 `contracts/README.md` 的「基线差异与待确认」一节）：

- 用例编号两套：SRS v4.0 附录 E 按 23 个用例编号，完整用例文档 V1.1 为 31 个（UC01–UC32）；跨引走设计文档 §10.2 与附录 B，不混引。
- 非命题要素：**已按新版指南 v1.2 定案为六类** IS / AS / SS / JG / JD / Non-O（旧版指南与 SRS 附录 A 的 IS / Non 已过时）；按 GR-1 以指南为准，SRS 附录 A 待同步修订。
- 指南版本号：新版指南封面即 v1.2，旧版 PDF 废止；`gRev` 一律按 v1.2 记，不再要求创建者补录确认。
- 指南 v1.2 切分新口径：初切以句号 + 分号为单位、句号 / 分号内以逗号分子句（非论证成分一般按句号，判决依据、态度声明除外）；双人一致性超过 80% 后由裁定者按四项原则（一致遵循 / 不一致择一 / 遗漏补充 / 明显违背纠正）定统一切分版；与 SRS 10% 差异率阈值按设计文档 §7.1 并行留存。
- 导出格式：SRS 基线为 CSV / JSON / SVG / PNG / PDF；用例文档另提 JPG、XLSX；设计文档 §10.2 记为待确认——基线按 SRS 五种，另两种不阻断。

## 分工（面向全员 vibe coding：按决策权 + 验收权分）

全员用 AI 做 vibe coding，生成代码的成本趋近于零；真正稀缺的是「什么算对」的判定权、全系统唯一一份契约、能自动判对错的金标准与验收、能推导规则并现场改对的人。因此分工不按工作量、也不按特性编号，而按「**语义域 + 独占规则文件 + 交叉签收**」：代码由谁（哪个 AI）生成不重要，每位 owner 对自己领域的判定口径与验收负责。详见分工方案 V2.0。

### 四人分工总览（标注系统 + 教学支持系统）

| 成员 | 领域问题（定义「什么算对」） | 独占契约（`contracts/`，AI 只读） | 金标准与验收（本人产出） | 签收人 |
|---|---|---|---|---|
| 甲（何亚伦） | 状态 × 角色 × 操作：谁能做什么、何时锁死；两库隔离与可交付环境 | `contracts/platform/`：数据模型与类型、7 类角色权限矩阵、任务状态机与两处门禁规则表、审计事件表、两库隔离约定 | 权限 / 门禁自动化测试（错阶段 403、冻结后写被拒等负向用例）、两库隔离用例、全链路空壳骨架 + 一键环境 + 8 步冒烟基线 | 丙 |
| 乙（徐凡） | 原始材料如何变成可标注的输入：指南、标签字典、裁判理由抽取、切分、任务 | `contracts/input/`：指南三章节结构、标签字典（六类非命题 IS/AS/SS/JG/JD/Non-O + 命题类型）、裁判理由抽取范围、切分输出结构（句号 + 分号初切）、任务配置与分配规则 | 2 份去敏演示文书 + 金标准切分、编码冲突 / 解析降级 / 切分差异用例、一份已冻结命题集样例 JSON | 丁 |
| 丙（修源） | 多份独立标注如何收敛成一份可信结论：命题、比对、裁定、冻结 | `contracts/proposition/`：命题结构与标签枚举引用、比对判定表（命题三类 / 关系三类 / 教学四类差异）、冻结校验清单与版本、一致率口径（6:4 可配） | 双人标注 → 比对 → 裁定 → 冻结全流程用例、冻结后只读负向用例、漏标 / 多标与一致率用例 | 甲 |
| 丁（王贵晨） | 结论如何变成结构正确、可交换的图：关系、嵌套、布局、导出 | `contracts/relation-render/`：五类关系与嵌套文法、渲染输入 JSON Schema、布局规则、导出字段与命名规范 | 嵌套 / 多对一 / 悬空边结构校验用例、导出 SVG / PNG / PDF / CSV / JSON 可打开、三版本号齐全且字段对齐、F9 四入口一致 | 乙 |

**教学支持（F9–F13）不单独立域**：同一套系统换一个库、换一组角色（教师、学生）、加一份标准标注快照；归属仍是甲（教师 / 学生角色与两库隔离）、乙（F10 发布练习与标准标注、F11 领取与作答）、丙（F12 提交与标准比对、F13 差异讲解与学情）、丁（F9 论证框架与图例学习）。交付形态是「配置 + 数据包 + 复用 F4 / F5 / F8 的薄页面」，不新造引擎。

四条原则：

1. 每人一条端到端语义域（不按「前端 / 后端」切）：页面、接口、数据库都归自己，AI 的「改—跑—看」闭环完整留在一个人手里。
2. 权限、状态机、两处门禁由甲作为唯一规则源；契约文件只有 owner 能改，其他人及其 AI 只读引用。
3. 教学支持不另立标准：学生作答复用 F4 编辑器、比对复用 F5、图示复用 F8 排版；里程碑上排在主流程跑通之后（第 13–15 周，引擎可用即可提前）。
4. 交叉签收：实现与验收分离，甲与丙互签、乙与丁互签；签收人按 SRS、用例文档与标注指南写黑盒用例，不看实现与提示词。

## vibe coding 协作机制（五条）

1. **端到端空壳骨架先行**：第 1 周先把「登录 → 建任务 → 切分 → 命题 → 比对 → 冻结 → 关系 → 出图 → 导出」做成假数据可点通的骨架；技术栈（设计 V5.0 §2.4：TypeScript 前端 + Java Web 后端 + PostgreSQL + SVG 渲染，单制品部署）、目录归属、组件库、运行与测试命令、禁区写进根目录 `AGENTS.md`，所有人的 AI 读同一份。四份基线文档 + `contracts/` 是 AI 的唯一规格输入，提示词里禁止让 AI 自造标签编码或字段。
2. **契约只读分发**：`contracts/` 下设 platform / input / proposition / relation-render 四个子目录，每域 owner 独占修改权；共享内核（路由、认证、数据库迁移）只有甲能合并。
3. **交叉签收**：甲与丙互签、乙与丁互签；关键不变量必须有负向用例——冻结后只读、嵌套括号配对、漏标 / 多标口径、导出字段对齐与三版本号齐全。
4. **人的责任是「能推导 + 现场改规则」**：不要求逐行读懂 AI 代码；但每位 owner 要能在 5 分钟内口述本域判定规则，并现场让 AI 改一条规则且全套验收仍绿。
5. **验收即交付**：不拿人肉演示当验收，关键路径（冻结、定稿、比对、导出）各有自动化测试，合并流水线常开。

## 协作方式

- `main` 分支不直接改：从 `main` 切自己的分支，例如 `feat/F5-freeze`、`fix/F4-seq`；做完提 PR，至少 1 人看过再合。
- 提交信息写清模块，例如 `feat(F4): 命题列表自动编号`、`fix(F1): 修复 PDF 抽取失败`。
- 目录归属：每域一个纵向切片 `features/<域>/`（`platform` 甲、`input` 乙、`proposition` 丙、`relation-render` 丁），域内后端 Java 模块归对应 owner；设计 V5.0 §2.3 的模块职责落进对应切片（input=Preparation、proposition=Annotation、relation-render=Output、platform=Identity·Infrastructure + 公共支撑），共享规则在 `argument-core`；前端页面在 `frontend/src/features/<域>/`；`contracts/` 按域归属；AI 只在自己目录生成代码。工程结构见文末「工程骨架与本地启动」。
- API 按设计 V5.0 §6.4：前缀 `/api/v1`，正式 `/annotation`、教学 `/teaching`；变更请求带 `Idempotency-Key`，编辑与门禁命令带 `If-Match`。
- 契约文件（`contracts/`）改动必须有 reviewer 同意并跑契约测试；接口、字段、判定口径先改契约再改实现。
- 每个特性开一条 Issue（标题 `[F4] 命题标注`），Assignee 填负责人；Projects 看板按「待办 / 进行中 / 完成」拖。
- 不要把 token、密码、`.env`、`node_modules/`、构建产物、截图提交上来（`.gitignore` 已配好）。
- 每周碰一次：各自进度、卡点、契约变更。

## 工程骨架与本地启动（`feat/skeleton`，2026-12-19）

技术栈：Java 21（Spring Boot 3.5.16，唯一可执行制品）+ TypeScript（React + Vite，SVG 论证图渲染）+ PostgreSQL 16（`compose.yaml` 两套独立实例）。Maven 由 `mvnw` / `mvnw.cmd` 自举（Maven 3.9.16），本机无需预装 Maven。

| 路径 | 内容 | owner |
|---|---|---|
| `pom.xml`、`mvnw`、`mvnw.cmd`、`.mvn/` | 聚合 POM 与 Maven Wrapper | 甲 |
| `argument-core/` | 共享规则纯计算（`TextInterval` 等值对象），无 Spring / HTTP / SQL 依赖 | 甲（共享内核，改动由甲合并） |
| `features/platform/` | 唯一可执行模块 `PlatformApplication`：`GET /api/v1/health`、正式登录与会话认证（`/api/v1/auth/login|logout|me`，默认强制 Bearer 会话）、`X-Correlation-Id` 过滤器、统一错误外壳（构建时读入 `contracts/platform/errors.json`，不手抄枚举）、`db/migration/`（两库迁移与运行态持久化） | 甲 |
| `features/input/` `features/proposition/` `features/relation-render/` | 各自域的空模块（`package-info.java` + README） | 乙 / 丙 / 丁 |
| `frontend/` | React + Vite + TS 平台端页面：正式登录页（`#/login`）与会话失效回登录、哈希路由（任务 / 工作项 / 通知 / 审计 / 账号 / 备份 / 各域页面与教学支持）+ `Authorization: Bearer` 与幂等头封装；域页面放 `frontend/src/features/<域>/` | 各域 |
| `compose.yaml`、`.env.example` | PostgreSQL 两实例：`db-formal` 5432 / `db-teaching` 5433，各自独立卷与口令 | 甲 |

启动（开发模式：前后端分离热更新）：

```bash
# 后端（8080）
./mvnw -B package        # Windows cmd/PowerShell 用 mvnw.cmd -B package
java -jar features/platform/target/platform-0.1.0-SNAPSHOT.jar
# 联调演示（可选）：加 --la.demo.seed-actors=true 预置演示主体及默认口令（默认不生效）：
# u_creator（含 AUDIT_READ）、u_ann1/u_ann2/u_adj、u_rel1/u_rel2/u_rel_adj、u_teacher、u_student、u_admin
# 默认演示口令 Demo@1234（可用 --la.demo.default-password=... 覆盖）；正式引导管理员用环境变量
# LA_AUTH_BOOTSTRAP_ADMIN_ID / LA_AUTH_BOOTSTRAP_ADMIN_PASSWORD 指定（首次启动创建 ACCOUNT_MANAGE 管理员）

# 前端开发（5173，/api 代理到 8080）
cd frontend && npm install && npm run dev

# 数据库（可选；配置本侧数据库后启用迁移与运行态持久化，需 Docker Desktop）
cp .env.example .env     # 修改两个口令
docker compose up -d
```

一键本地运行（单 jar，前端静态页已打进制品，只需访问 8080）：

- 前置：JDK 21 + Node.js 22（首次运行需联网拉取 Maven / npm 依赖），不需要数据库。
- Windows：双击 `start.cmd`（或命令行执行 `start.cmd`）；macOS / Linux / Git Bash：`bash start.sh`。
- 脚本依次构建前端 `frontend/dist` → `mvn -Pwith-frontend package` → `java -jar --la.demo.seed-actors=true` 启动并打开 <http://localhost:8080>（浏览器进入 `#/login`）；已构建过可加 `--skip-build` 跳过构建。
- 本地演示账号：`u_creator`（任务创建者，兼 `AUDIT_READ`）、`u_admin`（兼 `ACCOUNT_MANAGE`）、`u_ann1`/`u_ann2`/`u_adj`、`u_rel1`/`u_rel2`/`u_rel_adj`、`u_teacher`、`u_student`，默认口令 `Demo@1234`；正式环境不要使用演示口令。
- 等价手工命令：

```bash
cd frontend && npm ci && npm run build && cd ..
bash mvnw -B -DskipTests package -Pwith-frontend   # Windows 用 mvnw.cmd ... -Pwith-frontend
java -jar features/platform/target/platform-0.1.0-SNAPSHOT.jar
```

持续集成（仅测试与构建，不含部署）：`.github/workflows/ci.yml` 在 PR 与 `main` push 时执行 `bash mvnw -B test`（全模块测试，含各域契约测试）、前端 `npm ci && npm run build`，以及 `-Pwith-frontend` 单 jar 的首页与 `/api/v1/health` 冒烟（public 仓库 GitHub-hosted runner 免费）。

健康检查：`/api/v1/health` 返回 `authentication=SESSION`（正式登录会话，`POST /api/v1/auth/login` 签发 Bearer 令牌；服务默认拒绝裸 `X-Actor-Id`，仅在显式 `la.auth.allow-legacy-actor-header=true` 时兼容旧调试头）、`formalDatabase`/`teachingDatabase`（按本侧数据库配置与迁移结果返回 `CONNECTED` 或 `NOT_CONFIGURED`，跨侧始终 `NOT_CONFIGURED`）、`jobQueue=IN_PROCESS`、`isolation=OK:<side>`、`deploymentSide`；`X-Correlation-Id` 必回且与错误体 `correlationId` 一致；错误外壳 `{"error":{"code","message","correlationId","details"}}`（404 `NOT_VISIBLE` / 405 `METHOD_NOT_ALLOWED` / 500 `INTERNAL_ERROR`）；`HealthSmokeTest` 4 条冒烟（`./mvnw test`）。

当前状态（2026-12-26）：平台域与各域主流程页面、教学支持链路、正式登录与会话认证（`/api/v1/auth/login|logout|me`、前端 `#/login` 登录页、账号停用/重设口令即时吊销会话）已接入真实路由与实现；正式库/教学库 PostgreSQL 隔离与运行态持久化、账号管理、整场备份恢复、导出与教学 F9–F13 已落地。具体验收状态、测试计数与后续事项以 `STATUS.md` 为准。
