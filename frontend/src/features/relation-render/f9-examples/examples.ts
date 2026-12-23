import source from './cases.txt?raw'
import venue from './venue.svg?raw'
import parcel from './parcel.svg?raw'
import notice from './notice.svg?raw'

const graphs: Record<string, string> = { venue, parcel, notice }
export const types = {
  SF: '个别事实判断', GF: '一般事实判断', SM: '个别规范判断',
  'GM-L': '法律条文', 'GM-I': '法律解释',
}

export const examples = source.trim().split(/\r?\n\s*\r?\n/).map(block => {
  const [heading, ...lines] = block.split(/\r?\n/)
  const [documentId, title, question] = heading.split(' ')
  let text = ''
  const items = lines.filter(line => line.startsWith('P-')).map((line, index) => {
    const [id, code, ...words] = line.split(' ')
    const start = text.length
    text += words.join(' ')
    return { documentId, id, typeCode: code as keyof typeof types,
      displayNo: index + 1, start, end: text.length }
  })
  return { documentId, title, question, text, items, svg: graphs[documentId] }
})

export function occurrences(typeCode: keyof typeof types) {
  return examples.flatMap(doc => doc.items.filter(item => item.typeCode === typeCode)
    .map(item => ({ ...item, text: doc.text.slice(item.start, item.end) })))
}
