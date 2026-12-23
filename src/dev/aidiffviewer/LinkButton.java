package dev.aidiffviewer;

import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;

import javax.swing.JButton;
import javax.swing.plaf.basic.BasicButtonUI;
import java.awt.Color;
import java.awt.Cursor;

/** A small text button that looks the same in every theme and never takes focus from the code. */
final class LinkButton extends JButton {
  private static final Color COLOR = JBColor.namedColor("Link.activeForeground", new JBColor(0x2470B3, 0x589DF6));

  LinkButton(String text, String tooltip, Runnable run) {
    super(text);
    setToolTipText(tooltip);
    setFocusable(false);
    setOpaque(false);
    setContentAreaFilled(false);
    setBorder(JBUI.Borders.empty(1, 6));
    setFont(JBFont.small());
    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    setForeground(COLOR);
    addChangeListener(event -> setForeground(getModel().isRollover() ? COLOR.brighter() : COLOR));
    addActionListener(event -> run.run());
  }

  @Override
  public void updateUI() { setUI(new BasicButtonUI()); }
}
