// Builds the plugin and puts it into every JetBrains app on this computer that it works with. Run `node setup.mjs help`.
import { execFileSync } from 'node:child_process'
import { cpSync, existsSync, globSync, lstatSync, mkdirSync, readFileSync, renameSync, rmSync, symlinkSync, unlinkSync, writeFileSync } from 'node:fs'
import { homedir } from 'node:os'
import { delimiter, dirname, join, resolve } from 'node:path'
import { parseArgs } from 'node:util'
import { crc32, deflateRawSync } from 'node:zlib'

const usage = `node setup.mjs [install]   build the plugin, install it, and link the skill for the AI tools
node setup.mjs build       only build it, into build/ai-diff-viewer.zip
node setup.mjs test        build it and run the checks that need no app
node setup.mjs hook        make Claude Code chats listen to their reviews again when they reopen, such as after a restart
  --app <folder>           use the app in this folder instead of looking for them; can be repeated
  --plugins <folder>       install into this folder instead of the app's own
  --skills <folder>        link the skill here instead of ~/.agents/skills and ~/.claude/skills; can be repeated`
const root = import.meta.dirname, home = homedir(), env = process.env
const { command, options } = readArguments()
const isWindows = process.platform === 'win32', isMac = process.platform === 'darwin'
const out = join(root, 'build'), builtPlugin = join(out, 'plugin', 'ai-diff-viewer')
const neededBuild = readFileSync(join(root, 'resources/META-INF/plugin.xml'), 'utf8').match(/since-build="(\d+)"/)[1]

function readArguments() {
  try {
    const { positionals: [command = 'install'], values } = parseArgs({ allowPositionals: true,
      options: { app: { type: 'string', multiple: true }, plugins: { type: 'string' }, skills: { type: 'string', multiple: true } } })
    return ['install', 'build', 'test', 'hook'].includes(command) ? { command, options: values } : {}
  } catch {
    return {}
  }
}

function main() {
  if (!command) return console.log(usage)
  if (command === 'hook') return addHook()
  const apps = findApps()
  if (!apps.length) throw new Error('No JetBrains app that the plugin works with was found. Pass its folder with --app <folder>.')
  if (command !== 'install') {
    build(apps[0])
    console.log(`Built ${join(out, 'ai-diff-viewer.zip')} with ${apps[0].name}`)
    if (command === 'test') test(apps[0])
    return
  }
  linkSkill()
  // Each app compiles its own copy, which shows at once when one of them lacks something the plugin uses.
  for (const app of apps) {
    try {
      build(app)
    } catch (error) {
      console.error(`The plugin does not build for ${app.name} ${app.version}, so it was left out: ${error.message}`)
      process.exitCode = 1
      continue
    }
    install(app)
  }
}

/** Adds one hook to Claude Code's settings, in place of an older copy of it. The rest of the file stays as it is. */
function addHook() {
  const file = join(env.CLAUDE_CONFIG_DIR ?? join(home, '.claude'), 'settings.json'), script = join(root, 'skill', 'comments.mjs')
  const settings = existsSync(file) ? JSON.parse(readFileSync(file, 'utf8').replace(/^\uFEFF/, '')) : {}
  const isOurs = hook => hook.args?.[0]?.endsWith('comments.mjs') && hook.args[1] === 'reopened'
  const others = (settings.hooks?.SessionStart ?? []).filter(group => !group.hooks?.some(isOurs))
  // It ends at once in a chat without reviews. The timeout is how long another one listens, in seconds.
  const hook = { type: 'command', command: process.execPath, args: [script, 'reopened'], asyncRewake: true, timeout: 7 * 24 * 3600 }
  settings.hooks = { ...settings.hooks, SessionStart: [...others, { matcher: 'resume', hooks: [hook] }] }
  mkdirSync(dirname(file), { recursive: true })
  writeFileSync(file, JSON.stringify(settings, null, 2) + '\n')
  console.log(`Added a SessionStart hook to ${file}`)
}

// Apps

