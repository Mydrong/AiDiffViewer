package dev.aidiffviewer;

import com.intellij.diff.EditorDiffViewer;
import com.intellij.diff.FrameDiffTool;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.tools.fragmented.UnifiedDiffViewer;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.tools.util.base.DiffViewerListener;
import com.intellij.diff.tools.util.side.OnesideTextDiffViewer;
import com.intellij.diff.tools.util.side.TwosideTextDiffViewer;
import com.intellij.diff.util.Side;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.impl.ContextMenuPopupHandler;
import com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.JBColor;
import com.intellij.util.diff.Diff;
import com.intellij.util.diff.FilesTooBigForDiffException;

import javax.swing.JPanel;
import javax.swing.JViewport;
import java.awt.Color;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One file's diff in a review: its notes, comments, changed-text colors and collapsed parts. */
final class ReviewViewer implements Folds.Rules {
  /** Behind the lines of a comment on several of them. */
  private static final Color COMMENTED = new JBColor(0xDCE8FF, 0x2F3B52);

  /** An editor line, and the editor that shows it. */
  record Position(EditorEx editor, int line) {}

  /** A line of a file, 1-based, and where it is in the review. */
  record CodeLine(int line, String code, boolean isOld, int y) {}

  private final ReviewService service;
  private final DiffViewerBase viewer;
  private final DiffRequest request;
  private final ReviewDiffExtension.Target target;
  /** The whole diff's text when this shows one round, which notes and comments are not about. Null otherwise. */
  private final ReviewDiffExtension.Current current;
  private final Folds folds;
  private final FoldTabs tabs;
  /** Where the code of a deleted file went; null when the file still exists. */
  private final CodeOverlay movesOut;
  private final List<RangeHighlighter> colors = new ArrayList<>();
  /** Shown threads and drafts by their key, with the state they were drawn in. */
  private final Map<String, Inlay<?>> comments = new HashMap<>();
  private final Map<String, String> drawn = new HashMap<>();
  private final List<RangeHighlighter> toggles = new ArrayList<>();
  private final List<RangeHighlighter> ranges = new ArrayList<>();
  private boolean isCollapsedForApproval;

  ReviewViewer(ReviewService service, DiffViewerBase viewer, DiffRequest request, ReviewDiffExtension.Target target) {
    this.service = service;
    this.viewer = viewer;
    this.request = request;
    this.target = target;
    current = request.getUserData(ReviewDiffExtension.CURRENT);
    folds = Folds.of(viewer, this, this::foldsChanged);
    tabs = folds == null ? null : new FoldTabs(folds, () -> service.fileHeaderHeight(target.blockId()), viewer);
    movesOut = viewer instanceof OnesideTextDiffViewer oneside && oneside.getSide() == Side.LEFT
        ? new CodeOverlay(oneside.getEditor(), () -> service.fileHeaderHeight(target.blockId()), viewer) : null;
    for (EditorEx editor : editors()) CommentButton.install(editor, viewer, (first, last) -> startComment(editor, first, last));
    viewer.addListener(new DiffViewerListener() {
      /** The right-click menu of a normal editor tab. The diff has just installed its own shorter one, and the last one counts. */
      @Override
      protected void onInit() {
        for (EditorEx editor : editors()) editor.installPopupHandler(new ContextMenuPopupHandler.Simple("EditorPopupMenu"));
      }

      @Override
      protected void onAfterRediff() { refresh(); }
    });
    service.onCommentsChanged(this::refreshComments, viewer);
    service.onReviewUpdated(() -> {
      if (request.getUserData(ReviewDiffExtension.NOTES_READY) != null) drawReview();
    }, viewer);
    if (viewer instanceof UnifiedDiffViewer unified) analyze(unified);
  }

  /** The unified view copies its code colors from the two sides, which the app only colors while an editor for them is showing. */
  private static void analyze(UnifiedDiffViewer unified) {
    EditorFactory factory = EditorFactory.getInstance();
    for (Side side : Side.values()) {
      Editor editor = factory.createViewer(unified.getDocument(side), unified.getProject(), EditorKind.DIFF);
      editor.getComponent().setBounds(0, 0, 1, 1);
      unified.getEditor().getContentComponent().add(editor.getComponent());
      Disposer.register(unified, () -> factory.releaseEditor(editor));
    }
  }

