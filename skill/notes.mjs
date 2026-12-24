import { createHash } from 'node:crypto'

const keyOf = note => [note.file.toLowerCase(), note.side === 'old' ? 'old' : 'new', note.code?.trim() || `line ${note.line}`].join('\0')

/** The id of each note of a review, in order. Has to match idFor in the plugin's Review.java. */
export const noteIds = notes => notes.map((note, i) =>
  note.id ?? 'n' + createHash('sha256').update(`${keyOf(note)}\0${notes.slice(0, i).filter(other => keyOf(other) === keyOf(note)).length}`).digest('hex').slice(0, 10))
