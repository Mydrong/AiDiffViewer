package dev.aidiffviewer;

import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.combined.CombinedDiffViewer;
import com.intellij.diff.util.Side;
import com.intellij.openapi.editor.LogicalPosition;

import javax.swing.JComponent;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.Point;
import java.util.List;

/** What is at the top of the view, to put it back there after the review or its code changed. */
final class Place {
  private final CombinedBlockId file;
  /** Null when no code of the file is loaded or shown. */
  private final ReviewViewer.CodeLine line;
  /** How far below the top of the view the line, or else the file's name, is. */
  private final int below;
  private CombinedDiffViewer selectedIn;

  private Place(CombinedBlockId file, ReviewViewer.CodeLine line, int below) {
    this.file = file;
    this.line = line;
    this.below = below;
  }

  /** Null at the very top, where a review should stay whatever comes first in it. */
  static Place in(CombinedDiffViewer viewer, List<CombinedBlockId> files) {
    for (CombinedBlockId file : files) {
      JComponent block = Headers.component(viewer, file);
      JViewport view = block == null ? null : viewOf(block);
      if (view == null) continue;
      int top = view.getViewPosition().y, y = SwingUtilities.convertPoint(block, 0, 0, view.getView()).y;
      if (top == 0) return null;
      if (y + block.getHeight() <= top) continue;
      var shown = viewer.getDiffViewerForId$intellij_platform_diff_impl(file);
      var line = shown == null || Headers.isCollapsed(viewer, file) ? null : ReviewViewer.firstVisibleLine(shown, view, top + Headers.height(viewer, file));
      return new Place(file, line, (line == null ? y : line.y()) - top);
    }
    return null;
  }

  static Place top(CombinedBlockId file) { return new Place(file, null, 0); }

  /** For going back to it once more. */
  Place again() { return new Place(file, line, below); }

  boolean isSameAs(Place other) {
    return file.equals(other.file) && (line == null || other.line == null ? line == other.line : line.line() == other.line.line() && line.isOld() == other.line.isOld());
  }

  CombinedBlockId file() { return file; }

  /** The same place, or the next file that is left when this one is gone. */
  Place among(List<CombinedBlockId> before, List<CombinedBlockId> now) {
    if (now.contains(file)) return this;
    return before.stream().skip(before.indexOf(file)).filter(now::contains).findFirst().map(next -> new Place(next, null, 0)).orElse(null);
  }

  /** Scrolls back to it. True while it is still moving or loading. */
  boolean restore(CombinedDiffViewer viewer, boolean isReady) {
    JComponent block = Headers.component(viewer, file);
    JViewport view = block == null ? null : viewOf(block);
    if (view == null) return true;
    // A new viewer loads only what is in view, and closes deleted files.
    if (selectedIn != viewer) {
      if (selectedIn != null || !isReady) viewer.selectDiffBlock(file, false, CombinedDiffViewer.ScrollPolicy.SCROLL_TO_BLOCK);
      if (line != null) Headers.expand(viewer, file);
      selectedIn = viewer;
    }
    if (line == null) return scrollTo(view, SwingUtilities.convertPoint(block, 0, 0, view.getView()).y - below);
    var shown = viewer.getDiffViewerForId$intellij_platform_diff_impl(file);
    var position = shown == null || !isReady ? null : ReviewViewer.locate(shown, line.isOld() ? Side.LEFT : Side.RIGHT, line.line(), line.code());
    if (position == null) return true;
    return scrollTo(view, yOf(position, view) - below);
  }

  static JViewport viewOf(JComponent component) { return (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, component); }

  static int yOf(ReviewViewer.Position position, JViewport view) {
    Point line = position.editor().logicalPositionToXY(new LogicalPosition(position.line(), 0));
    return SwingUtilities.convertPoint(position.editor().getContentComponent(), line, view.getView()).y;
  }

  /** True when it had to move. */
  static boolean scrollTo(JViewport view, int y) {
    int last = Math.max(0, view.getView().getHeight() - view.getHeight());
    Point wanted = new Point(view.getViewPosition().x, Math.min(Math.max(0, y), last));
    if (wanted.equals(view.getViewPosition())) return false;
    view.setViewPosition(wanted);
    return true;
  }
}
