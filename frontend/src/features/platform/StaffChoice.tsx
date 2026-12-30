import { useState } from 'react'

/** 本地演示账号目录（与演示种子一致），按轮次与角色分组，供点击选择。 */
export const STAFF_DIRECTORY = {
  PROPOSITION: { annotators: ['u_ann1', 'u_ann2'], adjudicators: ['u_adj'] },
  RELATION: { annotators: ['u_rel1', 'u_rel2'], adjudicators: ['u_rel_adj'] },
} as const

export type StaffRound = keyof typeof STAFF_DIRECTORY

function StaffChoice({
  label,
  multiple,
  name,
  ids,
  selected,
  onChange,
}: {
  label: string
  multiple?: boolean
  name: string
  ids: string[]
  selected: string[]
  onChange: (ids: string[]) => void
}) {
  const [query, setQuery] = useState('')
  const options = [...new Set([...ids, ...selected])]
  const shown = options.filter((id) => id.toLowerCase().includes(query.trim().toLowerCase()))
  const allSelected = multiple && ids.length > 0 && ids.every((id) => selected.includes(id))
  return (
    <fieldset className="staff-picker">
      <legend>{label} <span>{multiple ? '多选' : '单选'}</span></legend>
      <div className="staff-summary">
        <span>{multiple ? '已选 ' + selected.length + ' 人' : selected[0] || '暂未指定'}</span>
        <span className="staff-summary-actions">
          {multiple && (
            <button
              type="button"
              className="text-link"
              disabled={allSelected}
              onClick={() => onChange([...new Set([...selected, ...ids])])}
            >
              全选
            </button>
          )}
          <button
            type="button"
            className="text-link"
            disabled={!selected.length}
            onClick={() => onChange([])}
          >
            清除选择
          </button>
        </span>
      </div>
      {options.length > 6 && (
        <input
          type="search"
          aria-label={'搜索' + label}
          placeholder="搜索账号"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
      )}
      <div className="staff-options">
        {shown.map((id) => {
          const checked = selected.includes(id)
          const missing = !ids.includes(id)
          return (
            <label key={id} className="staff-option" data-checked={checked} data-missing={missing}>
              <input
                type={multiple ? 'checkbox' : 'radio'}
                name={name}
                value={id}
                checked={checked}
                disabled={missing && !multiple}
                onChange={() =>
                  onChange(
                    !multiple
                      ? [id]
                      : checked
                        ? selected.filter((x) => x !== id)
                        : [...selected, id],
                  )
                }
              />
              <span>{id}</span>
              {missing && <small>账号不可用</small>}
            </label>
          )
        })}
        {!shown.length && <span className="hint">{query ? '没有匹配的账号' : '暂无可选账号'}</span>}
      </div>
    </fieldset>
  )
}

export function RoundAssignmentFields({
  round,
  annotators,
  adjudicator,
  coAck,
  onChange,
  onCoAck,
  disabled,
}: {
  round: StaffRound
  annotators: string[]
  adjudicator: string
  coAck: boolean
  onChange: (annotators: string[], adjudicator: string) => void
  onCoAck: (value: boolean) => void
  disabled?: boolean
}) {
  const directory = STAFF_DIRECTORY[round]
  const title =
    round === 'PROPOSITION'
      ? '命题轮分配（发布需 ≥2 名标注员与 1 名裁定者）'
      : '关系轮分配（发布时可暂缺，冻结前补齐）'
  return (
    <fieldset className="fieldset field-wide round-assignment">
      <legend>{title}</legend>
      <div className="staff-form">
        <fieldset className="staff-grid" disabled={disabled}>
          <StaffChoice
            key={round + '-ann'}
            label="标注员"
            multiple
            name={round + '-annotators'}
            ids={[...directory.annotators]}
            selected={annotators}
            onChange={(ids) => onChange(ids, adjudicator)}
          />
          <StaffChoice
            key={round + '-adj'}
            label="裁定者"
            name={round + '-adjudicator'}
            ids={[...directory.adjudicators]}
            selected={adjudicator ? [adjudicator] : []}
            onChange={(ids) => onChange(annotators, ids[0] ?? '')}
          />
        </fieldset>
        {adjudicator && annotators.includes(adjudicator) && <label className="checkbox">
          <input
            type="checkbox"
            checked={coAck}
            disabled={disabled}
            onChange={(e) => onCoAck(e.target.checked)}
          />
          <span className={coAck ? undefined : 'lock-warning'}>确认允许 {adjudicator} 兼任本轮标注员与裁定者</span>
        </label>}
      </div>
    </fieldset>
  )
}
