package dev.aidiffviewer;

import com.intellij.diff.DiffContext;
import com.intellij.diff.actions.impl.SetEditorSettingsActionGroup;
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.CustomComponentAction;
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.DumbAwareToggleAction;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ArrayUtil;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicButtonUI;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Component;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** What a review adds to the bar above its diff: round chips, sending the drafts, the list of threads, and a bell for what the AI did. */
final class DiffBar {
  private static final int SHOWN_CHIPS = 5;
  private static final int SHOWN_NEWS = 20;
  private static final Color BUTTON = new JBColor(0x3574F0, 0x3574F0);

  private final ReviewService service;
  private final JComponent diff;
  private final JPanel chips = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(2), 0));
  private final Bell bell = new Bell();
  private final AllThreads allThreads = new AllThreads();
  /** Where the bell was last put, so that looking for it again and again costs nothing. */
  private ActionToolbarImpl right;

  DiffBar(ReviewService service, DiffContext context, JComponent diff, Disposable parent) {
    this.service = service;
    this.diff = diff;
    chips.setOpaque(false);
    context.putUserData(DiffUserDataKeys.CONTEXT_ACTIONS, List.<AnAction>of(new Chips()));
    service.onNews(this::refresh, parent);
    service.onCommentsChanged(this::refresh, parent);
    refresh();
  }

  /** The app clears the right end of its bar each time it makes a new viewer, and has no place there for others. */
  void addBell() {
    if (right != null && right.isShowing() && right.getActionGroup() instanceof DefaultActionGroup group && group.containsAction(bell)) return;
    for (ActionToolbarImpl toolbar : UIUtil.findComponentsOfType(diff, ActionToolbarImpl.class))
      if (toolbar.getPlace().equals("DiffRightToolbar") && toolbar.getActionGroup() instanceof DefaultActionGroup group && !group.containsAction(bell)) {
        group.add(allThreads);
        group.add(bell);
        for (AnAction action : group.getChildren(ActionManager.getInstance()))
          if (action instanceof SetEditorSettingsActionGroup gear) group.replaceAction(gear, new Gear(gear));
        toolbar.updateActionsAsync();
        right = toolbar;
      }
  }

  private void refresh() {
    chips.removeAll();
    List<Iterations.Iteration> iterations = service.iterations();
    int shown = service.shownIteration();
    if (!iterations.isEmpty()) {
      chips.add(new Chip("All", "The whole change, with the code as it is now", shown == 0, false, () -> service.showIteration(0)));
      List<Iterations.Iteration> older = iterations.subList(0, Math.max(0, iterations.size() - SHOWN_CHIPS));
      if (!older.isEmpty()) {
        Chip more = new Chip("…", "Earlier iterations", false, older.stream().anyMatch(service::isNew), () -> {});
        more.addActionListener(event -> chooseFrom(older, more));
        chips.add(more);
      }
      for (Iterations.Iteration iteration : iterations)
        if (!older.contains(iteration) || iteration.number == shown)
          chips.add(new Chip(String.valueOf(iteration.number), tooltip(iteration), iteration.number == shown, service.isNew(iteration),
              () -> service.showIteration(iteration.number)));
    }
    int drafts = service.savedDrafts().size();
    if (drafts > 0) {
      if (!iterations.isEmpty()) chips.add(Box.createHorizontalStrut(JBUI.scale(8)));
      Chip send = new Chip("Send All Comments (" + drafts + ")", "Send your drafts to your AI together", false, false, () -> service.send(service.savedDrafts()));
      send.fill = BUTTON;
      send.setForeground(Color.WHITE);
      chips.add(send);
    }
    chips.revalidate();
    chips.repaint();
    for (ActionToolbarImpl toolbar : UIUtil.findComponentsOfType(diff, ActionToolbarImpl.class))
      if (toolbar.getActionGroup() instanceof DefaultActionGroup group && group.containsAction(bell)) toolbar.updateActionsAsync();
  }

  private static String tooltip(Iterations.Iteration iteration) {
    return "<html>" + Markup.inlineHtml(iteration.summary) + "<br><font color='" + gray() + "'>" + DateFormatUtil.formatPrettyDateTime(iteration.time)
        + ", " + iteration.files.size() + (iteration.files.size() == 1 ? " file" : " files") + "</font></html>";
  }

  private void chooseFrom(List<Iterations.Iteration> iterations, Component under) {
    StringBuilder html = new StringBuilder();
    for (Iterations.Iteration iteration : iterations.reversed())
      html.append(row(service.isNew(iteration), "i" + iteration.number, String.valueOf(iteration.number), ": " + Markup.inlineHtml(iteration.summary), iteration.time, 0));
    popup(html.toString(), link -> service.showIteration(Integer.parseInt(link.substring(1)))).showUnderneathOf(under);
  }

  private void showNews(Component under) {
    List<News.Entry> entries = service.news();
    List<News.Item> items = new ArrayList<>();
    StringBuilder html = new StringBuilder();
    for (News.Entry entry : entries.subList(0, Math.min(entries.size(), SHOWN_NEWS))) {
      append(html, items, entry.item(), 0);
      for (News.Item answer : entry.answers()) append(html, items, answer, 16);
    }
    if (items.isEmpty()) html.append("Nothing yet. Answers from your AI and new iterations show up here.");
    if (service.newsCount() > 0) html.append("<p style='margin:8px 0 0 0'><a href='all'>Mark all as read</a></p>");
    popup(html.toString(), link -> {
      if (link.equals("all")) service.seeAllNews();
      else service.follow(items.get(Integer.parseInt(link.substring(1))));
    }).showUnderneathOf(under);
  }

  private void showThreads(Component under) {
    List<Comments.Event> pending = new ArrayList<>();
    List<Comments.Thread> threads = new ArrayList<>();
    popup(link -> link.charAt(0) == 's' || link.charAt(0) == 'c', () -> {
      pending.clear();
      pending.addAll(service.pendingDrafts());
      threads.clear();
      threads.addAll(service.threads());
      // The newest talk first; notes nobody answered keep their reading order after it.
      threads.sort(Comparator.comparingLong((Comments.Thread thread) -> thread.lastTime).reversed());
      StringBuilder html = new StringBuilder();
      for (int i = 0; i < pending.size(); i++) html.append(pendingRow(pending.get(i), i));
      if (!pending.isEmpty() && !threads.isEmpty())
        html.append("<div style='margin:4px 0; border-top:1px solid #").append(ColorUtil.toHex(JBColor.border())).append("'></div>");
      for (int i = 0; i < threads.size(); i++) html.append(threadRow(threads.get(i), "t" + i));
      if (pending.isEmpty() && threads.isEmpty()) html.append("No comments yet. Click the plus next to a line to add one.");
      return html.toString();
    }, link -> {
      int index = Integer.parseInt(link.substring(1));
      switch (link.charAt(0)) {
        case 's' -> service.send(List.of(pending.get(index)));
        case 'c' -> service.deleteDraft(pending.get(index));
        case 'e' -> service.goToDraft(pending.get(index));
        case 'd' -> service.goTo(service.locationOf(pending.get(index)));
        default -> service.goTo(threads.get(index).location());
      }
    }).showUnderneathOf(under);
  }

  /** A comment or reply that was not sent yet, and what can be done with it. */
  private String pendingRow(Comments.Event draft, int index) {
    return "<div style='margin:4px 0 8px 0'><a href='d" + index + "'>" + StringUtil.escapeXmlEntities(placeOf(service.locationOf(draft))) + "</a> &nbsp;<font color='"
        + gray() + "'>" + (draft.to == null ? "Comment" : "Reply") + " not sent yet</font><br>" + said("You", InlineBox.COMMENT_ACCENT, draft.unsentText())
        + "<br><a href='s" + index + "'>Send Now</a> &nbsp; <a href='e" + index + "'>Edit</a> &nbsp; <a href='c" + index + "'>Cancel</a></div>";
  }

  /** Where a thread is, and its latest message in its author's color. */
  private static String threadRow(Comments.Thread thread, String link) {
    Comments.Message latest = thread.messages.getLast();
    boolean isNote = thread.note != null && thread.messages.size() == 1;
    boolean isOwn = !isNote && latest.from().equals(Comments.USER);
    String author = isNote ? thread.note.step + ". " + Markup.preview(thread.note.title) : isOwn ? "You" : latest.from();
    String time = thread.lastTime == 0 ? "" : " &nbsp;<font color='" + gray() + "'>" + DateFormatUtil.formatPrettyDateTime(thread.lastTime) + "</font>";
    return "<div style='margin:4px 0 8px 0'><a href='" + link + "'>" + StringUtil.escapeXmlEntities(placeOf(thread.location())) + "</a>" + time
        + "<br>" + said(author, isOwn ? InlineBox.COMMENT_ACCENT : InlineBox.NOTE_ACCENT, isNote ? thread.note.text : latest.text()) + "</div>";
  }

  private static String said(String author, Color color, String text) {
    return "<font color='#" + ColorUtil.toHex(color) + "'><b>" + StringUtil.escapeXmlEntities(author) + "</b></font> "
        + StringUtil.escapeXmlEntities(StringUtil.shortenTextWithEllipsis(Markup.preview(text), 90, 0));
  }

  private static String placeOf(ReviewService.Location at) { return at.file().substring(at.file().lastIndexOf('/') + 1) + ":" + at.line(); }

  private void append(StringBuilder html, List<News.Item> items, News.Item item, int indent) {
    String link = "w" + items.size();
    items.add(item);
    if (item.iteration() != null) {
      html.append(row(service.isNew(item), link, "Iteration " + item.iteration().number, ": " + Markup.inlineHtml(item.iteration().summary), item.time(), indent));
      return;
    }
    String place = placeOf(item.thread().location());
    html.append(row(service.isNew(item), link, item.thread().messages.getLast().from() + " replied", " on " + StringUtil.escapeXmlEntities(place), item.time(), indent));
  }

  private static String row(boolean isNew, String link, String label, String rest, long time, int indent) {
    return "<div style='margin:3px 0 3px " + indent + "px'><font color='#" + ColorUtil.toHex(CountIcon.COLOR) + "'>" + (isNew ? "&bull; " : "") + "</font><a href='"
        + link + "'>" + StringUtil.escapeXmlEntities(label) + "</a>" + rest + " &nbsp;<font color='" + gray() + "'>" + DateFormatUtil.formatPrettyDateTime(time) + "</font></div>";
  }

  private static String gray() { return "#" + ColorUtil.toHex(UIUtil.getContextHelpForeground()); }

  private static JBPopup popup(String html, Consumer<String> onLink) { return popup(link -> false, () -> html, onLink); }

  /** Stays open after some links, showing what is there then. */
  private static JBPopup popup(Predicate<String> staysOpen, Supplier<String> html, Consumer<String> onLink) {
    JBPopup[] popup = {null};
    JEditorPane[] page = {null};
    JBScrollPane scroll = new JBScrollPane(ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
    page[0] = InlineBox.html(html.get(), link -> {
      if (!staysOpen.test(link)) popup[0].cancel();
      onLink.accept(link);
      // Later, because the page is still handling the click.
      if (staysOpen.test(link)) SwingUtilities.invokeLater(() -> {
        if (popup[0].isDisposed()) return;
        InlineBox.setHtml(page[0], html.get());
        fit(scroll, page[0]);
        popup[0].setSize(scroll.getPreferredSize());
      });
    });
    page[0].setBorder(JBUI.Borders.empty(8, 12));
    scroll.setViewportView(page[0]);
    scroll.setBorder(JBUI.Borders.empty());
    fit(scroll, page[0]);
    popup[0] = JBPopupFactory.getInstance().createComponentPopupBuilder(scroll, page[0]).setRequestFocus(true).createPopup();
    return popup[0];
  }

  private static void fit(JBScrollPane scroll, JEditorPane page) {
    page.setSize(Short.MAX_VALUE, Short.MAX_VALUE);
    int width = Math.min(page.getPreferredSize().width, JBUI.scale(460));
    page.setSize(width, Short.MAX_VALUE);
    int height = page.getPreferredSize().height;
    scroll.setPreferredSize(new Dimension(width + JBUI.scale(4), Math.min(height, JBUI.scale(420)) + JBUI.scale(4)));
  }

  private final class Chips extends DumbAwareAction implements CustomComponentAction {
    Chips() { super("Iterations"); }

    @Override
    public JComponent createCustomComponent(Presentation presentation, String place) { return chips; }

    @Override
    public void actionPerformed(AnActionEvent event) {}

    @Override
    public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
  }

  /** The app's own gear menu, with what a review adds at the top. */
  private final class Gear extends ActionGroup implements DumbAware {
    private final ActionGroup gear;
    private final AnAction[] mine = {new Separator("AI Diff Viewer"), new PushToggle(), new Separator()};

    Gear(ActionGroup gear) {
      this.gear = gear;
      copyFrom(gear);
      getTemplatePresentation().setPopupGroup(true);
    }

    @Override
    public AnAction[] getChildren(AnActionEvent event) { return ArrayUtil.mergeArrays(mine, gear.getChildren(event)); }

    @Override
    public void update(AnActionEvent event) { gear.update(event); }

    @Override
    public ActionUpdateThread getActionUpdateThread() { return gear.getActionUpdateThread(); }
  }

  private final class PushToggle extends DumbAwareToggleAction {
    PushToggle() { super("Send Comments to the Chat That Made the Review", "Off keeps them saved here until you turn it on again", null); }

    @Override
    public boolean isSelected(AnActionEvent event) { return Push.isOn(Review.FOLDER); }

    @Override
    public void setSelected(AnActionEvent event, boolean isOn) { service.setPushOn(isOn); }

    @Override
    public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.BGT; }
  }

  private final class AllThreads extends DumbAwareAction {
    AllThreads() { super("All Comment Threads", null, AllIcons.General.Balloon); }

    @Override
    public void update(AnActionEvent event) { event.getPresentation().setIcon(CountIcon.of(AllIcons.General.Balloon, service.pendingDrafts().size())); }

    @Override
    public void actionPerformed(AnActionEvent event) {
      showThreads(event.getInputEvent() == null ? diff : event.getInputEvent().getComponent());
    }

    @Override
    public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
  }

  private final class Bell extends DumbAwareAction {
    Bell() { super("What Your AI Did", null, AllIcons.Toolwindows.Notifications); }

    @Override
    public void update(AnActionEvent event) { event.getPresentation().setIcon(CountIcon.of(AllIcons.Toolwindows.Notifications, service.newsCount())); }

    @Override
    public void actionPerformed(AnActionEvent event) {
      showNews(event.getInputEvent() == null ? diff : event.getInputEvent().getComponent());
    }

    @Override
    public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
  }

  /** A round button; the dot says that this round was not looked at yet. */
  private static final class Chip extends JButton {
    private final boolean isShown;
    private final boolean isNew;
    /** Its color, for one that should stand out. */
    private Color fill;

    Chip(String text, String tooltip, boolean isShown, boolean isNew, Runnable run) {
      super(text);
      this.isShown = isShown;
      this.isNew = isNew;
      setToolTipText(tooltip);
      setFocusable(false);
      setOpaque(false);
      setContentAreaFilled(false);
      setRolloverEnabled(true);
      setBorder(JBUI.Borders.empty(3, 9));
      setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
      addActionListener(event -> run.run());
    }

    @Override
    public void updateUI() { setUI(new BasicButtonUI()); }

    @Override
    protected void paintComponent(Graphics graphics) {
      Graphics2D g = (Graphics2D) graphics.create();
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int height = getHeight() - 1;
      if (fill != null || isShown || getModel().isRollover()) {
        g.setColor(fill != null ? getModel().isRollover() ? ColorUtil.brighter(fill, 1) : fill : isShown ? JBUI.CurrentTheme.ActionButton.pressedBackground() : JBUI.CurrentTheme.ActionButton.hoverBackground());
        g.fillRoundRect(0, 0, getWidth() - 1, height, height, height);
      }
      if (isNew) {
        int size = JBUI.scale(5);
        g.setColor(CountIcon.COLOR);
        g.fillOval(getWidth() - size - JBUI.scale(3), JBUI.scale(2), size, size);
      }
      g.dispose();
      super.paintComponent(graphics);
    }
  }
}
