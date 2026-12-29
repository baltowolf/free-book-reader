import { ext, esc, decode, rtf, clamp } from './core.js'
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
    ALLOWED_ATTR: ['id', 'href', 'src', 'alt', 'lang', 'dir'],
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
    const ref = attr(a, 'href')
    a.removeAttribute('href')
    if (ref.includes('#')) a.dataset.target = ref.split('#').pop()
  }
  for (const a of holder.querySelectorAll('[id]')) {
    a.dataset.anchor = a.id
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
      }[n.localName] || 'span'
    const href = n.getAttributeNS?.('http://www.w3.org/1999/xlink', 'href') || attr(n, 'href')
    if (n.localName === 'image') return '<img src="' + esc(images.get(href.slice(1))) + '">'
    if (n.localName === 'empty-line') return '<br>'
    const body = Array.from(n.childNodes, render).join('')
    return `<${tag} ${attr(n, 'id') ? 'id="' + esc(attr(n, 'id')) + '"' : ''} ${href ? 'href="' + esc(href) + '"' : ''}>${body}</${tag}>`
  }
  return {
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
  return {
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
    html: chapters.map((k) => '<section>' + clean(decode(files[k]), files, k) + '</section>').join(''),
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
    if (tag === 'r')
      return first(n, 'b') ? '<b>' + body + '</b>' : first(n, 'i') ? '<i>' + body + '</i>' : body
    if (tag === 'p' || tag === 'h') {
      const style = attr(first(n, 'pStyle'), 'w:val') || attr(n, 'text:style-name')
      const h = tag === 'h' || /heading|заголовок|title|^[1-6]$/i.test(style)
      return h ? '<h2>' + body + '</h2>' : '<p>' + body + '</p>'
    }
    return body
  }
  return {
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
    async text(n) {
      const p = await doc.getPage(n + 1)
      return (await p.getTextContent()).items.map((t) => t.str + (t.hasEOL ? '\n' : ' ')).join('')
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
async function djvu(bytes) {
  const lib = await import('/djvu/djvu_rs.js')
  await lib.default()
  const doc = lib.WasmDocument.from_bytes(bytes)
  return {
    count: doc.page_count(),
    dispose: () => doc.free(),
    text(n) {
      const page = doc.page(n)
      try {
        return page.text() || ''
      } finally {
        page.free()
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
export async function parse(name, bytes, choose) {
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
      if (kind === 'chm')
        return {
          html: Object.keys(files)
            .filter((f) => /\.html?$/i.test(f))
            .sort()
            .map((f) => clean(decode(files[f]), files, f))
            .join(''),
        }
      const options = Object.keys(files).filter((f) =>
        /\.(fb2|epub|docx?|odt|txt|rtf|pdf|djvu?|cbz|cbr|mobi|azw3|chm|md|markdown|html?)$/i.test(f),
      )
      if (!options.length) return comic(files)
      const file = options.length === 1 ? options[0] : await choose(options)
      return parse(file, files[file], choose)
    }
    default:
      throw Error('Неизвестный формат')
  }
}
