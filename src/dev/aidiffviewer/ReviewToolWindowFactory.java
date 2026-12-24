package dev.aidiffviewer;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.ui.ColorUtil;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.content.ContentFactory;
import com.intellij.util.text.DateFormatUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.Icon;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.ScrollPaneConstants;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** The side panel: the project's saved reviews, or the open review's steps and the files no step mentions. */
public final class ReviewToolWindowFactory implements ToolWindowFactory, DumbAware {
  @Override
  public void createToolWindowContent(Project project, ToolWindow window) {
    window.getContentManager().addContent(ContentFactory.getInstance().createContent(new StepsPanel(project, window), null, false));
  }

  private static final class StepsPanel extends JPanel {
    private static final int WATCH_MS = 1500;
    private static final int DRAFT_LENGTH = 40;

    private final ReviewService service;
    private final JEditorPane page = InlineBox.html("", this::follow);
    private List<Review.Note> notes = List.of();
    private int current = -1;
    private final Project project;
    private List<Review> saved = List.of();
    private String savedFingerprint;
    private String shownPage;

    StepsPanel(Project project, ToolWindow window) {
      super(new BorderLayout());
      this.project = project;
      service = ReviewService.get(project);
      page.setBorder(JBUI.Borders.empty(8, 12));
      JBScrollPane scroll = new JBScrollPane(page, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
      scroll.setBorder(JBUI.Borders.empty());

      var group = new DefaultActionGroup(
          button("All Reviews", AllIcons.Actions.Back, () -> service.close()),
          button("Previous Note", AllIcons.Actions.PreviousOccurence, () -> step(-1)),
          button("Next Note", AllIcons.Actions.NextOccurence, () -> step(1)),
          button("Reload Review", AllIcons.Actions.Refresh, this::reload));
      var toolbar = ActionManager.getInstance().createActionToolbar("AiDiffViewer", group, true);
      toolbar.setTargetComponent(this);
      add(toolbar.getComponent(), BorderLayout.NORTH);
      add(scroll, BorderLayout.CENTER);
      service.onChanged(this::render);
      service.onReviewUpdated(this::renderOpened, window.getDisposable());
      service.onCommentsChanged(() -> {
        if (service.opened() != null) renderOpened();
      }, window.getDisposable());
      service.onNews(() -> {
        if (service.opened() != null) renderOpened();
      }, window.getDisposable());
      render();

      // Polled so a review appears in the list as soon as its file is written.
      Timer watch = new Timer(WATCH_MS, event -> {
        if (isShowing() && service.opened() == null && !Review.fingerprint(Review.FOLDER).equals(savedFingerprint)) renderSaved();
      });
      watch.start();
      Disposer.register(window.getDisposable(), watch::stop);
    }

    private DumbAwareAction button(String text, Icon icon, Runnable run) {
      return new DumbAwareAction(text, null, icon) {
        @Override
        public void actionPerformed(AnActionEvent event) { run.run(); }

        @Override
        public void update(AnActionEvent event) { event.getPresentation().setEnabled(service.opened() != null); }

        @Override
        public ActionUpdateThread getActionUpdateThread() { return ActionUpdateThread.EDT; }
      };
    }

    private void render() {
      current = -1;
      if (service.opened() == null) {
        renderSaved();
        return;
      }
      renderOpened();
      page.setCaretPosition(0);
    }

    private void renderOpened() {
      ReviewService.Opened opened = service.opened();
      Review review = opened.review;
      Review.Note last = current < 0 ? null : notes.get(current);
      notes = new ArrayList<>();
      StringBuilder html = new StringBuilder("<html><body><h3>").append(Markup.toHtml(review.title).replaceAll("</?p[^>]*>", ""))
          .append("</h3>").append(Markup.toHtml(review.overview));
      appendDrafts(html);
      appendIterations(html);
      appendComments(html);
      Set<String> changed = service.iterations().stream().filter(service::isNew).flatMap(iteration -> iteration.files.stream())
          .map(String::toLowerCase).collect(Collectors.toSet());
      for (int i = 0; i < review.steps.size(); i++) {
        Review.Step step = review.steps.get(i);
        html.append("<p style='margin:12px 0 2px 0'><b>").append(i + 1).append(". ")
            .append(Markup.toHtml(step.title).replaceAll("</?p[^>]*>", "")).append("</b></p>").append(Markup.toHtml(step.summary));
        for (Review.Note note : step.notes) {
          html.append("<div style='margin-left:10px'><a href='n").append(notes.size()).append("'>")
              .append(fileName(note.file)).append(':').append(note.line).append("</a>")
              .append(changed.contains(note.file.toLowerCase()) ? gray(" changed") : "").append("</div>");
          notes.add(note);
        }
      }
      appendLeftOut(html, opened);
      if (last != null) current = indexOf(last);
      String next = html.append("</body></html>").toString();
      if (next.equals(shownPage)) return;
      shownPage = next;
      // Setting the text scrolls to its end; keep the reader's place instead.
      var place = page.getVisibleRect();
      page.setText(next);
      SwingUtilities.invokeLater(() -> page.scrollRectToVisible(place));
    }

    /** Where the note is now, so Next Note goes on from it after the review was rewritten. */
    private int indexOf(Review.Note last) {
      for (int i = 0; i < notes.size(); i++)
        if (notes.get(i).file.equals(last.file) && java.util.Objects.equals(notes.get(i).code, last.code)) return i;
      return Math.min(current, notes.size() - 1);
    }

    private void renderSaved() {
      savedFingerprint = Review.fingerprint(Review.FOLDER);
      saved = Review.saved(Review.FOLDER, project.getBasePath());
      if (saved.isEmpty()) {
        page.setText("<html><body>No reviews for this project yet. Ask your AI to walk you through a diff and it will show up here.</body></html>");
        return;
      }
      String gray = "#" + ColorUtil.toHex(UIUtil.getContextHelpForeground());
      StringBuilder html = new StringBuilder("<html><body><h3>Reviews</h3>");
      for (int i = 0; i < saved.size(); i++) {
        Review review = saved.get(i);
        html.append("<p style='margin:10px 0 0 0'><a href='r").append(i).append("'>").append(StringUtil.escapeXmlEntities(review.title))
            .append("</a></p><div style='color:").append(gray).append("'>").append(DateFormatUtil.formatPrettyDateTime(review.modified))
            .append(", ").append(review.steps.size()).append(review.steps.size() == 1 ? " step" : " steps")
            .append(" &nbsp; <a href='d").append(i).append("'>Delete</a></div>");
      }
      page.setText(html.append("</body></html>").toString());
      page.setCaretPosition(0);
    }

    private void delete(Review review) {
      boolean confirmed = MessageDialogBuilder.yesNo("Delete Review", "Delete \"" + review.title + "\"? This cannot be undone.")
          .yesText("Delete").noText("Cancel").ask(project);
      if (!confirmed) return;
      try {
        Files.deleteIfExists(Review.fileFor(review.id));
        Files.deleteIfExists(Comments.fileFor(Review.FOLDER, review.id));
        Files.deleteIfExists(News.fileFor(Review.FOLDER, review.id));
        Files.deleteIfExists(Comments.hiddenFileFor(Review.FOLDER, review.id));
        Files.deleteIfExists(Push.fileFor(Review.FOLDER, review.id));
        service.deleteDraftsOf(review.id);
        Iterations.delete(Iterations.folderFor(Review.FOLDER, review.id));
      } catch (IOException e) {
        service.warn("Could not delete the review: " + e.getMessage());
      }
      renderSaved();
    }

    private void appendDrafts(StringBuilder html) {
      List<Comments.Event> drafts = service.savedDrafts();
      if (drafts.isEmpty()) return;
      html.append("<p style='margin:12px 0 2px 0'><b>Drafts</b> &nbsp; <a href='s0'>Send all</a></p>");
      for (int i = 0; i < drafts.size(); i++) {
        ReviewService.Location at = service.locationOf(drafts.get(i));
        String text = StringUtil.shortenTextWithEllipsis(drafts.get(i).text.replaceAll("\\s+", " "), DRAFT_LENGTH, 0);
        html.append("<div style='margin-left:10px'><a href='u").append(i).append("'>").append(fileName(at.file())).append(':').append(at.line())
            .append("</a> ").append(gray(StringUtil.escapeXmlEntities(text))).append("</div>");
      }
    }

    private void appendIterations(StringBuilder html) {
      if (service.iterations().isEmpty()) return;
      html.append("<p style='margin:12px 0 2px 0'><b>Iterations</b></p>");
      appendIteration(html, 0, "All", "", false);
      for (Iterations.Iteration iteration : service.iterations())
        appendIteration(html, iteration.number, String.valueOf(iteration.number), ": " + Markup.inlineHtml(iteration.summary), service.isNew(iteration));
    }

    private void appendIteration(StringBuilder html, int number, String name, String summary, boolean isNew) {
      html.append("<div style='margin-left:10px'><a href='i").append(number).append("'>").append(name).append("</a>").append(summary)
          .append(isNew ? gray(" new") : service.shownIteration() == number ? gray(" shown") : "").append("</div>");
    }

    private static String gray(String text) {
      return "<span style='color:#" + ColorUtil.toHex(UIUtil.getContextHelpForeground()) + "'>" + text + "</span>";
    }

    private void appendComments(StringBuilder html) {
      List<Comments.Thread> threads = service.conversations();
      if (threads.isEmpty()) return;
      String gray = "#" + ColorUtil.toHex(UIUtil.getContextHelpForeground());
      html.append("<p style='margin:12px 0 2px 0'><b>Your comments</b></p>");
      for (int i = 0; i < threads.size(); i++) {
        Comments.Thread thread = threads.get(i);
        String state = !thread.isWaiting() ? "answered" : thread.isSeen ? "being read" : "waiting";
        ReviewService.Location at = thread.location();
        html.append("<div style='margin-left:10px'><a href='c").append(i).append("'>").append(fileName(at.file())).append(':')
            .append(at.line()).append("</a> <span style='color:").append(gray).append("'>").append(state).append("</span></div>");
      }
    }

    private static void appendLeftOut(StringBuilder html, ReviewService.Opened opened) {
      if (opened.leftOut.isEmpty() && opened.binaryCount == 0) return;
      String gray = "#" + ColorUtil.toHex(UIUtil.getContextHelpForeground());
      html.append("<p style='margin:14px 0 2px 0'><b>Left out of this review</b></p>");
      int index = 0;
      for (String file : opened.leftOut.keySet())
        html.append("<div style='margin-left:10px'><a href='f").append(index++).append("'>").append(fileName(file)).append("</a></div>");
      if (opened.binaryCount > 0)
        html.append("<div style='margin-left:10px;color:").append(gray).append("'>").append(opened.binaryCount).append(" binary files hidden</div>");
    }

    private static String fileName(String file) {
      return StringUtil.escapeXmlEntities(file.substring(file.lastIndexOf('/') + 1));
    }

    private void follow(String link) {
      if (ReviewService.Location.ofLink(link) != null) {
        service.follow(link);
        return;
      }
      int index = Integer.parseInt(link.substring(1));
      if (link.startsWith("r")) service.open(saved.get(index), null);
      else if (link.startsWith("i")) service.showIteration(index);
      else if (link.startsWith("d")) delete(saved.get(index));
      else if (link.startsWith("f")) service.showLeftOut(List.copyOf(service.opened().leftOut.keySet()).get(index));
      else if (link.startsWith("s")) service.send(service.savedDrafts());
      else if (link.startsWith("u")) service.goTo(service.locationOf(service.savedDrafts().get(index)));
      else if (link.startsWith("c")) service.goTo(service.conversations().get(index).location());
      else show(index);
    }

    private void step(int direction) {
      if (!notes.isEmpty()) show(Math.min(Math.max(current + direction, 0), notes.size() - 1));
    }

    private void show(int index) {
      current = index;
      service.goTo(ReviewService.Location.of(notes.get(index)));
    }

    private void reload() {
      try {
        service.open(Review.load(service.opened().review.id), current < 0 ? null : ReviewService.Location.of(notes.get(current)));
      } catch (IOException e) {
        service.warn(e.getMessage());
      }
    }
  }
}
