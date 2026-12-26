# F9 接线与契约追加建议（#62、#122，待签收）

丁域新增[学习契约草案](../../contracts/relation-render/learning.json)，待乙签收及甲接线。字段草案见 LearningService 的 Java record 与 LearningPage 的同名类型，禁止客户端上传主体、角色、班级或授权。以下均在 /api/v1/teaching/learning 下，适配器解包平台响应后传给页面。

| 方法与路径 | 参数 | 服务与返回 |
|---|---|---|
| GET entries | gRev | entries(gRev) → Entries，entries 为可见入口，availableActions 中 GET 仅阅读，PUT 仅本人进度 |
| GET examples | gRev、可选 typeCode | examples → Summary[]，count 为要素数或该类型次数 |
| GET search | gRev、q | search → Summary[]，仅匹配授权标题或理由，count 为文内要素总数 |
| GET examples/{exampleId} | gRev | detail → Example，含同版说理、标注与丁域生成的静态 SVG |
| GET examples/{exampleId}/occurrences | gRev、typeCode | occurrences → Occurrences，局部 UTF-16 半开区间按起点、终点、ID 排序 |
| GET progress | gRev | progress → Progress[]，本人有效记录按更新时间升序 |
| PUT progress | Progress、Idempotency-Key | save → 204，记录入口及可选版本和位置 |

甲在 TEACHING 部署中注入 Teaching.transaction，每次请求从认证会话与教学库同一事务构造 View。无登录 principal 为空，无有效指南读取权 binding 返回 null。examplesAllowed 表示可查询示例目录（允许空集），不授予具体对象。effectiveGrants 只含有效、未撤销、未过期的本人对象授予，班级授予须带 classId 和实际主体，activeClasses 仅本人有效班级。仅显式个人授予允许 classId 为空。教师兼任同样处理。published 仅读本次候选授予对应的当前已发布教学快照，不取正式库，不把练习公开状态当授予。版本键必须全等，standardSetId 对应 set_rev，sRev 对应 s_rev。版本键包含 docId、dRev。每个要素必须携带局部引文 UTF-8 字节的 64 位小写 SHA-256 quoteHash，详情和逐处命中须一致。初次读取不写入进度。乙交付已局部化 cRev 及 reasoningRange，禁止再次扣减。SVG 用无变换的丁域图，data-origin 绑定要素 ID。

甲将 Denied.status 与 getMessage() 映射为平台错误。401 先于不可见 404，本人进度写权限不足 403。内容写删拒绝 405，拒绝额外主体字段，响应禁止缓存。saveOwn 按本人及幂等键去重、记录服务端时间并在提交前复核授予。最小调用为 `new LearningService(teaching).occurrences(gRev, exampleId, typeCode)`。

甲在现有教学路由内挂载 `<LearningPage sessionKey={sessionKey} grantRevision={grantRevision} gRev={gRev} request={authenticatedFetch} />`。request 保留 AbortSignal、HTTP 状态及幂等键，返回解包 JSON 的 Response。登出立即卸载，切换账号、班级、授予或发布版本必须同步换 key 或卸载。撤权推送由平台提供，未推送前静止页面不能自行感知。乙提供教学绑定版本及字典，内置内容仅适配 v1.2 与当前字典版本，其他版本用 renderGuide 注入同版组件。不得回退到候选数据。

验证时在主线应用补丁，运行 `./mvnw -o -B -pl features/relation-render -am -Dtest=LearningServiceTest -Dsurefire.failIfNoSpecifiedTests=false test`。在 frontend 运行 npm run build 与 npm run dev -- --host 127.0.0.1 --port 5189，再执行 python src/features/relation-render/learning/check.py。浏览器仅使用隔离响应和合成图，截图写入当前目录。

## F13 讲解直达 F9（#122，待平台接入）

在报告页把同一主体、同一 gRev 的服务端授权知识点集合传给 learning/knowledge.ts 的工厂。目录未就绪时不传回调。平台在拟定路由 #/teaching/learning 挂载学习页。

```tsx
<TeachingReportPanel {...reportProps} knowledgePointHref={knowledgePointHref(report.gRev, allowedIds)} />
<LearningPage {...sessionProps} target={learningJump(location.query)} resolvePoint={resolvePoint} />
```

sessionProps.gRev 从当前授权上下文取得，不能直接信任链接。resolvePoint(target, signal) 根据当前身份查同版授权目录，返回 { knowledgePointId, gRev, entryKey, code } 或 null。禁止用编号推断类型。要素类型、关系类型、图示符号分别精确匹配 data-element、data-relation-code 和 data-symbol。自定义 renderGuide 同步提供唯一锚点。撤权、主体或目录变化时由平台更新 grantRevision 或 sessionKey 并清空旧目录。页面仅在目录允许 GET 和对应入口时定位，直达不写进度。check.py 使用模拟目录，不证明正式报告或真实撤权已接通。
