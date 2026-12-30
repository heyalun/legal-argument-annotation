import { useState } from 'react'
import { documentOptionLabel, type DocumentOption } from '../referenceOptions'

type Entry = {docId: string; dRev: string; title?: string; caseNo?: string}
const fields = [
  ['docId', '文书编号'], ['dRev', '文书版本'], ['title', '标题（可选）'], ['caseNo', '案号（可选）'],
] as const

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

export function DocumentFields({value,onChange,options=[]}:{value:string;onChange:(text:string)=>void;options?:DocumentOption[]}) {
  const [advanced, setAdvanced] = useState(false)
  const [error, setError] = useState('')
  const rows: Entry[] = advanced ? [] : JSON.parse(value.trim() || '[]')
  const replace = (next: Entry[]) => onChange(JSON.stringify(next,null,2))
  function addOption(option: DocumentOption) {
    if (!option?.docId || !option?.dRev) return
    if (rows.some((row) => row.docId === option.docId && row.dRev === option.dRev)) return
    const entry: Entry = { docId: option.docId, dRev: option.dRev }
    if (option.title) entry.title = option.title
    if (option.caseNo) entry.caseNo = option.caseNo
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
    {!advanced && options.length > 0 && <label className="field">
      <span>从已导入文书选择</span>
      <select value="" onChange={e => {
        const picked = options.find((item) => `${item.docId}\u0000${item.dRev}` === e.target.value)
        if (picked) addOption(picked)
      }}>
        <option value="">选择文书与版本…</option>
        {options.map((option) => (
          <option key={`${option.docId}\u0000${option.dRev}`} value={`${option.docId}\u0000${option.dRev}`}>
            {documentOptionLabel(option)}
          </option>
        ))}
      </select>
    </label>}
    {advanced ? <label className="field">批量录入（JSON 数组）
      <textarea rows={5} value={value} onChange={e=>{onChange(e.target.value);setError('')}}
        placeholder='[{"docId":"doc_1","dRev":"d1"}]'/>
    </label> : rows.map((row,i)=><div className="form-grid" key={i}>
      <div className="section-head field-wide">
        <strong>文书 {i+1}</strong>
        <button type="button" className="btn btn-ghost" aria-label={'移除文书 '+(i+1)}
          onClick={()=>replace(rows.filter((_,n)=>n!==i))}>移除</button>
      </div>
      {fields.map(([key,label])=><label className="field" key={key}>
        <span>{label}</span>
        <input value={row[key] ?? ''} required={key==='docId'||key==='dRev'}
          onChange={e=>replace(rows.map((doc,n)=>n===i?{...doc,[key]:e.target.value}:doc))}/>
      </label>)}
    </div>)}
    <div className="form-actions">
      {!advanced && <button type="button" className="btn btn-secondary"
        onClick={()=>replace([...rows,{docId:'',dRev:''}])}>＋ 添加文书</button>}
      <button type="button" className="btn btn-ghost" onClick={switchMode} data-back={advanced || undefined}>{advanced?'返回逐条填写':'批量录入'}</button>
    </div>
    {error && <p className="notice notice-error" role="alert">{error}</p>}
  </fieldset>
}
