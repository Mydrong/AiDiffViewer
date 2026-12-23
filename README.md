# AI Diff Viewer

A Rider plugin that shows a diff with an AI's notes under the changed lines, in the order the AI wants you to read them.
You can reply to any note, comment on any line, and mark blocks LGTM. The AI answers in the same thread.

It comes with a skill, `skill/`, that teaches an AI tool to write the reviews and answer the comments. It works with
Claude Code and Antigravity, and with any tool that reads skills from `~/.agents/skills`.

## Set up a computer

Needs Windows, Rider 2026.3, Git and [Node.js](https://nodejs.org). In a PowerShell window:

    git clone https://github.com/Mydrong/AiDiffViewer.git "$HOME\Documents\AiDiffViewer"
    powershell -ExecutionPolicy Bypass -File "$HOME\Documents\AiDiffViewer\install.ps1"

The script builds the plugin with Rider's own Java, installs it, and links the skill into `~/.agents/skills` and
`~/.claude/skills`. Keep the folder: the skill runs from it. If Rider is open with an older version, the script waits until
you close it.

To update, `git pull` and run `install.ps1` again.

If you use Rider's Backup and Sync, set the plugin up on every computer, or exclude it under Backup and Sync > Plugins >
Configure. Otherwise a computer without it can switch it off on the others.

## Use it

Ask your AI to walk you through a diff. The review shows up in the AI Diff Viewer panel in Rider.

Reviews, comments and LGTM marks are in `~/.ai-diff-viewer`. They stay on the computer they were made on.

## Change it

- `build.ps1` compiles `src/`; `test.ps1` then runs the checks that need no IDE.
- The plugin uses internal Rider classes, so it is limited to one Rider version. For a new one, raise `since-build` and
  `until-build` in `resources/META-INF/plugin.xml`, build, and try it.
- The plugin and the skill share the files in `~/.ai-diff-viewer`. `idFor` in `Review.java` has to match `noteId` in
  `skill/check.mjs`.
- Keep the skill free of anything only one AI tool has.
