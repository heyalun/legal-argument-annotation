import dictionary from '../../../../../contracts/input/label-dictionary.json'
import relationGrammar from '../../../../../contracts/relation-render/relation-grammar.json'
import { authHeaders } from '../../../api/client'
import type { KnowledgePoint } from '../../relation-render/learning/knowledge'

export type KnowledgePointEntry = {
  entryKey: '要素类型' | '关系类型' | '图示符号'
  code: string
}

export type KnowledgePointMap = Record<string, KnowledgePointEntry>

/**
 * 由同版授权目录构建知识点映射：只有目录允许的入口才纳入，编码取自标签字典与关系文法，
 * 不按编号猜测类型。
 */
export function buildKnowledgePoints(entries: readonly string[]): KnowledgePointMap {
  const map: KnowledgePointMap = {}
  const allowed = new Set(entries)
  if (allowed.has('要素类型')) {
    for (const label of dictionary.labels) {
      map[label.code] = { entryKey: '要素类型', code: label.code }
    }
  }
  if (allowed.has('关系类型') || allowed.has('图示符号')) {
    for (const relation of relationGrammar.relationTypes) {
      const kind = relation.kind
      if (allowed.has('关系类型')) {
        map[kind] = { entryKey: '关系类型', code: kind }
      }
      const symbol = relation.symbol
      if (allowed.has('图示符号') && symbol && !map[symbol]) {
        map[symbol] = { entryKey: '图示符号', code: symbol }
      }
    }
  }
  return map
}

export async function fetchKnowledgePointMap(
  gRev: string,
  actorId: string,
  signal: AbortSignal,
): Promise<KnowledgePointMap> {
  const path =
    '/api/v1/teaching/learning/entries?' + new URLSearchParams({ gRev }).toString()
  const response = await fetch(path, {
    signal,
    cache: 'no-store',
    headers: { ...authHeaders(actorId), Accept: 'application/json' },
  })
  if (!response.ok) {
    return {}
  }
  const directory = (await response.json()) as {
    gRev?: string
    entries?: string[]
    availableActions?: string[]
  }
  if (
    directory.gRev !== gRev ||
    !Array.isArray(directory.entries) ||
    !Array.isArray(directory.availableActions) ||
    !directory.availableActions.includes('GET')
  ) {
    return {}
  }
  return buildKnowledgePoints(directory.entries)
}

export function toKnowledgePoint(
  knowledgePointId: string,
  gRev: string,
  map: KnowledgePointMap,
): KnowledgePoint | null {
  const entry = map[knowledgePointId]
  if (!entry) {
    return null
  }
  return { knowledgePointId, gRev, entryKey: entry.entryKey, code: entry.code }
}
