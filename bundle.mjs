import { build } from 'esbuild'
import { cpSync, mkdirSync, readFileSync, readdirSync, writeFileSync } from 'node:fs'
const dest = 'app/build/web/'
mkdirSync(dest, { recursive: true })
const copy = (from, to) => cpSync(from, dest + to, { recursive: true })
for (const f of ['index.html', 'layout.css', 'tide.md']) copy('web/' + f, f)
for (const name of ['lora', 'manrope'])
  for (const lang of ['latin', 'cyrillic'])
    for (const weight of [400, 700]) {
      const f = `${name}-${lang}-${weight}-normal.woff2`
      copy('node_modules/@fontsource/' + name + '/files/' + f, f)
    }
for (const f of [
  'cmaps',
  'standard_fonts',
  'legacy/build/pdf.worker.min.mjs',
  'legacy/build/pdf.min.mjs',
])
  copy('node_modules/pdfjs-dist/' + f, f.split('/').pop())
for (const f of ['7zz.es6.js', '7zz.wasm']) copy('node_modules/7z-wasm/' + f, f)
copy('node_modules/djvu-rs', 'djvu')
await build({
  entryPoints: ['web/app.js'],
  outfile: dest + 'app.js',
  bundle: true,
  external: ['/7zz.es6.js', '/pdf.min.mjs', '/djvu/djvu_rs.js'],
  format: 'esm',
  target: 'chrome95',
  alias: { stream: 'stream-browserify' },
  inject: ['web/globals.js'],
  define: { global: 'globalThis' },
  legalComments: 'eof',
})
let notices = []
for (const path of Object.keys(JSON.parse(readFileSync('package-lock.json')).packages)) {
  if (!path) continue
  try {
    for (const name of readdirSync(path).filter((n) =>
      /^(unrar)?licen[cs]e(\..+)?$|^notice(\..+)?$/i.test(n),
    ))
      notices.push(path.slice(13) + '\n' + readFileSync(path + '/' + name, 'utf8'))
  } catch {}
}
writeFileSync(dest + 'notices.txt', notices.join('\n\n'))
