// Checks a review file against the repository it describes, saves its code as an iteration if asked to, then prints its link.
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { dirname, join, relative } from 'node:path'
import { chatOf, rememberChat, root } from './chat.mjs'
import { noteIds } from './notes.mjs'

const [id, option, summary = ''] = process.argv.slice(2)
if (!/^[A-Za-z0-9_-]{1,80}$/.test(id ?? '') || (option !== undefined && (option !== '--save' || !summary.trim()))) {
  console.error('usage: node check.mjs <review-id> [--save "<one line on what changed in this round>"]')
  process.exit(2)
}
const review = JSON.parse(readFileSync(join(root, `${id}.json`), 'utf8'))
const problems = []
const base = review.base ?? 'HEAD'
const revisions = [base, ...(review.head ? [review.head] : [])]
let repository = review.project
const gitBytes = (...args) => execFileSync('git', ['-c', 'core.quotePath=false', '-C', repository, ...args], { maxBuffer: 1 << 28, stdio: ['ignore', 'pipe', 'ignore'] })
const git = (...args) => gitBytes(...args).toString('utf8')

/** Only the user's own Git settings can make this output look different, so it overrides them. */
const diff = (...args) => git('diff', '--no-ext-diff', '--no-textconv', '--no-color', '--no-relative', '--inter-hunk-context=0', '--no-renames', ...args)
try { repository = git('rev-parse', '--show-toplevel').trim() } catch { console.log(`PROBLEM  "project" is not in a Git repository: ${review.project}`); process.exit(1) }

const texts = new Map(), saved = new Map(), hunks = new Map()
function linesOf(file, isOld) {
  const key = `${isOld}:${file}`
  if (!texts.has(key)) texts.set(key, read(file, isOld)?.toString('utf8').split(/\r?\n/) ?? null)
  return texts.get(key)
}
function read(file, isOld) {
  if (!isOld && !review.head) {
    const path = join(repository, file)
    return existsSync(path) && statSync(path).isFile() ? readFileSync(path) : null
  }
  const revision = isOld ? base : review.head
  if (!changed.has(file)) try { return gitBytes('show', `${revision}:${file}`) } catch { return null }
  if (!saved.has(revision)) saved.set(revision, readAll(revision))
  return saved.get(revision).get(file) ?? null
}

/** All changed files of a revision at once, because starting Git for each one takes long. */
function readAll(revision) {
  const names = [...changed], files = new Map()
  const out = execFileSync('git', ['-C', repository, 'cat-file', '--batch'], { input: names.map(file => `${revision}:${file}\n`).join(''), maxBuffer: 1 << 30, stdio: ['pipe', 'pipe', 'ignore'] })
  let at = 0
  for (const file of names) {
    const end = out.indexOf(10, at), [, type, size] = out.toString('utf8', at, end).match(/^[0-9a-f]+ (\w+) (\d+)$/) ?? []
    at = end + 1
    if (!type) continue
    if (type === 'blob') files.set(file, out.subarray(at, at + +size))
    at += +size + 1
  }
  return files
}

/** The changed parts of a file, without context. */
function hunksOf(file) {
  const options = ['-U0', '--ignore-cr-at-eol', '--src-prefix=a/', '--dst-prefix=b/', ...revisions]
  if (!hunks.size) for (const part of diff(...options).split(/^(?=diff --git )/m)) {
    const [, before, after] = part.match(/^--- (?:a\/(.+?)|\/dev\/null)\t?\r?\n\+\+\+ (?:b\/(.+?)|\/dev\/null)\t?\r?$/m) ?? []
    hunks.set(after ?? before, part)
  }
  // Git quotes some names, which are looked up one by one. Without any, a missing file has only other line ends.
  if (!hunks.has(file)) hunks.set(file, hunks.has(undefined) ? diff(...options, '--', file) : '')
  return hunks.get(file)
}

const changed = new Set(diff('--name-only', ...revisions).split('\n').filter(Boolean))
if (!review.head) for (const file of git('ls-files', '--others', '--exclude-standard').split('\n').filter(Boolean)) changed.add(file)

/** A note or a hide entry has to name text that is on its line. */
function checkLine(entry, where) {
  if (!changed.has(entry.file)) return problems.push(`${where}: file is not in the diff`)
  const lines = linesOf(entry.file, entry.side === 'old')
  if (lines === null) return problems.push(`${where}: file does not exist on the ${entry.side ?? 'new'} side`)
  if (!entry.code) return problems.push(`${where}: no "code"`)
  if (lines[entry.line - 1]?.includes(entry.code.trim())) return
  const found = lines.flatMap((line, i) => line.includes(entry.code.trim()) ? [i + 1] : [])
  problems.push(`${where}: ${found.length ? `"${entry.code}" is on line ${found.join(', ')}` : `"${entry.code}" is not in the file`}`)
}

