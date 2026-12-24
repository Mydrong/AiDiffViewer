package dev.aidiffviewer;

import com.intellij.diff.tools.fragmented.UnifiedDiffViewer;
import com.intellij.diff.tools.simple.SimpleDiffViewer;
import com.intellij.diff.tools.util.FoldingModelSupport;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.util.Side;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.FoldingListener;
import com.intellij.openapi.util.UserDataHolderBase;

import javax.swing.SwingUtilities;
import java.awt.EventQueue;
import java.awt.event.InputEvent;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/** Replaces the app's collapsed lines in one file's diff with ones that open bit by bit and can hold unimportant changes. */
final class Folds {
  /** A change as both sides' text, with 0-based old and new line ranges. */
  record Hunk(int oldStart, int oldEnd, int newStart, int newEnd, List<String> oldLines, List<String> newLines, String lineAbove, String lineBelow) {
    String key(String file) { return Approvals.key(file, oldLines, newLines, lineAbove, lineBelow); }
  }

  /** A change on screen, and the lines its button can go on. */
  record Block(int[] range, Hunk hunk, int[] lines, boolean isOnOldSide, boolean isApproved) {}

  /** What the review and the user say about a change. */
  interface Rules {
    /** Buttons that lead to where this change's code went. */
    List<LinkButton> moves(Hunk hunk);

    boolean isMinor(Hunk hunk);

    boolean isApproved(Hunk hunk);

    void setApproved(Hunk hunk, boolean isApproved);

    /** An LGTM is for the whole change, not for what one round did to it. */
    boolean canApprove();

    /** Lines to keep visible because something is written under them, as {editor, line}. */
    List<int[]> keptLines();
  }

  /** Only touched on the UI thread. */
  private static boolean isOpening;

  private final DiffViewerBase viewer;
  private final FoldingModelSupport model;
  private final List<EditorEx> editors;
  private final Rules rules;
  private final Runnable onChanged;
  private HiddenLines lines;
  private List<int[]> changes = List.of();
  private List<Hunk> hunks = List.of();
  private List<int[]> initial = List.of();
  private List<int[]> installed = List.of();
  private List<int[]> hidden = List.of();
  private boolean isInstalling;
  private boolean isAllShown;

  /** Null for a new or deleted file, which has nothing to hide. */
  static Folds of(DiffViewerBase viewer, Rules rules, Runnable onChanged) {
    if (viewer instanceof SimpleDiffViewer two) return new Folds(viewer, two.getFoldingModel(), List.of(two.getEditor1(), two.getEditor2()), rules, onChanged);
    if (viewer instanceof UnifiedDiffViewer one) return new Folds(viewer, one.getFoldingModel(), List.of(one.getEditor()), rules, onChanged);
    return null;
  }

  private Folds(DiffViewerBase viewer, FoldingModelSupport model, List<EditorEx> editors, Rules rules, Runnable onChanged) {
    this.viewer = viewer;
    this.model = model;
    this.editors = editors;
    this.rules = rules;
    this.onChanged = onChanged;
    // A click on the wavy line itself opens the fold without going through this class.
    for (EditorEx editor : editors) editor.getFoldingModel().addListener(new FoldingListener() {
      @Override
      public void onFoldRegionStateChange(FoldRegion region) {
        if (isInstalling) return;
        // The app also opens a fold just for putting the caret in it, which nobody asked for.
        boolean isAsked = isOpening || EventQueue.getCurrentEvent() instanceof InputEvent;
        SwingUtilities.invokeLater(isAsked ? Folds.this::readCollapsed : Folds.this::collapseAgain);
      }
    }, viewer);
  }

  EditorEx editor() { return editors.getLast(); }

  EditorEx oldEditor() { return editors.getFirst(); }

  List<int[]> hidden() { return hidden; }

  boolean canShowAll() { return !hidden.isEmpty(); }

  boolean canHide() { return !initial.isEmpty() && !same(hidden, initial); }

  List<int[]> approvedIn(int[] range) { return lines.changesInside(range, matching(rules::isApproved)); }

  List<int[]> minorIn(int[] range) {
    return lines.changesInside(range, matching(hunk -> rules.isMinor(hunk) && !rules.isApproved(hunk)));
  }

