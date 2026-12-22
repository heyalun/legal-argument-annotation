## 只读关系图例（FR-F9-04）

导入 TeachingLegend.tsx 的具名组件 `TeachingLegend` 即可展示。preview.tsx 仅用于独立预览。
在 frontend 下运行 `npm ci`、`npm run dev`，访问 Vite 打印的地址加 `/src/features/relation-render/preview.html`。
窄屏可在图内横向滚动。执行 `npx tsc --noEmit` 和 `node --test src/features/relation-render/legend.test.mjs` 检查类型和组件。

指南 v1.2 第 6 章的合成样例由 TeachingLegendTest 使用 F8GraphFixtures、ArgumentGraphLayout 和 ArgumentGraphSvg 生成。
J 和 M 共用 [1]，其余按 [2] 至 [4] 对照。页面只加载静态图片，不读取文书或写学习进度。

在仓库根目录执行 `./mvnw -pl features/relation-render -am -Dtest=TeachingLegendTest -Dsurefire.failIfNoSpecifiedTests=false test` 校验资源。
需要更新时显式追加 `-DgenerateLegend=true`，复查 SVG、替代文本和编号后再提交。Windows 使用 mvnw.cmd 并用引号包住各 -D 参数。
