export type ActorScopedLoad<T> = {
  actorId: string | null
  data: T
  loading: boolean
  error: unknown
}

/**
 * 用户数据组件按当前 actor 绑定已加载数据：actor 改变时立即隐藏旧主体数据并进入加载态，
 * 旧主体在途响应由调用方 cleanup 丢弃，不写入新主体状态。
 */
export function actorScopedView<T>(
  actorId: string,
  state: ActorScopedLoad<T>,
  fallbackData: T,
): ActorScopedLoad<T> {
  if (state.actorId === actorId) {
    return state
  }
  return { actorId, data: fallbackData, loading: true, error: null }
}

/**
 * 同主体刷新同一实体时保留已加载数据，避免工作项流程面板在写命令成功后重载时被卸载；
 * 主体或实体变化仍清空旧数据进入加载态。
 */
export function beginSameEntityReload<T extends object>(
  previous: ActorScopedLoad<T | null>,
  actorId: string | null,
  matches: (data: T) => boolean,
): ActorScopedLoad<T | null> {
  if (previous.actorId === actorId && previous.data && matches(previous.data)) {
    return { ...previous, loading: true, error: null }
  }
  return { actorId, data: null, loading: true, error: null }
}
