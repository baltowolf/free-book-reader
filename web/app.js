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
import { parse, thumbnail } from './formats.js'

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
// WebView can block direct <img> loads even when the JPEG is an intercepted local asset.
// Decode visible covers from local bytes and keep the text cover if a file is missing.
const covers = new IntersectionObserver(
  (entries) => {
    for (const { target, isIntersecting } of entries) {
      if (!isIntersecting) continue
      covers.unobserve(target)
      loadCover(target)
    }
  },
  { rootMargin: '500px' },
)
const repaired = new Set()
async function loadCover(target) {
  const id = target.dataset.cover
  let url
  try {
    const response = await fetch('/cover/' + id)
    if (!response.ok) throw Error('Нет локальной обложки')
    const blob = await response.blob()
    if (!target.isConnected) return
    const image = new Image()
    image.alt = ''
    image.src = url = URL.createObjectURL(blob)
    await image.decode()
    if (!target.isConnected) return
    target.className = 'cover actual'
    target.replaceChildren(image)
  } catch {
    const book = state.rows[id]
    if (book && !repaired.has(id) && book.size <= 32000000) {
      repaired.add(id)
      book.hasCover = false
      book.inspected = 0
      save(book, ['hasCover', 'inspected'])
      if (!active()) metadata([book])
    }
  } finally {
    if (url) URL.revokeObjectURL(url)
  }
}
function observeCovers(list) {
  for (const node of list.querySelectorAll('.cover[data-cover]:not([data-watched])')) {
    node.dataset.watched = '1'
    covers.observe(node)
  }
}
function cover(b) {
  const t = b.sample ? 0 : Number.parseInt(b.id.slice(0, 4), 16) % 5
  return `<div class="cover c${t}" ${b.hasCover ? `data-cover="${esc(b.id)}"` : ''}>${b.sample ? art : `<strong>${esc(b.title.slice(0, 42))}</strong><i></i><small>${esc((b.author || '').slice(0, 28))}</small>`}</div>`
}
const read = (b) =>
  openBook(b, () => {
    render()
    metadata()
  })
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
  covers.disconnect()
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
      observeCovers(list)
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
  observeCovers(list)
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
function storage() {
  const toggle = () => send('storage')
  if (state.allFiles) {
    close()
    toggle()
    return
  }
  confirm(
    'Поиск по устройству',
    'Android запросит доступ ко всем файлам. Поиск охватит доступные общие папки, включая загрузки и SD-карты. Если включена синхронизация, найденные документы также попадут в выбранное хранилище. Для выборочного доступа подключите отдельную папку.',
    toggle,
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
      row(
        'ScanLine',
        state.allFiles ? 'Отключить поиск по устройству' : 'Найти книги на устройстве',
        storage,
        'Общие папки, загрузки и SD-карты',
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
          save(b, ['collections'])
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
          save(b, ['title', 'author', 'series', 'lang', 'description', 'edited'])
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
    save(b, [k])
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
          save(b, ['hidden'])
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
      (folder && !d.level && !d.device
        ? row('X', 'Отключить папку', () => {
            close()
            send('detach', { uri: d.root })
          })
        : ''),
  )
}
function editCollection(name) {
  const p = pref()
  const change = (next) => {
    const transform = (list) => [...new Set(list.map((k) => (k === name ? next : k)).filter(Boolean))]
    for (const b of Object.values(state.rows))
      if (b.sources && b.collections?.includes(name)) {
        b.collections = transform(b.collections)
        save(b, ['collections'])
      }
    p.collections = transform([...p.collections, ...(name ? [] : [next])])
    save(p)
    close()
    render()
    collectionList()
  }
  sheet(
    name ? 'Изменить коллекцию' : 'Новая коллекция',
    input('collection', 'Название', name) +
      btn(
        'Check',
        'Сохранить',
        () => {
          const next = val('collection')
          if (!next) return message('Введите название')
          change(next)
        },
        'wide primary',
      ) +
      (name
        ? row('Trash2', 'Удалить коллекцию', () =>
            confirm('Удалить коллекцию?', 'Книги останутся на устройстве.', () => change('')),
          )
        : ''),
  )
}
function collectionList() {
  const tags = [...new Set([...pref().collections, ...books().flatMap((b) => b.collections || [])])]
  sheet(
    'Коллекции',
    btn('Plus', 'Новая коллекция', () => editCollection(''), 'primary wide') +
      tags
        .sort()
        .map((k) => {
          const ids = books().filter((b) => b.collections?.includes(k))
          return (
            '<div class="flex">' +
            row('Layers', k, () => select('collections', k), 'Книг: ' + ids.length) +
            round('Pencil', 'Изменить', () => editCollection(k)) +
            '</div>'
          )
        })
        .join('') +
      '<p>Состав коллекций меняется в меню каждой книги.</p>',
  )
}
function shelves() {
  return (
    Object.entries(groups)
      .map(([g, title], i) =>
        row(['Layers', 'Users', 'BookMarked', 'Rows3', 'Folders'][i], title, () => {
          if (g === 'collections') return collectionList()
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

            [...groups.keys()]
              .sort()
              .map((k) => row('BookOpen', k, () => select(g, k), String(groups.get(k))))
              .join('') || '<p>Здесь пока пусто</p>',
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
  if (!ids.length) return message('На полке нет книг')
  kids = ids
  state.kids = ids
  send('kids', { ids })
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
            state.kids = null
            send('kids', { ids: [] })
            navigate(0)
          } else message('Попробуйте ещё раз')
        },
        'primary wide',
      ),
  )
}
function entries(search = '') {
  const needle = normalize(search).trim()
  const list = marks().filter(
    (m) =>
      (notes === 'Все' || m.type === notes) &&
      normalize([m.quote, m.comment, state.rows[m.book]?.title].join(' ')).includes(needle),
  )
  return (
    list.map((m) => markCard(m, () => openBook(state.rows[m.book], render, m), render)).join('') ||
    '<div class="empty">' +
      (needle
        ? 'Записей не найдено'
        : 'Выделите фрагмент при чтении, чтобы сохранить цитату или слово.') +
      '</div>'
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
    '<input id="records-query" type="search" placeholder="Найти по тексту, заметке или книге"><div id="entries">' +
    entries() +
    '</div>'
  )
}
function more() {
  return (
    '<h3>Библиотека</h3>' +
    row(
      'Cloud',
      'Синхронизация',
      cloud,
      state.cloud
        ? state.error ||
            (state.drive
              ? 'Google Диск · ' + (state.driveEmail || 'Подключён')
              : state.treeSync
                ? 'Общая папка'
                : 'Общий ZIP')
        : state.error || 'Google Диск, общая папка или ZIP',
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
    row(
      'ScanLine',
      state.allFiles ? 'Отключить поиск по устройству' : 'Поиск по устройству',
      storage,
      state.allFiles ? 'Включён' : 'Только выбранные папки',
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
              save(b, ['hidden'])
              navigate(0)
            }),
          )
          .join('') || '<p>Нет скрытых книг</p>',
      ),
    ) +
    '<h3>Free Book Reader · 0.7.0</h3>' +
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
function autoStatus() {
  const format = (at) => (at ? new Date(at).toLocaleString('ru') : 'пока не было')
  const precise = (at) => at ? `${format(at)}.${String(new Date(at).getMilliseconds()).padStart(3, '0')}` : format(at)
  return `<section class="auto-status"><strong>Фоновая синхронизация</strong>
    ${state.pendingSync ? '<p>Изменения ожидают отправки</p>' : ''}
    <div>После изменений <span>${format(Math.max(state.lastPush || 0, state.lastQuickPush || 0))}</span></div>
    <div>По расписанию <span>${format(state.lastPeriodic)}</span></div>
    ${state.drive && (state.lastRecheck || state.lastQuickCheck) ? `<div>Проверка изменений <span>${format(Math.max(state.lastRecheck || 0, state.lastQuickCheck || 0))}</span></div>` : ''}
    ${state.drive && state.driveBookmarkReceived ? `<details><summary>Последняя полученная закладка</summary><div>Создана <span>${precise(state.driveBookmarkCreated)}</span></div><div>Получена <span>${precise(state.driveBookmarkReceived)}</span></div><small>${typeof state.receiptInteractive === 'boolean' ? (state.receiptInteractive ? 'При получении экран был активен. ' : 'Получено при погашенном экране. ') : ''}Время создания зависит от часов другого устройства.</small></details>` : ''}
    <small>${state.drive ? 'После сна читалка проверит изменения, как только Android разрешит доступ к сети. ' : ''}Плановая проверка — ${state.drive ? 15 : 30} мин. Время запуска выбирает Android.</small>
    </section>`
}
function cloud() {
  const authorize = () =>
    confirm(
      'Подключить Google Диск?',
      'Книги, включая скрытые, шрифты, настройки и записи будут автоматически передаваться в закрытую папку приложения на Google Диске выбранного аккаунта. При поиске по всему устройству в неё попадут и новые найденные документы. Для обмена используйте тот же аккаунт на другом устройстве.',
      () => send('drive'),
    )
  const provider = state.drive ? 'Google Диск' : state.treeSync ? 'Общая папка' : 'Общий ZIP'
  sheet(
    'Синхронизация',
    state.cloud
      ? '<h3>' +
          provider +
          '</h3>' +
          (state.driveEmail ? '<p>' + esc(state.driveEmail) + '</p>' : '') +
          (state.error ? '<p>' + esc(state.error) + '</p>' : '') +
          (state.drive && state.driveDevices
            ? `<p>Каталогов устройств · ${state.driveDevices}<br>Получено книг · ${state.driveReceived}　 Отправлено · ${state.driveSent}</p>`
            : '') +
          row(
            'RefreshCw',
            'Синхронизировать сейчас',
            () => {
              close()
              busy(true)
              send('sync')
            },
            'Последний обмен · ' + new Date(state.last).toLocaleString('ru'),
          ) +
          autoStatus() +
          (state.drive
            ? row(
                'Cloud',
                'Подтвердить доступ Google',
                authorize,
                'Для смены аккаунта сначала отключите синхронизацию',
              )
            : '') +
          row('X', 'Отключить', () =>
            confirm(
              'Отключить синхронизацию?',
              'Обмен на этом устройстве прекратится. Сохранённые в облаке файлы останутся на месте.',
              () => send('disconnect'),
            ),
          )
      : (state.error ? '<p>' + esc(state.error) + '</p>' : '') +
          '<p>Подключите один способ на всех устройствах. Передаются книги, включая скрытые, шрифты, настройки и записи. Используйте личное хранилище.</p>' +
          row(
            'Cloud',
            'Google Диск',
            authorize,
            'Прямой обмен через Drive API · только данные приложения',
          ) +
          row('FolderPlus', 'Общая папка', () => pick(17), 'Через системный проводник') +
          row(
            'Plus',
            'Создать общий ZIP',
            () => pick(15),
            'Нужен постоянный доступ на чтение и запись',
          ) +
          row('FolderOpen', 'Подключить существующий ZIP', () => pick(16)),
  )
}
function render() {
  covers.disconnect()
  const home = $('#home')
  home.innerHTML = `<div class="page">${tab ? '<header><h1>' + titles[tab] + '</h1></header>' : ''}${[library, shelves, notebook, more][tab]()}</div>${kids ? '' : `<nav>${titles.map((v, i) => btn(['LibraryBig', 'Layers', 'NotebookPen', 'Settings'][i], v, () => navigate(i), tab === i ? 'selected' : '')).join('')}</nav>`}`
  if (tab === 2)
    $('#records-query').oninput = () => ($('#entries').innerHTML = entries($('#records-query').value))
  if (!tab) {
    libraryList()
    if ($('#query'))
      $('#query').oninput = (e) => {
        q = e.target.value
        libraryList()
      }
  }
}
async function metadata(items = books()) {
  for (const b of items) {
    if (active() || state.rows[b.id] !== b) break
    if (
      b.inspected === 2 ||
      !['epub', 'fb2', 'odt', 'docx', 'mobi', 'azw3', 'pdf', 'cbz', 'cbr', 'djvu', 'djv'].includes(
        ext(b.name),
      ) ||
      b.size > 32000000
    )
      continue
    try {
      const r = await fetch('/book/' + b.id)
      if (!r.ok) continue
      const info = await parse(b.name, new Uint8Array(await r.arrayBuffer()))
      try {
        if (state.rows[b.id] !== b) continue
        if (!b.hasCover) {
          const data = await thumbnail(info).catch(() => null)
          if (data) send('cover', { id: b.id, data })
        }
        if (!b.edited && !active() && state.rows[b.id] === b) {
          for (const k of ['title', 'author', 'series', 'lang', 'description'])
            if (info[k]) b[k] = info[k]
          b.indexed = true
          save(b, ['title', 'author', 'lang', 'series', 'description', 'indexed'])
          if (!tab && !active() && !searching) libraryList()
        }
        if (!active() && state.rows[b.id] === b) {
          b.inspected = 2
          save(b, ['inspected'])
        }
      } finally {
        info.dispose?.()
      }
    } catch (e) {
      console.warn(e)
    }
  }
}
window.reader = {
  canRelease() {
    return (
      !active() &&
      !tab &&
      !searching &&
      !kids &&
      !group &&
      filter === 'Все' &&
      !$('#overlay').childElementCount &&
      $('#busy').hidden &&
      window.scrollY === 0 &&
      !document.activeElement?.matches('input,textarea,[contenteditable]')
    )
  },
  child(id) {
    enterKids([id])
  },
  message,
  busy,
  back() {
    if ($('.sheet')) close()
    else if (active()) backReader()
    else if (kids) leaveKids()
    else if (tab || group || searching || filter !== 'Все') navigate(0)
    else send('exit')
  },
  cover(id) {
    if (!state.rows[id]) return
    state.rows[id].hasCover = true
    if (!active() && !tab && !searching) libraryList()
  },
  background(json) {
    this.receive(json, '', true)
  },
  receive(json, id, background = false) {
    if (!background) busy(false)
    const next = JSON.parse(json)
    if (next.rows.settings) next.rows.settings = { ...defaults, ...next.rows.settings }
    Object.assign(state, next)
    kids = next.kids?.length ? next.kids : null
    if (kids) tab = 0
    if (active()) {
      readerRefresh()
      return
    }
    if (background && document.activeElement?.matches('#home input, #home textarea')) {
      document.activeElement.addEventListener(
        'blur',
        () => {
          if (!active()) render()
        },
        { once: true },
      )
      return
    }
    const syncOpen = $('.sheet h2')?.textContent === 'Синхронизация'
    render()
    if (syncOpen) cloud()
    if (id && state.rows[id] && (!kids || kids.includes(id))) read(state.rows[id])
    else metadata()
  },
}
window.addEventListener('unhandledrejection', (e) => {
  busy(false)
  message(e.reason?.message || 'Не удалось выполнить действие')
})
send('load')
