import { apiRequest, getActorId } from '../../../api/client.ts'
import { locked, type Draft, type Scope, type Source } from './model.ts'

function path(s: Scope) {
  if (!s.actor || getActorId() !== s.actor || !s.workId || !s.draftId)
    throw Error('请重新选择本人工作项与草稿')
  return 'annotation/works/' + encodeURIComponent(s.workId) + '/drafts/' + encodeURIComponent(s.draftId)
}

export const platform: Source = {
  read: s => apiRequest<Draft>(path(s)),
  async add(s,d,body) {
    const reason = locked(s,d)
    if (reason || body.pRev !== s.activePRev) throw Error(reason || '版本已变更')
    await apiRequest(path(s) + '/relations', {
      method: 'POST', ifMatch: d.etag, autoIdempotency: true, body
    })
  },
  async remove(s,d,id) {
    const reason = locked(s,d)
    if (reason || !id) throw Error(reason || '缺少关系标识')
    await apiRequest(path(s) + '/relations/' + encodeURIComponent(id), {
      method: 'DELETE', ifMatch: d.etag, autoIdempotency: true
    })
  }
}
