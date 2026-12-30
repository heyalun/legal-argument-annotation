import { actorOptionLabel, actorsWithRole, type ReferenceActor } from '../referenceOptions'

type PickerBaseProps = {
  id: string
  actors: ReferenceActor[]
  role: string
  value: string | string[]
  hint?: string
  wide?: boolean
}

export function AnnotatorPicker({
  id,
  actors,
  role,
  value,
  onChange,
  hint,
  wide,
}: Omit<PickerBaseProps, 'value'> & {
  value: string[]
  onChange: (ids: string[]) => void
}) {
  const candidates = actorsWithRole(actors, role)
  const missing = value.filter((userId) => !candidates.some((actor) => actor.userId === userId))
  const toggle = (userId: string) => {
    onChange(value.includes(userId) ? value.filter((item) => item !== userId) : [...value, userId])
  }
  return (
    <div className={wide ? 'field field-wide' : 'field'} id={id}>
      <span>标注员（可多选，仅列出持对应标注员角色的启用账号）</span>
      <div className="picker-options" role="group" aria-label="可选标注员">
        {candidates.map((actor) => (
          <label className="checkbox" key={actor.userId}>
            <input
              type="checkbox"
              checked={value.includes(actor.userId)}
              onChange={() => toggle(actor.userId)}
            />
            <span>{actorOptionLabel(actor)}</span>
          </label>
        ))}
        {missing.map((userId) => (
          <label className="checkbox" key={userId}>
            <input type="checkbox" checked onChange={() => toggle(userId)} />
            <span>{userId}（当前已选，未在启用账号中）</span>
          </label>
        ))}
        {candidates.length === 0 && missing.length === 0 && (
          <span className="hint">暂无可选账号，请先在「账号管理」创建并分配标注员角色。</span>
        )}
      </div>
      {hint && <small className="hint">{hint}</small>}
    </div>
  )
}

export function AdjudicatorPicker({
  id,
  actors,
  role,
  value,
  onChange,
  hint,
  wide,
}: Omit<PickerBaseProps, 'value'> & {
  value: string
  onChange: (id: string) => void
}) {
  const candidates = actorsWithRole(actors, role)
  const known = !value || candidates.some((actor) => actor.userId === value)
  return (
    <label className={wide ? 'field field-wide' : 'field'} htmlFor={id}>
      <span>裁定者（单选，仅列出持对应裁定者角色的启用账号）</span>
      <select id={id} value={value} onChange={(event) => onChange(event.target.value)}>
        <option value="">待分配（不指定）</option>
        {candidates.map((actor) => (
          <option key={actor.userId} value={actor.userId}>
            {actorOptionLabel(actor)}
          </option>
        ))}
        {!known && <option value={value}>{value}（当前已选，未在启用账号中）</option>}
      </select>
      {hint && <small className="hint">{hint}</small>}
    </label>
  )
}