  private List<EditorEx> editors() {
    if (!(viewer instanceof EditorDiffViewer shown)) return List.of();
    List<EditorEx> result = new ArrayList<>();
    for (Editor editor : shown.getEditors()) result.add((EditorEx) editor);
    return result;
  }

  private void refresh() {
    colors.forEach(RangeHighlighter::dispose);
    colors.clear();
    // Gone first, or they would be taken for the diff's own colors.
    ranges.forEach(RangeHighlighter::dispose);
    ranges.clear();

    for (EditorEx editor : editors()) colors.addAll(ChangedText.narrow(editor));
    drawReview();
  }

  private void drawReview() {
    if (folds != null) folds.refresh(ReviewDiffFile.isExpandedByDefault());
    else service.setHeaderButtons(target.blockId(), this::wholeFileButtons);
    if (movesOut != null) showMovesOut();
    refreshComments();
    request.putUserData(ReviewDiffExtension.NOTES_READY, true);
  }

  private void showMovesOut() {
    movesOut.clear();
    for (Review.Move move : target.review().moves) {
      int line = move.from.file.equalsIgnoreCase(target.file()) ? shownLine(Side.LEFT, move.from.line, move.from.code) : -1;
      if (line >= 0) movesOut.addRight(new int[]{line}, moveButton(move));
    }
    movesOut.place();
  }

  private LinkButton moveButton(Review.Move move) {
    String name = move.to.file.substring(move.to.file.lastIndexOf('/') + 1);
    return new LinkButton("Moved to " + name + ":" + move.to.line, "This code is unchanged. Go to it in " + move.to.file,
        () -> service.goTo(ReviewService.Location.of(move.to)));
  }

  @Override
  public List<LinkButton> moves(Folds.Hunk hunk) {
    return target.review().moves.stream().filter(move -> move.from.file.equalsIgnoreCase(target.file())).filter(move -> {
      int line = shownLine(Side.LEFT, move.from.line, move.from.code);
      return hunk.oldStart() <= line && line < hunk.oldEnd();
    }).map(this::moveButton).toList();
  }

  private void foldsChanged() {
    tabs.refresh();
    service.setHeaderButtons(target.blockId(), this::headerButtons);
  }

  private JPanel headerButtons() {
    JPanel buttons = new JPanel(new GridBagLayout());
    buttons.setOpaque(false);
    if (folds.canHide()) buttons.add(new LinkButton("Hide unchanged", "Show only the changes that matter again", folds::hideUnchanged));
    if (folds.canShowAll()) buttons.add(new LinkButton("Show all", "Show the whole file", folds::showAll));
    return buttons;
  }

  /** A new or deleted file is one block of changes, approved as a whole. */
  private JPanel wholeFileButtons() {
    JPanel buttons = new JPanel(new GridBagLayout());
    buttons.setOpaque(false);
    if (!canApprove()) return buttons;
    String key = Approvals.key(target.file(), List.of(), List.of(editors().getFirst().getDocument().getText()), "", "");
    boolean isApproved = service.isApproved(key);
    if (isApproved && !isCollapsedForApproval) service.setFileCollapsed(target.blockId(), true);
    isCollapsedForApproval = isApproved;
    buttons.add(isApproved
        ? new LinkButton("Undo LGTM", "Ask to see this file again next time", () -> approveFile(key, false))
        : new LinkButton("LGTM", "Hide this file now and in later rounds, until its code changes", () -> approveFile(key, true)));
    return buttons;
  }

  private void approveFile(String key, boolean isApproved) {
    service.setApproved(key, isApproved);
    service.setHeaderButtons(target.blockId(), this::wholeFileButtons);
    if (isApproved) service.returnTo(target.blockId());
  }

  @Override
  public boolean canApprove() { return current == null; }

  @Override
  public boolean isApproved(Folds.Hunk hunk) { return canApprove() && service.isApproved(hunk.key(target.file())); }

  @Override
  public void setApproved(Folds.Hunk hunk, boolean isApproved) { service.setApproved(hunk.key(target.file()), isApproved); }

