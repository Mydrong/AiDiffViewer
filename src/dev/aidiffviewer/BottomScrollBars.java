package dev.aidiffviewer;

import com.intellij.diff.EditorDiffViewer;
import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.combined.CombinedDiffViewer;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.ui.components.JBScrollBar;
import com.intellij.util.ui.JBUI;

import javax.swing.BoundedRangeModel;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.Adjustable;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.List;

/** Scroll bars along the bottom of the diff for the file that goes on below it, because its own are at its end. */
final class BottomScrollBars extends JPanel {
  private static final int HEIGHT = 12;

  BottomScrollBars() {
    super(null);
    setOpaque(false);
    setVisible(false);
    setPreferredSize(new Dimension(0, JBUI.scale(HEIGHT)));
  }

  /** Call often; it changes something only when another file or width is in view. */
  void update(CombinedDiffViewer viewer, List<CombinedBlockId> files) {
    List<EditorEx> wide = editorsBelow(viewer, files).stream().filter(editor -> isWide(modelOf(editor))).toList();
    if (isVisible() == wide.isEmpty()) {
      setVisible(!wide.isEmpty());
      if (getParent() != null) getParent().revalidate();
    }
    while (getComponentCount() > wide.size()) remove(getComponentCount() - 1);
    while (getComponentCount() < wide.size()) add(new JBScrollBar(Adjustable.HORIZONTAL));
    for (int i = 0; i < wide.size(); i++) {
      JBScrollBar bar = (JBScrollBar) getComponent(i);
      JScrollPane pane = wide.get(i).getScrollPane();
      if (bar.getModel() != modelOf(wide.get(i))) bar.setModel(modelOf(wide.get(i)));
      JViewport code = pane.getViewport();
      Rectangle bounds = new Rectangle(SwingUtilities.convertPoint(code, 0, 0, this).x, 0, code.getWidth(), getHeight());
      if (!bar.getBounds().equals(bounds)) bar.setBounds(bounds);
    }
  }

  private static BoundedRangeModel modelOf(EditorEx editor) { return editor.getScrollPane().getHorizontalScrollBar().getModel(); }

  private static boolean isWide(BoundedRangeModel model) { return model.getMaximum() - model.getMinimum() > model.getExtent(); }

  private List<EditorEx> editorsBelow(CombinedDiffViewer viewer, List<CombinedBlockId> files) {
    for (CombinedBlockId file : files) {
      JComponent block = Headers.component(viewer, file);
      JViewport view = block == null ? null : Place.viewOf(block);
      if (view == null) continue;
      // Counting its own height keeps it from showing and hiding itself in turns.
      int bottom = view.getViewPosition().y + view.getHeight() + (isVisible() ? getHeight() : 0);
      int top = SwingUtilities.convertPoint(block, 0, 0, view.getView()).y;
      if (top >= bottom || top + block.getHeight() <= bottom || Headers.isCollapsed(viewer, file)) continue;
      if (!(viewer.getDiffViewerForId$intellij_platform_diff_impl(file) instanceof EditorDiffViewer shown)) return List.of();
      return shown.getEditors().stream().map((Editor editor) -> (EditorEx) editor).toList();
    }
    return List.of();
  }
}
