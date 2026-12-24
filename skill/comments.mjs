// Carries the user's comments on a review to the AI, and its answers back to the app.
//   node comments.mjs wait <review-id> [--for <seconds>]    ends when the user has written something unanswered, and prints it
//   node comments.mjs reply <review-id> <comment-id> --from <your name> [--file <path>]    answers with that file's text, or stdin
//   node comments.mjs push <review-id>    run by the plugin when no AI is waiting: sends them to the closed chat that made the review
//   node comments.mjs reopened    run by a Claude Code hook when a chat opens again: waits for its reviews, and wakes the chat with exit code 2
import { execFileSync, spawn, spawnSync } from 'node:child_process'
import { appendFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { parseArgs } from 'node:util'
import { chatOf, rememberChat, root } from './chat.mjs'
import { noteIds } from './notes.mjs'

const BUSY_STEP_MS = Number(process.env.AI_DIFF_VIEWER_BUSY_STEP ?? 5000)
const usage = 'usage: node comments.mjs wait <review-id> [--for <seconds>] | reply <review-id> <comment-id> --from <your name> [--file <path>]'
let args
try { args = parseArgs({ allowPositionals: true, options: { for: { type: 'string' }, from: { type: 'string' }, file: { type: 'string' } } }) }
catch (error) { console.error(`${error.message}\n${usage}`); process.exit(2) }
const { positionals: [command, id, commentId], values: options } = args
if (command === 'reopened') process.exit(await reopened())
if (!['wait', 'reply', 'push'].includes(command) || !/^[A-Za-z0-9_-]{1,80}$/.test(id ?? '') || (command === 'reply' && !commentId) || !(Number(options.for ?? 0) >= 0)) {
  console.error(usage)
  process.exit(2)
}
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
    if (event.type === 'reply') { thread?.messages.push({ from: event.from, text: event.text }); if (thread) thread.isSeen = false }
    if (['seen', 'unseen'].includes(event.type) && thread) thread.isSeen = event.type === 'seen'
    if (event.type === 'resolve') found.delete(event.to)
  }
  return [...found.values()]
}

/** The threads the user is waiting for an answer in. None while the user has sending turned off in the app. */
const waiting = () => existsSync(join(root, 'push-off')) ? [] : threads().filter(thread => thread.messages.at(-1).from === 'user')

/** What to tell the AI about these threads, which count as seen from now on. */
function handOver(list) {
  const lines = []
  const notes = (JSON.parse(readFileSync(join(root, `${id}.json`), 'utf8')).steps ?? []).flatMap(step => step.notes ?? [])
  const ids = noteIds(notes)
  for (const thread of list) {
    append({ type: 'seen', to: thread.id })
    // The app shows a note's thread where the note is now, so that is what the user is looking at, not where it began.
    const at = notes[ids.indexOf(thread.id)] ?? thread
    const range = at.endLine ? `-${at.endLine}` : ''
    const about = at.selection ? `selected lines:\n    ${at.selection.replaceAll('\n', '\n    ')}` : `code: ${at.code?.trim()}`
    lines.push(`Comment ${thread.id} on ${at.file}:${at.line ?? 1}${range}${at.side === 'old' ? ' (old side)' : ''}\n  ${about}`)
    if (thread.from) lines.push(`  This is a reply to your note there. If you change its "code", also put "id": "${thread.id}" on the note, so the conversation stays under it.`)
    for (const message of thread.messages) lines.push(`  ${message.from}: ${message.text.replaceAll('\n', '\n    ')}`)
  }
  return lines.join('\n')
}

function reply(to, from, text) {
  if (!threads().some(thread => thread.id === to)) return false
  append({ type: 'reply', to, from, text })
  return true
}

if (command === 'reply') {
  const text = readFileSync(options.file ?? 0, 'utf8').replace(/^\uFEFF/, '').trim()
  if (!text) { console.error('no text'); process.exit(2) }
  if (!reply(commentId, options.from ?? 'AI', text)) { console.error(`no open comment ${commentId}`); process.exit(1) }
  console.log('answered')
  process.exit(0)
}
if (command === 'push') process.exit(await push().catch(error => { console.log(`Claude did not start: ${error.message.split('\n')[0]}`); return 1 }))

// The newest waiter is the one that answers, and the chat that gets a push when it is closed.
rememberChat(id)
const token = `${process.pid}-${Date.now()}`
writeFileSync(waiterFile, token)
const end = options.for === undefined ? Infinity : Date.now() + Number(options.for) * 1000
for (;;) {
  if (!existsSync(join(root, `${id}.json`))) { console.log('The review was deleted.'); break }
  if (readFileSync(waiterFile, 'utf8') !== token) { console.log('Another wait took over.'); break }
  const list = waiting()
  if (list.length) { console.log(handOver(list)); break }
  if (Date.now() >= end) { console.log('No comments yet. Run this again to keep listening.'); break }
  await new Promise(done => setTimeout(done, Math.min(1000, end - Date.now())))
}