  /** Imports, blank lines and what the review asks to hide. */
  @Override
  public boolean isMinor(Folds.Hunk hunk) {
    if (CodeLines.onlyImports(hunk.oldLines()) && CodeLines.onlyImports(hunk.newLines())) return true;
    for (Review.Note hide : target.review().hide) {
      if (!hide.file.equalsIgnoreCase(target.file())) continue;
      int line = shownLine(hide.isOld() ? Side.LEFT : Side.RIGHT, hide.line, hide.code);
      if (hide.isOld() ? hunk.oldStart() <= line && line < hunk.oldEnd() : hunk.newStart() <= line && line < hunk.newEnd()) return true;
    }
    return false;
  }

  @Override
  public List<int[]> keptLines() {
    List<Position> positions = new ArrayList<>();
    // One round shows only what it changed, not every line with a note.
    if (current == null) for (Comments.Thread thread : service.threads(target.file())) addLines(positions, thread.start, locate(thread.location()));
    for (Comments.Event draft : service.drafts(target.file())) addLines(positions, draft, locate(draft));
    List<EditorEx> editors = editors();
    // What is written on an approved block goes away with it.
    return positions.stream().filter(java.util.Objects::nonNull).map(position -> new int[]{editors.indexOf(position.editor()), position.line()})
        .filter(line -> !folds.isInApproved(line[0], line[1])).toList();
  }

  /** Every line a comment is about. */
  private void addLines(List<Position> positions, Comments.Event event, Position first) {
    Position last = lastLine(event, first);
    positions.add(first);
    positions.add(last);
    if (first != null && first.editor() == last.editor())
      for (int line = first.line() + 1; line < last.line(); line++) positions.add(new Position(first.editor(), line));
  }

  /** The last line of a comment on several, where its box goes; first for one on a single line. */
  private Position lastLine(Comments.Event event, Position first) {
    if (first == null || event.endLine == 0) return first;
    Position last = locate("old".equals(event.endSide) ? Side.LEFT : Side.RIGHT, event.endLine, event.endCode);
    return last == null || last.editor() == first.editor() && last.line() < first.line() ? first : last;
  }

  private void tint(Position first, Position last) {
    // The two sides of a split view are separate editors, so a range over both has nothing to tint.
    if (first == null || first.equals(last) || first.editor() != last.editor()) return;
    Document document = first.editor().getDocument();
    TextAttributes attributes = new TextAttributes();
    attributes.setBackgroundColor(COMMENTED);
    // Low, so the colors on changed text stay on top.
    ranges.add(first.editor().getMarkupModel().addRangeHighlighter(document.getLineStartOffset(first.line()),
        document.getLineEndOffset(last.line()), HighlighterLayer.CARET_ROW + 1, attributes, HighlighterTargetArea.LINES_IN_RANGE));
  }

  private Document document(Side side) {
    if (viewer instanceof TwosideTextDiffViewer two) return two.getEditor(side).getDocument();
    if (viewer instanceof OnesideTextDiffViewer one) return one.getSide() == side ? one.getEditor().getDocument() : null;
    return viewer instanceof UnifiedDiffViewer unified ? unified.getDocument(side) : null;
  }

  /** The 0-based line here of a 1-based line of the whole diff, or -1 when it is not in what is shown. */
  private int shownLine(Side side, int line, String code) {
    Document shown = document(side);
    if (shown == null) return -1;
    if (current == null) return Review.resolveLine(shown, line, code);
    Document whole = current.side(side);
    return whole == null ? -1 : sameLine(whole, shown, Review.resolveLine(whole, line, code));
  }

  /** Where a line is in another version of its file, or -1 when that does not have it. */
  static int sameLine(Document from, Document to, int line) {
    try {
      return Diff.translateLine(from.getCharsSequence(), to.getCharsSequence(), line, false);
    } catch (FilesTooBigForDiffException e) {
      return -1;
    }
  }

  // Comments

  private void startComment(EditorEx editor, int firstLine, int lastLine) {
    CodeLine at = codeLine(viewer, editor, firstLine, 0);
    CodeLine end = firstLine == lastLine ? at : codeLine(viewer, editor, lastLine, 0);
    if (current != null) {
      at = inWhole(at);
      end = inWhole(end);
      if (at == null || end == null) {
        service.warn("The current code no longer has this line, so there is nothing to comment on. Choose All to see the code as it is now.");
        return;
      }
    }
    Comments.Event draft = new Comments.Event();
    draft.type = "comment";
    draft.id = "c" + Long.toString(System.currentTimeMillis(), 36);
    draft.file = target.file();
    draft.side = at.isOld() ? "old" : "new";
    draft.line = at.line();
    draft.code = at.code();
    if (firstLine != lastLine) {
      draft.endSide = end.isOld() ? "old" : "new";
      draft.endLine = end.line();
      draft.endCode = end.code();
      draft.selection = selectedText(editor, firstLine, lastLine);
    }
    service.addDraft(draft);
  }

