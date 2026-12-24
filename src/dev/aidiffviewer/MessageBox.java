package dev.aidiffviewer;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.ui.ColorUtil;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.Consumer;

/** One message of a thread in its own frame, which its first line opens and closes. */
final class MessageBox extends InlineBox {
  private final JLabel name;
  private final JLabel preview;
  private final JEditorPane body;
  private final Color frame;

  /** An empty preview gives the whole first line to the name, as for a note's title. */
  /** The accent and tint are its author's, so that an AI's words and the reader's own tell apart. */
  MessageBox(EditorEx editor, Color accent, Color tint, String author, String preview, String html,
             Consumer<String> onLink, boolean isOpen, Consumer<Boolean> onToggle) {
    super(editor, accent, ColorUtil.mix(tint, UIUtil.getLabelForeground(), 0.03));
    frame = ColorUtil.mix(tint, accent, 0.55);
    setOpaque(false);
    setBorder(JBUI.Borders.empty(5, 8));

    name = new JLabel(author);
    name.setFont(JBFont.label().asBold());
    name.setForeground(accent);
    this.preview = new JLabel(preview);
    this.preview.setForeground(UIUtil.getContextHelpForeground());
    JPanel header = new JPanel(new BorderLayout(JBUI.scale(8), 0));
    header.setOpaque(false);
    header.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    header.add(name, preview.isEmpty() ? BorderLayout.CENTER : BorderLayout.WEST);
    if (!preview.isEmpty()) header.add(this.preview, BorderLayout.CENTER);
    header.addMouseListener(new MouseAdapter() {
      @Override
      public void mousePressed(MouseEvent event) {
        if (event.getButton() != MouseEvent.BUTTON1) return;
        boolean isNowOpen = !body.isVisible();
        setOpen(isNowOpen);
        onToggle.accept(isNowOpen);
        resized();
      }
    });
    add(header);
    body = html(html, onLink);
    add(body);
    setOpen(isOpen);
  }

  private void setOpen(boolean isOpen) {
    name.setIcon(isOpen ? AllIcons.General.ArrowDown : AllIcons.General.ArrowRight);
    preview.setVisible(!isOpen);
    body.setVisible(isOpen);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    int arc = JBUI.scale(8);
    g.setColor(getBackground());
    g.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
    g.setColor(frame);
    g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
    g.dispose();
  }
}
