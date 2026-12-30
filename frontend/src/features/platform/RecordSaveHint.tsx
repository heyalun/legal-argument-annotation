import { ActionHint } from './ActionHint'
import { LocalTime } from './ui'

type Props = {
  saving: boolean
  dirty: boolean
  savedAt?: string | null
  hasReport: boolean
  recheckRequired: boolean
  incomplete: boolean
  failed: boolean
}

/** Both adjudication rounds autosave only after the record is complete. */
export function RecordSaveHint({saving, dirty, savedAt, hasReport, recheckRequired, incomplete, failed}: Props) {
  if (saving) return <ActionHint state="pending">正在保存认定记录…</ActionHint>
  if (!hasReport) return <ActionHint>请先选择正式比对报告</ActionHint>
  if (recheckRequired) return <ActionHint>请先核对新报告并勾选确认</ActionHint>
  if (dirty && incomplete) return <ActionHint>记录未保存，请先补全上方内容</ActionHint>
  if (dirty && failed) return <ActionHint>修改尚未保存，请检查提示后重试</ActionHint>
  if (dirty) return <ActionHint state="pending">修改待保存，稍后自动保存</ActionHint>
  if (savedAt) return <ActionHint state="ready">已保存 · <LocalTime value={savedAt} /></ActionHint>
  return <ActionHint state="info">尚未保存认定记录</ActionHint>
}
