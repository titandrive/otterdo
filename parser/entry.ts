// The widget's way into OpenTodo's quick-add parser (web/src/lib/nlp of the OpenTodo
// repository, AGPL-3.0-only), bundled by build.sh into one script the app runs on the
// phone. `read` answers in the shape of the server's POST /api/v1/quick-add/parse
// (internal/httpapi/quickadd.go parseLine), so the app reads either the same way.
import { parse, type ParseContext } from 'opentodo-nlp/parse'
import { resolveReminder } from 'opentodo-nlp/reminders'
import { findLabel, type LabelRef } from 'opentodo-nlp/quickadd'

interface Context extends Omit<ParseContext, 'links'> {
  now: string
  labels?: LabelRef[]
}

interface Chip { kind: string; start: number; end: number }

export function read(line: string, ctx: Context) {
  const { labels = [], ...rest } = ctx
  // The route reports links as quick add reads them.
  const r = parse(line, { ...rest, links: true })
  const fields: Record<string, unknown> = {}
  if (r.due) fields.due = r.due.time ? { date: r.due.date, time: r.due.time } : { date: r.due.date }
  if (r.deadline) fields.deadline = r.deadline
  if (r.start) fields.start = r.start
  if (r.startDate) {
    fields.start = r.startDate
    if (r.startTime) fields.start_time = r.startTime
  }
  if (r.sector) fields.sector = r.sector
  if (r.evening) fields.evening = true
  if (r.dayPart) fields.day_part = r.dayPart
  if (r.projectId) fields.project_id = r.projectId
  if (r.energy) fields.energy = r.energy
  if (r.labels.length) {
    fields.labels = r.labels.map((name) => {
      const id = findLabel(name, labels)?.id
      return id ? { id, name } : { name }
    })
  }
  if (r.priority) fields.priority = r.priority
  if (r.estimateMinutes) fields.estimate_minutes = r.estimateMinutes
  if (r.spentMinutes) fields.spent_minutes = r.spentMinutes
  if (r.recurrence) fields.recurrence = r.recurrence
  if (r.reminders.length) {
    fields.reminders = r.reminders.map((rem) => {
      const res = resolveReminder(rem, r.due, ctx.today, ctx.now)
      return res.kind === 'relative' ? { kind: 'relative', offset_minutes: res.offsetMinutes } : { kind: 'absolute', date: res.date, time: res.time }
    })
  }
  if (r.links.length) fields.links = r.links
  // One entry per stretch of the line an attribute was read from, in line order.
  const chips: Chip[] = []
  for (const c of r.chips) for (const s of c.spans) chips.push({ kind: c.kind, start: s.start, end: s.end })
  chips.sort((a, b) => a.start - b.start)
  return { title: r.title, fields, chips, unmatched: r.unmatched.map((u) => u.span.text) }
}

/** The parser itself, for verify.mjs to run OpenTodo's shared test cases through the bundle. */
export { parse }
