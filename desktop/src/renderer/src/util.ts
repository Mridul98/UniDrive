export function fmtBytes(n: number | null | undefined): string {
  if (n === null || n === undefined) return '—'
  if (n === 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  const i = Math.min(units.length - 1, Math.floor(Math.log(Math.abs(n)) / Math.log(1024)))
  const v = n / 1024 ** i
  return `${i === 0 ? v.toFixed(0) : v.toFixed(1)} ${units[i]}`
}

export function fmtDate(epoch: number | null | undefined): string {
  if (!epoch) return '—'
  const ms = epoch < 1e12 ? epoch * 1000 : epoch
  const d = new Date(ms)
  return d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }) +
    ' ' + d.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit' })
}

export function parentOf(path: string): string {
  if (path === '/' || path === '') return '/'
  const i = path.lastIndexOf('/')
  return i <= 0 ? '/' : path.slice(0, i)
}

export function joinPath(dir: string, name: string): string {
  return (dir === '/' ? '' : dir) + '/' + name
}

const CATEGORY_VARS: Record<string, string> = {
  Images: '--c-images',
  Videos: '--c-videos',
  Audio: '--c-audio',
  Documents: '--c-documents',
  Spreadsheets: '--c-spreadsheets',
  Presentations: '--c-presentations',
  Archives: '--c-archives',
  Code: '--c-code'
}

export function catColor(category: string | null | undefined): string {
  return `var(${CATEGORY_VARS[category ?? ''] ?? '--c-other'})`
}

export function sortEntries<T extends { name: string; is_dir: boolean }>(list: T[]): T[] {
  return [...list].sort((a, b) => {
    if (a.is_dir !== b.is_dir) return a.is_dir ? -1 : 1
    return a.name.localeCompare(b.name, undefined, { numeric: true, sensitivity: 'base' })
  })
}
