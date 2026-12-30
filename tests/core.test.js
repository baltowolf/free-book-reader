import test from 'node:test'
import assert from 'node:assert/strict'
import { djvuLoader, normalize, filterBooks, matches, rtf, decode, esc } from '../web/core.js'
const files = [
  {
    title: 'Ёж',
    author: 'Аня',
    name: 'z.epub',
    lang: 'ru',
    sources: [{ folder: 'Дом', uri: 'a' }],
    collections: ['Ночь'],
    size: 50,
  },
  {
    title: 'Атлас',
    name: 'x.pdf',
    status: 'Читаю',
    sources: [
      { folder: 'Дом/А', uri: 'Download/x.pdf' },
      { folder: 'Б', uri: 'b' },
    ],
    size: 5,
  },
  { title: 'Скрыта', name: 'a.txt', hidden: true, sources: [{}] },
]
test('составной поиск нечувствителен к регистру и ё', () =>
  assert.deepEqual(filterBooks(files, { q: 'еж АНЯ RU epub' }), [files[0]]))
test('скрытые книги, сортировка по размеру и подпапки', () =>
  assert.deepEqual(filterBooks(files, { group: 'folder', key: 'Дом', sort: 'size', desc: false }), [
    files[1],
    files[0],
  ]))
test('коллекции и дубликаты', () => {
  assert.deepEqual(filterBooks(files, { group: 'collections', key: 'Ночь' }), [files[0]])
  for (const filter of ['Дубликаты', 'Загрузки', 'Читаю'])
    assert.deepEqual(filterBooks(files, { filter }), [files[1]])
})
test('позиции совпадений, пустая строка', () => {
  assert.deepEqual(matches('Счёт и счЕТ', 'счет'), [0, 7])
  assert.deepEqual(matches('текст', ''), [])
})
test('RTF кириллица, Unicode, служебные группы', () => {
  const s = String.raw`{\rtf1\ansi\ansicpg1251{\fonttbl abc}\'c0\par \u1041?}`
  assert.equal(rtf(new TextEncoder().encode(s)), 'А\nБ')
})
test('Windows-1251 и экранирование разметки', () => {
  assert.equal(decode(Uint8Array.of(207, 240, 232, 226, 229, 242)), 'Привет')
  assert.equal(esc('<"&>'), '&lt;&quot;&amp;&gt;')
})

test('DjVu — обложка и читалка ждут одной инициализации WebAssembly', async () => {
  let finish
  const pending = new Promise((resolve) => {
    finish = resolve
  })
  let starts = 0
  const lib = {
    async default() {
      if (++starts > 1) return
      await pending
      this.WasmDocument = { from_bytes: () => 'ready' }
    },
  }
  const load = djvuLoader(async () => lib)
  const cover = load()
  await Promise.resolve()
  const book = load()
  assert.equal(cover, book)
  assert.equal(starts, 1)
  finish()
  assert.equal((await book).WasmDocument.from_bytes(), 'ready')
  assert.equal(await load(), await cover)
  assert.equal(starts, 1)
})
