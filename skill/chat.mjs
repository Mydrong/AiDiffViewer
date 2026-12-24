// Which chat made a review or last listened to it, so that comments can still reach it after it was closed.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

export const root = process.env.AI_DIFF_VIEWER_HOME ?? join(homedir(), '.ai-diff-viewer')
const fileOf = id => join(root, 'chats', `${id}.json`)

/** Notes the chat this runs in. Only Claude Code tells its commands which chat they belong to; for others this does nothing. */
export function rememberChat(id) {
  const { CLAUDE_CODE_SESSION_ID: session, CLAUDE_CODE_EXECPATH: program } = process.env
  if (!session) return
  // The plugin runs `script` with `node`: neither has to be on the app's path.
  const script = join(dirname(fileURLToPath(import.meta.url)), 'comments.mjs')
  mkdirSync(dirname(fileOf(id)), { recursive: true })
  writeFileSync(fileOf(id), JSON.stringify({ app: 'Claude', session, folder: process.env.CLAUDE_PROJECT_DIR ?? process.cwd(), program: program ?? 'claude', node: process.execPath, script }, null, 2))
}

export function chatOf(id) {
  if (!existsSync(fileOf(id))) return null
  const chat = JSON.parse(readFileSync(fileOf(id), 'utf8'))
  // An update of Claude removes the program it was made with.
  return existsSync(chat.program) ? chat : { ...chat, program: 'claude' }
}
