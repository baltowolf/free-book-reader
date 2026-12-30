import { esc } from './core.js'
import {
  AudioLines,
  Headphones,
  BookOpenText,
  LibraryBig,
  NotebookPen,
  FolderOpen,
  LayoutGrid,
  SlidersHorizontal,
  Plus,
  Search,
  Ellipsis,
  ArrowLeft,
  ArrowRight,
  Sun,
  Moon,
  X,
  Check,
  Settings,
  BookMarked,
  Cloud,
  Upload,
  Download,
  Bookmark,
  CircleHelp,
  ChevronRight,
  ListFilter,
  FilePlus2,
  FolderPlus,
  RefreshCw,
  Heart,
  Share2,
  Trash2,
  TextSearch,
  List,
  Music2,
  Speech,
  Type,
  Pencil,
  Copy,
  Languages,
  BookA,
  Clock,
  HandHeart,
  CopyPlus,
  ArrowDownUp,
  Play,
  CircleStop,
  ListTree,
  PanelsTopLeft,
  Highlighter,
  FileText,
  ScanLine,
  Users,
  Baby,
  Rows3,
  BookOpen,
  Layers,
  Folders,
} from 'lucide'
export const I = {
  AudioLines,
  Headphones,
  BookOpenText,
  LibraryBig,
  NotebookPen,
  FolderOpen,
  LayoutGrid,
  SlidersHorizontal,
  Plus,
  Search,
  Ellipsis,
  ArrowLeft,
  ArrowRight,
  Sun,
  Moon,
  X,
  Check,
  Settings,
  BookMarked,
  Cloud,
  Upload,
  Download,
  Bookmark,
  CircleHelp,
  ChevronRight,
  ListFilter,
  FilePlus2,
  FolderPlus,
  RefreshCw,
  Heart,
  Share2,
  Trash2,
  TextSearch,
  List,
  Music2,
  Speech,
  Type,
  Pencil,
  Copy,
  Languages,
  BookA,
  Clock,
  HandHeart,
  CopyPlus,
  ArrowDownUp,
  Play,
  CircleStop,
  ListTree,
  PanelsTopLeft,
  Highlighter,
  FileText,
  ScanLine,
  Users,
  Baby,
  Rows3,
  BookOpen,
  Layers,
  Folders,
}
export const $ = (s, root = document) => root.querySelector(s)
export const $$ = (s, root = document) => Array.from(root.querySelectorAll(s))
export const icon = (name, size = 21) =>
  !name
    ? ''
    : `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${I[
        name
      ]
        .map(
          ([tag, props]) =>
            `<${tag} ${Object.entries(props)
              .map(([k, v]) => k + '="' + v + '"')
              .join(' ')}/>`,
        )
        .join('')}</svg>`
const actions = new Map()
let seq = 0
export function act(fn) {
  actions.set(++seq, fn)
  return 'data-action="' + seq + '"'
}
new MutationObserver((records) => {
  for (const record of records)
    for (const n of record.removedNodes)
      if (n.nodeType === 1 && !n.isConnected)
        for (const el of [n, ...$$('[data-action]', n)]) actions.delete(Number(el.dataset.action))
}).observe(document.body, { childList: true, subtree: true })
document.addEventListener('click', async (e) => {
  const el = e.target.closest('[data-action]')
  if (el)
    try {
      await actions.get(Number(el.dataset.action))?.(e)
    } catch (err) {
      console.error(err)
      busy(false)
      message(err.message)
    }
})
export const btn = (name, label, fn, cls = '') =>
  `<button class="${cls}" ${act(fn)} aria-label="${esc(label)}">${icon(name)}${cls.includes('round') ? '' : esc(label)}</button>`
export const round = (name, label, fn, cls = '') => btn(name, label, fn, 'round ' + cls)
export const row = (name, label, fn, sub = '') =>
  `<button class="row" ${act(fn)}>${icon(name)}<div>${esc(label)}${sub ? '<small>' + esc(sub) + '</small>' : ''}</div>${icon('ChevronRight', 16)}</button>`
export const input = (key, label, value = '', type = 'text') =>
  `<label>${esc(label)}<input id="f-${key}" type="${type}" value="${esc(value)}"></label>`
