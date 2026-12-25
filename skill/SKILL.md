---
name: ai-diff-viewer
description: Walk the user through a diff inside their JetBrains IDE (Rider, IntelliJ IDEA, PyCharm, WebStorm, CLion, GoLand and others), with notes inline on the changed lines and files in reading order, listed in the IDE and opened from one link, and answer the comments the user leaves there. Use when the user asks to be walked through, shown or explained a diff, a commit, a branch or the changes just made, or asks a question about code in a review that is already open, so the answer can link to its lines.
---

# AI Diff Viewer

The AI Diff Viewer plugin for JetBrains IDEs reads `~/.ai-diff-viewer/<id>.json`, opens that diff in the order you
choose and draws each note under its line. The user scrolls from top to bottom and your notes walk them through it. The
explanation belongs in the review, not in chat.

Any AI tool can use this. `<skill>` below is the folder this file is in; put its full path there. The scripts need Node.js.
`~` is the user's home folder, on Windows `%USERPROFILE%`.

## Make a review

1. Read the whole diff first. Uncommitted work: `git diff HEAD` plus untracked files (`git status --short`).
2. Pick what matters and put it in reading order (below).
3. Write `~/.ai-diff-viewer/<id>.json`. The id is letters, digits, `-` and `_`.
4. Run `node <skill>/check.mjs <id>`. Fix every PROBLEM, and go through the changes it lists as shown without a
   note. When that is done, run it once more with `--save "First version"` to save the first iteration (below). It ends
   with the link and the name of the app it opens in.
5. Give the user one or two sentences and that link, as a Markdown link. Do not repeat the steps in chat. The review also
   appears by itself in the app's AI Diff Viewer panel, so mention that instead of explaining the link.
6. Listen for comments (below). If that has to run in the foreground, send the link first and do not end your turn.

```json
{
  "title": "Refuse orders that are already paid",
  "project": "C:/path/to/repo",
  "base": "HEAD",
  "head": null,
  "overview": "What changed and why, in two or three sentences, and what was left out.",
  "hide": [
    { "file": "src/orders.py", "line": 31, "code": "logger = get_logger(__name__)" }
  ],
  "moves": [
    {
      "from": { "file": "src/orders.py", "line": 140, "code": "def refund(order):" },
      "to": { "file": "src/refunds.py", "line": 58, "code": "def refund(order):" }
    }
  ],
  "steps": [
    {
      "title": "Check that an order is unpaid before charging it",
      "summary": "Skip orders that were already paid when charging. Before, pressing the button twice charged the customer twice.",
      "notes": [
        { "file": "src/orders.py", "line": 64, "side": "old", "code": "MAX_RETRIES", "text": "**Replaced by** [`RetryPolicy`](src/retry.py:22), which has no fixed limit." },
        { "file": "src/orders.py", "line": 67, "code": "if order.is_paid:", "text": "Runs when the customer presses Pay a second time. The order is already paid, so nothing is charged. Before, they paid twice." }
      ]
    }
  ]
}
```

- `project` is the full path of the Git repository's top folder, even when only a folder inside it is open in the app. The
  `file` paths start from there and use `/`.
- `base` and `head` are revisions. Leave `head` null to compare with the files on disk, for uncommitted work. For one
  commit use `"base": "<sha>~1", "head": "<sha>"`. For a branch use the merge base and the branch.
