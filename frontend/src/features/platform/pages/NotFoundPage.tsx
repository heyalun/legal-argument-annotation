import { Link, useRouter } from '../../../router'
import { PageHeader } from '../ui'

export function NotFoundPage() {
  const { location } = useRouter()
  return (
    <div className="page">
      <PageHeader title="页面不存在" subtitle={`未匹配到路由：${location.path}`} />
      <section className="panel">
        <p>请从平台导航重新进入，或返回系统首页。</p>
        <div className="placeholder-actions">
          <Link to="/platform" className="btn btn-primary" data-back>
            返回系统首页
          </Link>
          <Link to="/platform/tasks" className="btn btn-secondary">
            前往任务列表
          </Link>
        </div>
      </section>
    </div>
  )
}
