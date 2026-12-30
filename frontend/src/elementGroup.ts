export function elementGroup(code: string) {
  if (code === 'SF' || code === 'GF') return 'fact'
  if (code === 'SM' || code === 'SM-C') return 'specific'
  if (code.startsWith('GM-')) return 'general'
  return 'other'
}
