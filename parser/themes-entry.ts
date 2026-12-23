// The widget's way into OpenTodo's themes (web/src/lib/theme of the OpenTodo repository,
// AGPL-3.0-only), bundled by themes.mjs into one script the app runs on the phone. A theme
// is a small document of a few seeds; OpenTodo derives every other colour from them, and
// `resolve` answers what the web app would show for it, each colour as `#rrggbb`.
import { deriveTheme } from 'opentodo-theme/derive'
import { validateTheme, type ThemeDocument } from 'opentodo-theme/format'
import { labToRgb, lchToLab, toHex } from 'opentodo-lib/colourMath'
import builtinDocs from 'opentodo-builtin'

const HEX = /^#[0-9a-f]{6}$/i
const OKLCH = /^oklch\(([\d.]+) ([\d.]+) ([\d.]+)(?: \/ ([\d.]+))?\)$/

/** A resolved value (`#rrggbb` or `oklch(L C H[ / a])`) as `#rrggbb`; null for anything else. */
function hex(value: string): string | null {
  const v = value.trim()
  if (HEX.test(v)) return v.toLowerCase()
  const m = OKLCH.exec(v)
  return m ? toHex(labToRgb(lchToLab(Number(m[1]), Number(m[2]), Number(m[3])))) : null
}

export interface Resolved { id: string; name: string; author: string; kind: 'light' | 'dark'; colors: Record<string, string> }

/** The theme of a document as the web app shows it, or what is wrong with the document. */
export function resolve(doc: unknown): Resolved | { error: string; path: string } {
  const r = validateTheme(doc)
  if (!r.ok) return { error: String(r.error), path: r.path }
  const t = deriveTheme(r.doc)
  const colors: Record<string, string> = {}
  for (const [name, value] of Object.entries(t.tokens)) {
    const h = hex(value)
    if (h) colors[name] = h
  }
  return { id: r.doc.id, name: r.doc.name, author: r.doc.author, kind: r.doc.kind, colors }
}

/** The themes OpenTodo ships, its own two first, as documents. */
export const builtin: ThemeDocument[] = builtinDocs as ThemeDocument[]
