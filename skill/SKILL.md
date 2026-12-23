---
name: ai-diff-viewer
description: Walk the user through a diff inside Rider, with notes inline on the changed lines and files in reading order, listed in Rider and opened from one link, and answer the comments the user leaves there. Use when the user asks to be walked through, shown or explained a diff, a commit, a branch or the changes just made, or asks a question about code in a review that is already open, so the answer can link to its lines.
---

# AI Diff Viewer

The AI Diff Viewer plugin for Rider reads `~/.ai-diff-viewer/<id>.json`, opens that diff in the order you choose and draws
each note under its line. The user scrolls from top to bottom and your notes walk them through it. The explanation belongs
in the review, not in chat.

Any AI tool can use this. `<skill>` below is the folder this file is in; put its full path there. The scripts need Node.js.

## Make a review

1. Read the whole diff first. Uncommitted work: `git diff HEAD` plus untracked files (`git status --short`).
2. Pick what matters and put it in reading order (below).
3. Write `~/.ai-diff-viewer/<id>.json`. The id is letters, digits, `-` and `_`.
4. Run `node <skill>/check.mjs <id>`. Fix every PROBLEM, and go through the changes it lists as shown
   without a note.
5. Give the user one or two sentences and the link, as a Markdown link. Do not repeat the steps in chat. The review also
   appears by itself in the AI Diff Viewer panel in Rider, so mention that instead of explaining the link.
6. Listen for comments (below). If that has to run in the foreground, send the link first and do not end your turn.

```json
{
  "title": "Skip chunks that are already loaded",
  "project": "C:/path/to/repo",
  "base": "HEAD",
  "head": null,
  "overview": "What changed and why, in two or three sentences, and what was left out.",
  "hide": [
    { "file": "Source/Chunk.h", "line": 31, "code": "bool IsLoaded(int32 Index) const;" }
  ],
  "moves": [
    {
      "from": { "file": "Source/Chunk.cpp", "line": 140, "code": "void FChunk::Unload()" },
      "to": { "file": "Source/ChunkMap.cpp", "line": 58, "code": "void FChunk::Unload()" }
    }
  ],
  "steps": [
    {
      "title": "Check that a chunk is loaded before spawning it",
      "summary": "Skip chunks that are already in the map when spawning. Before, walking back and forth over a chunk border spawned the same chunk twice.",
      "notes": [
        { "file": "Source/Chunk.cpp", "line": 64, "side": "old", "code": "MaxChunks", "text": "**Replaced by** [`LoadedChunks`](Source/ChunkMap.h:22), which has no fixed size." },
        { "file": "Source/Chunk.cpp", "line": 67, "code": "if (!IsLoaded(Index))", "text": "Why this line changed." }
      ]
    }
  ]
}
```

- `project` is the folder of the solution open in Rider.
- `base` and `head` are revisions. Leave `head` null to compare with the files on disk, for uncommitted work. For one
  commit use `"base": "<sha>~1", "head": "<sha>"`. For a branch use the merge base and the branch.
- `line` is 1-based in the new file, or in the old file with `"side": "old"`. Use the old side only for removed lines.
- `code` is text from that line. The plugin uses it to find the line again after later edits, so always include it.
- `text`, `summary` and `overview` take `**bold**`, `` `code` ``, `- ` lists, blank lines between paragraphs, and links to
  lines: `[text](Source/Chunk.cpp:67)`, or `:67:old` for the old side. Use a name from that line as the link's text.

### Show only what matters

- Only files with a note are shown. The rest are listed in the panel under "Left out of this review". Say in `overview`
  what kind of file was left out.
- Changes to imports and includes collapse by themselves. Never write a note about them.
- Leave out a header whose changes are only declarations or signatures. If a header also holds something worth showing, put
  its signature-only changes in `hide`. Do show functions whose body is in the header, and changes to data.
- Put renames, reformatting, comment edits and other mechanical changes in `hide`. Each entry names one line inside the
  change and collapses that whole change.
- Never hide something risky, surprising or behavior-changing. The user can still open what is hidden, but may not look.

### Code that only moved

- When code moved to another file or another place in its file and is otherwise the same, put it in `moves` and do **not** write a
  note about it. Rider shows a "Moved to ChunkMap.cpp:58" chip where it was, and clicking it goes there.
