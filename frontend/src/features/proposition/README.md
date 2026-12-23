# 命题标注前端（丙）

基于平台 v1.22 与 PR #69：本目录提供命题标注编辑组件、可接入平台现有工作项路由的只读页面及自动化校验。

- PropositionEditor 由调用方传递经授权的 AnnotationSource 和受控要素数组。原文保持不变，坐标使用理由局部 UTF-16 半开区间，标签复用唯一字典并按运行时启用码过滤。建立、重标、合并、拆分、删除自动重排显示序号，拆分/合并记录来源 ID，保存序列化计算真实 SHA-256，保留待补标签。
- WorkPropositionPage 使用现有工作项、本人草稿列表/详情、ACTIVE 冻结命题端点。冻结快照校验 workId/docId/dRev/gRev/pRev，按主体与工作项隔离；加载错误仅展示错误。当前阶段先读，命题写入入口等待平台正式绑定上下文。
- 平台接入：在甲负责的 WorkSectionPage 中导入 WorkPropositionPage 并传入 workId。总览状态应为部分接入，命题写入阶段完成后再更新为真实页面。
- 写入联调需甲提供授权后的同版理由原文、cRev、统一切割单元、启用标签码、当前主体标注/裁定操作权限和归档状态；服务端须将草稿保存与提交绑定该上下文，复验提交确认、合法标签/源区间/哈希、已提交锁定、冻结门禁以及裁定草稿落到统一版。随后使用 POST drafts / PUT draft / POST submissions，始终以当前草稿 ETag、幂等键发送命令。丙侧组件的 submissionProblems 仅供用户即时反馈。
- 前端测试：在 frontend 下运行 node --test src/features/proposition/proposition.test.mjs 与 npm run build。

此 PR 不改变平台路由、后端或已冻结契约；实际写入和四域端到端验收随正式绑定和命题提交接线完成。