function findApps() {
  const patterns = isWindows ? [`${env.LOCALAPPDATA}/Programs/*`, `${env.ProgramFiles}/JetBrains/*`, `${env.LOCALAPPDATA}/JetBrains/Toolbox/apps/{*,*/*,*/*/*}`].map(folder => `${folder}/product-info.json`)
      : isMac ? ['/Applications', '/Applications/JetBrains Toolbox', `${home}/Applications`, `${home}/Applications/JetBrains Toolbox`].map(folder => `${folder}/*.app/Contents/Resources/product-info.json`)
        : [`${home}/.local/share/JetBrains/Toolbox/apps/{*,*/*,*/*/*}`, '/opt/*', '/opt/jetbrains/*', '/usr/share/*', '/snap/*/current'].map(folder => `${folder}/product-info.json`)
  const found = new Map()
  const files = options.app?.map(folder => join(resolve(folder), isMac ? 'Contents/Resources/product-info.json' : 'product-info.json'))
    ?? patterns.flatMap(pattern => globSync(pattern.replaceAll('\\', '/')))
  for (const file of files) {
    const info = JSON.parse(readFileSync(file, 'utf8'))
    const app = { name: info.name, version: info.version, folder: resolve(dirname(file), isMac ? '..' : '.'), build: info.buildNumber,
      plugins: options.plugins ?? pluginsFolder(info) }
    // Thin clients have neither Git nor a diff viewer of their own.
    if (['GW', 'JBC'].includes(info.productCode)) continue
    if (!app.build.startsWith(`${neededBuild}.`)) console.log(`Skipped ${app.name} ${app.version}: this version of the plugin is for 20${neededBuild.slice(0, 2)}.${neededBuild[2]}`)
    else found.set(app.folder, app)
  }
  return [...found.values()]
}

function pluginsFolder({ productVendor: vendor = 'JetBrains', dataDirectoryName: name }) {
  if (isWindows) return join(env.APPDATA, vendor, name, 'plugins')
  if (isMac) return join(home, 'Library/Application Support', vendor, name, 'plugins')
  return join(env.XDG_DATA_HOME ?? join(home, '.local/share'), vendor, name)
}

/** A tool of the app's own Java, or else of an installed one. */
function java(app, tool) {
  const bundled = join(app.folder, isMac ? 'jbr/Contents/Home/bin' : 'jbr/bin', isWindows ? `${tool}.exe` : tool)
  if (existsSync(bundled)) return bundled
  return env.JAVA_HOME ? join(env.JAVA_HOME, 'bin', tool) : tool
}

// Building

function build(app) {
  rmSync(out, { recursive: true, force: true })
  const classes = join(out, 'classes'), lib = join(builtPlugin, 'lib')
  for (const folder of [classes, lib]) mkdirSync(folder, { recursive: true })
  compile(app, join(root, 'src'), classes, jarsOf(app))
  cpSync(join(root, 'resources'), classes, { recursive: true })
  writeZip(classes, join(lib, 'ai-diff-viewer.jar'))
  writeZip(join(out, 'plugin'), join(out, 'ai-diff-viewer.zip'))
}

function jarsOf(app) {
  return ['lib', 'plugins/vcs-git/lib', 'plugins/platform-vcs-plugin/lib']
    .flatMap(folder => globSync('**/*.jar', { cwd: join(app.folder, folder) }).map(jar => join(app.folder, folder, jar)))
}

function compile(app, sources, target, classpath) {
  const quoted = path => `"${path.replaceAll('\\', '/')}"`
  const files = globSync('**/*.java', { cwd: sources }).map(file => quoted(join(sources, file)))
  const args = join(out, 'javac.args')
  writeFileSync(args, ['-proc:none', '-nowarn', '-encoding UTF-8', '--release 21', `-d ${quoted(target)}`, `-cp ${quoted(classpath.join(delimiter))}`, ...files].join('\n'))
  try {
    execFileSync(java(app, 'javac'), [`@${args}`], { stdio: ['ignore', 'inherit', 'inherit'] })
  } catch (error) {
    throw new Error(error.code === 'ENOENT' ? 'no Java compiler was found. Install a JDK, 21 or newer, and set JAVA_HOME' : 'compiling failed')
  }
}

