import { elementGroup } from '../../../elementGroup'
import dictionary from '../../../../../contracts/input/label-dictionary.json'
import { contrasts, lessons } from './lessons'
import './element-guide.css'

type Label = (typeof dictionary.labels)[number]

function category(label: Label) {
  return label.dimension
    ? label.dimension.particularity + label.dimension.domain + '判断'
    : label.nameZh
}

type Actions = { explore?: (code: string) => void }

function Entry({ label, explore }: { label: Label } & Actions) {
  const [criterion, positive, negative, reason] = lessons[label.code]
  return <article data-element={label.code}>
    <h4><b data-element-group={elementGroup(label.code)}>{label.code}</b> {label.nameZh}</h4>
    <small>{label.dimension && category(label) + " · "}{label.sources[0]}{label.parent && ' · 上位类 ' + label.parent}</small>
    <p>{label.definition}</p>
    <p><strong>判断要点</strong> {criterion}</p>
    <p className="eg-positive"><strong>正例</strong> {positive}</p>
    <p className="eg-negative"><strong>反例</strong> {negative}<br />原因：{reason}</p>
    {explore && <button onClick={() => explore(label.code)}>还是不懂 · 查看{label.code}实例</button>}
  </article>
}

export function ElementGuide({ explore }: Actions = {}) {
  return <section className="rr-element-guide" aria-label="要素类型知识库">
    <small>学习中心　/　指南 v1.2 修订版 · 第 4 章</small>
    <h2>要素类型知识库</h2>
    <p>名称与定义取自标签字典 {dictionary.contractVersion}。所有例句均为合成教学示例。</p>
    <h3>易混类型辨析</h3>
    <div className="eg-grid">
      {contrasts.map(([a, b, question, rule]) =>
        <article key={a} data-pair={a + '/' + b}>
          <h4>{question}</h4>
          {[a, b].map(code => <p key={code}><b data-element-group={elementGroup(code)}>{code}</b> {lessons[code][1]}</p>)}
          <strong>{rule}</strong>
        </article>)}
    </div>
    {Object.keys(dictionary.kinds).map(kind => {
      const group = dictionary.labels.filter(label => label.kind === kind)
      return <section key={kind}>
        <h3>{kind === 'PROPOSITION' ? '命题要素' : '非命题要素'} · {group.length}</h3>
        <div className="eg-grid">
          {group.map(label => <Entry key={label.code} label={label} explore={explore} />)}
        </div>
      </section>
    })}
  </section>
}
