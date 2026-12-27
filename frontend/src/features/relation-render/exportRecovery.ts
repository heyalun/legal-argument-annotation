import { strToU8, zipSync } from 'fflate'

export type BoundGuide = {
  gRev: string; status: string; title: string; versionNumber: string
  fileFingerprint: string; sections: Record<string, string>
}

export async function digest(blob: Blob) {
  const value = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  return Array.from(new Uint8Array(value), byte => byte.toString(16).padStart(2, '0')).join('')
}

export async function withGuide(original: Blob, originalHash: string, guide: BoundGuide, gRev: string) {
  const { title, versionNumber, fileFingerprint, sections } = guide
  if (!gRev || guide.gRev !== gRev || guide.status !== 'BOUND' ||
      !['ELEMENT_TYPES','RELATION_TYPES','DIAGRAM_SYMBOLS'].every(k => typeof sections?.[k] === 'string' && sections[k].trim())) {
    throw new Error('未取得同版本的完整绑定章节，已停止生成指南包。')
  }
  if (await digest(original) !== originalHash.toLowerCase()) throw new Error('原始分卷校验失败，已停止打包。')
  const snapshot = { gRev, title, versionNumber, fileFingerprint, sections, originalZipSha256: originalHash }
  // Keep the signed-off archive byte-for-byte, including its manifest and part checksums.
  const bytes = zipSync({
    'original.zip': new Uint8Array(await original.arrayBuffer()),
    'guide-sections.json': strToU8(JSON.stringify(snapshot, null, 2)),
  }, { level: 0 })
  return new Blob([new Uint8Array(bytes)], { type: 'application/zip' })
}
