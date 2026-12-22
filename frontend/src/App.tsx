import { useEffect, useState } from 'react'

type Health = { status: string; components: Record<string, string> }

// 骨架占位页：只做两域入口与后端连通性探测；正式页面由各域 owner 在 frontend/src/features/<域>/ 下填充
export default function App() {
  const [health, setHealth] = useState<Health | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    fetch('/api/v1/health')
      .then((r) => (r.ok ? r.json() : Promise.reject(new Error(`HTTP ${r.status}`))))
      .then((data: Health) => setHealth(data))
      .catch((e: unknown) => setError(e instanceof Error ? e.message : String(e)))
  }, [])

  return (
    <main className="shell">
      <header>
        <h1>法律论证标注与教学支持系统</h1>
        <p className="hint">骨架占位页 · 正式页面与交互由各域 owner 按契约填充</p>
      </header>

      <section className="cards">
        <article>
          <h2>标注模式</h2>
          <p className="path">/api/v1/annotation</p>
          <p>文书导入 → 切分 → 命题标注 → 比对裁定 → 冻结 → 关系标注 → 定稿 → 导出图示</p>
        </article>
        <article>
          <h2>教学支持</h2>
          <p className="path">/api/v1/teaching</p>
          <p>练习配置 → 领取作答 → 提交与标准比对 → 差异讲解与学情（独立教学库）</p>
        </article>
      </section>

      <footer className="health">
        {error && <span className="bad">后端未连通：{error}（先启动后端 8080）</span>}
        {!error && !health && <span>正在探测后端健康检查…</span>}
        {health && (
          <span>
            后端 {health.status}：
            {Object.entries(health.components)
              .map(([name, value]) => `${name}=${value}`)
              .join(' · ')}
          </span>
        )}
      </footer>
    </main>
  )
}
