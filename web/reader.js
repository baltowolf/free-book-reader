import { parse } from './formats.js'
import { clamp, esc, matches } from './core.js'
import {
  state,
  pref,
  save,
  marks,
  markCard,
  colors,
  editMark,
  act,
  btn,
  round,
  row,
  input,
  choices,
  val,
  icon,
  $,
  $$,
  busy,
  send,
  pick,
  message,
  sheet,
  close,
  confirm,
} from './ui.js'

let book,
  doc,
  done,
  page,
  count,
  offsets = [],
  full = '',
  toc = [],
  past = [],
  results = [],
  hit = -1,
  query = '',
  generation = 0,
  modeText = false,
  zoom = 1,
  crop = 0,
  selection,
  resize,
  scrollTimer,
  thumbnails,
  drawing = 0,
  member = '',
  position = null,
  queryVersion = 0,
  retainedOffset = 0
const themes = [
  ['День', '#fcfbf7', '#262722'],
  ['Ночь', '#151918', '#d6d9ce'],
  ['Сепия', '#f4e3bf', '#493b25'],
  ['Сумерки', '#28273c', '#d4cce1'],
  ['Консоль', '#0b1713', '#86dc97'],
]
export const active = () => !!book
const fixed = () => !!doc?.draw
const view = () => $('#viewport')
const body = () => $('#paper')
const isVertical = () => pref().vertical && !fixed()
const delay = () => new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)))
const collection = () => marks().filter((m) => m.book === book.id && (m.member || '') === member)
const goMark = (m) => {
  close()
  jump(fixed() ? m.page : atPage(m.offset ?? 0), true)
}
export function createMark(b, type, after) {
  const here = b === book
  const item = {
    id: 'mark-' + crypto.randomUUID(),
    book: b.id,
    type,
    at: Date.now(),
    member: here ? member : '',
    page: here ? page : 0,
    offset: here ? startOf(page) : 0,
    color: 0,
    quote: '',
  }
  if (here && selection && ['Цитата', 'Словарь', 'Заметка'].includes(type))
    Object.assign(item, selection)
  if (type === 'Закладка') {
    save(item)
    message('Закладка добавлена')
    after()
  } else editMark(item, after)
}
function choose(files) {
  busy(false)
  return new Promise((resolve, reject) => {
    let chosen = false
    sheet(
      'В архиве несколько книг',
      files
        .map((f) =>
          row('BookOpen', f, () => {
            chosen = true
            close()
            busy(true)
            resolve(f)
          }),
        )
        .join(''),
      () => {
        if (!chosen) reject(Error('Выбор отменён'))
      },
    )
  })
}
export async function openBook(b, after, mark, listen = false) {
  if (!b || book) return
  close()
  busy(true)
  book = b
  done = after
  page = 0
  past = []
  results = []
  hit = -1
  query = ''
  zoom = 1
  crop = 0
  modeText = false
  selection = null
  toc = []
  const id = ++generation
  try {
    const res = await fetch('/book/' + b.id)
    if (!res.ok) throw Error('Файл недоступен. Выберите его заново.')
    const loaded = await parse(b.name, new Uint8Array(await res.arrayBuffer()), (files) =>
      mark?.member && files.includes(mark.member) ? mark.member : choose(files),
    )
    if (id !== generation) {
      loaded.dispose?.()
      return
    }
    doc = loaded
    member = loaded.member || ''
    position = member ? b.positions?.find((p) => p.member === member) || { member } : b
    past = Array.isArray(position.history) ? position.history.slice(-25) : []
    zoom = clamp(Number(position.zoom) || 1, 1, 4)
    crop = clamp(Number(position.crop) || 0, 0, 25)
    modeText = !!(fixed() && position.modeText)
    retainedOffset = mark?.offset ?? position.offset ?? 0
    if (!doc.html && !doc.count) throw Error('В файле нет доступных страниц')
    if (!b.edited && !member)
      for (const k of ['title', 'author', 'series', 'lang', 'description'])
        if (doc[k] && typeof doc[k] === 'string') b[k] = doc[k]
    b.read = Math.max(Date.now(), Number(b.read || 0) + 1)
    if (b.status !== 'Прочитано') b.status = 'Читаю'
    $('#home').hidden = true
    $('#reading').hidden = false
    $('#reading').innerHTML =
      `<header>${round('ArrowLeft', 'В библиотеку', backReader)}<b class="grow">${esc(b.title)}</b>${round('Search', 'Найти', search)}${round('Bookmark', 'Закладка', bookmark)}</header>
  <div id="viewport"><article id="paper"></article></div>
  <aside id="footnotes" hidden></aside>
  <div id="selection" hidden>${round('Highlighter', 'Цитата', () => annotate('Цитата'))}${round('NotebookPen', 'Заметка', () => annotate('Заметка'))}${round('BookA', 'Словарь', () => annotate('Словарь'))}${round('Languages', 'Перевести', () => send('translate', { text: selection.quote }))}${round(
    'Copy',
    'Копировать',
    () => {
      send('copy', { text: selection.quote })
      message('Скопировано')
    },
  )}${round('Share2', 'Поделиться', () => send('text', { text: selection.quote }))}</div>
  <footer><div class="progress"><button id="number" ${act(goto)}></button><input id="seek" type="range" min="0"><small id="percent"></small></div>
  <div class="tools">${round('ListTree', 'Оглавление и записи', contents)}${round('LayoutGrid', 'Миниатюры', grid)}${round('Headphones', 'Слушать', listenMenu)}${round('Type', 'Настройки чтения', settings)}${round('Ellipsis', 'Ещё', extras)}</div></footer>`
    if (!fixed()) {
      body().innerHTML = doc.html
      body().lang = b.lang || 'ru'
      indexText()
      const refs = $$('[data-target]', body())
      const notes = new Map($$('[data-anchor]', body()).map((n) => [n.dataset.anchor, n]))
      doc.refs = refs
        .map((ref) => ({ ref, note: notes.get(ref.dataset.target) }))
        .filter(({ ref, note }) => note && note.textContent.length < 1200 && ref.textContent.length < 15)
      $('#reading').classList.toggle('hasnotes', doc.refs.length > 0)
      for (const image of $$('img', body())) image.onload = reflow
    }
    bind()
    style()
    await delay()
    if (!book || id !== generation) return
    await layout(retainedOffset, mark?.page ?? position.page ?? 0)
    if (mark?.length && fixed() && offsets.length) scrollToText(mark.offset, mark.length)
    busy(false)
    if (listen) listenMenu()
  } catch (err) {
    if (id === generation) {
      backReader()
      message(err.message || 'Не удалось открыть книгу')
      console.error(err.name, err.message, err.stack)
    }
  }
}
export function backReader() {
  if (!book) return
  ++generation
  ++queryVersion
  ++drawing
  clearTimeout(resize)
  clearTimeout(scrollTimer)
  close()
  busy(false)
  thumbnails?.disconnect()
  CSS.highlights?.clear()
  doc?.dispose?.()
  book = doc = selection = position = null
  member = ''
  full = ''
  offsets = []
  toc = []
  results = []
  const r = $('#reading')
  r.hidden = true
  r.replaceChildren()
  r.className = ''
  $('#home').hidden = false
  document.documentElement.style.removeProperty('--shade')
  send('display', { bg: '#f8f5ed', light: true, brightness: -1 })
  done?.()
}
export function readerRefresh() {
  if (book && state.rows[book.id]) {
    book = state.rows[book.id]
    position = member ? book.positions?.find((p) => p.member === member) || position : book
  }
  if (doc && body()) highlight()
}
function style() {
  const p = pref(),
    r = $('#reading')
  const [, bg, ink] = themes[p.theme] || themes[0]
  const bright = p.brightness
  send('display', {
    bg,
    light: [0, 2].includes(p.theme),
    brightness: bright < 0 ? -1 : Math.max(0.01, bright / 100),
    orientation: p.orientation,
    awake: p.awake,
  })
  document.documentElement.style.setProperty(
    '--shade',
    bright < 0 ? 0 : Math.max(0, (8 - bright) * 0.09),
  )
  r.style.cssText = `--bg:${bg};--ink:${ink};--margin:${p.margin}px;--size:${p.size}px;--line:${p.spacing};--weight:${p.weight};--indent:${p.indent}em;--align:${p.align === 'По ширине' ? 'justify' : 'start'};--hyphen:${p.hyphen ? 'auto' : 'none'}`
  const custom = state.fonts.includes(p.font)
  $('#custom').textContent = custom
    ? '@font-face{font-family:Personal;src:url("/font/' + encodeURIComponent(p.font) + '")}'
    : ''
  r.style.setProperty('--font', custom ? 'Personal' : p.font)
  r.classList.toggle('vertical', isVertical())
  r.classList.toggle('fixed', fixed())
}
function indexText() {
  offsets = []
  full = ''
  const tree = document.createTreeWalker(body(), NodeFilter.SHOW_TEXT)
  while (tree.nextNode()) {
    const node = tree.currentNode
    if (!node.length) continue
    offsets.push({ node, start: full.length })
    full += node.data
  }
}
function pos(n) {
  let low = 0,
    high = offsets.length - 1
  while (low < high) {
    const mid = Math.ceil((low + high) / 2)
    if (offsets[mid].start <= n) low = mid
    else high = mid - 1
  }
  const { node, start } = offsets[low]
  return [node, clamp(n - start, 0, node.length)]
}
function range(n, end) {
  const r = new Range()
  r.setStart(...pos(n))
  r.setEnd(...pos(end))
  return r
}
function pageFor(rect) {
  const v = view(),
    base = v.getBoundingClientRect()
  return Math.max(
    0,
    Math.floor(
      isVertical()
        ? (rect.top - base.top + v.scrollTop + 1) / v.clientHeight
        : (rect.left - base.left + v.scrollLeft + 1) / base.width,
    ),
  )
}
function atPage(n) {
  if (!full || fixed()) return 0
  n = clamp(n, 0, full.length - 1)
  let rect = range(n, n + 1).getClientRects()[0]
  if (!rect) rect = pos(n)[0].parentElement.getClientRects()[0]
  return rect ? clamp(pageFor(rect), 0, count - 1) : 0
}
function startOf(n) {
  if (fixed() || n === 0 || !full) return 0
  let low = 0,
    high = full.length
  while (low < high) {
    const mid = (low + high) >>> 1
    if (atPage(mid) < n) low = mid + 1
    else high = mid
  }
  return low
}
function highlight() {
  if (!CSS.highlights || !offsets.length) return
  CSS.highlights.clear()
  colors.forEach((c, i) => {
    const ranges = collection()
      .filter((m) => m.color === i && m.length && (!fixed() || m.page === page))
      .map((m) => range(m.offset, m.offset + m.length))
    CSS.highlights.set('c' + i, new Highlight(...ranges))
  })
  const found = results.filter((m) => !fixed() || m.page === page).slice(0, 3000)
  if (found.length)
    CSS.highlights.set(
      'found',
      new Highlight(...found.map((m) => range(m.offset, m.offset + query.length))),
    )
  if (hit >= 0 && results[hit] && (!fixed() || results[hit].page === page))
    CSS.highlights.set(
      'focus',
      new Highlight(range(results[hit].offset, results[hit].offset + query.length)),
    )
}
async function layout(offset, n) {
  style()
  const v = view()
  if (doc.refs?.length) $('#footnotes').hidden = false
  if (fixed()) {
    count = doc.count
    toc = doc.toc || []
  } else {
    v.scrollTo(0, 0)
    body().style.setProperty('--width', v.clientWidth + 'px')
    body().style.setProperty('--height', v.clientHeight + 'px')
    count = Math.max(1, Math.round(v.scrollWidth / v.getBoundingClientRect().width))
    if (isVertical()) count = Math.max(1, Math.ceil(v.scrollHeight / v.clientHeight))
    toc = $$('h1,h2,h3,h4', body()).map((h) => ({
      title: h.textContent.trim(),
      page: pageFor(h.getBoundingClientRect()),
    }))
    if (doc.outline?.length) {
      const anchors = new Map($$('[data-anchor]', body()).map((a) => [a.dataset.anchor, a]))
      const outline = doc.outline
        .filter((t) => anchors.has(t.anchor))
        .map((t) => ({ title: t.title, page: pageFor(anchors.get(t.anchor).getBoundingClientRect()) }))
      if (outline.length) toc = outline
    }
    n = atPage(offset)
  }
  await jump(n, false, offset)
}
function textLayer(parent, zones) {
  if (!zones.length) return
  const layer = document.createElement('div')
  layer.className = 'text-overlay'
  const ctx = document.createElement('canvas').getContext('2d')
  const width = parent.getBoundingClientRect().width,
    height = parent.getBoundingClientRect().height
  for (const z of zones) {
    const el = document.createElement('span')
    const font = Math.max(1, height * z.h)
    ctx.font = font + 'px sans-serif'
    const scale = (z.w * width) / (ctx.measureText(z.text.trimEnd()).width || 1)
    el.style.cssText = `top:${z.y * 100}%;left:${z.x * 100}%;font-size:${font}px;transform:rotate(${z.angle || 0}rad) scaleX(${scale || 1})`
    el.textContent = z.text
    layer.append(el)
  }
  parent.append(layer)
}
function scrollToText(offset, length) {
  if (!offsets.length) return
  const r = range(offset, offset + length).getBoundingClientRect(),
    v = view(),
    box = v.getBoundingClientRect()
  v.scrollTop += r.top - box.top - v.clientHeight * 0.35
  v.scrollLeft += r.left - box.left - v.clientWidth * 0.3
}
async function jump(n, remember = false, anchor = null) {
  if (!book || !doc || !view()) return
  const renderId = ++drawing
  if (remember && n !== page) {
    past.push(page)
    past = past.slice(-25)
  }
  page = clamp(Math.trunc(n) || 0, 0, count - 1)
  selection = null
  $('#selection').hidden = true
  const v = view()
  if (fixed()) {
    const requested = page,
      d = doc
    const el = document.createElement(modeText ? 'div' : 'canvas')
    if (modeText) {
      el.className = 'extracted'
      el.textContent = (await d.text(page)) || 'У страницы нет текстового слоя'
    } else await d.draw(page, el, Math.min(2600, Math.round(v.clientWidth * devicePixelRatio * zoom)))
    const zones =
      !modeText && d.zones
        ? await Promise.resolve()
            .then(() => d.zones(requested))
            .catch(() => [])
        : []
    if (renderId !== drawing || requested !== page || d !== doc) return
    body().replaceChildren(el)
    if (!modeText) {
      const holder = document.createElement('div')
      holder.className = 'facsimile'
      holder.style.width = zoom * (100 + crop * 2) + '%'
      holder.style.marginLeft = -crop + '%'
      body().replaceChildren(holder)
      holder.append(el)
      textLayer(holder, zones)
      el.style.filter =
        pref().theme === 1 ? 'invert(1) hue-rotate(180deg)' : pref().theme === 2 ? 'sepia(.4)' : ''
    }
    v.scrollTo(0, 0)
    indexText()
  } else if (isVertical()) v.scrollTop = v.clientHeight * page
  else v.scrollLeft = v.getBoundingClientRect().width * page
  retainedOffset = anchor ?? startOf(page)
  progress()
  highlight()
}
function progress() {
  if (!fixed() && doc.refs?.length) {
    const area = $('#footnotes')
    area.replaceChildren()
    area.hidden = false
    for (const { ref, note } of doc.refs) {
      if (pageFor(ref.getBoundingClientRect()) !== page) continue
      const line = document.createElement('div')
      line.textContent = ref.textContent + ' ' + note.textContent
      area.append(line)
    }
  }
  const pct = Math.round(((page + 1) * 100) / count)
  $('#seek').max = count - 1
  $('#seek').value = page
  $('#number').textContent = page + 1 + ' / ' + count
  $('#percent').textContent = pct + '%'
  const bookmarked = collection().some(
    (m) => m.type === 'Закладка' && (fixed() ? m.page : atPage(m.offset)) === page,
  )
  $('#reading header button:last-child').classList.toggle('marked', bookmarked)
  const values = {
    page,
    offset: retainedOffset,
    percent: pct,
    read: Math.max(Date.now(), Number(book.read || 0) + 1),
    history: past,
    zoom,
    crop,
    modeText,
  }
  Object.assign(book, values)
  if (member) {
    position = { ...values, member }
    book.positions = [...(book.positions || []).filter((p) => p.member !== member), position]
    book.member = member
  }
  save(book, [
    ...Object.keys(values),
    'positions',
    'member',
    'status',
    ...(!member && !book.edited ? ['title', 'author', 'series', 'lang', 'description'] : []),
  ])
}
function bookmark() {
  const exists = collection().find(
    (m) => m.type === 'Закладка' && (fixed() ? m.page : atPage(m.offset)) === page,
  )
  if (exists) {
    save({ ...exists, deleted: true })
    message('Закладка снята')
    progress()
  } else createMark(book, 'Закладка', progress)
}
function annotate(type) {
  createMark(book, type, () => {
    highlight()
    progress()
  })
  $('#selection').hidden = true
  selection = null
}
document.addEventListener('selectionchange', () => {
  if (!book || !body()) return
  const s = getSelection()
  if (!s.rangeCount || s.isCollapsed || !body().contains(s.anchorNode)) {
    if ($('#selection')) $('#selection').hidden = true
    return
  }
  const r = s.getRangeAt(0),
    pre = new Range()
  pre.selectNodeContents(body())
  pre.setEnd(r.startContainer, r.startOffset)
  selection = { quote: r.toString(), offset: pre.toString().length, length: r.toString().length }
  $('#selection').hidden = !selection.quote.trim()
})
function bind() {
  const v = view()
  $('#seek').oninput = (e) => jump(+e.target.value)
  let touch,
    onEdge,
    swiped = 0,
    pinch,
    atStart,
    atEnd
  v.ontouchstart = (e) => {
    atStart = v.scrollTop <= 1
    atEnd = v.scrollTop + v.clientHeight >= v.scrollHeight - 2
    touch = e.touches[0]
    onEdge = touch.clientX - v.getBoundingClientRect().left < 22
    pinch = e.touches.length > 1 ? distance(e) : 0
    function distance(ev) {
      return Math.hypot(ev.touches[1].clientX - touch.clientX, ev.touches[1].clientY - touch.clientY)
    }
  }
  v.addEventListener(
    'touchmove',
    (e) => {
      if (!touch) return
      if (pinch && fixed() && e.touches.length > 1) {
        e.preventDefault()
        const [a, b] = e.touches,
          dist = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY)
        zoom = clamp((zoom * dist) / pinch, 1, 4)
        pinch = dist
        if ($('.facsimile', v)) $('.facsimile', v).style.width = zoom * (100 + 2 * crop) + '%'
      } else if (onEdge && !pinch && Math.abs(touch.clientY - e.touches[0].clientY) > 3) {
        e.preventDefault()
        const p = pref()
        p.brightness = clamp(
          (p.brightness < 0 ? 50 : p.brightness) +
            Math.round((touch.clientY - e.touches[0].clientY) / 3),
          0,
          100,
        )
        touch = e.touches[0]
        style()
        message('Яркость ' + p.brightness + '%')
      }
    },
    { passive: false },
  )
  v.ontouchend = (e) => {
    if (!touch) return
    if (pinch) {
      if (!e.touches.length) {
        jump(page)
        touch = null
      }
      return
    }
    if (onEdge) save(pref())
    const dx = touch.clientX - e.changedTouches[0].clientX,
      dy = touch.clientY - e.changedTouches[0].clientY
    if (
      fixed() &&
      pref().vertical &&
      zoom === 1 &&
      !onEdge &&
      Math.abs(dy) > 58 &&
      Math.abs(dy) > Math.abs(dx) &&
      ((atStart && dy < 0) || (atEnd && dy > 0))
    ) {
      swiped = Date.now()
      jump(page + Math.sign(dy))
    } else if (
      !isVertical() &&
      zoom === 1 &&
      getSelection().isCollapsed &&
      Math.abs(dx) > 48 &&
      Math.abs(dx) > Math.abs(dy)
    ) {
      swiped = Date.now()
      jump(page + Math.sign(dx))
    }
  }
  v.onclick = (e) => {
    if (!getSelection().isCollapsed || Date.now() - swiped < 300) return
    const link = e.target.closest('[data-target]')
    if (link) {
      const el = $$('[data-anchor]', body()).find((n) => n.dataset.anchor === link.dataset.target)
      if (el)
        sheet(
          'Сноска',
          '<p>' +
            esc(el.textContent) +
            '</p>' +
            btn(
              'ArrowRight',
              'Перейти',
              () => {
                close()
                jump(pageFor(el.getBoundingClientRect()), true)
              },
              'primary wide',
            ),
        )
      return
    }
    if (e.clientY - v.getBoundingClientRect().top < 60) {
      if (e.clientX < 62) {
        pref().theme = pref().theme === 1 ? 0 : 1
        apply()
        return
      }
      if (e.clientX > innerWidth - 62) return bookmark()
    }
    if (e.clientX < innerWidth * 0.3) jump(page - 1)
    else if (e.clientX > innerWidth * 0.7) jump(page + 1)
    else {
      $('#reading').classList.toggle('focus')
      reflow()
    }
  }
  v.onscroll = () => {
    if (!isVertical()) return
    clearTimeout(scrollTimer)
    scrollTimer = setTimeout(() => {
      if (!book || !view()) return
      page =
        v.scrollHeight - v.scrollTop - v.clientHeight < 2
          ? count - 1
          : Math.floor(v.scrollTop / v.clientHeight)
      retainedOffset = startOf(page)
      progress()
    }, 180)
  }
}
function reflow() {
  clearTimeout(resize)
  resize = setTimeout(() => {
    if (book && doc && body()) layout(retainedOffset, page)
  }, 100)
}
window.addEventListener('resize', reflow)
document.fonts.addEventListener('loadingdone', reflow)
function apply() {
  save(pref())
  style()
  reflow()
}
function goto() {
  const start = toc.filter((t) => t.page <= page).pop()?.page || 0,
    end = toc.find((t) => t.page > page)?.page || count
  sheet(
    'Перейти на страницу',
    `<p>В главе · ${page - start + 1} из ${end - start}</p>` +
      input('page', 'Страница книги', page + 1, 'number') +
      btn(
        'ArrowRight',
        'Перейти',
        () => {
          const n = +val('page')
          close()
          jump(n - 1, true)
        },
        'primary wide',
      ),
  )
}
function contents() {
  const list = collection()
  sheet(
    'Оглавление и записи',
    btn(
      'NotebookPen',
      'Добавить заметку',
      () => {
        selection = null
        annotate('Заметка')
      },
      'wide',
    ) +
      list
        .map((m) =>
          markCard(m, goMark, () => {
            highlight()
            contents()
          }),
        )
        .join('') +
      '<h3>Оглавление</h3>' +
      (toc
        .map((t) =>
          row(
            'BookOpen',
            t.title,
            () => {
              close()
              jump(t.page, true)
            },
            'Страница ' + (t.page + 1),
          ),
        )
        .join('') || '<p>Заголовков нет</p>') +
      '<h3>История переходов</h3>' +
      past
        .slice(-25)
        .reverse()
        .map((n) =>
          row('Clock', 'Страница ' + (n + 1), () => {
            close()
            jump(n)
          }),
        )
        .join(''),
  )
}
function extras() {
  sheet(
    'Книга',
    (state.kids?.length
      ? ''
      : row('Baby', 'Детский режим', () => {
          const id = book.id
          backReader()
          window.reader.child(id)
        })) +
      row('NotebookPen', 'Отзыв о книге', () => annotate('Отзыв')) +
      row('Clock', 'История и заметки', contents) +
      (state.kids?.length
        ? ''
        : row('PanelsTopLeft', 'Новое окно', () => {
            close()
            send('window', { id: book.id })
          })) +
      (fixed()
        ? row('FileText', modeText ? 'Показать оригинал' : 'Текст страницы', () => {
            close()
            modeText = !modeText
            jump(page)
          })
        : '') +
      row('CircleStop', 'Остановить озвучку', () => {
        close()
        send('stop')
      }),
  )
}
function grid() {
  sheet('Миниатюры', '<div id="tiles"></div>', () => thumbnails?.disconnect())
  const tiles = $('#tiles')
  let pending = Promise.resolve()
  thumbnails = new IntersectionObserver(
    (items) => {
      for (const item of items) {
        const el = item.target,
          n = +el.dataset.n
        el.replaceChildren()
        if (!item.isIntersecting) continue
        pending = pending
          .then(async () => {
            if (!el.isConnected || el.childElementCount) return
            if (fixed()) {
              const canvas = document.createElement('canvas')
              await doc.draw(n, canvas, 250)
              el.append(canvas)
            } else {
              const copy = body().cloneNode(true)
              copy.removeAttribute('id')
              copy.className = 'mini'
              for (const key of [
                '--weight',
                '--align',
                '--hyphen',
                '--indent',
                '--font',
                '--size',
                '--line',
              ])
                copy.style.setProperty(key, $('#reading').style.getPropertyValue(key))
              const width = view().getBoundingClientRect().width,
                height = view().getBoundingClientRect().height
              const ratio = el.getBoundingClientRect().width / width
              copy.style.cssText += `;width:${width}px;height:${isVertical() ? 'auto' : height + 'px'};transform:scale(${ratio}) translate(${isVertical() ? 0 : -n * width}px,${isVertical() ? -n * height : 0}px);font-family:${getComputedStyle(body()).fontFamily};font-size:${pref().size}px;line-height:${pref().spacing};column-width:${isVertical() ? 'auto' : width + 'px'};column-gap:0`
              el.style.height = height * ratio + 'px'
              el.append(copy)
            }
          })
          .catch(console.warn)
      }
    },
    { root: $('.sheet') },
  )
  tiles.innerHTML = Array.from(
    { length: count },
    (_, n) =>
      `<button class="${n === page ? 'chosen' : ''}" ${act(() => {
        close()
        jump(n, true)
      })}><div class="tile" data-n="${n}"></div>${n + 1}</button>`,
  ).join('')
  $$('.tile').forEach((t) => thumbnails.observe(t))
  $('.chosen', tiles)?.scrollIntoView({ block: 'center' })
}
async function scanText(begin, fn, valid = () => true) {
  const current = doc
  for (let n = begin; n < count && doc === current && valid(); n++) {
    const value = await current.text(n)
    if (doc !== current || !valid()) return
    fn(value, n)
    if (n % 12 === 11) await new Promise((r) => setTimeout(r, 0))
  }
}
function search() {
  sheet(
    'Поиск в книге',
    input('query', 'Текст', query) +
      btn('Search', 'Найти', find, 'primary wide') +
      '<div id="found"></div>',
  )
  $('#f-query').onkeydown = (e) => {
    if (e.key === 'Enter') find()
  }
  if (results.length) present()
  else $('#f-query').focus()
  async function find() {
    query = val('query')
    hit = -1
    results = []
    const request = ++queryVersion
    if (!query) {
      $('#found').replaceChildren()
      highlight()
      return
    }
    $('#found').textContent = 'Ищем…'
    const collect = (s, n) => {
      if (request !== queryVersion) return
      for (const offset of matches(s, query))
        results.push({
          offset,
          page: n,
          preview: s.slice(Math.max(0, offset - 30), offset + query.length + 50),
        })
    }
    if (fixed()) await scanText(0, collect, () => request === queryVersion)
    else collect(full, 0)
    present()
    highlight()
  }
  function present() {
    if (!$('#found')) return
    $('#found').innerHTML =
      '<p>Совпадений: ' +
      results.length +
      '</p>' +
      results
        .slice(0, 300)
        .map((r, i) => row('Search', r.preview, () => showHit(i)))
        .join('')
  }
}
async function showHit(i) {
  close()
  hit = (i + results.length) % results.length
  const r = results[hit]
  if (fixed() && !doc.zones) modeText = true
  await jump(fixed() ? r.page : atPage(r.offset), true)
  if (!book || !view()) return
  if (fixed()) {
    if (!offsets.length) {
      modeText = true
      await jump(r.page)
    }
    scrollToText(r.offset, query.length)
  }
  $('.hit')?.remove()
  $('#reading').insertAdjacentHTML(
    'beforeend',
    `<div class="hit">${round('ArrowLeft', 'Предыдущее', () => showHit(hit - 1))}${hit + 1} / ${results.length}${round('ArrowRight', 'Следующее', () => showHit(hit + 1))}${round(
      'X',
      'Закрыть',
      () => {
        $('.hit').remove()
        results = []
        hit = -1
        highlight()
      },
    )}</div>`,
  )
}
function listenMenu() {
  const p = pref()
  sheet(
    'Чтение вслух',
    choices('rate', 'Скорость', [0.6, 0.8, 1, 1.2, 1.5, 1.8, 2], p.rate) +
      choices('timer', 'Таймер сна, минут · 0 без таймера', [0, 10, 20, 30, 45, 60, 90], p.timer) +
      input('lang', 'Язык голоса', book.lang || p.voice || (/[а-яё]/i.test(full) ? 'ru' : 'en')) +
      btn(
        'Play',
        'С текущей страницы',
        async () => {
          p.rate = +val('rate')
          p.timer = +val('timer')
          p.voice = val('lang')
          save(p)
          close()
          let text = ''
          if (fixed()) {
            busy(true)
            await scanText(page, (s) => {
              text += s + '\n'
            })
            busy(false)
          } else {
            if (!full.trim()) return message('Нет текста для озвучки')
            const readRange = range(startOf(page), full.length)
            const chunk = document.createElement('div')
            chunk.append(readRange.cloneContents())
            for (const block of $$('p,br,h1,h2,h3,h4,li', chunk)) block.append('\n')
            text = chunk.textContent
          }
          if (!book) return
          if (!text.trim()) return message('Нет текста для озвучки')
          send('speak', { title: book.title, text, rate: p.rate, timer: p.timer, lang: p.voice })
          message('Управление в уведомлении')
        },
        'primary wide',
      ) +
      btn(
        'CircleStop',
        'Остановить',
        () => {
          close()
          send('stop')
        },
        'wide',
      ) +
      row(
        'Download',
        'Установить голоса Android',
        () => send('voices'),
        'Для чтения без сети загрузите голос нужного языка. Системный синтезатор может использовать интернет.',
      ),
  )
}
function settings() {
  const p = pref(),
    fonts = ['Lora', 'Manrope', 'serif', 'sans-serif', 'monospace', ...state.fonts]
  const slider = (k, l, v, min, max, step = 1) =>
    `<label>${l} <output>${v}</output><input type="range" id="f-${k}" min="${min}" max="${max}" step="${step}" value="${v}"></label>`
  sheet(
    'Вид страницы',
    `<div class="chips">${themes
      .map(
        ([label, bg, fg], i) =>
          `<button class="${i === p.theme ? 'chosen' : ''}" style="background:${bg};color:${fg}" ${act(
            () => {
              p.theme = i
              apply()
              settings()
            },
          )}>${label}</button>`,
      )
      .join('')}</div>` +
      slider('brightness', 'Яркость · −1 авто', p.brightness, -1, 100) +
      (fixed() && !modeText
        ? slider('zoom', 'Масштаб', zoom, 1, 4, 0.1) + slider('crop', 'Обрезка краёв, %', crop, 0, 25)
        : choices('font', 'Шрифт', fonts, p.font) +
          btn('Plus', 'Загрузить свой шрифт', () => pick(12), 'wide') +
          slider('size', 'Размер', p.size, 12, 42) +
          slider('spacing', 'Межстрочный интервал', p.spacing, 1, 2.4, 0.05) +
          slider('indent', 'Отступ абзаца', p.indent, 0, 3, 0.25) +
          choices('align', 'Выравнивание', ['По ширине', 'По левому краю'], p.align) +
          choices(
            'weight',
            'Начертание',
            ['Обычное', 'Жирное'],
            p.weight === 700 ? 'Жирное' : 'Обычное',
          ) +
          choices('hyphen', 'Переносы', ['Выкл', 'Авто'], p.hyphen ? 'Авто' : 'Выкл')) +
      slider('margin', 'Поля', p.margin, 4, 54) +
      choices(
        'orientation',
        'Ориентация',
        ['Авто', 'Вертикальная', 'Горизонтальная'],
        ['Авто', 'Вертикальная', 'Горизонтальная'][p.orientation],
      ) +
      choices(
        'vertical',
        'Листание',
        ['По горизонтали', 'По вертикали'],
        p.vertical ? 'По вертикали' : 'По горизонтали',
      ) +
      choices(
        'awake',
        'Экран',
        ['Системное отключение', 'Не гасить'],
        p.awake ? 'Не гасить' : 'Системное отключение',
      ) +
      btn('Check', 'Готово', close, 'wide primary'),
  )
  for (const el of $$('.sheet input,.sheet select'))
    el.oninput = () => {
      const k = el.id.slice(2)
      if (el.type === 'range') {
        el.previousElementSibling.textContent = el.value
        if (k === 'zoom') zoom = +el.value
        else if (k === 'crop') crop = +el.value
        else p[k] = +el.value
      } else if (k === 'weight') p.weight = el.selectedIndex ? 700 : 400
      else if (k === 'orientation') p.orientation = el.selectedIndex
      else if (['awake', 'vertical', 'hyphen'].includes(k)) p[k] = !!el.selectedIndex
      else p[k] = el.value
      apply()
    }
}
