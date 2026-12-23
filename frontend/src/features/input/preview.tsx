import { StrictMode, useState } from 'react'
import { createRoot } from 'react-dom/client'
import '../../styles.css'
import { RouterProvider } from '../../router'
import { InputPrepPage } from './InputPrepPage'
import { WorkCutPage } from './WorkCutPage'

function InputStandalonePreview() {
  const [view, setView] = useState<'prep' | 'cut'>('prep')
  return (
    <RouterProvider>
      <div style={{ maxWidth: 1180, margin: '0 auto', padding: 20 }}>
        <div className="input-tabs" style={{ marginBottom: 16 }}>
          <button
            type="button"
            className={`input-tab ${view === 'prep' ? 'active' : ''}`}
            onClick={() => setView('prep')}
          >
            预览：输入准备（#/platform/input）
          </button>
          <button
            type="button"
            className={`input-tab ${view === 'cut' ? 'active' : ''}`}
            onClick={() => setView('cut')}
          >
            预览：切分对齐（#/platform/works/w_demo_01/input）
          </button>
        </div>
        {view === 'prep' ? (
          <InputPrepPage />
        ) : (
          <WorkCutPage workId="w_demo_01" standalonePreview />
        )}
      </div>
    </RouterProvider>
  )
}

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <InputStandalonePreview />
  </StrictMode>,
)
