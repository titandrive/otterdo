// Runs OpenTodo's shared quick-add test cases (the ones that pin its web and server
// parsers to each other) through the bundled script, comparing as its vectors.test.ts does.
import { readFileSync } from 'node:fs'
import { isDeepStrictEqual } from 'node:util'
import vm from 'node:vm'

const [bundle, vectors] = process.argv.slice(2)
const box = vm.createContext({})
vm.runInContext(readFileSync(bundle, 'utf8'), box)
const { parse } = vm.runInContext('OpenTodoParser', box)
const plain = (x) => JSON.parse(JSON.stringify(x))
let failed = 0
const cases = JSON.parse(readFileSync(vectors, 'utf8')).cases
for (const c of cases) {
  const r = parse(c.line, c.ctx)
  const e = c.expect
  const got = {
    title: r.title, due: r.due, projectId: r.projectId, labels: r.labels, priority: r.priority,
    estimateMinutes: r.estimateMinutes, spentMinutes: r.spentMinutes, recurrence: r.recurrence, reminders: r.reminders,
    ...('dayPart' in e ? { dayPart: r.dayPart, evening: r.evening } : {}),
    ...('energy' in e ? { energy: r.energy ?? '' } : {}),
    ...('sector' in e ? { sector: r.sector ?? '' } : {}),
    ...('deadline' in e ? { deadline: r.deadline ?? '' } : {}),
    ...('startDate' in e ? { startDate: r.startDate ?? '', startTime: r.startTime ?? '' } : {}),
    ...('someday' in e ? { someday: r.start === 'someday' } : {}),
    ...('links' in e ? { links: r.links } : {}),
    ...('assigneeId' in e ? { assigneeId: r.assigneeId ?? '' } : {}),
  }
  if (!isDeepStrictEqual(plain(got), plain(e))) {
    failed++
    if (failed <= 5) console.error(`FAIL ${c.name}\n  got  ${JSON.stringify(got)}\n  want ${JSON.stringify(e)}`)
  }
}
console.log(`${cases.length - failed} of ${cases.length} shared cases pass`)
process.exit(failed ? 1 : 0)
