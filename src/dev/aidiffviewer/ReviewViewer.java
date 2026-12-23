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
import com.intellij.openapi.editor.impl.EditorEmbeddedComponentManager;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.util.Disposer;

import javax.swing.JPanel;
import javax.swing.JViewport;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One file's diff in a review: its notes, comments, changed-text colors and collapsed parts. */
final class ReviewViewer implements Folds.Rules {
  /** An editor line, and the editor that shows it. */
  record Position(EditorEx editor, int line) {}

  /** A line of a file, 1-based, and where it is in the review. */
  record CodeLine(int line, String code, boolean isOld, int y) {}

  private final ReviewService service;
  private final DiffViewerBase viewer;
  private final DiffRequest request;
  private final ReviewDiffExtension.Target target;
  private final Folds folds;
  private final FoldTabs tabs;
  /** Where the code of a deleted file went; null when the file still exists. */
  private final CodeOverlay movesOut;
  private final List<RangeHighlighter> colors = new ArrayList<>();
  /** Shown threads and drafts by their key, with the state they were drawn in. */
  private final Map<String, Inlay<?>> comments = new HashMap<>();
  private final Map<String, String> drawn = new HashMap<>();
  private boolean isCollapsedForApproval;

  ReviewViewer(ReviewService service, DiffViewerBase viewer, DiffRequest request, ReviewDiffExtension.Target target) {
    this.service = service;
    this.viewer = viewer;
    this.request = request;
    this.target = target;
    folds = Folds.of(viewer, this, this::foldsChanged);
    tabs = folds == null ? null : new FoldTabs(folds, () -> service.fileHeaderHeight(target.blockId()), viewer);
    movesOut = viewer instanceof OnesideTextDiffViewer oneside && oneside.getSide() == Side.LEFT
        ? new CodeOverlay(oneside.getEditor(), () -> service.fileHeaderHeight(target.blockId()), viewer) : null;
    for (EditorEx editor : editors()) CommentButton.install(editor, viewer, line -> startComment(editor, line));
    viewer.addListener(new DiffViewerListener() {
      @Override
      protected void onAfterRediff() { refresh(); }
    });
    service.onCommentsChanged(this::refreshComments, viewer);
    service.onReviewUpdated(() -> {
      if (request.getUserData(ReviewDiffExtension.NOTES_READY) != null) drawReview();
    }, viewer);
    if (viewer instanceof UnifiedDiffViewer unified) analyze(unified);
  }

  /** The unified view copies its code colors from the two sides, which Rider only colors while an editor for them is showing. */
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
    Document document = editors().getFirst().getDocument();
    for (Review.Move move : target.review().moves)
      if (move.from.file.equalsIgnoreCase(target.file()))
        movesOut.addRight(new int[]{Review.resolveLine(document, move.from.line, move.from.code)}, moveButton(move));
    movesOut.place();
  }

  private LinkButton moveButton(Review.Move move) {
    String name = move.to.file.substring(move.to.file.lastIndexOf('/') + 1);
    return new LinkButton("Moved to " + name + ":" + move.to.line, "This code is unchanged. Go to it in " + move.to.file,
        () -> service.goTo(ReviewService.Location.of(move.to)));
  }

  @Override
  public List<LinkButton> moves(Folds.Hunk hunk) {
    Document document = document(Side.LEFT);
    if (document == null) return List.of();
    return target.review().moves.stream().filter(move -> move.from.file.equalsIgnoreCase(target.file())).filter(move -> {
      int line = Review.resolveLine(document, move.from.line, move.from.code);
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
  public boolean isApproved(Folds.Hunk hunk) { return service.isApproved(hunk.key(target.file())); }

  @Override
  public void setApproved(Folds.Hunk hunk, boolean isApproved) { service.setApproved(hunk.key(target.file()), isApproved); }

  /** Imports, blank lines and what the review asks to hide. */
  @Override
  public boolean isMinor(Folds.Hunk hunk) {
    if (CodeLines.onlyImports(hunk.oldLines()) && CodeLines.onlyImports(hunk.newLines())) return true;
    for (Review.Note hide : target.review().hide) {
      if (!hide.file.equalsIgnoreCase(target.file())) continue;
      Document document = document(hide.isOld() ? Side.LEFT : Side.RIGHT);
      if (document == null) continue;
      int line = Review.resolveLine(document, hide.line, hide.code);
      if (hide.isOld() ? hunk.oldStart() <= line && line < hunk.oldEnd() : hunk.newStart() <= line && line < hunk.newEnd()) return true;
    }
    return false;
  }

  @Override
  public List<int[]> keptLines() {
    List<Position> positions = new ArrayList<>();
    for (Comments.Thread thread : service.threads(target.file())) positions.add(locate(thread.location()));
    for (Comments.Event draft : service.drafts(target.file())) positions.add(locate(draft));
    List<EditorEx> editors = editors();
    // What is written on an approved block goes away with it.
    return positions.stream().filter(java.util.Objects::nonNull).map(position -> new int[]{editors.indexOf(position.editor()), position.line()})
        .filter(line -> !folds.isInApproved(line[0], line[1])).toList();
  }

  private Document document(Side side) {
    if (viewer instanceof TwosideTextDiffViewer two) return two.getEditor(side).getDocument();
    return viewer instanceof UnifiedDiffViewer unified ? unified.getDocument(side) : null;
  }

  // Comments

  private void startComment(EditorEx editor, int line) {
    Comments.Event draft = new Comments.Event();
    draft.type = "comment";
    draft.id = "c" + Long.toString(System.currentTimeMillis(), 36);
    draft.file = target.file();
    draft.text = "";
    CodeLine at = codeLine(viewer, editor, line, 0);
    draft.side = at.isOld() ? "old" : "new";
    draft.line = at.line();
    draft.code = at.code();
    service.addDraft(draft);
  }

  private static CodeLine codeLine(FrameDiffTool.DiffViewer viewer, EditorEx editor, int line, int y) {
    Side side = Side.RIGHT;
    int fileLine = line;
    if (viewer instanceof TwosideTextDiffViewer two) side = Side.fromRight(editor == two.getEditor2());
    else if (viewer instanceof OnesideTextDiffViewer one) side = one.getSide();
    else if (viewer instanceof UnifiedDiffViewer unified) {
      int[] lines = unified.transferLineFromOnesideStrict(line).first;
      side = Side.fromRight(lines[1] >= 0);
      fileLine = side.select(lines);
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

  private Position locate(ReviewService.Location at) { return locate(viewer, at.isOld() ? Side.LEFT : Side.RIGHT, at.line(), at.code()); }

  private Position locate(Comments.Event event) {
    return locate(viewer, "old".equals(event.side) ? Side.LEFT : Side.RIGHT, event.line, event.code);
  }

  private void refreshComments() {
    if (viewer.isDisposed()) return;
    Map<String, java.util.function.IntConsumer> wanted = new LinkedHashMap<>();
    Map<String, Position> places = new HashMap<>();
    Map<String, String> states = new HashMap<>();
    for (Comments.Thread thread : service.threads(target.file())) {
      Comments.Event reply = service.replyTo(thread);
      states.put(thread.id(), thread.state() + service.isUnheard(thread) + (reply != null));
      places.put(thread.id(), locate(thread.location()));
      wanted.put(thread.id(), priority -> draw(thread.id(), places.get(thread.id()), priority, editor -> new ThreadBox(service, editor, thread, reply)));
    }
    for (Comments.Event draft : service.drafts(target.file())) {
      states.put(draft.id, "draft");
      places.put(draft.id, locate(draft));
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
