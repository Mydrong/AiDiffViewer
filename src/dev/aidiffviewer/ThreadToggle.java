package dev.aidiffviewer;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.util.ui.JBUI;

import javax.swing.Icon;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;

/** The speech bubble in the gutter that hides the threads under its line and brings them back. */
final class ThreadToggle extends GutterIconRenderer {
  private final ReviewService service;
  private final List<Comments.Thread> threads;
  private final boolean isHidden;

  ThreadToggle(ReviewService service, List<Comments.Thread> threads) {
    this.service = service;
    this.threads = threads;
    isHidden = threads.stream().allMatch(service::isHidden);
  }

  @Override
  public Icon getIcon() {
    return new Bubble(isHidden, threads.stream().allMatch(thread -> thread.note != null) ? InlineBox.NOTE_ACCENT : InlineBox.COMMENT_ACCENT);
  }

  @Override
  public String getTooltipText() {
    String what = threads.size() == 1 ? "this thread" : "these " + threads.size() + " threads";
    return isHidden ? "Show " + what : "Hide " + what + " until something new is written";
  }

  @Override
  public AnAction getClickAction() {
    return new DumbAwareAction() {
      @Override
      public void actionPerformed(AnActionEvent event) { service.setHidden(threads, !isHidden); }

      @Override
      public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
    };
  }

  @Override
  public boolean isNavigateAction() { return true; }

  @Override
  public boolean equals(Object other) {
    return other instanceof ThreadToggle toggle && service == toggle.service && threads.equals(toggle.threads) && isHidden == toggle.isHidden;
  }

  @Override
  public int hashCode() { return threads.hashCode(); }

  /** Filled with an arrow to the right while the threads are hidden, an outline with an arrow down while they show. */
  private record Bubble(boolean isHidden, Color color) implements Icon {
    @Override
    public int getIconWidth() { return JBUI.scale(14); }

    @Override
    public int getIconHeight() { return JBUI.scale(14); }

    @Override
    public void paintIcon(Component component, Graphics graphics, int x, int y) {
      Graphics2D g = (Graphics2D) graphics.create(x, y, getIconWidth(), getIconHeight());
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
      g.scale(getIconWidth() / 14.0, getIconHeight() / 14.0);
      var bubble = new Area(new RoundRectangle2D.Double(1, 1, 12, 9.5, 4, 4));
      bubble.add(new Area(new Polygon(new int[]{3, 7, 3}, new int[]{9, 9, 13}, 3)));
      g.setColor(color);
      if (isHidden) g.fill(bubble);
      g.setStroke(new BasicStroke(1.1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      g.draw(bubble);
      if (isHidden) g.setColor(Color.WHITE);
      g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
      var arrow = new Path2D.Double();
      if (isHidden) {
        arrow.moveTo(6, 3.5);
        arrow.lineTo(8.3, 5.75);
        arrow.lineTo(6, 8);
      } else {
        arrow.moveTo(4.7, 4.7);
        arrow.lineTo(7, 7);
        arrow.lineTo(9.3, 4.7);
      }
      g.draw(arrow);
      g.dispose();
    }
  }
}
