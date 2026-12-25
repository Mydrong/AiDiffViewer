# AI Diff Viewer

A plugin for JetBrains IDEs that shows a diff with an AI's notes under the changed lines, in the order the AI wants you to
read them. You can reply to any note, comment on any line, and mark blocks LGTM. The AI answers in the same thread.

![A diff of two files, with the AI's notes under the changed lines](docs/review.png)

It comes with a skill, `skill/`, that teaches an AI tool to write the reviews and answer the comments. It works with
Claude Code and Antigravity, and with any tool that reads skills from `~/.agents/skills`. The project can be in any
language, as long as it is in Git.

## Set up a computer

Needs a JetBrains IDE, version 2026.3, that has the Git plugin, plus Git and [Node.js](https://nodejs.org) 22.2 or newer:

    git clone https://github.com/Mydrong/AiDiffViewer.git
    node AiDiffViewer/setup.mjs

The script finds the JetBrains IDEs on the computer, builds the plugin with each one's own Java, installs it, and links the
skill into `~/.agents/skills` and `~/.claude/skills`. Keep the folder: the skill runs from it. If an IDE is open with an
older version of the plugin, the script waits on Windows until you close it.

`node setup.mjs help` lists the options, such as `--app` for an IDE it does not find.

To update, `git pull` and run `setup.mjs` again. Also run it after installing another JetBrains IDE.

## Use it

Ask your AI to walk you through a diff. The review shows up in the AI Diff Viewer panel of the IDE that has the project
open. The IDE and the AI have to run on the same computer, so not in WSL, a container or over SSH.

![The AI Diff Viewer panel, with the summary, iterations, comments and steps of a review](docs/panel.png)

The AI leaves out what is not worth your time. Files with only minor changes are listed in the panel instead of shown, and
small changes inside a file, such as renames, reformatting and imports, are collapsed. You can still open all of them.

A regular diff can't tell when a function moves from one file to another: it shows deleted code in one and new code in the
other. The AI can tell, and marks the old place with a chip that says where the code went. Click it to go there.

![A function shown as removed, with a chip that says it moved to refunds.ts, and its new place below](docs/moved.png)

Click **LGTM** on a change you are happy with to hide it. It stays hidden in later iterations too, until its code changes, so
each round shows only what you still have to look at.

Each time the AI finishes a round of changes, the bar above the diff gets a numbered chip that shows only what that round
changed. Point at it for a one-line summary; **All** is the whole diff with the code as it is now. The bell lists new rounds
and answers. For this the AI's skill copies the changed files. It makes no commits.

![The second round on its own: only the order id was added](docs/iteration.png)

To comment on several lines, select them and click the plus next to one of them. Comments and answers take Markdown, and code
in a fenced block is colored as in the editor.

![A question on a changed line and the AI's answer under it](docs/thread.png)

Send a comment right away, or save it as a draft. While there are drafts, the same bar has a button that sends them all together,
so that the AI makes one round of changes out of them. Until then it does not see them.

A break in the code has a set of buttons above it and one below, to show more of the code on that side. The speech bubble
beside the bell lists every thread with its latest message, and clicking one goes there. What you have not sent yet is at the
top of that list, to send, edit or cancel, and the number on the icon counts it.

Each message in a thread has its own frame, and clicking its first line opens or closes it. Only the newest starts open.

The speech bubble next to the line numbers hides the thread under its line and brings it back. A hidden thread also comes back
when something new is written in it.

Comments go to the AI chat that last listened to the review, usually the one that made it. To move a review to another chat, ask
that one to listen to it.

- **While that chat listens**, it gets them within a second or two. Waiting uses no tokens.
- **When it is closed**, the plugin continues it in the background, with Claude Code only. This needs the `claude` command to be
  signed in (`claude auth login`). That run can read and edit files, but not build, test or do anything else that needs approval.
- **When it is open but not listening**, the plugin gives you a message to paste into it. `node setup.mjs hook` avoids this for
  chats that Claude reopens after a restart: it adds a hook to Claude Code's settings that makes them listen again.

**Send Comments to the Chat That Made the Review** in the gear menu turns this off. Comments then stay saved until you turn it on.

Reviews, comments, drafts, hidden threads, LGTM marks, which chat each review belongs to and these copies are in `~/.ai-diff-viewer`. They stay on the computer they were made on.

## What was tested

| | |
|---|---|
| Rider 2026.3 on Windows | Everything |
| Other JetBrains IDEs | Not tried. The plugin only uses parts that all of them share |
| macOS and Linux | Not tried. Voice typing is only on Windows |

## Change it

- `node setup.mjs build` compiles `src/`. `node setup.mjs test` also runs the checks that need no IDE.
- The plugin uses internal classes of the IDEs, so it is limited to one version of them. For a new one, raise `since-build`
  and `until-build` in `resources/META-INF/plugin.xml`, build, and try it.
- The plugin and the skill share the files in `~/.ai-diff-viewer`. `idFor` in `Review.java` has to match `noteId` in
  `skill/check.mjs`, and `IMPORT` in `CodeLines.java` has to match the one there.
- Keep the skill free of anything only one AI tool, IDE, language or operating system has.