- `line` is 1-based in the new file, or in the old file with `"side": "old"`. Use the old side only for removed lines.
- `code` is text from that line. The plugin uses it to find the line again after later edits, so always include it.
- `text`, `summary` and `overview` take Markdown: `**bold**`, `` `code` ``, fenced code blocks with a language such as ```` ```cpp ````,
  headings, bulleted and numbered lists, blank lines between paragraphs (not tables), and links to
  lines: `[text](src/orders.py:67)`, or `:67:old` for the old side. Use a name from that line as the link's text.

### Show only what matters

- Only files with a note are shown. The rest are listed in the panel under "Left out of this review". Say in `overview`
  what kind of file was left out.
- Changes to imports and includes collapse by themselves. Never write a note about them.
- Leave out a file whose changes only restate what another file shows, such as a C++ header with just declarations or
  signatures, or generated code. If it also holds something worth showing, put the rest in `hide`. Do show functions whose
  body is in a header, and changes to data.
- Put renames, reformatting, comment edits and other mechanical changes in `hide`. Each entry names one line inside the
  change and collapses that whole change.
- Never hide something risky, surprising or behavior-changing. The user can still open what is hidden, but may not look.

### Code that only moved

- When code moved to another file or another place in its file and is otherwise the same, put it in `moves` and do
  **not** write a note about it. The diff shows a "Moved to refunds.py:58" chip where it was, and clicking it goes there.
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

The user reads to judge the design, and cannot do that until they know when each piece of code runs. Saying why the code
exists is not enough. Rules elsewhere about terse replies or short code comments do not apply to notes.

- **New function:** on its first line, say what it is for, who calls it and at what moment, with links to the calls. The
  checker does not list functions in new files, so go through those yourself.
- **Condition, early return, limit or fallback:** name the situation that reaches it, what happens then, and what would go
  wrong without it. Include the empty or zero case.
- **Code that depends on order or on earlier state:** give numbered steps with named things and real numbers.
- **Stored state, such as a cache, list, claim or tag:** say what adds it, what removes it, and what happens if the work is
  interrupted.
- **Special value, such as -1:** say what it means for each kind of thing that can have it.
- **Design choice:** give the alternative and its cost, so the user can disagree. When a note has to defend the code ("needed
  because", "only runs when"), first check whether the fix belongs in the function it calls or in an existing helper.
- **Behavior change or something that looks wrong:** say so in bold, with what happened before.
- Use one running example for the whole review: introduce it in `overview` and use the same names and numbers in the notes.
- Explain a project term or technical word the first time it appears, in `overview` when many notes use it.
- **When code was removed or replaced and its replacement is not right beside it, say what replaced it and where, with a
  link.** If nothing replaced it, say that and why it is no longer needed. Check the replacement in the code; do not guess.
- New files get a green header. Deleted files get a red one and start collapsed, so their notes are not seen at first: put
  what the user must know in the step's `summary` or in a note elsewhere that links there.
- Skip a changed line only when none of the above applies to it.

A note that leaves the user asking "when does this happen?":

> Claiming the same target again replaces the quantity. That lets a colonist plan the same blueprint again without counting
> it twice.

The same note, answering it:

> Runs on nearly every delivery. For a blueprint that needs 10 wood:
>
> 1. The colonist claims 10 and fetches it.
> 2. It picks work again, now to deliver, and claims 10 again.
> 3. This line replaces the first claim. Adding a second would count 20 wood as coming.

Before saving, read each note as the user and ask: when does this happen, who calls it, what if it is empty, and why is it
done here? If neither the note nor the code beside it answers one that applies, add the answer.

## Comments from the user

The user can comment on any line and reply to any of your notes. What they write reaches you only
through this command, which ends when there is something to answer and prints it:

    node <skill>/comments.mjs wait <id>

- If your tool starts you again when a background command ends, as Claude Code and Antigravity do, run it in the background as
  soon as a review is ready and leave it running.
- If it does not, or you are not sure, run it in the foreground with `--for 240`, or less if your commands time out sooner,
  and run it again each time it prints "No comments yet". After about 15 minutes without a comment, stop and tell the user
  to say "read my comments" in chat when they have written some. Then use `--for 0`, which only looks once.

The user can save comments as drafts and send them all together. `wait` then prints them all at once. They are one round: read
every one before changing anything, since a later comment can change what an earlier one needs. Answer each in its own thread,
and save one iteration for all of them. Drafts that were not sent are in `~/.ai-diff-viewer/drafts`: do not read or act on them.

When it prints comments:

1. Treat each comment as the user's own words about that line, or about all of the `selected lines` when it shows those. A question gets an answer; a requested change gets made. Things
   that need explicit permission (commit, push, delete, send) still need a yes in chat.
2. Answer in the review. Write the answer to a temporary UTF-8 file, with the same formatting and links as a note, and give the
   name you go by, such as Claude or Antigravity:

       node <skill>/comments.mjs reply <id> <comment-id> --from <your name> --file <path>

3. If the user asked how or when something works, put the answer in the note too, even when no code changed, and check whether
   other notes leave the same question open. A kind of note the user asks for once belongs on the whole review.
4. If code changed, update the review's notes, then run the checker with `--save` (see Iterations). A conversation stays
   under its note as long as the note's `code` does. If that changes, put the `"id"` that `wait` and the checker print on the
   note. An open review and its panel pick up the new notes, titles, files and code by themselves and keep the user's place,
   so do not ask them to reload or open the link again.
5. Start `wait` again.

When no chat is listening, the plugin sends the comments itself to the chat that last ran `wait` or made the review, if that was
a closed Claude Code chat. Such a message says which comments it is about and how to answer them.

Comments go to whichever chat last started `wait` for the review, so the chat that made the changes should be the one that makes
the review and listens. When the user asks another chat to take a review over, that chat just runs `wait` on it. If your own
`wait` ends with "Another wait took over", do not start it again: the comments go to that chat now.

## Iterations

Each round of changes is saved as an iteration. The user sees them as numbered chips above the diff, where clicking one shows
only what that round changed, and gets a notification for each new one and each answer.

    node <skill>/check.mjs <id> --save "Move the start point into the colony system"

- Save once per round, as soon as all its code is written and the review's notes are up to date. Not after every edit.
- Do not wait for builds, tests or code reviews: start them, save the iteration while they run, and tell the user it is ready to
  read and what is still running. Fixes that come out of them are a new iteration.
- Never say in a note or an answer that something was tested before its result is in.
- The text is all the user sees when pointing at the chip. Write one line, up to about 70 characters, starting with a verb: what
  the code does differently since the last iteration, not "address comments" or a list of files.
- A round of only answers or reworded notes needs none, and the checker saves none when the code did not change. What the user
  edited in between becomes part of the next one.
- The checker copies the changed files to `~/.ai-diff-viewer/iterations`. It commits nothing and touches nothing in the
  repository.

## Later rounds

The user marks blocks **LGTM**. Those stay collapsed, in this and later reviews of the project, until their code changes. So
when the change moves on, update the same review instead of making a new one, and keep its id.

## Link to lines when answering questions

With a review open, link the lines an answer is about:

- `<link>?file=src/orders.py&line=67` (add `&side=old` for removed lines)
- `<link>?step=2`
- `<link>?iteration=3` shows only what that iteration changed. Give this one in chat after a round of changes.

`<link>` is the one the checker printed for the review.

A file outside the diff opens in a normal editor at that line. When an answer deserves a lasting note, add it to the JSON,
run the checker again and link its line.

## Links and problems

- Always give the `jetbrains://` link the checker prints. It goes straight to the app the project was last opened in. Do not
  guess one: every app has its own.
- If the user asks you to open it, or says links do not work in chat, run `Start-Process '<link>'` in
  PowerShell on Windows, `open '<link>'` on macOS or `xdg-open '<link>'` on Linux.
- "Open ... first": that project is not open in the app, or `project` is not its repository.
- "No review at ...": the id does not match the file name.
- Types and functions without their colors: the app is still analyzing, or the file is not part of its project yet. Some
  projects need their project files regenerated after adding a file.
- Reviews stay in `~/.ai-diff-viewer` until the user deletes them from the panel. Never delete one unasked.
