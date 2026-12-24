package dev.aidiffviewer;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.event.EditorMouseEvent;
import com.intellij.openapi.editor.event.EditorMouseListener;
import com.intellij.openapi.editor.event.EditorMouseMotionListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.ui.JBColor;

import javax.swing.JButton;
import javax.swing.Timer;
import javax.swing.plaf.basic.BasicButtonUI;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/** The plus over the line numbers of the line under the mouse; clicking it comments on that line, or on the selected ones. */
final class CommentButton extends JButton {
  interface OnComment {
    void comment(int firstLine, int lastLine);
  }

  private static final Color COLOR = new JBColor(0x3574F0, 0x3574F0);
  /** Long enough to move from the line onto the button, which counts as leaving the editor. */
  private static final int HIDE_MS = 200;

  private final EditorEx editor;
  private final Timer hide = new Timer(HIDE_MS, event -> setVisible(false));
  private int firstLine = -1;
  private int lastLine = -1;

  static void install(EditorEx editor, Disposable parent, OnComment onClick) {
    CommentButton button = new CommentButton(editor, onClick);
    editor.getGutterComponentEx().add(button);
    editor.addEditorMouseMotionListener(new EditorMouseMotionListener() {
      @Override
      public void mouseMoved(EditorMouseEvent event) { button.showAt(event); }
    }, parent);
    editor.addEditorMouseListener(new EditorMouseListener() {
      @Override
      public void mouseExited(EditorMouseEvent event) { button.hide.restart(); }
    }, parent);
  }

  private CommentButton(EditorEx editor, OnComment onClick) {
    this.editor = editor;
    hide.setRepeats(false);
    setVisible(false);
    setFocusable(false);
    setOpaque(false);
    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    addActionListener(event -> onClick.comment(firstLine, lastLine));
    addMouseListener(new MouseAdapter() {
      @Override
      public void mouseEntered(MouseEvent event) { hide.stop(); }

      @Override
      public void mouseExited(MouseEvent event) { hide.restart(); }
    });
  }

  private void showAt(EditorMouseEvent event) {
    int hovered = event.getLogicalPosition().line;
    int top = editor.logicalPositionToXY(new LogicalPosition(hovered, 0)).y;
    int y = event.getMouseEvent().getY();
    // Below the last line, on a note or on a collapsed part there is no line to comment on.
    boolean isOnLine = hovered < editor.getDocument().getLineCount() && y >= top && y < top + editor.getLineHeight()
        && !editor.getFoldingModel().isOffsetCollapsed(editor.getDocument().getLineStartOffset(hovered));
    if (!isOnLine) {
      hide.restart();
      return;
    }
    hide.stop();
    selectLines(hovered);
    var gutter = editor.getGutterComponentEx();
    int size = editor.getLineHeight() - 2;
    int x = gutter.getLineNumberAreaOffset() + gutter.getLineNumberAreaWidth() - size;
    // The old side of a split diff has its gutter mirrored.
    if (editor.getVerticalScrollbarOrientation() == EditorEx.VERTICAL_SCROLLBAR_LEFT) x = gutter.getWidth() - x - size;
    setBounds(Math.max(0, x), top + 1, size, size);
    setVisible(true);
  }

  /** All the selected lines when the mouse is on one of them, else only that one. */
  private void selectLines(int hovered) {
    firstLine = hovered;
    lastLine = hovered;
    var selection = editor.getSelectionModel();
    if (selection.hasSelection()) {
      var document = editor.getDocument();
      int first = document.getLineNumber(selection.getSelectionStart());
      // A selection that ends at the start of a line does not include it.
      int last = document.getLineNumber(selection.getSelectionEnd() - 1);
      if (first < last && first <= hovered && hovered <= document.getLineNumber(selection.getSelectionEnd())) {
        firstLine = first;
        lastLine = last;
      }
    }
    setToolTipText(firstLine == lastLine ? "Comment on this line" : "Comment on the " + (lastLine - firstLine + 1) + " selected lines");
  }

  @Override
  public void updateUI() { setUI(new BasicButtonUI()); }

  @Override
  protected void paintComponent(Graphics graphics) {
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(getModel().isRollover() ? COLOR.brighter() : COLOR);
    int size = getWidth(), middle = size / 2, arm = size / 4;
    g.fillRoundRect(0, 0, size, size, size / 3, size / 3);
    g.setColor(Color.WHITE);
    g.setStroke(new BasicStroke(Math.max(1.5f, size / 12f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    g.drawLine(middle - arm, middle, middle + arm, middle);
    g.drawLine(middle, middle - arm, middle, middle + arm);
    g.dispose();
  }

  @Override
  protected void paintBorder(Graphics graphics) {}
}
