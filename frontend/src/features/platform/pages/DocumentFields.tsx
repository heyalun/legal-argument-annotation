import { useState } from 'react'
import { Link } from '../../../router'
import { documentOptionLabel, type DocumentOption } from '../referenceOptions'

type Entry = {docId: string; dRev: string; title?: string; caseNo?: string}

export function parseDocuments(text: string): Entry[] {
  let raw: unknown
  try { raw = JSON.parse(text.trim() || '[]') }
  catch { throw new Error('文书清单格式有误，请检查括号、引号和逗号。') }
  if (!Array.isArray(raw)) throw new Error('请用数组填写文书清单。')
  return raw.map((item,i) => {
    const docId = typeof item?.docId === 'string' ? item.docId.trim() : ''
    const dRev = typeof item?.dRev === 'string' ? item.dRev.trim() : ''
    if (!docId || !dRev) throw new Error('请补全文书 ' + (i+1) + ' 的编号和版本，或移除该行。')
    const entry: Entry = {docId,dRev}
    for (const key of ['title','caseNo'] as const) {
      if (typeof item[key] === 'string' && item[key].trim()) entry[key] = item[key].trim()
    }
    return entry
  })
}

function safeRows(text: string): Entry[] {
  try { return parseDocuments(text) }
  catch { return [] }
}

function entryLabel(entry: Entry) {
  const name = [entry.title, entry.caseNo].filter(Boolean).join(' · ')
  return `${name ? `${name} · ` : ''}${entry.docId} / ${entry.dRev}`
}

export function DocumentFields({value,onChange,options=[]}:{value:string;onChange:(text:string)=>void;options?:DocumentOption[]}) {
  const [advanced, setAdvanced] = useState(false)
  const [error, setError] = useState('')
  const rows: Entry[] = advanced ? [] : safeRows(value)
  const replace = (next: Entry[]) => onChange(next.length ? JSON.stringify(next,null,2) : '')
  const picked = (option: DocumentOption) => rows.some((row) => row.docId === option.docId && row.dRev === option.dRev)
  function addOption(option: DocumentOption) {
    if (!option?.docId || !option?.dRev) return
    if (picked(option)) return
    const entry: Entry = { docId: option.docId, dRev: option.dRev }
    if (option.title) entry.title = option.title
    if (option.caseNo) entry.caseNo = option.caseNo
    setError('')
    replace([...rows, entry])
  }
  function switchMode() {
    if (advanced) {
      try { replace(parseDocuments(value)) }
      catch (e) { setError((e as Error).message); return }
    }
    setError('')
    setAdvanced(!advanced)
  }
  return <fieldset className="fieldset field-wide document-fields">
    <legend>选入文书</legend>
    {!advanced && <>
      <label className="field">
        <span>从已导入文书选择（可重复添加多个版本）</span>
        <select value="" onChange={e => {
          const pickedOption = options.find((item) => `${item.docId}\u0000${item.dRev}` === e.target.value)
          if (pickedOption) addOption(pickedOption)
        }}>
          <option value="">选择文书与版本…</option>
          {options.map((option) => (
            <option key={`${option.docId}\u0000${option.dRev}`} value={`${option.docId}\u0000${option.dRev}`}
              disabled={picked(option)}>
              {documentOptionLabel(option)}{picked(option) ? '（已选）' : ''}
            </option>
          ))}
        </select>
        <small className="hint">
          {options.length === 0
            ? '暂无已导入文书。'
            : `已选 ${rows.length} 份文书，发布任务至少需要 1 份。`}{' '}
          <Link to="/platform/input" className="text-link">去导入文书</Link>
        </small>
      </label>
      {rows.length > 0 && <ul className="document-picked">
        {rows.map((row, i) => (
          <li key={`${row.docId}\u0000${row.dRev}`}>
            <span>{entryLabel(row)}{row.title || row.caseNo ? '' : '（如已导入文书含标题/案号将自动带入）'}</span>
            <button type="button" className="btn btn-ghost" aria-label={'移除文书 ' + (i+1)}
              onClick={()=>replace(rows.filter((_,n)=>n!==i))}>移除</button>
          </li>
        ))}
      </ul>}
    </>}
    {advanced && <label className="field">批量录入（JSON 数组，每项含 docId、dRev，可选 title、caseNo）
      <textarea rows={5} value={value} onChange={e=>{onChange(e.target.value);setError('')}}
        placeholder='[{"docId":"doc_1","dRev":"d1"}]'/>
    </label>}
    <div className="form-actions">
      <button type="button" className="btn btn-ghost" onClick={switchMode} data-back={advanced || undefined}>
        {advanced ? '返回选项选择' : '高级：手动录入 JSON'}
      </button>
    </div>
    {error && <p className="notice notice-error" role="alert">{error}</p>}
  </fieldset>
}