/** Exit codes are the contract with the plugin: 0 sent, 3 no chat to send to, 4 the chat is open but not listening, 1 failed. */
async function push() {
  const chat = chatOf(id)
  if (!chat) { console.log('No chat is known for this review.'); return 3 }
  const lock = join(root, 'chats', `${chat.session}.lock`)
  for (;;) {
    const [pid, review] = existsSync(lock) ? readFileSync(lock, 'utf8').split(' ') : []
    if (!pid || !isRunning(Number(pid))) break
    if (review === id) return 0 // That run also picks up what was written since.
    await new Promise(done => setTimeout(done, 1000)) // The chat is busy with another review.
  }
  writeFileSync(lock, `${process.pid} ${id}`)
  try {
    for (let list = waiting(); list.length; list = waiting().filter(thread => !thread.isSeen)) {
      // Two copies of one chat overwrite each other's messages. One that is busy listens again when it is done.
      let idle = 0
      for (let state = stateOf(chat); state; state = stateOf(chat)) {
        idle = state === 'busy' ? 0 : idle + 1
        if (idle > 1) { console.log('The chat is open but not listening.'); return 4 }
        await new Promise(done => setTimeout(done, BUSY_STEP_MS))
        list = waiting().filter(thread => !thread.isSeen)
        if (!list.length) return 0
      }
      const problem = ask(chat, list)
      if (problem) {
        for (const thread of list) append({ type: 'unseen', to: thread.id })
        console.log(problem)
        return 1
      }
    }
    return 0
  } finally { rmSync(lock, { force: true }) }
}

/** The reviews of the chat that a hook reports on. Ends at once when it has none, so that other chats keep nothing running. */
async function reopened() {
  const { session_id: session } = JSON.parse(readFileSync(0, 'utf8'))
  const chats = join(root, 'chats')
  const ids = (existsSync(chats) ? readdirSync(chats) : []).filter(name => name.endsWith('.json')).map(name => name.slice(0, -5))
    .filter(name => existsSync(join(root, `${name}.json`)) && chatOf(name).session === session)
  if (!ids.length) return 0
  const script = fileURLToPath(import.meta.url)
  const waits = ids.map(name => spawn(process.execPath, [script, 'wait', name], { stdio: ['ignore', 'pipe', 'inherit'], windowsHide: true, env: { ...process.env, CLAUDE_CODE_SESSION_ID: session } }))
  const said = await Promise.race(waits.map(async (wait, i) => {
    let text = ''
    for await (const part of wait.stdout) text += part
    return text.startsWith('Comment ') ? `The user wrote in the AI Diff Viewer review "${ids[i]}". Answer as the ai-diff-viewer skill says, and start its wait again.\n\n${text}` : new Promise(() => {})
  }))
  for (const wait of waits) wait.kill()
  process.stderr.write(said)
  return 2
}

function isRunning(pid) {
  try { process.kill(pid, 0); return true } catch (error) { return error.code === 'EPERM' }
}

/** 'busy', 'idle' or another state of a chat that is open, or undefined. */
function stateOf(chat) {
  const chats = JSON.parse(execFileSync(chat.program, ['agents', '--json'], { encoding: 'utf8', env: cleanEnvironment(), windowsHide: true }))
  const open = chats.find(({ sessionId, pid }) => sessionId === chat.session && pid)
  return open && (open.status ?? 'open')
}

/** Continues the chat for one round. Returns what went wrong, or null. */
function ask(chat, list) {
  const here = dirname(fileURLToPath(import.meta.url)).replaceAll('\\', '/')
  const checker = `node "${here}/check.mjs"`
  const prompt = `The user wrote in the AI Diff Viewer review "${id}" while this chat was closed, so this message brings it to you.

${handOver(list)}

Follow the ai-diff-viewer skill, with these differences for this turn:
- Do not run comments.mjs. Return one answer for every comment above instead, with its id and the text to show under it.
- Nobody can approve anything now. You can read and edit files and run ${checker} ${id}. When something else is needed, such as a build or tests, do not work around it: say in the answer that it still has to be done.
- If you change code, update the review's notes and save an iteration as the skill says.`
  const schema = { type: 'object', required: ['answers'], properties: { answers: { type: 'array', items: { type: 'object', required: ['comment', 'text'], properties: { comment: { type: 'string' }, text: { type: 'string' } } } } } }
  const run = spawnSync(chat.program, ['-p', '--resume', chat.session, '--output-format', 'json', '--json-schema', JSON.stringify(schema),
    '--permission-mode', 'acceptEdits', '--permission-prompts', 'none', '--add-dir', root, '--allowedTools', `Bash(${checker} ${id}*)`],
    { cwd: chat.folder, input: prompt, encoding: 'utf8', env: cleanEnvironment(), windowsHide: true, maxBuffer: 1 << 28 })
  if (run.error) return `Claude did not start: ${run.error.message}`
  let result
  try { result = JSON.parse(run.stdout) } catch { return `Claude ended without an answer. ${(run.stderr || run.stdout).trim().slice(0, 300)}` }
  if (result.is_error || !result.structured_output) {
    const reason = String(result.result ?? '')
    return /authenticat|log ?in/i.test(reason) ? 'Claude is signed out on the command line. Run "claude auth login" in a terminal, then send again.' : `Claude could not answer. ${reason.slice(0, 300)}`
  }
  for (const answer of result.structured_output.answers) if (list.some(thread => thread.id === answer.comment)) reply(answer.comment, 'Claude', answer.text.trim())
  return null
}

/** An app started from another chat passes on what would make this one count as part of it. */
function cleanEnvironment() {
  if (!process.env.CLAUDECODE) return process.env
  return Object.fromEntries(Object.entries(process.env).filter(([name]) => name === 'CLAUDE_CONFIG_DIR' || !/^(CLAUDE|ANTHROPIC_BASE_URL$)/.test(name)))
}
