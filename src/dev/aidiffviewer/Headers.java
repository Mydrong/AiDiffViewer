package dev.aidiffviewer;

import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.combined.CombinedDiffViewer;
import com.intellij.diff.tools.combined.CombinedPathBlockId;
import com.intellij.diff.tools.combined.CombinedSimpleDiffBlock;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.border.Border;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.Point;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/** The bar with a file's name: green for a new file, red and collapsed for a deleted one, and its buttons. */
final class Headers {
  private static final Color NEW = new JBColor(new Color(0x4046A758, true), new Color(0x5049A35A, true));
  private static final Color DELETED = new JBColor(new Color(0x40D9534F, true), new Color(0x55C9504C, true));
  private static final String DECORATED = "AiDiffViewer.Decorated";
  private static final String BUTTONS = "AiDiffViewer.Buttons";

  static void decorate(CombinedDiffViewer viewer) {
    for (Object block : blocks(viewer).values())
      if (block instanceof CombinedSimpleDiffBlock file) decorate(file);
  }

  private static void decorate(CombinedSimpleDiffBlock block) {
    FileStatus status = ((CombinedPathBlockId) block.getId()).getFileStatus();
    boolean isDeleted = status == FileStatus.DELETED;
    if (!isDeleted && status != FileStatus.ADDED) return;
    for (JComponent header : all(block)) {
      if (header.getClientProperty(DECORATED) != null) return;
      header.putClientProperty(DECORATED, true);
      header.setBorder(new Tint(header.getBorder(), isDeleted ? DELETED : NEW));
      JLabel label = new JLabel(isDeleted ? "Deleted" : "New");
      label.setFont(JBFont.small());
      label.setBorder(JBUI.Borders.empty(0, 6));
      label.setOpaque(false);
      header.add(label, BorderLayout.WEST);
    }
    if (isDeleted) block.setCollapsed(true);
  }

  /** Each header needs its own buttons, so the panel is asked for once per header. */
  static void setButtons(CombinedDiffViewer viewer, CombinedBlockId id, java.util.function.Supplier<JComponent> create) {
    if (!(blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block)) return;
    for (JComponent header : all(block)) {
      if (header.getClientProperty(BUTTONS) instanceof JComponent before) header.remove(before);
      JComponent buttons = create.get();
      header.putClientProperty(BUTTONS, buttons);
      header.add(buttons, BorderLayout.EAST);
      header.revalidate();
      header.repaint();
    }
  }

  static int height(CombinedDiffViewer viewer, CombinedBlockId id) {
    return blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block ? block.getHeader().getHeight() : 0;
  }

  static JComponent component(CombinedDiffViewer viewer, CombinedBlockId id) {
    return blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block ? block.getComponent() : null;
  }

  static boolean isCollapsed(CombinedDiffViewer viewer, CombinedBlockId id) {
    return blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block && !block.getBody().isVisible();
  }

  /** Scrolls back to a file name that is above the view, so collapsing its file does not skip the next one. */
  static void returnTo(CombinedDiffViewer viewer, CombinedBlockId id) {
    if (!(blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block)) return;
    SwingUtilities.invokeLater(() -> {
      if (!(SwingUtilities.getAncestorOfClass(JViewport.class, block.getComponent()) instanceof JViewport view)) return;
      int top = SwingUtilities.convertPoint(block.getComponent(), 0, 0, view.getView()).y;
      if (top < view.getViewPosition().y) view.setViewPosition(new Point(view.getViewPosition().x, top));
    });
  }

  /** Decorates first, because that collapses a deleted file and would otherwise close it again. */
  static void expand(CombinedDiffViewer viewer, CombinedBlockId id) {
    decorate(viewer);
    setCollapsed(viewer, id, false);
  }

  static void setCollapsed(CombinedDiffViewer viewer, CombinedBlockId id, boolean isCollapsed) {
    if (blocks(viewer).get(id) instanceof CombinedSimpleDiffBlock block) block.setCollapsed(isCollapsed);
  }

  private static List<JComponent> all(CombinedSimpleDiffBlock block) {
    return List.<JComponent>of(field(block, "pathOnlyHeader"), field(block, "headerWithToolbar"), field(block, "stickyHeader"));
  }

  @SuppressWarnings("unchecked")
  private static Map<CombinedBlockId, ?> blocks(CombinedDiffViewer viewer) { return field(viewer, "diffBlocks"); }

  /** There is no other way to reach these. */
  @SuppressWarnings("unchecked")
  private static <T> T field(Object owner, String name) {
    try {
      Field field = owner.getClass().getDeclaredField(name);
      field.setAccessible(true);
      return (T) field.get(owner);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("This version of " + App.name() + " draws file headers differently", e);
    }
  }

  /** Paints over the header's background, which the app resets on hover and selection, but under its text. */
  private record Tint(Border inner, Color color) implements Border {
    @Override
    public void paintBorder(Component component, Graphics g, int x, int y, int width, int height) {
      g.setColor(color);
      g.fillRect(x, y, width, height);
      if (inner != null) inner.paintBorder(component, g, x, y, width, height);
    }

    @Override
    public Insets getBorderInsets(Component component) { return inner == null ? JBUI.emptyInsets() : inner.getBorderInsets(component); }

    @Override
    public boolean isBorderOpaque() { return false; }
  }
}
