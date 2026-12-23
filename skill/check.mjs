// Checks a review file against the repository it describes, then prints its link.
import { readFileSync, existsSync } from 'node:fs'
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { homedir } from 'node:os'
import { join } from 'node:path'

const id = process.argv[2]
if (!/^[A-Za-z0-9_-]{1,80}$/.test(id ?? '')) { console.error('usage: node check.mjs <review-id>'); process.exit(2) }
const root = process.env.AI_DIFF_VIEWER_HOME ?? join(homedir(), '.ai-diff-viewer')
const review = JSON.parse(readFileSync(join(root, `${id}.json`), 'utf8'))
const problems = []
const base = review.base ?? 'HEAD'
const revisions = [base, ...(review.head ? [review.head] : [])]
const git = (...args) => execFileSync('git', ['-c', 'core.quotePath=false', '-C', review.project, ...args], { encoding: 'utf8', maxBuffer: 1 << 28, stdio: ['ignore', 'pipe', 'ignore'] })

const texts = new Map()
function linesOf(file, isOld) {
  const key = `${isOld}:${file}`
  if (!texts.has(key)) texts.set(key, read(file, isOld ? base : review.head ?? null)?.split(/\r?\n/) ?? null)
  return texts.get(key)
}
function read(file, revision) {
  if (revision === null) {
    const path = join(review.project, file)
    return existsSync(path) ? readFileSync(path, 'utf8') : null
  }
  try { return git('show', `${revision}:${file}`) } catch { return null }
}

const changed = new Set(git('diff', '--name-only', '--no-renames', ...revisions).split('\n').filter(Boolean))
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
    if (!file) { problems.push(`${where}: link "${label}" needs the form File.cpp:12`); continue }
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
    : [...git('diff', '-U0', '--no-renames', '--ignore-cr-at-eol', ...revisions, '--', file).matchAll(/^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@/gm)]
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

/** Has to match idFor in the plugin's Review.java. */
const keyOf = note => [note.file.toLowerCase(), note.side === 'old' ? 'old' : 'new', note.code?.trim() || `line ${note.line}`].join('\0')
const noteId = (note, i) => note.id ?? 'n' + createHash('sha256').update(`${keyOf(note)}\0${notes.slice(0, i).filter(other => keyOf(other) === keyOf(note)).length}`).digest('hex').slice(0, 10)
const noteIds = notes.map(noteId)
noteIds.forEach((noteId, i) => { if (noteIds.indexOf(noteId) !== i) problems.push(`${notes[i].file}:${notes[i].line}: another note has the id ${noteId} too`) })

/** Notes the user replied to that are not in the review any more. */
const conversations = new Map()
const commentsFile = join(root, 'comments', `${id}.jsonl`)
for (const line of existsSync(commentsFile) ? readFileSync(commentsFile, 'utf8').split('\n') : []) {
  let event
  try { event = JSON.parse(line) } catch { continue }
  if (event.type === 'comment' && event.from) conversations.set(event.id, event)
  if (event.type === 'resolve') conversations.delete(event.to)
}
const lostNotes = [...conversations.values()].filter(start => !noteIds.includes(start.id))

// Read top to bottom, the notes should come up in the order of the steps.
const files = [...new Set(notes.map(note => note.file))]
notes.forEach((note, i) => {
  const before = notes.slice(0, i).findLast(other => other.file === note.file)
  if (!before) return
  if (notes[i - 1].file !== note.file) problems.push(`${note.file}:${note.line}: other files come between this file's notes, so scrolling does not follow the steps`)
  if ((before.side ?? 'new') === (note.side ?? 'new') && before.line > note.line) problems.push(`${note.file}:${note.line}: comes after the note on line ${before.line}, so the notes are not in reading order`)
})

const isMinor = text => !text.trim() || /^\s*(#\s*(include|pragma once|import)\b|import\b|using\s+[\w.:]+\s*;|from\s+\S+\s+import\b|package\b)/.test(text)
const unexplained = []
for (const file of files) {
  if (linesOf(file, true) === null || linesOf(file, false) === null) continue // New and deleted files are read as a whole.
  const body = git('diff', '-U0', '--no-renames', '--ignore-cr-at-eol', ...revisions, '--', file)
  for (const hunk of body.split(/^(?=@@ )/m).slice(1)) {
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
console.log(`jetbrains://rider/ai-diff-viewer/${id}`)
process.exit(problems.length ? 1 : 0)
