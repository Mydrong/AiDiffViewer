package dev.aidiffviewer;

import com.intellij.util.ui.JBUI;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** A microphone in the color of the button it is on. */
final class MicIcon implements Icon {
  @Override
  public int getIconWidth() { return JBUI.scale(12); }

  @Override
  public int getIconHeight() { return JBUI.scale(14); }

  @Override
  public void paintIcon(Component component, Graphics graphics, int x, int y) {
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(component.getForeground());
    g.translate(x, y);
    g.scale(getIconWidth() / 12.0, getIconHeight() / 14.0);
    g.fillRoundRect(4, 1, 4, 7, 4, 4);
    g.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
    g.drawArc(2, 2, 8, 8, 180, 180);
    g.drawLine(6, 10, 6, 12);
    g.drawLine(4, 12, 8, 12);
    g.dispose();
  }
}