  /** The lines as the editor shows them. Removed ones are marked where the unified view mixes them with others. */
  private String selectedText(EditorEx editor, int firstLine, int lastLine) {
    List<CodeLine> lines = new ArrayList<>();
    for (int line = firstLine; line <= lastLine; line++) lines.add(codeLine(viewer, editor, line, 0));
    boolean isMixed = lines.stream().map(CodeLine::isOld).distinct().count() > 1;
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < lines.size(); i++) {
      if (i > 0) text.append('\n');
      if (isMixed) text.append(lines.get(i).isOld() ? "- " : "  ");
      text.append(Review.lineText(editor.getDocument(), firstLine + i));
    }
    return text.toString();
  }

  /** The same line of the whole diff, or null when it is gone. */
  private CodeLine inWhole(CodeLine at) {
    Side side = Side.fromRight(!at.isOld());
    Document whole = current.side(side);
    int line = whole == null ? -1 : sameLine(document(side), whole, at.line() - 1);
    return line < 0 ? null : new CodeLine(line + 1, Review.lineText(whole, line).strip(), at.isOld(), at.y());
  }

  private static CodeLine codeLine(FrameDiffTool.DiffViewer viewer, EditorEx editor, int line, int y) {
    Side side = Side.RIGHT;
    int fileLine = line;
    if (viewer instanceof TwosideTextDiffViewer two) side = Side.fromRight(editor == two.getEditor2());
    else if (viewer instanceof OnesideTextDiffViewer one) side = one.getSide();
    else if (viewer instanceof UnifiedDiffViewer unified) {
      // Strict, so that a removed line has no number on the right and counts as old.
      int right = unified.transferLineFromOnesideStrict(Side.RIGHT, line);
      side = Side.fromRight(right >= 0);
      fileLine = right >= 0 ? right : unified.transferLineFromOnesideStrict(Side.LEFT, line);
    }
    return new CodeLine(fileLine + 1, Review.lineText(editor.getDocument(), line).strip(), side.isLeft(), y);
  }

  /** The first line at or below top in the view, preferring one whose text is nowhere else in the file. Null when none is. */
  static CodeLine firstVisibleLine(FrameDiffTool.DiffViewer viewer, JViewport view, int top) {
    if (!(viewer instanceof EditorDiffViewer shown)) return null;
    EditorEx editor = (EditorEx) shown.getEditors().getLast();
    Document document = editor.getDocument();
    int start = Math.max(0, top - Place.yOf(new Position(editor, 0), view));
    CodeLine first = null;
    for (int line = editor.xyToLogicalPosition(new Point(0, start)).line; line < document.getLineCount(); line++) {
      int y = Place.yOf(new Position(editor, line), view);
      if (y >= top + view.getHeight()) break;
      String code = Review.lineText(document, line).strip();
      if (y < top || code.isEmpty() || editor.getFoldingModel().isOffsetCollapsed(document.getLineStartOffset(line))) continue;
      CodeLine found = codeLine(viewer, editor, line, y);
      if (found.line() < 1) continue;
      if (document.getText().indexOf(code) == document.getText().lastIndexOf(code)) return found;
      if (first == null) first = found;
    }
    return first;
  }

  private Position locate(ReviewService.Location at) { return locate(at.isOld() ? Side.LEFT : Side.RIGHT, at.line(), at.code()); }

  private Position locate(Comments.Event event) {
    return locate("old".equals(event.side) ? Side.LEFT : Side.RIGHT, event.line, event.code);
  }

  private Position locate(Side side, int line, String code) {
    int shown = shownLine(side, line, code);
    return shown < 0 ? null : locate(viewer, side, shown + 1, null);
  }

  private void refreshComments() {
    if (viewer.isDisposed()) return;
    Map<String, java.util.function.IntConsumer> wanted = new LinkedHashMap<>();
    Map<String, Position> places = new HashMap<>();
    Map<String, String> states = new HashMap<>();
    Map<Position, List<Comments.Thread>> lines = new LinkedHashMap<>();
    ranges.forEach(RangeHighlighter::dispose);
    ranges.clear();
    for (Comments.Thread thread : service.threads(target.file())) {
      Position first = locate(thread.location());
      Position place = lastLine(thread.start, first);
      if (place != null) lines.computeIfAbsent(place, line -> new ArrayList<>()).add(thread);
      if (service.isHidden(thread)) continue;
      tint(first, place);
      Comments.Event reply = service.replyTo(thread);
      states.put(thread.id(), service.foldRound() + thread.state() + service.statusOf(thread) + (reply == null ? "" : reply.draftState()));
      places.put(thread.id(), place);
      wanted.put(thread.id(), priority -> draw(thread.id(), places.get(thread.id()), priority, editor -> new ThreadBox(service, editor, thread, reply)));
    }
    for (Comments.Event draft : service.drafts(target.file())) {
      states.put(draft.id, draft.draftState());
      Position first = locate(draft);
      places.put(draft.id, lastLine(draft, first));
      tint(first, places.get(draft.id));
      wanted.put(draft.id, priority -> draw(draft.id, places.get(draft.id), priority, editor -> service.draftBox(editor, draft, "Comment for your AI")));
    }
    for (String key : List.copyOf(comments.keySet())) {
      if (states.getOrDefault(key, "").equals(drawn.get(key)) && isAt(comments.get(key), places.get(key))) continue;
      service.keepDraftFocus(viewer.getComponent());
      Disposer.dispose(comments.remove(key));
      drawn.remove(key);
    }
    // Boxes on the same line stay in this order, whichever is drawn last.
    int priority = 0;
    for (String key : wanted.keySet()) {
      priority--;
      if (comments.containsKey(key)) continue;
      wanted.get(key).accept(priority);
      drawn.put(key, states.get(key));
    }
    toggles.forEach(RangeHighlighter::dispose);
    toggles.clear();
    lines.forEach((line, threads) -> {
      RangeHighlighter toggle = line.editor().getMarkupModel().addLineHighlighter(line.line(), HighlighterLayer.LAST, null);
      toggle.setGutterIconRenderer(new ThreadToggle(service, threads));
      toggles.add(toggle);
    });
  }

  private void draw(String key, Position position, int priority, java.util.function.Function<EditorEx, InlineBox> create) {
    if (position == null) return;
    Inlay<?> inlay = addBelow(position, create.apply(position.editor()), priority);
    if (inlay != null) comments.put(key, inlay);
  }

  /** Redrawing a box under someone's typing would stop their dictation, so one still in its place stays. */
  private static boolean isAt(Inlay<?> inlay, Position position) {
    return position != null && inlay.isValid() && inlay.getEditor() == position.editor()
        && position.editor().getDocument().getLineNumber(inlay.getOffset()) == position.line();
  }

  private static Inlay<?> addBelow(Position position, InlineBox box, int priority) {
    EditorEx editor = position.editor();
    int offset = editor.getDocument().getLineEndOffset(position.line());
    var properties = new EditorEmbeddedComponentManager.Properties(
        EditorEmbeddedComponentManager.ResizePolicy.none(), null, true, false, false, false, priority, offset);
    Inlay<?> inlay = EditorEmbeddedComponentManager.getInstance().addComponent(editor, box, properties);
    if (inlay != null) box.onResize = () -> {
      if (inlay.isValid()) inlay.update();
    };
    return inlay;
  }

  /** Null when this viewer does not show that side, as for the old side of a new file. */
  static Position locate(FrameDiffTool.DiffViewer viewer, Side side, int line, String code) {
    if (viewer instanceof TwosideTextDiffViewer two) {
      EditorEx editor = two.getEditor(side);
      return new Position(editor, Review.resolveLine(editor.getDocument(), line, code));
    }
    if (viewer instanceof UnifiedDiffViewer unified) {
      Document document = unified.getDocument(side);
      EditorEx editor = unified.getEditor();
      int unifiedLine = unified.transferLineToOneside(side, Review.resolveLine(document, line, code));
      return new Position(editor, Math.min(unifiedLine, Math.max(0, editor.getDocument().getLineCount() - 1)));
    }
    if (viewer instanceof OnesideTextDiffViewer one && one.getSide() == side) {
      EditorEx editor = one.getEditor();
      return new Position(editor, Review.resolveLine(editor.getDocument(), line, code));
    }
    return null;
  }
}
