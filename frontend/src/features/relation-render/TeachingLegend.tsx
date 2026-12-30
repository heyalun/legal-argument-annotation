import diagram from './teaching.svg'
import './legend.css'

const relations = [
  [1, 'J 组合', '多个命题缺一不可，共同构成一个整体。', '无向 · p1、p2 用成员线连接 ⊕'],
  [1, 'M 匹配', '把个别判断与适用的一般判断对应起来。', '个别 → 一般 · 从同一个 ⊕ 指向 p3'],
  [2, 'S 支持', '匹配结果为结论 p4 提供直接理由。', '支持者 → 被支持命题 · 从 p3 经 ● 指向 p4'],
  [3, 'A 反对', '质疑命题或支持关系。这里质疑的是推理过程。', '反对者 → 被反对者 · p5 经 ○ 指向 [2] 的 ●'],
  [4, 'I 同一', 'p6 与 p7 表达相同含义，保留各自的编号。', '无向 · 在同一框中并列，不画箭头'],
] as const

const symbols = [
  ['矩形', '命题节点，框内只写序号'],
  ['圆形', '关系节点，同一关系除外'],
  ['●', '支持，实心圆'],
  ['○', '反对，空心圆'],
  ['⊕', 'J 组合看无向成员线，M 匹配看指向一般判断的箭头'],
  ['框内 /', '同一，如 p6/p7'],
]

export function TeachingLegend() {
  return (
    <section className="rr-legend" aria-label="关系图例与符号速查">
      <header>
        <h2>法律论证关系图例</h2>
        <span>指南 v1.2 · 合成示例　<span className="badge badge-locked">只读</span></span>
      </header>
      <div className="rr-figure">
        <div className="rr-scroll">
          <img src={diagram} draggable={false}
            alt="[1] J(p1,p2) 与 M(J(p1,p2),p3) 共用节点。[2] S(M(J(p1,p2),p3),p4)。[3] A(p5,S(M(J(p1,p2),p3),p4))。[4] I(p6,p7)。" />
        </div>
        <table>
          <caption>符号速查</caption>
          <tbody>
            {symbols.map(([symbol, meaning]) => (
              <tr key={symbol} data-symbol={symbol}><th scope="row">{symbol}</th><td>{meaning}</td></tr>
            ))}
          </tbody>
        </table>
      </div>
      <h3>按编号读图</h3>
      <div className="rr-notes">
        {relations.map(([number, name, meaning, direction]) => (
          <article key={name} data-relation-code={name[0]}>
            <strong data-index={number}>[{number}]　{name}</strong>
            <div>{meaning}</div>
            <div>{direction}</div>
          </article>
        ))}
      </div>
    </section>
  )
}
