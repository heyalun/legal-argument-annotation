import { Link } from '../../../router'
import { PageHeader } from '../ui'

export function InputPlaceholderPage() {
  return (
    <div className="page">
      <PageHeader
        title="输入准备"
        subtitle="指南导入、文书导入与切分准备；页面归属输入域（乙）。"
      />
      <section className="panel placeholder-panel">
        <div className="badge-row">
          <span className="badge badge-warn">页面占位</span>
          <span className="badge badge-muted">归属：输入域（乙）</span>
        </div>
        <p className="lead">
          该入口预留给标注指南与裁判文书的导入、版本检查与切片准备流程，页面在{' '}
          <code>frontend/src/features/input/</code> 下实现。
        </p>
        <h3 className="sub-heading">契约中的输入域路由（待乙接入实现）</h3>
        <ul className="endpoint-list">
          <li>
            <code>POST /api/v1/annotation/guides/import</code>
          </li>
          <li>
            <code>POST /api/v1/annotation/documents/import</code>
          </li>
        </ul>
        <div className="placeholder-actions">
          <Link to="/platform/tasks" className="btn btn-secondary">
            前往任务列表
          </Link>
          <Link to="/platform" className="btn btn-ghost">
            返回平台总览
          </Link>
        </div>
      </section>
    </div>
  )
}
