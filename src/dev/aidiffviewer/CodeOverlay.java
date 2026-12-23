package dev.aidiffviewer;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.InlayModel;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;

import javax.swing.JPanel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.HierarchyBoundsAdapter;
import java.awt.event.HierarchyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntSupplier;

/** Buttons floating on lines of code, kept in place as the diff scrolls and folds. */
final class CodeOverlay {
  /** The first line in lines with room at its end gets the panel; a centered one has just its break. */
  private record Item(int[] lines, boolean isCentered, JPanel panel) {}

  private final EditorEx editor;
  private final IntSupplier fileHeaderHeight;
  private final List<Item> items = new ArrayList<>();

  CodeOverlay(EditorEx editor, IntSupplier fileHeaderHeight, Disposable parent) {
    this.editor = editor;
    this.fileHeaderHeight = fileHeaderHeight;
    // The review scrolls the whole editor, which the editor itself does not notice.
    HierarchyBoundsAdapter onScroll = new HierarchyBoundsAdapter() {
      @Override
      public void ancestorMoved(HierarchyEvent event) { place(); }
    };
    editor.getContentComponent().addHierarchyBoundsListener(onScroll);
    Disposer.register(parent, () -> editor.getContentComponent().removeHierarchyBoundsListener(onScroll));
    editor.getScrollingModel().addVisibleAreaListener(event -> place(), parent);
    editor.getInlayModel().addListener(new InlayModel.SimpleAdapter() {
      @Override
      public void onAdded(Inlay<?> inlay) { place(); }

      @Override
      public void onUpdated(Inlay<?> inlay) { place(); }

      @Override
      public void onRemoved(Inlay<?> inlay) { place(); }
    }, parent);
  }

  void clear() {
    items.forEach(item -> editor.getContentComponent().remove(item.panel));
    items.clear();
    editor.getContentComponent().repaint();
  }

  void addCentered(int line, LinkButton... buttons) { add(new int[]{line}, true, buttons); }

  /** At the right edge of the first of these lines that leaves room there, then at the top of the view until they scroll away. */
  void addRight(int[] lines, LinkButton... buttons) { add(lines, false, buttons); }

  private void add(int[] lines, boolean isCentered, LinkButton... buttons) {
    JPanel pill = new Pill();
    for (LinkButton button : buttons) if (button != null) pill.add(button);
    items.add(new Item(lines, isCentered, pill));
    editor.getContentComponent().add(pill);
  }

  void place() {
    var area = editor.getScrollingModel().getVisibleArea();
    int top = topOfView();
    // The bar with the change markers is drawn over the code.
    int markerWidth = editor.getScrollPane().getVerticalScrollBar().getWidth();
    for (Item item : items) {
      if (Arrays.stream(item.lines).anyMatch(line -> line >= editor.getDocument().getLineCount())) continue;
      Dimension size = item.panel.getPreferredSize();
      int free = Math.max(0, area.width - size.width);
      int x = area.x + (item.isCentered ? free / 2 : Math.max(0, free - markerWidth - JBUI.scale(8)));
      int line = Arrays.stream(item.lines).filter(candidate -> endOf(candidate) < x).findFirst().orElse(item.lines[0]);
      int y = editor.logicalPositionToXY(new LogicalPosition(line, 0)).y + (editor.getLineHeight() - size.height) / 2;
      if (!item.isCentered) y = Math.max(y, Math.min(top, bottomOf(item.lines) - size.height));
      item.panel.setBounds(x, y, size.width, size.height);
      item.panel.validate();
    }
  }

  /** Scrolls back to a line that is above the view, so folding what is on screen does not skip what follows it. */
  void returnTo(int line) {
    SwingUtilities.invokeLater(() -> {
      if (editor.isDisposed() || !(SwingUtilities.getAncestorOfClass(JViewport.class, editor.getComponent()) instanceof JViewport view)) return;
      int above = topOfView() - editor.logicalPositionToXY(new LogicalPosition(line, 0)).y;
      if (above > 0) view.setViewPosition(new Point(view.getViewPosition().x, Math.max(0, view.getViewPosition().y - above)));
    });
  }

  /** Where code is first visible below the file name, which stays on top while its file scrolls. */
  private int topOfView() {
    Container view = SwingUtilities.getAncestorOfClass(JViewport.class, editor.getComponent());
    if (view == null) return 0;
    return SwingUtilities.convertPoint(view, 0, fileHeaderHeight.getAsInt() + JBUI.scale(4), editor.getContentComponent()).y;
  }

  /** Below the last line and the notes under it. */
  private int bottomOf(int[] lines) {
    int next = Arrays.stream(lines).max().orElseThrow() + 1;
    if (next >= editor.getDocument().getLineCount()) return editor.getContentComponent().getHeight();
    return editor.logicalPositionToXY(new LogicalPosition(next, 0)).y;
  }

  private int endOf(int line) { return editor.offsetToXY(editor.getDocument().getLineEndOffset(line)).x; }

  private static final class Pill extends JPanel {
    private static final Color BACKGROUND = new JBColor(0xF2F2F2, 0x3C3F41);
    private static final Color BORDER = new JBColor(0xC9C9C9, 0x5E6163);

    Pill() {
      super(new FlowLayout(FlowLayout.CENTER, 0, 0));
      setOpaque(false);
      setBorder(JBUI.Borders.empty(1, 4));
      setCursor(Cursor.getDefaultCursor());
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      Graphics2D g = (Graphics2D) graphics.create();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(BACKGROUND);
      g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, getHeight(), getHeight());
      g.setColor(BORDER);
      g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, getHeight(), getHeight());
      g.dispose();
    }
  }
}