  List<Block> visibleBlocks() {
    List<Block> result = new ArrayList<>();
    for (int i = 0; i < changes.size(); i++) {
      int[] range = changes.get(i);
      if (hidden.stream().anyMatch(other -> !lines.changesInside(other, List.<int[]>of(range)).isEmpty())) continue;
      // Lines only removed have no place on the new side of a split diff.
      boolean isOnOldSide = range.length == 4 && range[2] == range[3];
      int start = isOnOldSide ? range[0] : firstLine(range), end = isOnOldSide ? range[1] : range[range.length - 1];
      // The line above is for a block whose own lines all reach the edge.
      IntStream lines = IntStream.concat(IntStream.range(start, end), IntStream.of(start - 1).filter(line -> isVisible(isOnOldSide ? 0 : range.length / 2 - 1, line)));
      result.add(new Block(range, hunks.get(i), lines.toArray(), isOnOldSide, rules.isApproved(hunks.get(i))));
    }
    return result;
  }

  private boolean isVisible(int side, int line) {
    return line >= 0 && hidden.stream().noneMatch(range -> range[2 * side] <= line && line < range[2 * side + 1]);
  }

  boolean canApprove() { return rules.canApprove(); }

  List<LinkButton> moves(Block block) { return rules.moves(block.hunk); }

  void setApproved(Block block, boolean isApproved) {
    rules.setApproved(block.hunk, isApproved);
    initial = initial();
    if (!isApproved) {
      onChanged.run();
      return;
    }
    int[] around = lines.visibleAround(block.range, hidden);
    List<int[]> folded = isAllShown ? List.<int[]>of(lines.alone(block.range)) : lines.inside(initial, around);
    install(lines.merge(hidden, folded));
  }

  /** Opens a break only as far as these changes and a little context. */
  void showChanges(int[] range, List<int[]> shown) {
    List<int[]> next = new ArrayList<>(hidden);
    int index = next.indexOf(range);
    next.remove(index);
    install(lines.merge(next, lines.inside(lines.initial(shown, List.of(), contextLines()), range)));
  }

  boolean isInApproved(int editor, int line) {
    int[] change = lines.changeAt(editor, line);
    return change != null && rules.isApproved(hunks.get(changes.indexOf(change)));
  }

  private List<int[]> initial() {
    return lines.initial(matching(hunk -> !rules.isMinor(hunk) && !rules.isApproved(hunk)), rules.keptLines(), contextLines());
  }

  private List<int[]> matching(Predicate<Hunk> condition) {
    List<int[]> result = new ArrayList<>();
    for (int i = 0; i < changes.size(); i++) if (condition.test(hunks.get(i))) result.add(changes.get(i));
    return result;
  }

  int firstLine(int[] range) { return range[range.length - 2]; }

  /** Call after every diff. What was opened stays open unless the diff changed. */
  void refresh(boolean isExpandedByDefault) {
    List<int[]> before = changes;
    List<int[]> beforeInitial = initial;
    readChanges();
    initial = initial();
    if (before.isEmpty()) isAllShown = isExpandedByDefault;
    if (isAllShown) install(List.of());
    else if (before.isEmpty() || !same(before, changes) || same(hidden, beforeInitial)) install(initial);
    else install(same(beforeInitial, initial) ? hidden : hidden.stream().flatMap(range -> lines.inside(initial, range).stream()).toList());
  }

  void showAll() {
    isAllShown = true;
    install(List.of());
  }

  void hideUnchanged() {
    isAllShown = false;
    initial = initial();
    install(initial);
  }

  void showMore(int[] range, int count, boolean isAtTop) { replace(range, lines.showMore(range, count, isAtTop)); }

  void showScope(int[] range, boolean isAtTop) {
    replace(range, lines.showScope(range, List.of(editor().getDocument().getText().split("\n", -1)), isAtTop));
  }

  void showRange(int[] range) { replace(range, null); }

  private void replace(int[] range, int[] rest) {
    List<int[]> next = new ArrayList<>(hidden);
    int index = next.indexOf(range);
    if (index < 0) return;
    if (rest == null) next.remove(index);
    else next.set(index, rest);
    install(next);
  }

  private int contextLines() {
    var settings = viewer instanceof SimpleDiffViewer two ? two.getFoldingModelSettings() : ((UnifiedDiffViewer) viewer).getFoldingModelSettings();
    return settings.range < 0 ? Integer.MAX_VALUE / 4 : settings.range;
  }