function checkLinks(text, where) {
  for (const [, label, target] of (text ?? '').matchAll(/\[([^\]]+)\]\(([^)]+)\)/g)) {
    const [, file, line, old] = target.match(/^(.+?):(\d+)(:old)?$/) ?? []
    if (!file) { problems.push(`${where}: link "${label}" needs the form path/file.py:12`); continue }
    const lines = linesOf(file, Boolean(old))
    if (lines === null) problems.push(`${where}: link "${label}" goes to ${file}, which does not exist on that side`)
    else if (Number(line) < 1 || Number(line) > lines.length) problems.push(`${where}: link "${label}" goes to line ${line} of ${lines.length}`)
  }
}

if (!review.title) problems.push('no title')
checkLinks(review.overview, 'overview')
const notes = []
review.steps.forEach((step, index) => {
  checkLinks(step.summary, `step ${index + 1}`)
  for (const note of step.notes ?? []) {
    note.file = note.file.replaceAll('\\', '/')
    const where = `step ${index + 1}, ${note.file}:${note.line}`
    checkLine(note, where)
    checkLinks(note.text, where)
    notes.push(note)
  }
})
for (const entry of review.hide ?? []) {
  entry.file = entry.file.replaceAll('\\', '/')
  checkLine(entry, `hide, ${entry.file}:${entry.line}`)
}

/** Lines a file lost (old side) or gained, with their numbers and without blank ones. */
function changedLines(file, isOld) {
  const text = linesOf(file, isOld)
  if (text === null) return []
  const numbers = linesOf(file, !isOld) === null ? text.map((_, i) => i + 1)
    : [...hunksOf(file).matchAll(/^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/gm)]
      .flatMap(([, oldStart, oldCount = '1', newStart, newCount = '1']) => Array.from({ length: isOld ? +oldCount : +newCount }, (_, i) => +(isOld ? oldStart : newStart) + i))
  return numbers.map(line => ({ line, text: text[line - 1].trim() })).filter(entry => entry.text)
}

/** How many lines from here on are the same in both, ignoring indentation and blank lines. */
function sameLines(from, i, to, j) {
  let count = 0
  while (i + count < from.length && j + count < to.length && from[i + count].text === to[j + count].text) count++
  return count
}

const moves = review.moves ?? []
const movedLines = new Set()
for (const { from, to } of moves) {
  if (!from || !to) { problems.push('moves: each entry needs "from" and "to"'); continue }
  for (const end of [from, to]) end.file = end.file.replaceAll('\\', '/')
  from.side = 'old'
  const where = `moves, ${from.file}:${from.line}`
  const before = problems.length
  checkLine(from, where)
  checkLine(to, `${where}, to ${to.file}:${to.line}`)
  if (problems.length > before) continue
  const lost = changedLines(from.file, true), gained = changedLines(to.file, false)
  const start = lost.findIndex(entry => entry.line === from.line), end = gained.findIndex(entry => entry.line === to.line)
  if (start < 0 || end < 0) { problems.push(`${where}: ${start < 0 ? 'that line was not removed' : `${to.file}:${to.line} was not added`}`); continue }
  const same = sameLines(lost, start, gained, end)
  for (const entry of lost.slice(start, start + same)) movedLines.add(`${from.file}:${entry.line}`)
  const next = lost[start + same]
  if (next && !(from.end <= lost[start + same - 1].line) && next.line === lost[start + same - 1].line + 1 && !moves.some(other => other.from?.file === from.file && other.from.line === next.line))
    problems.push(`${where}: the same only up to line ${lost[start + same - 1].line}; line ${next.line} "${next.text.slice(0, 60)}" was removed or changed. If the move ends there, set "end": ${lost[start + same - 1].line} on "from" and explain the rest in a note; if the code changed, use a note instead`)
}

const ids = noteIds(notes)
ids.forEach((noteId, i) => { if (ids.indexOf(noteId) !== i) problems.push(`${notes[i].file}:${notes[i].line}: another note has the id ${noteId} too`) })

/** Notes the user replied to that are not in the review any more. */
const conversations = new Map()
const commentsFile = join(root, 'comments', `${id}.jsonl`)
for (const line of existsSync(commentsFile) ? readFileSync(commentsFile, 'utf8').split('\n') : []) {
  let event
  try { event = JSON.parse(line) } catch { continue }
  if (event.type === 'comment' && event.from) conversations.set(event.id, event)
  if (event.type === 'resolve') conversations.delete(event.to)
}
const lostNotes = [...conversations.values()].filter(start => !ids.includes(start.id))

