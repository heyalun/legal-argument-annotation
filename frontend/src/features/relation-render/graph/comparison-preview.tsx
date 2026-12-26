import { createRoot } from 'react-dom/client'
import { ComparisonView } from './ComparisonView'
import { readComparisonResponse } from './graphModel'
import comparisonRaw from './__fixtures__/comparison.sample.json?raw'
import '../../../styles.css'
import './graph.css'

const comparison = readComparisonResponse(JSON.parse(comparisonRaw), 'w_t_1_doc_001')

createRoot(document.getElementById('preview')!).render(
  <ComparisonView
    comparison={comparison}
    banner="去敏夹具预览 · 未连接业务服务 · 仅用于走查对照视图布局与红色虚线差异叠加，不构成正式数据或差异结论。"
  />,
)
