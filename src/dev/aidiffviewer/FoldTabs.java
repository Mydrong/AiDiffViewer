package dev.aidiffviewer;

import com.intellij.openapi.Disposable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/** The tab in the middle of each break, and the LGTM button on each block of changes. */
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
      int approved = folds.approvedIn(range).size(), minor = folds.minorIn(range).size();
      newSide.addCentered(folds.firstLine(range),
          new LinkButton("+" + MORE_LINES, "Show " + MORE_LINES + " more lines next to the code around this break", () -> folds.showMore(range, MORE_LINES)),
          new LinkButton("+Scope", "Show the rest of the function or block around this break", () -> folds.showScope(range)),
          new LinkButton("+All", "Show everything in this break", () -> folds.showRange(range)),
          approved == 0 ? null : new LinkButton(approved + " LGTM'd " + (approved == 1 ? "change" : "changes"), "Show what you approved here", () -> folds.showChanges(range, folds.approvedIn(range))),
          minor == 0 ? null : new LinkButton(minor + " minor " + (minor == 1 ? "change" : "changes"), "Show imports and other changes the review leaves out", () -> folds.showChanges(range, folds.minorIn(range))));
    }
    for (Folds.Block block : folds.visibleBlocks()) {
      CodeOverlay side = block.isOnOldSide() ? oldSide : newSide;
      List<LinkButton> buttons = new ArrayList<>(folds.moves(block));
      buttons.add(block.isApproved()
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
}