// Read top to bottom, the notes should come up in the order of the steps.
const files = [...new Set(notes.map(note => note.file))]
notes.forEach((note, i) => {
  const before = notes.slice(0, i).findLast(other => other.file === note.file)
  if (!before) return
  if (notes[i - 1].file !== note.file) problems.push(`${note.file}:${note.line}: other files come between this file's notes, so scrolling does not follow the steps`)
  if ((before.side ?? 'new') === (note.side ?? 'new') && before.line > note.line) problems.push(`${note.file}:${note.line}: comes after the note on line ${before.line}, so the notes are not in reading order`)
})

/** The same as IMPORT in the plugin's CodeLines.java, which collapses these by itself. */
const IMPORT = /^\s*(#\s*(include|import)\b.*|#\s*pragma\s+once|import\s.*|from\s+\S+\s+import\b.*|package\s+[\w.]+\s*;?|(global\s+)?using\s+((namespace|static)\s+)?[\w.:]+\s*;|use\s+[\w:\\]+.*;|(const|let|var)\s+.*=\s*require\s*\(.*\)\s*;?|(require|include)(_relative|_once)?\s*\(?\s*['"].*|@(import|use|forward)\s.*|Imports\s+[\w.]+|open\s+[A-Z][\w.]*|(class|struct)\s+\w+\s*;)\s*((\/\/|#).*)?$/
const isMinor = text => !text.trim() || IMPORT.test(text)
const unexplained = []
for (const file of files) {
  if (linesOf(file, true) === null || linesOf(file, false) === null) continue // New and deleted files are read as a whole.
  for (const hunk of hunksOf(file).split(/^(?=@@ )/m).slice(1)) {
    const [, oldStart, oldCount = '1', newStart, newCount = '1'] = hunk.match(/^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/)
    const lines = hunk.split('\n').slice(1).filter(line => /^[+-]/.test(line)).map(line => line.slice(1))
    const holds = entry => entry.file === file && (entry.side === 'old'
      ? entry.line >= +oldStart && entry.line < +oldStart + +oldCount
      : entry.line >= +newStart && entry.line < +newStart + +newCount)
    if (lines.every(isMinor) || notes.some(holds) || (review.hide ?? []).some(holds) || moves.some(move => holds(move.from) || holds(move.to))) continue
    const isRemoval = newCount === '0'
    unexplained.push(`${file}:${isRemoval ? `${oldStart} (old side)` : newStart}  ${lines.find(line => line.trim()).trim().slice(0, 90)}`)
  }
}

// Code that left one place and turned up unchanged in another.
const MIN_LINES = 5, MIN_LENGTH = 120
const isFiller = text => isMinor(text) || !/[A-Za-z]{2}/.test(text) || /^(using namespace\b|namespace\b|public:|private:|return( \w+)?;|continue;|break;|else$)/.test(text)
const gainedIn = [...changed].map(file => [file, changedLines(file, false)])
const starts = new Map()
for (const [file, gained] of gainedIn) gained.forEach((entry, i) => starts.set(entry.text, [...starts.get(entry.text) ?? [], [file, gained, i]]))
const looksMoved = []
for (const file of files) {
  const lost = changedLines(file, true)
  for (let i = 0; i < lost.length; i++) {
    const [target, gained, at, same] = (starts.get(lost[i].text) ?? []).map(([target, gained, at]) => [target, gained, at, sameLines(lost, i, gained, at)])
      .reduce((best, next) => next[3] > best[3] ? next : best, [null, null, 0, 0])
    if (isFiller(lost[i].text)) continue
    const moved = lost.slice(i, i + same)
    if (same < MIN_LINES || moved.filter(entry => !isFiller(entry.text)).map(entry => entry.text).join('').length < MIN_LENGTH) continue
    if (!moved.some(entry => movedLines.has(`${file}:${entry.line}`))) looksMoved.push(`${file}:${lost[i].line}-${moved.at(-1).line}  to  ${target}:${gained[at].line}  ${lost[i].text.slice(0, 70)}`)
    i += same - 1
  }
}

for (const problem of problems) console.log(`PROBLEM  ${problem}`)
if (unexplained.length) console.log(`Shown without a note (add one, put it in "hide", or leave it if it explains itself):\n${unexplained.map(line => `  ${line}`).join('\n')}`)
if (looksMoved.length) console.log(`Looks moved without a change (add it to "moves" when that is all that happened to it):\n${looksMoved.map(line => `  ${line}`).join('\n')}`)
if (lostNotes.length) console.log(`The user replied to these notes, which are gone (put the "id" on the note that replaces one, or leave it to show as a thread of its own):\n${lostNotes.map(start => `  "id": "${start.id}"  ${start.file}:${start.line}  ${start.text.replaceAll('\n', ' ').slice(0, 70)}`).join('\n')}`)
const leftOut = [...changed].filter(file => !files.includes(file))
if (leftOut.length) console.log(`Left out of the review: ${leftOut.join(', ')}`)
console.log(`${files.length} of ${changed.size} changed files are in the review`)
saveIteration()
const app = appWith(review.project)
if (!app) console.log('No link: no JetBrains app with the plugin has opened a project yet. The review will be in its AI Diff Viewer panel.')
else {
  if (!app.isOpened) console.log(`${app.name} has not opened this project yet. Ask the user to open it there before using the link.`)
  if (!chatOf(id)) rememberChat(id)
  console.log(`Opens in ${app.name}: ${app.link}${id}`)
}
process.exit(problems.length ? 1 : 0)

/**
 * Copies what changed since the last iteration to iterations/<id>/<number>/old and /new, where the plugin reads it.
 * A file missing on one side was added or deleted. iteration.json is written last: without it the folder does not count.
 */
function saveIteration() {
  const folder = join(root, 'iterations', id)
  const numbers = (existsSync(folder) ? readdirSync(folder) : []).filter(name => /^\d+$/.test(name) && existsSync(join(folder, name, 'iteration.json')))
    .map(Number).sort((a, b) => a - b)
  const last = numbers.at(-1) ?? 0
  const copies = new Map()
  for (const number of numbers) for (const side of ['old', 'new']) {
    const from = join(folder, `${number}`, side)
    for (const entry of existsSync(from) ? readdirSync(from, { recursive: true, withFileTypes: true }) : []) {
      if (!entry.isFile()) continue
      const path = join(entry.parentPath, entry.name)
      copies.set(relative(from, path).replaceAll('\\', '/'), side === 'new' ? path : null)
    }
  }

  const isBinary = bytes => bytes !== null && bytes.subarray(0, 8000).includes(0)
  const plain = bytes => bytes?.toString('latin1').replaceAll('\r\n', '\n') ?? null
  const changes = []
  for (const file of new Set([...copies.keys(), ...changed])) {
    const now = read(file, false)
    if (isBinary(now)) continue
    const copy = copies.get(file)
    const before = copy === undefined ? read(file, true) : copy && readFileSync(copy)
    if (!isBinary(before) && plain(before) !== plain(now)) changes.push({ file, before, now })
  }

  const since = last ? `since iteration ${last}` : 'and no iteration is saved yet'
  if (!changes.length) return option && console.log(`No new iteration: the code did not change ${since}`)
  if (!option) return console.log(`${changes.length} ${changes.length === 1 ? 'file' : 'files'} changed ${since}. When this round is done, run this again with --save "<one line on what changed>"`)
  if (problems.length) return console.log('No iteration saved: fix the problems first')
  const next = join(folder, `${last + 1}`)
  rmSync(next, { recursive: true, force: true })
  for (const { file, before, now } of changes) for (const [side, bytes] of [['old', before], ['new', now]]) {
    if (bytes === null) continue
    mkdirSync(dirname(join(next, side, file)), { recursive: true })
    writeFileSync(join(next, side, file), bytes)
  }
  writeFileSync(join(next, 'iteration.json'), JSON.stringify({ summary: summary.trim(), time: Date.now() }))
  console.log(`Saved iteration ${last + 1} with ${changes.length} changed ${changes.length === 1 ? 'file' : 'files'}`)
}

/** The app that opened the project last, or else the one that opened anything last. */
function appWith(project) {
  const folder = join(root, 'apps')
  const plain = path => path.replaceAll('\\', '/').replace(/\/$/, '').toLowerCase() + '/'
  const isRelated = path => plain(path).startsWith(plain(project)) || plain(project).startsWith(plain(path))
  return (existsSync(folder) ? readdirSync(folder) : []).filter(file => file.endsWith('.json')).map(file => {
    const { name, link, projects } = JSON.parse(readFileSync(join(folder, file), 'utf8'))
    const related = Object.entries(projects).filter(([path]) => isRelated(path))
    return { name, link, isOpened: related.length > 0, time: Math.max(...(related.length ? related : Object.entries(projects)).map(([, time]) => time)) }
  }).sort((a, b) => b.isOpened - a.isOpened || b.time - a.time)[0]
}