  private void readChanges() {
    changes = new ArrayList<>();
    hunks = new ArrayList<>();
    if (viewer instanceof SimpleDiffViewer two) {
      for (var change : two.getDiffChanges()) {
        int[] range = {change.getStartLine(Side.LEFT), change.getEndLine(Side.LEFT), change.getStartLine(Side.RIGHT), change.getEndLine(Side.RIGHT)};
        add(range, range, two.getEditor1().getDocument(), two.getEditor2().getDocument());
      }
    } else if (viewer instanceof UnifiedDiffViewer one) {
      for (var change : one.getDiffChanges()) {
        var fragment = change.getLineFragment();
        add(new int[]{change.getLine1(), change.getLine2()},
            new int[]{fragment.getStartLine1(), fragment.getEndLine1(), fragment.getStartLine2(), fragment.getEndLine2()},
            one.getDocument(Side.LEFT), one.getDocument(Side.RIGHT));
      }
    }
    lines = new HiddenLines(editors.stream().mapToInt(editor -> Math.max(1, editor.getDocument().getLineCount())).toArray(), changes);
  }

  private void add(int[] range, int[] sides, Document before, Document after) {
    changes.add(range);
    hunks.add(new Hunk(sides[0], sides[1], sides[2], sides[3], text(before, sides[0], sides[1]), text(after, sides[2], sides[3]),
        nearestText(after, sides[2] - 1, -1), nearestText(after, sides[3], 1)));
  }

  private static String nearestText(Document document, int line, int direction) {
    for (int i = line; i >= 0 && i < document.getLineCount(); i += direction)
      if (!Review.lineText(document, i).isBlank()) return Review.lineText(document, i);
    return "";
  }

  private static List<String> text(Document document, int start, int end) {
    List<String> result = new ArrayList<>();
    for (int line = start; line < Math.min(end, document.getLineCount()); line++) result.add(Review.lineText(document, line));
    return result;
  }

  private void install(List<int[]> next) {
    hidden = List.copyOf(next);
    installed = hidden;
    isInstalling = true;
    try {
      moveCaretsOut();
      // The app's own ranges come from the changes alone, so this hands it the lines to keep visible instead.
      Method compute = FoldingModelSupport.class.getDeclaredMethod("computeFoldedRanges", Iterator.class, FoldingModelSupport.Settings.class);
      compute.setAccessible(true);
      var settings = new FoldingModelSupport.Settings(0, false);
      var data = (FoldingModelSupport.Data) compute.invoke(model, lines.visibleBetween(hidden).iterator(), settings);
      model.install(data, new UserDataHolderBase(), settings);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("This version of " + App.name() + " folds diffs differently", e);
    } finally {
      isInstalling = false;
    }
    onChanged.run();
  }

  /** Opens whatever hides this place, for a link to it. */
  static void open(EditorEx editor, int offset) {
    isOpening = true;
    try {
      editor.getFoldingModel().runBatchFoldingOperation(() -> {
        for (FoldRegion region : editor.getFoldingModel().getAllFoldRegions())
          if (region.getStartOffset() <= offset && offset <= region.getEndOffset()) region.setExpanded(true);
      });
    } finally {
      isOpening = false;
    }
  }

  /** The app puts the caret on the first change, and does not close a fold around it. */
  private void moveCaretsOut() {
    for (int i = 0; i < editors.size(); i++) {
      EditorEx editor = editors.get(i);
      int line = editor.getCaretModel().getLogicalPosition().line, side = i;
      hidden.stream().filter(range -> range[2 * side] <= line && line < range[2 * side + 1]).findFirst()
          .ifPresent(range -> editor.getCaretModel().moveToOffset(editor.getDocument().getLineStartOffset(range[2 * side])));
    }
  }

  private void collapseAgain() {
    if (!viewer.isDisposed() && !hidden.stream().allMatch(this::isCollapsed)) install(hidden);
  }

  private void readCollapsed() {
    if (viewer.isDisposed()) return;
    List<int[]> collapsed = installed.stream().filter(this::isCollapsed).toList();
    if (same(collapsed, hidden)) return;
    hidden = collapsed;
    isAllShown = hidden.isEmpty();
    onChanged.run();
  }

  private boolean isCollapsed(int[] range) {
    Document document = editor().getDocument();
    return firstLine(range) < document.getLineCount()
        && editor().getFoldingModel().isOffsetCollapsed(document.getLineStartOffset(firstLine(range)));
  }

  private static boolean same(List<int[]> a, List<int[]> b) {
    return java.util.Arrays.deepEquals(a.toArray(), b.toArray());
  }
}
