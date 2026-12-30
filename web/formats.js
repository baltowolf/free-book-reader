import { djvuLoader, ext, esc, decode, rtf, clamp } from './core.js'
import { unzipSync } from 'fflate'
import { marked } from 'marked'
import purify from 'dompurify'
import { initMobiFile, initKf8File } from '@lingo-reader/mobi-parser'
import Word from 'word-extractor/lib/word-ole-extractor.js'
import Reader from 'word-extractor/lib/buffer-reader.js'
import { Buffer } from 'buffer'

const xml = (buf) => new DOMParser().parseFromString(decode(buf), 'application/xml')
const all = (d, k) => Array.from(d?.getElementsByTagNameNS('*', k) || [])
const first = (d, k) => all(d, k)[0]
const value = (d, k) => first(d, k)?.textContent?.trim() || ''
const attr = (d, k) => d?.getAttribute(k) || ''
const path = (base, ref) =>
  decodeURIComponent(new URL(ref, 'https://reader.invalid/' + base).pathname.slice(1))
const paragraphs = (s) =>
  s
    .split(/\r\n?|\n/)
    .filter((x) => x.trim())
    .map((x) => '<p>' + esc(x) + '</p>')
    .join('')
const imageRx = /\.(jpg|jpeg|png|gif|webp|bmp|avif)$/i
function unpack(bytes) {
  let total = 0
  return unzipSync(bytes, {
    filter: (f) => {
      if ((total += f.originalSize) > 384 * 1024 * 1024)
        throw Error('Слишком большой объём распакованных данных')
      return true
    },
  })
}
async function seven(bytes) {
  const { default: Seven } = await import('/7zz.es6.js')
  const tool = await Seven({ locateFile: () => '/7zz.wasm' })
  const fs = tool.FS
  fs.writeFile('/archive', bytes)
  fs.mkdir('/out')
  const status = tool.callMain(['x', '/archive', '-o/out', '-y', '-bso0'])
  if (status > 1) throw Error('Архив повреждён или защищён паролем')
  const result = Object.create(null)
  function walk(dir) {
    for (const n of fs.readdir(dir))
      if (n !== '.' && n !== '..') {
        const f = dir + '/' + n,
          stat = fs.lstat(f)
        if (fs.isDir(stat.mode)) walk(f)
        if (fs.isFile(stat.mode)) result[f.slice(5)] = fs.readFile(f)
      }
  }
  walk('/out')
  return result
}
function clean(source, assets = {}, base = '') {
  const root = purify.sanitize(source, {
    RETURN_DOM_FRAGMENT: true,
    ALLOWED_TAGS: [
      'article',
      'aside',
      'section',
      'div',
      'span',
      'p',
      'h1',
      'h2',
      'h3',
      'h4',
      'h5',
      'h6',
      'blockquote',
      'b',
      'strong',
      'i',
      'em',
      'u',
      's',
      'sub',
      'sup',
      'a',
      'pre',
      'code',
      'img',
      'br',
      'hr',
      'ol',
      'ul',
      'li',
      'table',
      'tr',
      'td',
      'th',
      'thead',
      'tbody',
      'ruby',
      'rt',
      'figure',
      'figcaption',
    ],
    ALLOWED_ATTR: ['id', 'name', 'href', 'src', 'alt', 'lang', 'dir', 'colspan', 'rowspan'],
    ALLOW_DATA_ATTR: false,
    ALLOW_ARIA_ATTR: false,
    ADD_URI_SAFE_ATTR: ['src'],
  })
  const holder = document.createElement('div')
  holder.append(root)
  for (const el of holder.querySelectorAll('img')) {
    const src = attr(el, 'src')
    if (src.startsWith('blob:') || /^data:image\/(jpeg|gif|png|webp);base64,/i.test(src)) continue
    try {
      const file = assets[path(base, src)]
      if (imageRx.test(src) && file instanceof Uint8Array) el.src = URL.createObjectURL(new Blob([file]))
      else el.remove()
    } catch {
      el.remove()
    }
  }
  for (const a of holder.querySelectorAll('a')) {
    const name = attr(a, 'name')
    if (name && !a.id) a.id = name
    a.removeAttribute('name')
    const ref = attr(a, 'href')
    a.removeAttribute('href')
    if (ref && !/^[a-z]+:/i.test(ref)) {
      const [filename, fragment] = ref.split('#')
      try {
        a.dataset.target =
          (base ? (filename ? path(base, filename) : base) + '#' : '') +
          decodeURIComponent(fragment || '')
      } catch {}
    }
  }
  for (const a of holder.querySelectorAll('[id]')) {
    a.dataset.anchor = (base ? base + '#' : '') + a.id
    a.removeAttribute('id')
  }
  return holder.innerHTML
}
function fb2(bytes) {
  const doc = xml(bytes),
    meta = first(doc, 'title-info'),
    images = new Map()
  for (const b of all(doc, 'binary'))
    if (/^image\/(jpeg|png|gif|webp)$/i.test(attr(b, 'content-type')))
      images.set(
        attr(b, 'id'),
        'data:' + attr(b, 'content-type') + ';base64,' + b.textContent.replace(/\s/g, ''),
      )
  function render(n) {
    if (n.nodeType === 3) return esc(n.nodeValue)
    if (n.nodeType !== 1) return ''
    const tag =
      {
        title: 'h2',
        subtitle: 'h3',
        p: 'p',
        emphasis: 'i',
        strong: 'b',
        cite: 'blockquote',
        v: 'p',
        section: 'section',
        sup: 'sup',
        sub: 'sub',
        a: 'a',
        poem: 'blockquote',
        strikethrough: 's',
        table: 'table',
        tr: 'tr',
        td: 'td',
        th: 'th',
        code: 'code',
      }[n.localName] || 'span'
    const href = n.getAttributeNS?.('http://www.w3.org/1999/xlink', 'href') || attr(n, 'href')
    if (n.localName === 'image') return '<img src="' + esc(images.get(href.slice(1))) + '">'
    if (n.localName === 'empty-line') return '<br>'
    const body = Array.from(n.childNodes, render).join('')
    return `<${tag} ${attr(n, 'id') ? 'id="' + esc(attr(n, 'id')) + '"' : ''} ${href ? 'href="' + esc(href) + '"' : ''}>${body}</${tag}>`
  }
  return {
    cover: images.get(
      (
        first(first(meta, 'coverpage'), 'image')?.getAttributeNS(
          'http://www.w3.org/1999/xlink',
          'href',
        ) || ''
      ).slice(1),
    ),
    title: value(meta, 'book-title'),
    lang: value(meta, 'lang'),
    series: attr(first(meta, 'sequence'), 'name'),
    author: all(meta, 'author')
      .map((a) => Array.from(a.children, (c) => c.textContent.trim()).join(' '))
      .join(', '),
    description: value(meta, 'annotation'),
    html: clean(all(doc, 'body').map(render).join('')),
  }
}
function chapter(files, k) {
  return '<section data-anchor="' + esc(k) + '#">' + clean(decode(files[k]), files, k) + '</section>'
}
function epub(files) {
  const opf =
    attr(first(xml(files['META-INF/container.xml']), 'rootfile'), 'full-path') ||
    Object.keys(files).find((x) => x.endsWith('.opf'))
  if (!opf) throw Error('В EPUB не найдено описание книги')
  const data = xml(files[opf]),
    entries = new Map(all(data, 'item').map((i) => [i.id, path(opf, attr(i, 'href'))]))
  const chapters = all(data, 'itemref')
    .map((i) => entries.get(attr(i, 'idref')))
    .filter(Boolean)
  const items = all(data, 'item')
  const coverId = attr(
    all(data, 'meta').find((i) => attr(i, 'name') === 'cover'),
    'content',
  )
  const cover =
    entries.get(coverId) ||
    entries.get(items.find((i) => attr(i, 'properties').includes('cover-image'))?.id) ||
    Object.keys(files).find((k) => /cover\.(jpe?g|png|webp)$/i.test(k))
  const nav = entries.get(items.find((i) => attr(i, 'properties').split(/\s/).includes('nav'))?.id)
  const ncx =
    entries.get(attr(first(data, 'spine'), 'toc')) || Object.keys(files).find((k) => /\.ncx$/i.test(k))
  const outline = []
  const link = (base, ref, title) => {
    if (!base || !ref || !title) return
    const [file, fragment] = ref.split('#')
    try {
      outline.push({
        title,
        anchor: (file ? path(base, file) : base) + '#' + decodeURIComponent(fragment || ''),
      })
    } catch {}
  }
  if (nav) {
    const navigation = xml(files[nav])
    const toc =
      all(navigation, 'nav').find((n) => attr(n, 'epub:type') === 'toc') || first(navigation, 'nav')
    for (const a of all(toc, 'a')) link(nav, attr(a, 'href'), a.textContent.trim())
  }
  if (!outline.length && ncx)
    for (const item of all(xml(files[ncx]), 'navPoint'))
      link(ncx, attr(first(item, 'content'), 'src'), value(item, 'text'))
  return {
    outline,
    cover: files[cover],
    title: value(data, 'title'),
    author: all(data, 'creator')
      .map((e) => e.textContent)
      .join(', '),
    lang: value(data, 'language'),
    series: attr(
      all(data, 'meta').find((i) => attr(i, 'name') === 'calibre:series'),
      'content',
    ),
    description: value(data, 'description'),
    html: chapters.map((k) => chapter(files, k)).join(''),
  }
}
function office(files, docx) {
  const d = xml(files[docx ? 'word/document.xml' : 'content.xml'])
  const meta = xml(files[docx ? 'docProps/core.xml' : 'meta.xml'])
  const notes = new Map(
    all(xml(files['word/footnotes.xml']), 'footnote').map((n) => [attr(n, 'w:id'), n.textContent]),
  )
  const links = new Map(
    all(xml(files['word/_rels/document.xml.rels']), 'Relationship').map((n) => [
      attr(n, 'Id'),
      attr(n, 'Target'),
    ]),
  )
  function render(n) {
    const tag = n.localName
    if (n.nodeType === 3) return docx ? '' : esc(n.nodeValue)
    if (tag === 't') return esc(n.textContent)
    if (tag === 'br' || tag === 'line-break') return '<br>'
    if (tag === 'tab') return '    '
    if (tag === 'footnoteReference')
      return '<sup><a href="#note' + esc(attr(n, 'w:id')) + '">' + esc(attr(n, 'w:id')) + '</a></sup>'
    if (tag === 'blip' || tag === 'image') {
      const src = docx ? 'word/' + links.get(attr(n, 'r:embed')) : attr(n, 'xlink:href')
      return '<img src="' + esc(src) + '">'
    }
    const body = Array.from(n.childNodes, render).join('')
    const mapped = {
      tbl: 'table',
      table: 'table',
      tr: 'tr',
      'table-row': 'tr',
      tc: 'td',
      'table-cell': 'td',
      list: 'ul',
      'list-item': 'li',
    }[tag]
    if (mapped) return '<' + mapped + '>' + body + '</' + mapped + '>'
    if (tag === 'r') {
      let run = body
      for (const [key, wrap] of [
        ['i', 'i'],
        ['b', 'b'],
        ['u', 'u'],
        ['strike', 's'],
      ]) {
        const mark = first(n, key)
        if (mark && !['false', '0', 'none'].includes(attr(mark, 'w:val')))
          run = '<' + wrap + '>' + run + '</' + wrap + '>'
      }
      return run
    }
    if (tag === 's' && !docx) return ' '.repeat(clamp(+attr(n, 'text:c') || 1, 1, 100))
    if (tag === 'p' || tag === 'h') {
      const style = attr(first(n, 'pStyle'), 'w:val') || attr(n, 'text:style-name')
      const h = tag === 'h' || /heading|заголовок|title|^[1-6]$/i.test(style)
      return h ? '<h2>' + body + '</h2>' : '<p>' + body + '</p>'
    }
    return body
  }
  return {
    cover: files['docProps/thumbnail.jpeg'] || files['Thumbnails/thumbnail.png'],
    title: value(meta, 'title'),
    author: value(meta, 'creator'),
    html: clean(
      render(first(d, 'body')) +
        Array.from(notes, ([id, s]) =>
          s.trim() ? '<aside id="note' + esc(id) + '">' + esc(s) + '</aside>' : '',
        ).join(''),
      files,
    ),
  }
}
async function pdf(bytes) {
  const pdfjs = await import('/pdf.min.mjs')
  pdfjs.GlobalWorkerOptions.workerSrc = '/pdf.worker.min.mjs'
  const doc = await pdfjs.getDocument({
    data: bytes,
    isEvalSupported: false,
    cMapUrl: '/cmaps/',
    cMapPacked: true,
    standardFontDataUrl: '/standard_fonts/',
  }).promise
  const info = (await doc.getMetadata().catch(() => ({}))).info
  const toc = []
  async function visit(items) {
    for (const i of items || []) {
      try {
        const dest = typeof i.dest === 'string' ? await doc.getDestination(i.dest) : i.dest
        if (dest)
          toc.push({
            title: i.title,
            page: typeof dest[0] === 'number' ? dest[0] : await doc.getPageIndex(dest[0]),
          })
      } catch {}
      await visit(i.items)
    }
  }
  await visit(await doc.getOutline().catch(() => []))
  return {
    title: info?.Title,
    author: info?.Author,
    toc,
    count: doc.numPages,
    dispose: () => doc.destroy(),
    async zones(n) {
      const p = await doc.getPage(n + 1),
        v = p.getViewport({ scale: 1 })
      return (await p.getTextContent()).items
        .filter((t) => t.str)
        .map((t) => {
          const m = pdfjs.Util.transform(v.transform, t.transform)
          const height = Math.hypot(m[2], m[3])
          return {
            text: t.str + (t.hasEOL ? '\n' : ' '),
            x: m[4] / v.width,
            y: (m[5] - height * 0.85) / v.height,
            w: t.width / v.width,
            h: height / v.height,
            angle: Math.atan2(m[1], m[0]),
          }
        })
    },
    async text(n) {
      return (await this.zones(n)).map((z) => z.text).join('')
    },
    async draw(n, canvas, width) {
      const page = await doc.getPage(n + 1),
        v = page.getViewport({ scale: 1 })
      const viewport = page.getViewport({ scale: Math.min(width / v.width, 3300 / v.height) })
      canvas.width = viewport.width
      canvas.height = viewport.height
      await page.render({ canvasContext: canvas.getContext('2d'), viewport }).promise
    },
  }
}
const loadDjvu = djvuLoader(() => import('/djvu/djvu_rs.js'))
async function djvu(bytes) {
  const lib = await loadDjvu()
  const doc = lib.WasmDocument.from_bytes(bytes)
  return {
    count: doc.page_count(),
    dispose: () => doc.free(),
    zones(n) {
      const p = doc.page(n)
      try {
        const w = p.width_at(100),
          h = p.height_at(100),
          list = []
        for (const z of JSON.parse(p.text_zones_json(100) || '[]')) {
          const key = [z.x, z.y, z.w, z.h].join('/')
          if (list.length && list.at(-1).key === key) list.at(-1).text += z.t + ' '
          else list.push({ key, text: z.t + ' ', x: z.x / w, y: z.y / h, w: z.w / w, h: z.h / h })
        }
        return list
      } finally {
        p.free()
      }
    },
    text(n) {
      const zones = this.zones(n)
      if (zones.length) return zones.map((z) => z.text).join('')
      const p = doc.page(n)
      try {
        return p.text() || ''
      } finally {
        p.free()
      }
    },
    draw(n, canvas, width) {
      const p = doc.page(n)
      try {
        const dpi = clamp(Math.round((width * 100) / p.width_at(100)), 10, 450)
        canvas.width = p.width_at(dpi)
        canvas.height = p.height_at(dpi)
        canvas
          .getContext('2d')
          .putImageData(new ImageData(p.render(dpi), canvas.width, canvas.height), 0, 0)
      } finally {
        p.free()
      }
    },
  }
}
function comic(files) {
  const names = Object.keys(files)
    .filter((k) => imageRx.test(k))
    .sort((a, b) => a.localeCompare(b, 'ru', { numeric: true }))
  return {
    count: names.length,
    text: () => '',
    async draw(n, canvas, width) {
      const img = await createImageBitmap(new Blob([files[names[n]]]))
      canvas.width = Math.min(width, img.width)
      canvas.height = (img.height * canvas.width) / img.width
      canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height)
      img.close()
    },
  }
}
async function parseFile(name, bytes, choose) {
  const kind = ext(name)
  switch (kind) {
    case 'md':
    case 'markdown':
      return { html: clean(marked.parse(decode(bytes))) }
    case 'html':
    case 'htm':
      return { html: clean(decode(bytes)) }
    case 'txt':
      return { html: paragraphs(decode(bytes)) }
    case 'rtf':
      return { html: paragraphs(rtf(bytes)) }
    case 'fb2':
      return fb2(bytes)
    case 'epub':
      return epub(unpack(bytes))
    case 'docx':
    case 'odt':
      return office(unpack(bytes), kind === 'docx')
    case 'doc':
      return { html: paragraphs((await new Word().extract(new Reader(Buffer.from(bytes)))).getBody()) }
    case 'mobi':
    case 'azw3': {
      const book = await (kind === 'mobi' ? initMobiFile : initKf8File)(new File([bytes], name))
      const meta = book.getMetadata()
      return {
        cover: book.getCoverImage(),
        dispose: () => book.destroy(),
        title: meta.title,
        lang: meta.language,
        author: [meta.author].flat().join(', '),
        description: meta.description,
        html: book
          .getSpine()
          .map((c) => clean(book.loadChapter(c.id)?.html || ''))
          .join(''),
      }
    }
    case 'pdf':
      return pdf(bytes)
    case 'djv':
    case 'djvu':
      return djvu(bytes)
    case 'cbz':
    case 'cbr':
      return comic(kind === 'cbz' ? unpack(bytes) : await seven(bytes))
    case 'chm':
    case 'zip':
    case 'rar': {
      const files = kind === 'zip' ? unpack(bytes) : await seven(bytes)
      if (kind === 'chm') {
        const paths = Object.keys(files)
          .filter((f) => /\.html?$/i.test(f))
          .sort((a, b) => a.localeCompare(b, 'ru', { numeric: true }))
        const byName = new Map(paths.map((k) => [k.toLowerCase(), k]))
        const toc = Object.keys(files).find((k) => /\.hhc$/i.test(k))
        const outline = [],
          ordered = new Set()
        if (toc) {
          const index = new DOMParser().parseFromString(decode(files[toc]), 'text/html')
          for (const node of index.querySelectorAll('object')) {
            const attrs = Object.fromEntries(
              Array.from(node.querySelectorAll('param'), (el) => [
                attr(el, 'name').toLowerCase(),
                attr(el, 'value'),
              ]),
            )
            if (!attrs.local) continue
            const key =
              byName.get(path(toc, attrs.local).toLowerCase()) ||
              byName.get(attrs.local.split('#')[0].toLowerCase())
            if (key) {
              ordered.add(key)
              outline.push({
                title: attrs.name || key,
                anchor: key + '#' + (attrs.local.split('#')[1] || ''),
              })
            }
          }
        }
        for (const k of paths) ordered.add(k)
        return { outline, html: [...ordered].map((k) => chapter(files, k)).join('') }
      }
      const options = Object.keys(files).filter((f) =>
        /\.(fb2|epub|docx?|odt|txt|rtf|pdf|djvu?|cbz|cbr|mobi|azw3|chm|md|markdown|html?)$/i.test(f),
      )
      if (!options.length) return comic(files)
      const file = options.length === 1 ? options[0] : await choose(options)
      return { ...(await parse(file, files[file], choose)), member: file }
    }
    default:
      throw Error('Неизвестный формат')
  }
}

export async function parse(name, bytes, choose) {
  const info = await parseFile(name, bytes, choose)
  const links = new Set((info.html || '').match(/blob:https:\/\/reader\.invalid\/[\w-]+/g) || [])
  const dispose = info.dispose
  info.dispose = () => {
    for (const url of links) URL.revokeObjectURL(url)
    links.clear()
    dispose?.()
  }
  return info
}
export async function thumbnail(info) {
  const canvas = document.createElement('canvas')
  if (info.draw && info.count) await info.draw(0, canvas, 256)
  else {
    const src = info.cover
    if (!src) return
    let img
    if (src instanceof Uint8Array) img = await createImageBitmap(new Blob([src]))
    else if (/^(blob:|data:image\/)/i.test(src)) {
      img = new Image()
      img.src = src
      await img.decode()
    } else return
    const scale = Math.min(1, 256 / img.width, 420 / img.height)
    canvas.width = img.width * scale
    canvas.height = img.height * scale
    canvas.getContext('2d').drawImage(img, 0, 0, canvas.width, canvas.height)
    img.close?.()
  }
  if (canvas.width && canvas.height) return canvas.toDataURL('image/jpeg', 0.8).split(',')[1]
}
