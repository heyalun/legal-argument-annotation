import { Link } from '../../../router'
import { guideOptionLabel, guideStatusLabel, type ReferenceGuide } from '../referenceOptions'

export function GuidePicker({
  id,
  value,
  onChange,
  guides,
}: {
  id: string
  value: string
  onChange: (gRev: string) => void
  guides: ReferenceGuide[]
}) {
  const known = !value || guides.some((guide) => guide.gRev === value)
  const selected = guides.find((guide) => guide.gRev === value)
  return (
    <div className="field">
      <span>指南版本</span>
      <select id={id} value={value} onChange={(event) => onChange(event.target.value)}>
        <option value="">未绑定（发布前需选择已绑定的指南）</option>
        {guides.map((guide) => (
          <option key={guide.gRev} value={guide.gRev}>
            {guideOptionLabel(guide)}
          </option>
        ))}
        {!known && <option value={value}>{value}（当前已选，未在已导入指南中）</option>}
      </select>
      <small className="hint">
        {!value
          ? '发布任务前须选择状态为「已绑定」的指南版本。'
          : selected?.status === 'BOUND'
            ? `已选已绑定指南 ${value}。`
            : selected
              ? `当前状态：${guideStatusLabel(selected.status)}，发布要求「已绑定」，请先到输入准备页确认绑定。`
              : '该版本不在已导入指南列表中，发布校验会拒绝，请重新选择。'}{' '}
        <Link to="/platform/input" className="text-link">
          去导入 / 绑定指南或文书
        </Link>
      </small>
    </div>
  )
}
