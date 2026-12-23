// Carries the user's comments on a review to the AI, and its answers back to Rider.
//   node comments.mjs wait <review-id> [--for <seconds>]    ends when the user has written something unanswered, and prints it
//   node comments.mjs reply <review-id> <comment-id> --from <your name> [--file <path>]    answers with that file's text, or stdin
import { appendFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { join } from 'node:path'
import { parseArgs } from 'node:util'

const usage = 'usage: node comments.mjs wait <review-id> [--for <seconds>] | reply <review-id> <comment-id> --from <your name> [--file <path>]'
let args
try { args = parseArgs({ allowPositionals: true, options: { for: { type: 'string' }, from: { type: 'string' }, file: { type: 'string' } } }) }
catch (error) { console.error(`${error.message}\n${usage}`); process.exit(2) }
const { positionals: [command, id, commentId], values: options } = args
if (!['wait', 'reply'].includes(command) || !/^[A-Za-z0-9_-]{1,80}$/.test(id ?? '') || (command === 'reply' && !commentId) || !(Number(options.for ?? 0) >= 0)) {
  console.error(usage)
  process.exit(2)
}
const root = process.env.AI_DIFF_VIEWER_HOME ?? join(homedir(), '.ai-diff-viewer')
const folder = join(root, 'comments'), file = join(folder, `${id}.jsonl`), waiterFile = join(folder, `${id}.waiter`)
mkdirSync(folder, { recursive: true })
const append = event => appendFileSync(file, JSON.stringify({ ...event, time: Date.now() }) + '\n')

function threads() {
  const found = new Map()
  for (const line of existsSync(file) ? readFileSync(file, 'utf8').split('\n') : []) {
    let event
    try { event = JSON.parse(line) } catch { continue } // Empty, or still being written.
    if (event.type === 'comment') found.set(event.id, { ...event, messages: [{ from: event.from ?? 'user', text: event.text }] })
    const thread = found.get(event.to)
    if (event.type === 'reply') thread?.messages.push({ from: event.from, text: event.text })
    if (event.type === 'resolve') found.delete(event.to)
  }
  return [...found.values()]
}

if (command === 'reply') {
  const text = readFileSync(options.file ?? 0, 'utf8').replace(/^\uFEFF/, '').trim()
  if (!text) { console.error('no text'); process.exit(2) }
  if (!threads().some(thread => thread.id === commentId)) { console.error(`no open comment ${commentId}`); process.exit(1) }
  append({ type: 'reply', to: commentId, from: options.from ?? 'AI', text })
  console.log('answered')
  process.exit(0)
}

// The newest waiter is the one that answers.
const token = `${process.pid}-${Date.now()}`
writeFileSync(waiterFile, token)
const end = options.for === undefined ? Infinity : Date.now() + Number(options.for) * 1000
for (;;) {
  if (!existsSync(join(root, `${id}.json`))) { console.log('The review was deleted.'); break }
  if (readFileSync(waiterFile, 'utf8') !== token) { console.log('Another wait took over.'); break }
  const waiting = threads().filter(thread => thread.messages.at(-1).from === 'user')
  if (waiting.length) {
    for (const thread of waiting) {
      append({ type: 'seen', to: thread.id })
      console.log(`Comment ${thread.id} on ${thread.file}:${thread.line}${thread.side === 'old' ? ' (old side)' : ''}\n  code: ${thread.code?.trim()}`)
      if (thread.from) console.log(`  This is a reply to your note there. If you change its "code", also put "id": "${thread.id}" on the note, so the conversation stays under it.`)
      for (const message of thread.messages) console.log(`  ${message.from}: ${message.text.replaceAll('\n', '\n    ')}`)
    }
    break
  }
  if (Date.now() >= end) { console.log('No comments yet. Run this again to keep listening.'); break }
  await new Promise(done => setTimeout(done, Math.min(1000, end - Date.now())))
}