- `from` is its first line in the old version and `to` its first line in the new one. When other removed code follows it
  directly, give `from` an `"end"` with its last old line.
- The checker verifies that the code is the same, apart from indentation, and lists moved code you missed. Code that moved
  *and* changed is not a move: write a note that says what changed and links to its new place.

### Order it for reading

- Files appear in the order the notes first mention them, and a file is shown once, whole. So keep a file's notes together,
  in line order, and start a new step within a file only where the topic changes.
- Put a thing before what uses it: usually the data or the new idea, then the main logic, then its callers, then cleanup and
  deletions.

### Write the titles and descriptions

- Word the review's `title` as the title of the pull request for the whole change, and each step's `title` as if that step were
  its own pull request. Start with an imperative verb and say what the change does: "Clear finished actions in the picker", not
  "Cleanup", "The picker" or "Who clears finished actions".
- Keep them short enough for one line in the panel, about 60 characters.
- Word each step's `summary`, the text under its title in the panel, as that pull request's description: what the change does,
  what happened before, and why it is better or what now behaves differently. Two or three sentences that make sense without
  opening the code. Do not repeat the title, and do not describe the review ("this step covers", "the notes below").
- `overview` is the description of the whole pull request. End it with what was left out of the review.

### Write the notes

- Explain what the code does not say: why it changed, what now behaves differently, what to check. Skip lines that explain
  themselves. Say so when something looks wrong.
- **When code was removed or replaced and its replacement is not right beside it, say what replaced it and where, with a
  link.** If nothing replaced it, say that and why it is no longer needed. Check the replacement in the code; do not guess.
- New files get a green header. Deleted files get a red one and start collapsed, so their notes are not seen at first: put
  what the user must know in the step's `summary` or in a note elsewhere that links there.

## Comments from the user

The user can comment on any line and reply to any of your notes. What they write reaches you only through this command, which ends when there is something to
answer and prints it:

    node <skill>/comments.mjs wait <id>

- If your tool starts you again when a background command ends, as Claude Code and Antigravity do, run it in the background as
  soon as a review is ready and leave it running.
- If it does not, or you are not sure, run it in the foreground with `--for 240`, or less if your commands time out sooner,
  and run it again each time it prints "No comments yet". After about 15 minutes without a comment, stop and tell the user
  to say "read my comments" in chat when they have written some. Then use `--for 0`, which only looks once.

When it prints a comment:

1. Treat the comment as the user's own words about that line. A question gets an answer; a requested change gets made. Things
   that need explicit permission (commit, push, delete, send) still need a yes in chat.
2. Answer in Rider. Write the answer to a temporary UTF-8 file, with the same formatting and links as a note, and give the
   name you go by, such as Claude or Antigravity:

       node <skill>/comments.mjs reply <id> <comment-id> --from <your name> --file <path>

3. If code changed, update the review's notes and run the checker again. A conversation stays under its note as long as the
   note's `code` does. If that changes, put the `"id"` that `wait` and the checker print on the note. An open review and its
   panel pick up the new notes, titles, files and code by themselves and keep the user's place, so do not ask them to
   reload or open the link again.
4. Start `wait` again.

## Later rounds

The user marks blocks **LGTM**. Those stay collapsed, in this and later reviews of the project, until their code changes. So
when the change moves on, update the same review instead of making a new one, and keep its id.

## Link to lines when answering questions

With a review open, link the lines an answer is about:

- `jetbrains://rider/ai-diff-viewer/<id>?file=Source/Chunk.cpp&line=67` (add `&side=old` for removed lines)
- `jetbrains://rider/ai-diff-viewer/<id>?step=2`

A file outside the diff opens in a normal editor at that line. When an answer deserves a lasting note, add it to the JSON,
run the checker again and link its line.

## Links and problems

- Always give `jetbrains://` links. They go straight to Rider; `http://localhost` ones open a browser tab first.
- If the user asks you to open it, or says links do not work in chat, run `Start-Process '<link>'` in PowerShell.
- "Open ... in Rider first": that solution is not open, or `project` is not its folder.
- "No review at ...": the id does not match the file name.
- Types and functions without their colors: Rider is still analyzing, or the file is not in the solution yet. For new C++
  files the project files have to be regenerated.
- Reviews stay in `~/.ai-diff-viewer` until the user deletes them from the panel. Never delete one unasked.
