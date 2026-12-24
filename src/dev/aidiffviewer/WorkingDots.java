package dev.aidiffviewer;

import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JComponent;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/** Three dots that light up one after the other while the AI is working on an answer. */
final class WorkingDots extends JComponent {
  private static final int DOTS = 3, FRAME_MS = 60, CYCLE_MS = 1200;

  private final Timer timer = new Timer(FRAME_MS, event -> repaint());

  @Override
  public void addNotify() {
    super.addNotify();
    timer.start();
  }

  @Override
  public void removeNotify() {
    timer.stop();
    super.removeNotify();
  }

  @Override
  public Dimension getPreferredSize() { return new Dimension(JBUI.scale(4 + DOTS * 6), JBUI.scale(14)); }

  @Override
  protected void paintComponent(Graphics graphics) {
    Graphics2D g = (Graphics2D) graphics.create();
    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    g.setColor(UIUtil.getContextHelpForeground());
    double now = System.currentTimeMillis() % CYCLE_MS / (double) CYCLE_MS;
    int size = JBUI.scale(4);
    for (int dot = 0; dot < DOTS; dot++) {
      double wave = Math.max(0, Math.sin(2 * Math.PI * (now - dot * 0.15)));
      g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, (float) (0.3 + 0.7 * wave)));
      g.fillOval(JBUI.scale(4 + dot * 6), (getHeight() - size) / 2 + JBUI.scale(1), size, size);
    }
    g.dispose();
  }
}