export const choices = (key, label, options, value) =>
  `<label>${esc(label)}<select id="f-${key}">${options.map((o) => `<option ${o === value ? 'selected' : ''}>${esc(o)}</option>`).join('')}</select></label>`
export const val = (k) => $('#f-' + k).value.trim()
export const send = (op, data = {}) => Device.post(op, JSON.stringify(data))
export const pick = (kind) => {
  close()
  send('pick', { kind })
}
export const busy = (on) => ($('#busy').hidden = !on)
let timer, cancel
export function message(text) {
  clearTimeout(timer)
  $('#toast').textContent = text
  timer = setTimeout(() => ($('#toast').textContent = ''), 3700)
}
export function close() {
  $('#overlay').replaceChildren()
  const fn = cancel
  cancel = null
  fn?.()
}
export function sheet(title, html, onCancel) {
  close()
  cancel = onCancel
  $('#overlay').innerHTML = `<div class="shade" ${act((e) => {
    if (e.target === e.currentTarget || e.target.classList.contains('shade')) close()
  })}><section class="sheet"><header><h2>${esc(title)}</h2>${round('X', 'Закрыть', close)}</header>${html}</section></div>`
}
export function confirm(title, detail, fn) {
  sheet(
    title,
    `<p>${esc(detail)}</p>` +
      btn(
        'Check',
        'Подтвердить',
        () => {
          close()
          fn()
        },
        'primary wide',
      ),
  )
}
export const state = { rows: {}, folders: [], fonts: [] }
export const defaults = {
  id: 'settings',
  theme: 0,
  size: 20,
  weight: 400,
  font: 'Lora',
  spacing: 1.55,
  margin: 22,
  indent: 1,
  align: 'По ширине',
  hyphen: true,
  vertical: false,
  brightness: -1,
  orientation: 0,
  awake: true,
  rate: 1,
  timer: 0,
  view: 0,
  sort: 'read',
  desc: true,
  collections: [],
}
export const pref = () => (state.rows.settings ??= JSON.parse(JSON.stringify(defaults)))
export function save(r, fields) {
  state.rows[r.id] = r
  if (state.cloud) state.pendingSync = true
  send('save', fields ? { ...r, fields } : r)
}
export const marks = () =>
  Object.values(state.rows)
    .filter((m) => m.id.startsWith('mark-') && !m.deleted)
    .sort((a, b) => b.at - a.at)
export const colors = ['#f7c74d', '#ff906d', '#86cbb0', '#87bafa', '#d59edf', '#ff9fbd']
export function editMark(item, done) {
  let color = item.color ?? 0
  sheet(
    item.type,
    `<label>Текст<textarea id="quote">${esc(item.quote)}</textarea></label>
 <div class="chips">${colors
   .map(
     (c, i) =>
       `<button style="background:${c}" class="swatch ${i === color ? 'chosen' : ''}" aria-label="Цвет ${i + 1}" ${act(
         (e) => {
           color = i
           $$('.swatch').forEach((x) => x.classList.toggle('chosen', x === e.target))
         },
       )}></button>`,
   )
   .join('')}</div>
 <label>Комментарий<textarea id="comment">${esc(item.comment)}</textarea></label>
 <div class="flex">${btn(
   'Check',
   'Сохранить',
   () => {
     save({ ...item, quote: $('#quote').value.trim(), comment: $('#comment').value.trim(), color })
     close()
     done()
   },
   'primary grow',
 )}
 ${round('Share2', 'Поделиться', () => send('text', { text: $('#quote').value + '\n' + $('#comment').value }))}
 ${
   item.id in state.rows
     ? round('Trash2', 'Удалить', () =>
         confirm('Удалить запись?', item.quote, () => {
           save({ ...item, deleted: true })
           done()
         }),
       )
     : ''
 }</div>`,
  )
}
export function markCard(m, go, done) {
  return `<article class="entry" style="border-color:${colors[m.color] || colors[0]}"><div ${act(() => go(m))}><small>${esc(m.type)} · ${esc(state.rows[m.book]?.title)}</small><b>${esc(m.quote || (m.type === 'Закладка' ? 'Страница ' + (m.page + 1) : m.type))}</b>${esc(m.comment)}</div>${round('Pencil', 'Изменить', () => editMark(m, done))}</article>`
}
