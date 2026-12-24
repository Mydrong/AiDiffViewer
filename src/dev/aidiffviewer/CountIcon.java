package dev.aidiffviewer;

import com.intellij.openapi.util.ScalableIcon;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;

import javax.swing.Icon;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** An icon with a number on its corner. The app's side bar takes only icons it can scale. */
record CountIcon(Icon icon, int count) implements ScalableIcon {
  static final Color COLOR = new JBColor(0x3574F0, 0x548AF7);

  static Icon of(Icon icon, int count) { return count == 0 ? icon : new CountIcon(icon, count); }

  @Override
  public void paintIcon(Component component, Graphics graphics, int x, int y) {
    icon.paintIcon(component, graphics, x, y);
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    g.setFont(JBFont.label().deriveFont(Font.BOLD, JBUI.scale(8f)));
    String text = count > 9 ? "9+" : String.valueOf(count);
    int height = JBUI.scale(10), width = Math.max(height, g.getFontMetrics().stringWidth(text) + JBUI.scale(4));
    int left = x + getIconWidth() - width + JBUI.scale(2), top = y - JBUI.scale(2);
    g.setColor(COLOR);
    g.fillRoundRect(left, top, width, height, height, height);
    g.setColor(Color.WHITE);
    var metrics = g.getFontMetrics();
    g.drawString(text, left + (width - metrics.stringWidth(text)) / 2f, top + (height - metrics.getHeight()) / 2f + metrics.getAscent());
    g.dispose();
  }

  @Override
  public float getScale() { return icon instanceof ScalableIcon scalable ? scalable.getScale() : 1; }

  @Override
  public Icon scale(float factor) { return icon instanceof ScalableIcon scalable ? new CountIcon(scalable.scale(factor), count) : this; }

  @Override
  public int getIconWidth() { return icon.getIconWidth(); }

  @Override
  public int getIconHeight() { return icon.getIconHeight(); }
}
