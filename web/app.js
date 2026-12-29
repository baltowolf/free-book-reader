import { esc, ext, filterBooks, field, normalize } from './core.js'
import {
  state,
  pref,
  save,
  marks,
  markCard,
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
  defaults,
} from './ui.js'
import { art } from './art.js'
import { openBook, backReader, active, readerRefresh, createMark } from './reader.js'
import { parse } from './formats.js'

let tab = 0,
  filter = 'Все',
  q = '',
  group = '',
  key = '',
  searching = false,
  notes = 'Все',
  kids = null
const titles = ['Библиотека', 'Полки', 'Записи', 'Ещё']
const filters = ['Все', 'Читаю', 'Избранное', 'В планах', 'Прочитано', 'Загрузки', 'Дубликаты']
const groups = {
  collections: 'Коллекции',
  author: 'Авторы',
  series: 'Серии',
  format: 'Форматы',
  folder: 'Папки',
}
const sorts = {
  read: 'Дата чтения',
  title: 'Название',
  name: 'Имя файла',
  format: 'Формат',
  size: 'Размер',
  modified: 'Дата изменения',
}
const books = () => Object.values(state.rows).filter((b) => b.sources?.length && !b.hidden)
const size = (n) => (n > 1048576 ? (n / 1048576).toFixed(1) + ' МБ' : Math.ceil(n / 1024) + ' КБ')
const reset = () => {
  group = key = q = ''
  filter = 'Все'
  searching = false
}
function navigate(n) {
  reset()
  tab = n
  close()
  render()
}
function select(g, k) {
  navigate(0)
  group = g
  key = k
  render()
}
function cover(b) {
  const t = b.sample ? 0 : Number.parseInt(b.id.slice(0, 4), 16) % 5
  return `<div class="cover c${t}">${b.sample ? art : `<strong>${esc(b.title.slice(0, 42))}</strong><i></i><small>${esc((b.author || '').slice(0, 28))}</small>`}</div>`
}
const read = (b) => openBook(b, render)
function bookCard(b) {
  const go = () => read(b)
  return `<article class="card"><button class="book" ${act(go)}>${cover(b)}<div class="details"><b>${esc(b.title)}</b>
 <span>${esc(b.author || b.series || 'Автор неизвестен')}</span><small>${esc(ext(b.name).toUpperCase())} · ${size(b.size)}${b.percent ? ' · ' + b.percent + '%' : ''}${b.star ? ' ♥' : ''}</small></div></button>${kids ? '' : round('Ellipsis', 'О книге ' + b.title, () => about(b))}</article>`
}
function libraryList() {
  const p = pref()
  const visible = filterBooks(books(), { filter, q, group, key, sort: p.sort, desc: p.desc }).filter(
    (b) => !kids || kids.includes(b.id),
  )
  const list = $('#list')
  list.className = 'books view' + (kids ? 3 : p.view)
  list.innerHTML =
    visible.slice(0, 100).map(bookCard).join('') ||
    '<div class="empty">На этой полке пока нет книг</div>'
  if (visible.length > 100) {
    let limit = 100
    const more = () => {
      list.insertAdjacentHTML(
        'beforeend',
        visible
          .slice(limit, limit + 100)
          .map(bookCard)
          .join(''),
      )
      limit += 100
      if (visible.length > limit)
        list.insertAdjacentHTML(
          'beforeend',
          btn(
            'Plus',
            'Показать ещё',
            (e) => {
              e.target.closest('button').remove()
              more()
            },
            'wide',
          ),
        )
    }
    list.insertAdjacentHTML(
      'beforeend',
      btn(
        'Plus',
        'Показать ещё',
        (e) => {
          e.target.closest('button').remove()
          more()
        },
        'wide',
      ),
    )
  }
  if ($('#count')) $('#count').textContent = visible.length
}
function sortMenu() {
  const p = pref()
  const change = (k, v) => {
    p[k] = v
    save(p)
    render()
    sortMenu()
  }
  sheet(
    'Вид библиотеки',
    `<div class="views">${['Полный', 'Краткий', 'Эскизы', 'Сетка'].map((x, i) => btn(['Rows3', 'List', 'PanelsTopLeft', 'LayoutGrid'][i], x, () => change('view', i), p.view === i ? 'on' : '')).join('')}</div>
 <div class="spread"><h3>Сортировка</h3>${btn('ArrowDownUp', p.desc ? 'По убыванию' : 'По возрастанию', () => change('desc', !p.desc))}</div>` +
      Object.entries(sorts)
        .map(([k, v]) =>
          row(p.sort === k ? 'Check' : '', v, () => {
            change('sort', k)
            close()
          }),
        )
        .join(''),
  )
}
function add() {
  sheet(
    'Пополнить библиотеку',
    row('FilePlus2', 'Выбрать книги', () => pick(10), 'Один или несколько файлов') +
      row(
        'FolderPlus',
        'Подключить папку',
        () => pick(11),
        'Автопоиск при открытии приложения, включая вложенные папки',
      ) +
      row('RefreshCw', 'Проверить папки', () => {
        close()
        busy(true)
        send('scan')
      }) +
      '<p>EPUB, FB2, PDF, DjVu, DOC, DOCX, RTF, ODT, MOBI, AZW3, CBR, CBZ, CHM, TXT, Markdown, HTML, ZIP и RAR</p>',
  )
}
function library() {
  const latest = filterBooks(books(), {})[0]
  if (kids)
    return `<header><h2>Детская полка</h2>${round('X', 'Выйти', leaveKids)}</header><div id="list"></div>`
  const hero = !searching && !group && latest && filter === 'Все'
  return `<header>${group || searching ? round('ArrowLeft', 'Назад', () => navigate(0)) : '<div class="brand">' + icon('BookOpen', 23) + ' Free Book Reader</div>'}<div class="grow"></div>
 ${round('Search', 'Поиск', () => {
   searching = true
   render()
   $('#query').focus()
 })}${round('Plus', 'Добавить', add, 'accent')}</header>
 ${hero ? `<section class="hero" ${act(() => read(latest))}>${art}<div class="eyebrow">${latest.read ? 'Продолжить чтение' : latest.sample ? 'Рассказ в подарок' : 'На вашей полке'}</div><h1>${esc(latest.title)}</h1><p>${esc(latest.author || ext(latest.name).toUpperCase())}</p><div class="resume">${icon('BookOpenText', 18)}${latest.read ? 'Продолжить' : 'Читать'}${latest.percent ? ' · ' + latest.percent + '%' : ''}</div></section>` : ''}
 ${searching ? '<input id="query" placeholder="Название, автор, серия, язык, формат" value="' + esc(q) + '">' : ''}
 <div class="spread"><h2>${esc(group ? key : 'Мои книги')} <small id="count"></small></h2>${round('SlidersHorizontal', 'Вид и сортировка', sortMenu)}</div>
 <div class="chips filters">${filters
   .map((x) =>
     btn(
       '',
       x,
       () => {
         filter = x
         const scroll = $('.filters').scrollLeft
         render()
         $('.filters').scrollLeft = scroll
       },
       filter === x ? 'on' : '',
     ),
   )
   .join('')}</div>
 <div id="list"></div>${!group && !q && filter === 'Все' ? btn('FolderPlus', 'Подключить папку', () => pick(11), 'dashed wide') : ''}`
}
function collection(b) {
  const p = pref(),
    tags = new Set(b.collections || [])
  const all = new Set([...p.collections, ...books().flatMap((v) => v.collections || [])])
  sheet(
    'Коллекции',
    Array.from(
      all,
      (k, i) =>
        `<label class="tick"><input type="checkbox" value="${esc(k)}" ${tags.has(k) ? 'checked' : ''}>${esc(k)}</label>`,
    ).join('') +
      input('new', 'Новая коллекция') +
      btn(
        'Check',
        'Готово',
        () => {
          b.collections = [
            ...new Set([...$$('.tick input:checked').map((i) => i.value), val('new')].filter(Boolean)),
          ]
          p.collections = [...new Set([...p.collections, ...b.collections])]
          save(p)
          save(b)
          close()
          render()
        },
        'wide primary',
      ),
  )
}
function edit(b) {
  const labels = { title: 'Название', author: 'Автор', series: 'Серия', lang: 'Язык (ru, en…)' }
  sheet(
    'Сведения о книге',
    Object.entries(labels)
      .map(([k, l]) => input(k, l, b[k]))
      .join('') +
      `<label>Аннотация<textarea id="f-description">${esc(b.description)}</textarea></label>` +
      btn(
        'Check',
        'Сохранить',
        () => {
          if (!val('title')) return message('Укажите название')
          for (const k of [...Object.keys(labels), 'description']) b[k] = val(k)
          b.edited = true
          save(b)
          render()
          about(b)
        },
        'primary wide',
      ),
  )
}
function about(b) {
  const set = (k, v) => {
    b[k] = v
    save(b)
    render()
    about(b)
  }
  sheet(
    b.title,
    `<p>${esc([b.author, b.series, b.lang, size(b.size)].filter(Boolean).join(' · '))}</p><p>${esc(b.description)}</p><div class="flex">
 ${btn('BookOpen', 'Читать', () => read(b), 'primary grow')}${round('Headphones', 'Слушать', () => openBook(b, render, null, true))}${round('Heart', 'Избранное', () => set('star', !b.star), b.star ? 'accent' : '')}</div>
 <div class="chips">${[filters[1], filters[3], filters[4]].map((x) => btn('', x, () => set('status', b.status === x ? '' : x), x === b.status ? 'on' : '')).join('')}</div>` +
      row('Pencil', 'Изменить сведения', () => edit(b)) +
      row('Layers', 'Коллекции', () => collection(b), b.collections?.join(', ')) +
      row('NotebookPen', 'Оставить отзыв', () => createMark(b, 'Отзыв', render)) +
      row('PanelsTopLeft', 'Открыть в новом окне', () => {
        close()
        send('window', { id: b.id })
      }) +
      row('Baby', 'Детский режим', () => enterKids([b.id])) +
      '<h3>Файлы · ' +
      b.sources.length +
      '</h3>' +
      b.sources.map((s) => row('FileText', s.name, () => manage(s, false), decodeURI(s.uri))).join('') +
      row(
        'X',
        'Скрыть из библиотеки',
        () => {
          b.hidden = true
          save(b)
          close()
          render()
        },
        'Файл сохранится на устройстве',
      ),
  )
}
function manage(d, folder) {
  const op = (action, data = {}) => {
    close()
    busy(true)
    send('manage', { action, uri: d.uri, ...data })
  }
  const name = folder ? d.path.split('/').pop() : d.name
  function rename(action) {
    sheet(
      action === 'mkdir' ? 'Новая папка' : 'Переименовать',
      input('name', 'Имя', action === 'mkdir' ? '' : name) +
        btn('Check', 'Сохранить', () => op(action, { name: val('name') }), 'primary wide'),
    )
  }
  function dest(action) {
    sheet(
      'Выберите папку',
      state.folders
        .filter((f) => f.uri && f.uri !== d.uri)
        .map((f) => row('FolderOpen', f.path, () => op(action, { to: f.uri })))
        .join('') || '<p>Сначала подключите папку назначения.</p>',
    )
  }
  sheet(
    name,
    '<p>' +
      esc(decodeURI(d.uri || d.root)) +
      '</p>' +
      (d.uri
        ? row('FolderOpen', 'Книги в папке', () => select('folder', folder ? d.path : d.folder)) +
          (folder
            ? row('FolderPlus', 'Создать папку', () => rename('mkdir'))
            : row('Share2', 'Поделиться', () => send('share', { uri: d.uri }))) +
          row('Copy', 'Копировать', () => dest('copy')) +
          (folder && !d.level
            ? ''
            : row('Pencil', 'Переименовать', () => rename('rename')) +
              row('ArrowRight', 'Переместить', () => dest('move')) +
              row('Trash2', 'Удалить с устройства', () =>
                confirm(
                  'Удалить безвозвратно?',
                  name + (folder ? ' и всё содержимое, включая другие файлы.' : ''),
                  () => op('delete'),
                ),
              ))
        : '') +
      (folder && !d.level
        ? row('X', 'Отключить папку', () => {
            close()
            send('detach', { uri: d.root })
          })
        : ''),
  )
}
function shelves() {
  return (
    Object.entries(groups)
      .map(([g, title], i) =>
        row(['Layers', 'Users', 'BookMarked', 'Rows3', 'Folders'][i], title, () => {
          if (g === 'folder')
            return sheet(
              title,
              btn('FolderPlus', 'Подключить папку', () => pick(11), 'primary wide') +
                state.folders
                  .map((f) =>
                    row(
                      'FolderOpen',
                      f.path,
                      () => manage(f, true),
                      f.uri ? 'Книг: ' + f.count + (f.errors ? ' · ошибок: ' + f.errors : '') : '',
                    ),
                  )
                  .join(''),
            )
          const groups = new Map()
          for (const b of books())
            for (const k of g === 'collections' ? b.collections || [] : [field(b, g)])
              groups.set(k, (groups.get(k) || 0) + 1)
          sheet(
            title,
            (g === 'collections'
              ? '<p>Чтобы создать коллекцию, выберите «Коллекции» в меню книги.</p>'
              : '') +
              ([...groups.keys()]
                .sort()
                .map((k) => row('BookOpen', k, () => select(g, k), String(groups.get(k))))
                .join('') || '<p>Здесь пока пусто</p>'),
          )
        }),
      )
      .join('') +
    row(
      'Baby',
      'Детская полка',
      () => {
        const sets = new Set(books().flatMap((b) => b.collections || []))
        sheet(
          'Выберите коллекцию',
          Array.from(sets, (k) =>
            row('BookOpen', k, () =>
              enterKids(
                books()
                  .filter((b) => b.collections?.includes(k))
                  .map((b) => b.id),
              ),
            ),
          ).join('') || '<p>Сначала добавьте книги в коллекцию.</p>',
        )
      },
      'Только книги из выбранной коллекции',
    )
  )
}
function enterKids(ids) {
  kids = ids
  navigate(0)
}
function leaveKids() {
  const n = 10 + Math.floor(Math.random() * 80)
  sheet(
    'Для взрослых',
    input('answer', n + ' + 17 = ?', '', 'number') +
      btn(
        'Check',
        'Выйти',
        () => {
          if (+val('answer') === n + 17) {
            kids = null
            navigate(0)
          } else message('Попробуйте ещё раз')
        },
        'primary wide',
      ),
  )
}
function notebook() {
  const kinds = ['Все', 'Цитата', 'Заметка', 'Закладка', 'Отзыв', 'Словарь']
  return (
    `<div class="chips">${kinds
      .map((t) =>
        btn(
          '',
          t,
          () => {
            notes = t
            render()
          },
          notes === t ? 'on' : '',
        ),
      )
      .join('')}</div>` +
    (marks()
      .filter((m) => notes === 'Все' || m.type === notes)
      .map((m) => markCard(m, () => openBook(state.rows[m.book], render, m), render))
      .join('') ||
      '<div class="empty">Чтобы сохранить цитату или слово, выделите текст во время чтения.</div>')
  )
}
function more() {
  return (
    '<h3>Библиотека</h3>' +
    row(
      'Cloud',
      'Синхронизация',
      cloud,
      state.cloud ? 'Подключена' : 'Google Диск или другой провайдер',
    ) +
    row(
      'Upload',
      'Создать резервную копию',
      () => pick(13),
      'Включает доступные книги, настройки и записи',
    ) +
    row(
      'Download',
      'Восстановить из архива',
      () => pick(14),
      'Изменения объединяются по времени записи',
    ) +
    row('Type', 'Мои шрифты', () => pick(12), state.fonts.join(', ') || 'Добавить TTF, OTF, WOFF') +
    row('BookOpen', 'Скрытые книги', () =>
      sheet(
        'Вернуть на полку',
        Object.values(state.rows)
          .filter((b) => b.hidden)
          .map((b) =>
            row('Plus', b.title, () => {
              b.hidden = false
              save(b)
              navigate(0)
            }),
          )
          .join('') || '<p>Нет скрытых книг</p>',
      ),
    ) +
    '<h3>Free Book Reader · 0.1.0</h3>' +
    row('HandHeart', 'Поддержать проект', () =>
      sheet(
        'Поддержать проект',
        '<p>Все возможности приложения бесплатны. Пожертвования добровольны и не влияют на доступ.</p>' +
          (state.donate
            ? btn('Heart', 'Перейти к пожертвованию', () => send('donate'), 'primary wide')
            : '<p>Приём платежей пока не подключён. Помочь проекту можно отзывом или сообщением об ошибке на GitHub.</p>') +
          row('ArrowRight', 'Проект на GitHub', () => send('site')),
      ),
    ) +
    row('FileText', 'Лицензии', async () =>
      sheet('Библиотеки', '<pre>' + esc(await (await fetch('/notices.txt')).text()) + '</pre>'),
    ) +
    btn('CircleStop', 'Остановить озвучку', () => send('stop'), 'wide')
  )
}
function cloud() {
  sheet(
    'Синхронизация',
    '<p>Выберите на Google Диске общий ZIP-файл с правом записи. Первое устройство создаёт архив, остальные подключают его. Android периодически объединяет изменения. Для каждой книги и каждой записи сохраняется более новая версия.</p><p>В архив попадут все доступные книги, включая скрытые, и личные заметки. Храните его в закрытой папке. Не редактируйте архив одновременно на двух устройствах.</p>' +
      (state.cloud
        ? row(
            'RefreshCw',
            'Синхронизировать сейчас',
            () => {
              close()
              busy(true)
              send('sync')
            },
            state.error || new Date(state.last).toLocaleString('ru'),
          ) +
          row('X', 'Отключить', () => {
            close()
            send('disconnect')
          })
        : row('Plus', 'Создать общий архив', () => pick(15)) +
          row('FolderOpen', 'Подключить архив', () => pick(16))),
  )
}
function render() {
  const home = $('#home')
  home.innerHTML = `<div class="page">${tab ? '<header><h1>' + titles[tab] + '</h1></header>' : ''}${[library, shelves, notebook, more][tab]()}</div>${kids ? '' : `<nav>${titles.map((v, i) => btn(['LibraryBig', 'Layers', 'NotebookPen', 'Settings'][i], v, () => navigate(i), tab === i ? 'selected' : '')).join('')}</nav>`}`
  if (!tab) {
    libraryList()
    if ($('#query'))
      $('#query').oninput = (e) => {
        q = e.target.value
        libraryList()
      }
  }
}
async function metadata() {
  for (const b of books()) {
    if (active() || state.rows[b.id] !== b) break
    if (
      b.edited ||
      b.indexed ||
      !['epub', 'fb2', 'odt', 'docx', 'mobi', 'azw3', 'pdf'].includes(ext(b.name)) ||
      b.size > 12000000
    )
      continue
    try {
      const r = await fetch('/book/' + b.id)
      if (!r.ok) continue
      const info = await parse(b.name, new Uint8Array(await r.arrayBuffer()))
      if (!b.edited && state.rows[b.id] === b) {
        for (const k of ['title', 'author', 'series', 'lang', 'description']) if (info[k]) b[k] = info[k]
        b.indexed = true
        save(b)
        if (!tab && !active() && !searching) libraryList()
      }
      info.dispose?.()
    } catch (e) {
      console.warn(e)
    }
  }
}
window.reader = {
  message,
  busy,
  back() {
    if ($('.sheet')) close()
    else if (active()) backReader()
    else if (kids) leaveKids()
    else if (tab || group || searching || filter !== 'Все') navigate(0)
    else send('exit')
  },
  receive(json, id) {
    busy(false)
    const next = JSON.parse(json)
    if (next.rows.settings) next.rows.settings = { ...defaults, ...next.rows.settings }
    Object.assign(state, next)
    if (active()) {
      readerRefresh()
      return
    }
    render()
    if (id && state.rows[id]) read(state.rows[id])
    else metadata()
  },
}
window.addEventListener('unhandledrejection', (e) => {
  busy(false)
  message(e.reason?.message || 'Не удалось выполнить действие')
})
send('load')