function test(app) {
  const target = join(out, 'test'), classes = join(out, 'classes')
  mkdirSync(target)
  compile(app, join(root, 'test'), target, [classes, ...jarsOf(app)])
  const classpath = [target, classes, join(app.folder, 'lib', '*'), join(app.folder, 'lib/modules', '*')]
  execFileSync(java(app, 'java'), ['-cp', classpath.join(delimiter), 'dev.aidiffviewer.ReviewTest'], { stdio: 'inherit' })
}

function writeZip(folder, target) {
  const parts = [], entries = []
  let offset = 0
  for (const file of globSync('**/*', { cwd: folder }).sort()) {
    if (lstatSync(join(folder, file)).isDirectory()) continue
    const name = Buffer.from(file.replaceAll('\\', '/')), data = readFileSync(join(folder, file)), packed = deflateRawSync(data)
    const fields = Buffer.alloc(26)
    fields.writeUInt16LE(20, 0) // Version needed.
    fields.writeUInt16LE(0x800, 2) // The name is UTF-8.
    fields.writeUInt16LE(8, 4) // Deflated.
    fields.writeUInt16LE(0x21, 8) // 1980-01-01, so that equal sources give equal files.
    fields.writeUInt32LE(crc32(data), 10)
    fields.writeUInt32LE(packed.length, 14)
    fields.writeUInt32LE(data.length, 18)
    fields.writeUInt16LE(name.length, 22)
    const tail = Buffer.alloc(14)
    tail.writeUInt32LE(offset, 10)
    entries.push(Buffer.from('PK\x01\x02\x14\x00', 'latin1'), fields, tail, name)
    parts.push(Buffer.from('PK\x03\x04', 'latin1'), fields, name, packed)
    offset += 4 + fields.length + name.length + packed.length
  }
  const directory = Buffer.concat(entries), count = entries.length / 4, end = Buffer.alloc(22)
  end.write('PK\x05\x06', 'latin1')
  end.writeUInt16LE(count, 8)
  end.writeUInt16LE(count, 10)
  end.writeUInt32LE(directory.length, 12)
  end.writeUInt32LE(offset, 16)
  writeFileSync(target, Buffer.concat([...parts, directory, end]))
}

// Installing

function install(app) {
  const target = join(app.plugins, 'ai-diff-viewer'), old = join(app.plugins, `.ai-diff-viewer-old-${process.pid}`)
  mkdirSync(app.plugins, { recursive: true })
  // Windows does not let go of the old version while the app runs.
  for (let isWaiting = false; existsSync(target);) {
    try {
      renameSync(target, old)
    } catch (error) {
      if (!['EBUSY', 'EPERM', 'EACCES'].includes(error.code)) throw error
      if (!isWaiting) console.log(`Waiting for you to close ${app.name}...`)
      isWaiting = true
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 500)
    }
  }
  rmSync(old, { recursive: true, force: true })
  cpSync(builtPlugin, target, { recursive: true })
  console.log(`Installed in ${app.name} ${app.version}. Open it now, or restart it if it is open.`)
}

/** Links instead of copies, so that editing or pulling the skill here is enough. */
function linkSkill() {
  for (const folder of options.skills ?? [join(home, '.agents/skills'), join(home, '.claude/skills')]) {
    const link = join(folder, 'ai-diff-viewer')
    const existing = lstatSync(link, { throwIfNoEntry: false })
    if (existing && !existing.isSymbolicLink()) {
      console.error(`${link} is a real folder, so it was left alone. Move it away and run this again.`)
      process.exitCode = 1
      continue
    }
    if (existing) unlinkSync(link)
    mkdirSync(folder, { recursive: true })
    symlinkSync(join(root, 'skill'), link, 'junction')
    console.log(`Linked the skill in ${folder}`)
  }
}

try {
  main()
} catch (error) {
  console.error(error.message)
  process.exitCode = 1
}
