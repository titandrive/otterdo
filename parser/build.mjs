// Bundles OpenTodo's quick-add parser into app/src/main/assets/quickadd.js.
//   node build.mjs /path/to/OpenTodo     (a checkout of github.com/OpenTodoApp/opentodo)
// Run it again after OpenTodo changes its grammar; the app's own build needs no Node.
import { execFileSync } from 'node:child_process'
import { existsSync, mkdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { build } from 'esbuild'

const here = dirname(fileURLToPath(import.meta.url))
const src = process.argv[2] && resolve(process.argv[2])
const nlp = src && join(src, 'web/src/lib/nlp')
if (!nlp || !existsSync(nlp)) {
  console.error('usage: node build.mjs /path/to/OpenTodo')
  process.exit(1)
}
const git = (...args) => execFileSync('git', ['-C', src, ...args], { encoding: 'utf8' }).trim()
let version
try { version = git('describe', '--tags') } catch { version = git('rev-parse', '--short', 'HEAD') }

const out = join(here, '../app/src/main/assets/quickadd.js')
mkdirSync(dirname(out), { recursive: true })
const result = await build({
  entryPoints: [join(here, 'entry.ts')],
  bundle: true,
  format: 'iife',
  globalName: 'OpenTodoParser',
  target: 'es2020',
  minify: true,
  legalComments: 'none',
  metafile: true,
  alias: { 'opentodo-nlp': nlp },
  banner: { js: `/* OpenTodo quick-add parser ${version} (web/src/lib/nlp), https://github.com/OpenTodoApp/opentodo, AGPL-3.0-only. Built by parser/build.mjs; do not edit. */` },
  outfile: out,
  plugins: [{
    // The parser's files word a few descriptions (a reminder's offset, a repeat rule) through the
    // web app's message catalog, which brings the whole app with it. Nothing here shows those
    // texts, so the catalog is left out.
    name: 'no-catalog',
    setup(b) {
      b.onResolve({ filter: /\/i18n(\/catalog)?$/ }, () => ({ path: join(here, 'catalog-stub.ts') }))
    },
  }],
})
const inputs = Object.keys(result.metafile.inputs).filter((p) => !p.includes('/nlp/') && !p.endsWith('entry.ts'))
console.log(`OpenTodo ${version}; besides nlp/: ${inputs.map((p) => p.split('/web/src/')[1] ?? p).join(', ')}`)
execFileSync('node', [join(here, 'verify.mjs'), out, join(nlp, 'quickadd.vectors.json')], { stdio: 'inherit' })
