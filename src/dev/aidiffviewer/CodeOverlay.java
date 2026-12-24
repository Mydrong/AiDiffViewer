package dev.aidiffviewer;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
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
  /** The first line in lines with room at its end gets the panel; a centered one has just its break, or is beside it. */
  private static final class Item {
    final int[] lines;
    final boolean isCentered;
    final int rowsDown;
    final JPanel panel;
    /** Where it goes while its line is in view, and how far down it may go to stay in view. */
    int x, y, lowest;
    boolean isPlaced;

    Item(int[] lines, boolean isCentered, int rowsDown, JPanel panel) {
      this.lines = lines;
      this.isCentered = isCentered;
      this.rowsDown = rowsDown;
      this.panel = panel;
    }
  }

  private static final int BESIDE_GAP = 2;

  private final EditorEx editor;
  private final IntSupplier fileHeaderHeight;
  private final List<Item> items = new ArrayList<>();
  private final List<Inlay<?>> spaces = new ArrayList<>();
  private boolean isPlacing;

  CodeOverlay(EditorEx editor, IntSupplier fileHeaderHeight, Disposable parent) {
    this.editor = editor;
    this.fileHeaderHeight = fileHeaderHeight;
    // The review scrolls the whole editor, which the editor itself does not notice.
    HierarchyBoundsAdapter onScroll = new HierarchyBoundsAdapter() {
      @Override
      public void ancestorMoved(HierarchyEvent event) { follow(); }
    };
    editor.getContentComponent().addHierarchyBoundsListener(onScroll);
    Disposer.register(parent, () -> editor.getContentComponent().removeHierarchyBoundsListener(onScroll));
    editor.getScrollingModel().addVisibleAreaListener(event -> {
      // Waiting would show the buttons moving sideways with the code first.
      if (event.getOldRectangle() != null && event.getOldRectangle().x != event.getNewRectangle().x) place();
      else placeSoon();
    }, parent);
    editor.getInlayModel().addListener(new InlayModel.SimpleAdapter() {
      @Override
      public void onAdded(Inlay<?> inlay) { placeSoon(); }

      @Override
      public void onUpdated(Inlay<?> inlay) { placeSoon(); }

      @Override
      public void onRemoved(Inlay<?> inlay) { placeSoon(); }
    }, parent);
  }

  void clear() {
    items.forEach(item -> editor.getContentComponent().remove(item.panel));
    items.clear();
    spaces.forEach(Disposer::dispose);
    spaces.clear();
    editor.getContentComponent().repaint();
  }

  void addCentered(int line, LinkButton... buttons) { add(new int[]{line}, true, 0, buttons); }

  /** Centered just above the break on this line; returns the height to reserve for it. */
  int addAbove(int line, LinkButton... buttons) { return add(new int[]{line}, true, -1, buttons); }

  /** Centered just below the break on this line; returns the height to reserve for it. */
  int addBelow(int line, LinkButton... buttons) { return add(new int[]{line}, true, 1, buttons); }

  /** At the right edge of the first of these lines that leaves room there, then at the top of the view until they scroll away. */
  void addRight(int[] lines, LinkButton... buttons) { add(lines, false, 0, buttons); }

  private int add(int[] lines, boolean isCentered, int rowsDown, LinkButton... buttons) {
    JPanel pill = new Pill();
    for (LinkButton button : buttons) if (button != null) pill.add(button);
    items.add(new Item(lines, isCentered, rowsDown, pill));
    editor.getContentComponent().add(pill);
    return pill.getPreferredSize().height + 2 * JBUI.scale(BESIDE_GAP);
  }

  /** An empty row between a break and the code line next to it, which is above the break or else below it. */
  void reserve(int breakEdge, boolean isAbove, int height) {
    Document document = editor.getDocument();
    int last = document.getLineCount() - 1;
    int line = Math.clamp(isAbove ? breakEdge - 1 : breakEdge, 0, Math.max(0, last));
    boolean isUnderLine = isAbove ? breakEdge > 0 : breakEdge > last;
    int offset = last < 0 ? 0 : isUnderLine ? document.getLineEndOffset(line) : document.getLineStartOffset(line);
    // The lowest priority keeps it farthest from the line, and so next to the break.
    Inlay<?> space = editor.getInlayModel().addBlockElement(offset, isUnderLine, !isUnderLine, Integer.MIN_VALUE, new Space(height));
    if (space != null) spaces.add(space);
  }

  /** Once for all the hints the app adds or removes together, during which it does not say where a line is. */
  private void placeSoon() {
    if (isPlacing) return;
    isPlacing = true;
    SwingUtilities.invokeLater(() -> {
      isPlacing = false;
      if (!editor.isDisposed()) place();
    });
  }

  void place() {
    var area = editor.getScrollingModel().getVisibleArea();
    // The bar with the change markers is drawn over the code.
    int markerWidth = editor.getScrollPane().getVerticalScrollBar().getWidth();
    for (Item item : items) {
      item.isPlaced = Arrays.stream(item.lines).allMatch(line -> line < editor.getDocument().getLineCount());
      if (!item.isPlaced) continue;
      Dimension size = item.panel.getPreferredSize();
      int free = Math.max(0, area.width - size.width);
      int x = area.x + (item.isCentered ? free / 2 : Math.max(0, free - markerWidth - JBUI.scale(8)));
      int line = Arrays.stream(item.lines).filter(candidate -> endOf(candidate) < x).findFirst().orElse(item.lines[0]);
      int y = editor.logicalPositionToXY(new LogicalPosition(line, 0)).y + (editor.getLineHeight() - size.height) / 2;
      if (item.rowsDown != 0) y += item.rowsDown * ((editor.getLineHeight() + size.height) / 2 + JBUI.scale(BESIDE_GAP));
      item.x = x;
      item.y = y;
      item.lowest = item.isCentered ? y : bottomOf(item.lines) - size.height;
      item.panel.setSize(size);
      item.panel.validate();
    }
    follow();
  }

  /** Keeps the buttons at the top of the view there. Runs on every step of a scroll, so it does not ask where lines are. */
  private void follow() {
    if (items.isEmpty()) return;
    int top = topOfView();
    for (Item item : items) if (item.isPlaced) item.panel.setLocation(item.x, Math.max(item.y, Math.min(top, item.lowest)));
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

  private record Space(int height) implements EditorCustomElementRenderer {
    @Override
    public int calcWidthInPixels(Inlay inlay) { return 1; }

    @Override
    public int calcHeightInPixels(Inlay inlay) { return height; }
  }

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
