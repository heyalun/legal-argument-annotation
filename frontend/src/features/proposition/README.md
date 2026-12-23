# 命题标注前端（丙）

基于平台 v1.23 与 PR #69/#73：本目录提供命题标注编辑组件、已接入工作项路由的只读页面及自动化校验。

- PropositionEditor 由调用方传递经授权的 AnnotationSource 和受控要素数组。原文保持不变，坐标使用理由局部 UTF-16 半开区间，标签复用唯一字典并按运行时启用码过滤。建立、重标、合并、拆分、删除自动重排显示序号，拆分/合并记录来源 ID，保存序列化计算真实 SHA-256，保留待补标签。
- WorkPropositionPage 读取工作项、本人草稿列表/详情、reasoning-context 和 ACTIVE 冻结命题端点。上下文核对 workId/taskId/docId/dRev/gRev/state、cRev、理由局部坐标、连续切割单元及权限标记；冻结快照另核对 pRev/cRev 与逐条引文 SHA-256，通过后展示只读原文及要素定位。切主体、切工作项立即隔离；未绑定的工作项保留本人草稿只读列表，其他请求错误隐藏内容。
- 平台接入已由甲通过 PR #73 完成。原文绑定上下文依赖 PR #76/v1.23 合并；总览仍为部分接入。
- 写入联调：服务端须将草稿保存与提交绑定正式上下文，复验提交确认、合法标签/源区间/哈希、已提交锁定、冻结门禁以及裁定草稿落到统一版。随后使用 POST drafts / PUT draft / POST submissions，始终以当前草稿 ETag、幂等键发送命令。丙侧组件的 submissionProblems 仅供用户即时反馈。
- 前端测试：在 frontend 下运行 node --test src/features/proposition/proposition.test.mjs 与 npm run build。

此 PR 不改变平台路由、后端或已冻结契约；实际写入和四域端到端验收随正式绑定和命题提交接线完成。
