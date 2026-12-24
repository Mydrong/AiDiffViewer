package dev.aidiffviewer;

import com.intellij.openapi.Disposable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.stream.Stream;

/** The buttons above and below each break, and the LGTM button on each block of changes. */
final class FoldTabs {
  private static final int MORE_LINES = 10;

  private final Folds folds;
  private final CodeOverlay newSide;
  private final CodeOverlay oldSide;

  FoldTabs(Folds folds, IntSupplier fileHeaderHeight, Disposable parent) {
    this.folds = folds;
    newSide = new CodeOverlay(folds.editor(), fileHeaderHeight, parent);
    oldSide = folds.oldEditor() == folds.editor() ? newSide : new CodeOverlay(folds.oldEditor(), fileHeaderHeight, parent);
  }

  void refresh() {
    newSide.clear();
    oldSide.clear();
    for (int[] range : folds.hidden()) {
      int line = folds.firstLine(range);
      boolean hasCodeAbove = line > 0, hasCodeBelow = range[range.length - 1] < folds.editor().getDocument().getLineCount();
      // Each set opens the break from its own side; what is hidden inside it is listed once.
      if (hasCodeAbove) reserve(range, true, newSide.addAbove(line, joined(expanders(range, true), hiddenChanges(range))));
      if (hasCodeBelow) reserve(range, false,
          newSide.addBelow(line, joined(expanders(range, false), hasCodeAbove ? new LinkButton[0] : hiddenChanges(range))));
      if (!hasCodeAbove && !hasCodeBelow) newSide.addCentered(line, joined(new LinkButton[]{showAll(range)}, hiddenChanges(range)));
    }
    for (Folds.Block block : folds.visibleBlocks()) {
      CodeOverlay side = block.isOnOldSide() ? oldSide : newSide;
      List<LinkButton> buttons = new ArrayList<>(folds.moves(block));
      if (folds.canApprove()) buttons.add(block.isApproved()
          ? new LinkButton("Undo LGTM", "Ask to see this block again next time", () -> folds.setApproved(block, false))
          : new LinkButton("LGTM", "Hide this block now and in later rounds, until its code changes", () -> {
            folds.setApproved(block, true);
            side.returnTo(block.lines()[0]);
          }));
      side.addRight(block.lines(), buttons.toArray(LinkButton[]::new));
    }
    newSide.place();
    oldSide.place();
  }

  private LinkButton[] expanders(int[] range, boolean isBelowCodeAbove) {
    String lines = isBelowCodeAbove ? "Show the next " + MORE_LINES + " lines of the code above" : "Show the " + MORE_LINES + " lines before the code below";
    String scope = isBelowCodeAbove ? "Show the rest of the function or block above" : "Show the start of the function or block below";
    return new LinkButton[]{
        new LinkButton("+" + MORE_LINES, lines, () -> folds.showMore(range, MORE_LINES, isBelowCodeAbove)),
        new LinkButton("+Scope", scope, () -> folds.showScope(range, isBelowCodeAbove)),
        showAll(range)};
  }

  private LinkButton showAll(int[] range) { return new LinkButton("+All", "Show everything in this break", () -> folds.showRange(range)); }

  private LinkButton[] hiddenChanges(int[] range) {
    int approved = folds.approvedIn(range).size(), minor = folds.minorIn(range).size();
    List<LinkButton> buttons = new ArrayList<>();
    if (approved > 0) buttons.add(new LinkButton(approved + " LGTM'd " + (approved == 1 ? "change" : "changes"), "Show what you approved here",
        () -> folds.showChanges(range, folds.approvedIn(range))));
    if (minor > 0) buttons.add(new LinkButton(minor + " minor " + (minor == 1 ? "change" : "changes"), "Show imports and other changes the review leaves out",
        () -> folds.showChanges(range, folds.minorIn(range))));
    return buttons.toArray(LinkButton[]::new);
  }

  private static LinkButton[] joined(LinkButton[] first, LinkButton[] second) {
    return Stream.concat(Stream.of(first), Stream.of(second)).toArray(LinkButton[]::new);
  }

  /** Makes room beside the break in both editors, so a split diff's sides stay level. */
  private void reserve(int[] range, boolean isAbove, int height) {
    newSide.reserve(range[range.length - (isAbove ? 2 : 1)], isAbove, height);
    if (range.length == 4) oldSide.reserve(range[isAbove ? 0 : 1], isAbove, height);
  }
}
