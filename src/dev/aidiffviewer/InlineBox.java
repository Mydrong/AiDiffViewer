package dev.aidiffviewer;

import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.HTMLEditorKitBuilder;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.event.HyperlinkEvent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.util.function.Consumer;

/** A box drawn under a line of code: rows stacked top to bottom, as wide as the editor leaves room for. */
class InlineBox extends JPanel {
  static final Color NOTE_ACCENT = new JBColor(0xC15F3C, 0xD97757);
  static final Color NOTE_BACKGROUND = new JBColor(0xFBF3EF, 0x35302E);
  static final Color COMMENT_ACCENT = new JBColor(0x3574F0, 0x548AF7);
  static final Color COMMENT_BACKGROUND = new JBColor(0xEDF3FF, 0x2B313D);
  private static final int GAP = 4;

  private final EditorEx editor;
  /** Set for a box inside another one. */
  private int givenWidth;
  /** Tells the editor to make room again after the box grew or shrank. */
  Runnable onResize = () -> {};

  InlineBox(EditorEx editor, Color accent, Color background) {
    super(null);
    this.editor = editor;
    setOpaque(true);
    setBackground(background);
    setBorder(JBUI.Borders.compound(JBUI.Borders.customLine(accent, 0, 3, 0, 0), JBUI.Borders.empty(6, 10)));
    setCursor(Cursor.getDefaultCursor());
  }

  static JEditorPane html(String body, Consumer<String> onLink) {
    JEditorPane pane = new JEditorPane();
    pane.setEditorKit(HTMLEditorKitBuilder.simple());
    pane.setEditable(false);
    pane.setOpaque(false);
    pane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true);
    pane.setFont(UIUtil.getLabelFont());
    pane.setForeground(UIUtil.getLabelForeground());
    setHtml(pane, body);
    pane.addHyperlinkListener(event -> {
      if (event.getEventType() == HyperlinkEvent.EventType.ACTIVATED) onLink.accept(event.getDescription());
    });
    return pane;
  }

  static void setHtml(JEditorPane pane, String body) { pane.setText("<html><body>" + body + "</body></html>"); }

  @Override
  public Dimension getPreferredSize() {
    int width = givenWidth;
    if (width == 0) {
      int visible = editor.getScrollPane().getViewport().getWidth();
      width = Math.max(JBUI.scale(260), Math.min(JBUI.scale(820), visible - JBUI.scale(24)));
    }
    return new Dimension(width, layOut(width, false));
  }

  @Override
  public void doLayout() { layOut(getWidth(), true); }

  /** The height the rows need at this width. */
  private int layOut(int width, boolean apply) {
    var insets = getInsets();
    int inner = width - insets.left - insets.right;
    int y = insets.top;
    for (Component row : getComponents()) {
      if (!row.isVisible()) continue;
      if (row instanceof InlineBox box) box.givenWidth = inner;
      // Text only knows its height once it knows its width.
      if (row instanceof JEditorPane) row.setSize(inner, Short.MAX_VALUE);
      int height = row.getPreferredSize().height;
      if (apply) row.setBounds(insets.left, y, inner, height);
      y += height + JBUI.scale(GAP);
    }
    return y - (getComponentCount() == 0 ? 0 : JBUI.scale(GAP)) + insets.bottom;
  }

  /** Call when a row changed its height. */
  void resized() {
    revalidate();
    for (Component box = this; box instanceof JComponent; box = box.getParent()) if (box instanceof InlineBox outer) outer.onResize.run();
    repaint();
  }
}
