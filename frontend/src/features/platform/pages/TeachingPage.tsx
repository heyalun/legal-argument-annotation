import { Link } from '../../../router'
import { PageHeader } from '../ui'

export function TeachingPage() {
  return (
    <div className="page">
      <PageHeader
        title="教学支持"
        subtitle="教师端与学生端页面占位；教学域使用独立教学库，禁止导入正式域数据。"
      />
      <section className="panel placeholder-panel">
        <div className="badge-row">
          <span className="badge badge-warn">页面占位</span>
          <span className="badge badge-muted">接口前缀 /api/v1/teaching</span>
        </div>
        <p className="lead">
          教学支持后续包含：教师发布练习与标准、学生领取作答与提交、与标准比对及学情反馈。当前仅预留模式入口与路由{' '}
          <code>#/teaching</code>，教学域页面与 HTTP 路由待对应 owner 按契约接入。
        </p>
        <div className="placeholder-actions">
          <Link to="/platform" className="btn btn-secondary">
            返回标注模式
          </Link>
        </div>
      </section>
    </div>
  )
}
