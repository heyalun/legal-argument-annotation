import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import App from './App.tsx'
import './features/input/input.css'
import './features/proposition/proposition.css'
import './features/relation-render/editor/editor.css'
import './features/relation-render/adjudication/review.css'
import './features/relation-render/graph/graph.css'
import './features/relation-render/element-guide/element-guide.css'
import './features/relation-render/legend.css'
import './features/relation-render/study/study.css'
import './features/relation-render/learning/learning.css'
import './styles.css'
import './ux-enhancements.css'
import './features/relation-render/paper/theme.css'
import './features/relation-render/paper/highlights'
import './features/relation-render/paper/forms.css'

import './glass.css'
import './features/proposition/sentence-workspace.css'
import './features/platform/workflow.css'
import './features/platform/results.css'
import './features/relation-render/editor/relation-workspace.css'
import './features/platform/action-hint.css'

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <App />
  </StrictMode>,
)
