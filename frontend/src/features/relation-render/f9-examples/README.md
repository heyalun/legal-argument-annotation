# F9 合成教学文书

初始样例基线 e736794，交付基线 b8c02ba，指南 v1.2 修订版。三段说理均为合成，仅用于只读教学预览。法人住所地中的 GM-L 引文沿用 contracts/input/label-dictionary.json 对应示例。管辖示例限于一般地域管辖、基层法院一审，见[民事诉讼法第十八条、第二十二条](https://enipc.court.gov.cn/zh-cn/news/view-6231.html)。邮件示例限于非对话方式、指定接收系统且未另约生效时间，依据[民法典第一百三十七条](https://wb.flk.npc.gov.cn/flfg/PDF/bd53dd912c1048f2aecbaa229238334b.pdf#page=24)作教学解释，不判断解除权是否成立。签收示例中录像质疑从系统记录到本人签收的推论。没有接口、进度记录或正式库数据。

在 frontend 下运行 npm ci、npm run dev -- --host 127.0.0.1，打开 http://127.0.0.1:5173/src/features/relation-render/f9-examples/ 。集成时从 ExampleReader.tsx 引入 Examples。类型检查运行 npx tsc --noEmit。Chrome 交互检查在 frontend 下另开终端运行，截图写入当前目录，请勿提交。

```powershell
npm install --prefix "$env:TEMP/f9-check" playwright-core
node src/features/relation-render/f9-examples/check.mjs "$env:TEMP/f9-check/node_modules/playwright-core/index.mjs"
```

## 数据与重建

cases.txt 按空行分篇，首行为文书键、标题和问题。P 行依原文顺序给稳定 ID、类型和正文，拼接后按 UTF-16 累计半开区间。R 行为关系 ID、类型与有序操作数，先内后外。显示序号按行派生。后续“还是不懂”可调用 examples.ts 的 occurrences('SF') 等列出所有位置，按 documentId 切篇后用 id 定位命题框，正文取 text.slice(start, end)（text 为文书全文）。不要按片段搜索或用显示号跨篇索引。

指南或字典更新时需人工复核样例和类型名并重新生成。下列命令从仓库根目录运行，使用 JDK 21+。Generate.java 仅构造离线合成快照，通过 RenderInputProjection.projectFormal、ArgumentGraphLayout 和 ArgumentGraphSvg 生成内置资源。只允许插入这些受信任的本地 SVG。未接收外部 SVG，也未授予导出权限。

```powershell
$f = 'frontend/src/features/relation-render/f9-examples'
javac -encoding UTF-8 -d "$env:TEMP/f9-classes" -sourcepath features/relation-render/src/main/java "$f/Generate.java"
java -cp "$env:TEMP/f9-classes" Generate $f
```
