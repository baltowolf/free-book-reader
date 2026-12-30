export const esc = (x) =>
  String(x ?? '').replace(
    /[<>&"']/g,
    (c) => ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;', "'": '&#39;' })[c],
  )
export const ext = (name) => name.split('.').pop().toLowerCase()
export const clamp = (n, min, max) => Math.max(min, Math.min(n, max))
export const normalize = (s) =>
  String(s ?? '')
    .toLocaleLowerCase()
    .replaceAll('ё', 'е')
export function filterBooks(books, { q = '', filter = 'Все', sort = 'read', desc = true, group, key }) {
  const match = normalize(q).trim().split(/\s+/)
  return books
    .filter((b) => {
      if (!b.sources?.length || b.hidden) return false
      if (
        !match.every((w) =>
          normalize([b.title, b.author, b.name, b.series, b.lang].join(' ')).includes(w),
        )
      )
        return false
      if (group === 'collections' && !b.collections?.includes(key)) return false
      if (
        group === 'folder' &&
        !b.sources.some((s) => s.folder === key || s.folder.startsWith(key + '/'))
      )
        return false
      if (group && !['collections', 'folder'].includes(group) && field(b, group) !== key) return false
      switch (filter) {
        case 'Избранное':
          return b.star
        case 'Загрузки':
          return b.sources.some((s) => /download|загрузки/i.test(decodeURI(s.uri) + ' ' + s.folder))
        case 'Дубликаты':
          return b.sources.length > 1
        case 'Все':
          return true
        default:
          return b.status === filter
      }
    })
    .sort((a, b) => {
      const x = field(a, sort),
        y = field(b, sort)
      return (
        (['read', 'modified', 'size'].includes(sort)
          ? (Number(x) || 0) - (Number(y) || 0)
          : String(x).localeCompare(y, 'ru', { numeric: true })) * (desc ? -1 : 1)
      )
    })
}
export const field = (b, k) => (k === 'format' ? ext(b.name).toUpperCase() : b[k] || 'Без указания')
export function decode(bytes) {
  if (!bytes) return ''
  if (bytes[0] === 255 && bytes[1] === 254) return new TextDecoder('utf-16le').decode(bytes)
  if (bytes[0] === 254 && bytes[1] === 255) return new TextDecoder('utf-16be').decode(bytes)
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(bytes)
  } catch {
    return new TextDecoder('windows-1251').decode(bytes)
  }
}
export function rtf(bytes) {
  const raw = Array.from(bytes, (c) => String.fromCharCode(c)).join('')
  const dec = new TextDecoder(/\\ansicpg1251/.test(raw) ? 'windows-1251' : 'windows-1252')
  let text = '',
    skip = 0,
    st = { hide: false, uc: 1 },
    stack = []
  const tokens = /\\(?:([a-z]+)(-?\d+)? ?|'([a-f0-9]{2})|(.))|([{}])|([^\r\n])/gi
  for (const [, word, n, hex, ctrl, brace, c] of raw.matchAll(tokens)) {
    if (brace === '{') {
      stack.push(st)
      st = { ...st }
      continue
    }
    if (brace === '}') {
      st = stack.pop() || st
      continue
    }
    if (
      ctrl === '*' ||
      /^(fonttbl|colortbl|stylesheet|info|pict|object|header|footer|fldinst|generator|listtable)$/.test(
        word,
      )
    )
      st.hide = true
    if (st.hide) continue
    if (word === 'uc') st.uc = Number(n)
    else if (word === 'u') {
      text += String.fromCharCode(Number(n))
      skip = st.uc
    } else if (word)
      text +=
        {
          par: '\n',
          line: '\n',
          tab: '\t',
          emdash: '—',
          endash: '–',
          bullet: '•',
          lquote: '‘',
          rquote: '’',
          ldblquote: '“',
          rdblquote: '”',
        }[word] || ''
    else if (skip) skip--
    else if (ctrl) text += ctrl === '~' ? ' ' : ctrl
    else text += dec.decode(Uint8Array.of(hex ? parseInt(hex, 16) : c.charCodeAt(0)))
  }
  return text
}
export function matches(text, query) {
  if (!query.trim()) return []
  const s = normalize(text),
    q = normalize(query),
    out = []
  for (let i = s.indexOf(q); i >= 0; i = s.indexOf(q, i + q.length)) out.push(i)
  return out
}

// The DjVu module sets its selected variant before the WebAssembly exports are ready.
// All callers, including background cover generation, must await the same initialization.
export function djvuLoader(load) {
  let ready
  return () =>
    (ready ??= load().then(async (lib) => {
      await lib.default()
      return lib
    }))
}
