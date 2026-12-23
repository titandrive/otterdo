// Bundles OpenTodo's theme derivation into app/src/main/assets/themes.js, and writes the
// themes OpenTodo ships, already derived, to app/src/main/assets/themes.json.
//   node themes.mjs /path/to/OpenTodo     (a checkout of github.com/OpenTodoApp/opentodo)
// Run it again after OpenTodo changes its themes; the app's own build needs no Node.
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import vm from 'node:vm'
import { build } from 'esbuild'

const here = dirname(fileURLToPath(import.meta.url))
const src = process.argv[2] && resolve(process.argv[2])
const lib = src && join(src, 'web/src/lib')
const theme = lib && join(lib, 'theme')
if (!theme || !existsSync(theme)) {
  console.error('usage: node themes.mjs /path/to/OpenTodo')
  process.exit(1)
}
const git = (...args) => execFileSync('git', ['-C', src, ...args], { encoding: 'utf8' }).trim()
let version
try { version = git('describe', '--tags') } catch { version = git('rev-parse', '--short', 'HEAD') }

// OpenTodo's own two themes first, then the palettes by name, as its lists show them.
const dir = join(theme, 'builtin')
const docs = readdirSync(dir).filter((f) => f.endsWith('.json')).map((f) => JSON.parse(readFileSync(join(dir, f), 'utf8')))
  .sort((a, b) => (b.id.startsWith('opentodo-') - a.id.startsWith('opentodo-')) || a.name.localeCompare(b.name))

// The family a light and dark pair shares, from OpenTodo's catalogue (a generated list, written as JSON).
const catalogue = readFileSync(join(dir, 'index.ts'), 'utf8')
const families = Object.fromEntries(JSON.parse(catalogue.slice(catalogue.indexOf('= [', catalogue.indexOf('export const CATALOGUE')) + 2, catalogue.lastIndexOf(']') + 1)).map((t) => [t.id, t.family]))
const family = (id) => families[id] ?? (id.startsWith('opentodo-') ? 'opentodo' : id)

const assets = join(here, '../app/src/main/assets')
const out = join(assets, 'themes.js')
mkdirSync(assets, { recursive: true })
const result = await build({
  entryPoints: [join(here, 'themes-entry.ts')],
  bundle: true,
  format: 'iife',
  globalName: 'OpenTodoThemes',
  target: 'es2020',
  minify: true,
  legalComments: 'none',
  metafile: true,
  alias: { 'opentodo-theme': theme, 'opentodo-lib': lib },
  banner: { js: `/* OpenTodo theme derivation ${version} (web/src/lib/theme), https://github.com/OpenTodoApp/opentodo, AGPL-3.0-only; the palettes it ships are MIT, see OpenTodo-Themes-CREDITS.md. Built by parser/themes.mjs; do not edit. */` },
  outfile: out,
  plugins: [{
    name: 'builtin-themes',
    setup(b) {
      b.onResolve({ filter: /^opentodo-builtin$/ }, () => ({ path: 'builtin', namespace: 'builtin' }))
      b.onLoad({ filter: /.*/, namespace: 'builtin' }, () => ({ contents: JSON.stringify(docs), loader: 'json' }))
      // Wording for people (a colour's name, an error's sentence) comes through the web app's
      // message catalog, which brings the whole app with it. Nothing here shows those texts.
      b.onResolve({ filter: /\/i18n(\/catalog)?$/ }, () => ({ path: join(here, 'catalog-stub.ts') }))
    },
  }],
})
const inputs = Object.keys(result.metafile.inputs).filter((p) => !p.includes('/theme/') && !p.endsWith('themes-entry.ts') && !p.startsWith('builtin:'))
console.log(`OpenTodo ${version}; besides theme/: ${inputs.map((p) => p.split('/web/src/')[1] ?? p).join(', ')}`)

// The bundle, run as the phone runs it: OpenTodo's own derivation cases, then the shipped themes.
const box = vm.createContext({})
vm.runInContext(readFileSync(out, 'utf8'), box)
const kit = vm.runInContext('OpenTodoThemes', box)
const plain = (x) => JSON.parse(JSON.stringify(x))
const shipped = docs.map((d) => ({ ...plain(kit.resolve(d)), family: family(d.id) }))
const bad = shipped.filter((t) => t.error || Object.keys(t.colors).length < 60)
if (bad.length) {
  console.error('not derived:', JSON.stringify(bad).slice(0, 400))
  process.exit(1)
}
writeFileSync(join(assets, 'themes.json'), JSON.stringify({ opentodo: version, themes: shipped }))
console.log(`${shipped.length} themes: ${shipped.map((t) => t.id).join(', ')}`)
