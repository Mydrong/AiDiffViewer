package dev.aidiffviewer;

import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;

import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.awt.Rectangle;

/** A note or a comment, with its answers. */
final class ThreadBox extends InlineBox {
  final String id;

  ThreadBox(ReviewService service, EditorEx editor, Comments.Thread thread, Comments.Event reply) {
    super(editor, thread.note == null ? COMMENT_ACCENT : NOTE_ACCENT, thread.note == null ? COMMENT_BACKGROUND : NOTE_BACKGROUND);
    id = thread.id();
    Review.Note note = thread.note;
    int count = thread.messages.size();
    for (int i = 0; i < count; i++) {
      Comments.Message message = thread.messages.get(i);
      boolean isNote = i == 0 && note != null;
      boolean isOwn = !isNote && message.from().equals(Comments.USER);
      String author = isNote ? note.step + ". " + Markup.preview(note.title) : isOwn ? "You" : message.from();
      String text = isNote ? note.text : message.text();
      // A new message changes every key, so that only it starts open again.
      String key = thread.id() + "/" + count + "/" + i;
      add(new MessageBox(editor, isOwn ? COMMENT_ACCENT : NOTE_ACCENT, isOwn ? COMMENT_BACKGROUND : NOTE_BACKGROUND,
          author, isNote ? "" : Markup.preview(text), Markup.toHtml(text), service::follow,
          service.isExpanded(key, i == count - 1), isExpanded -> service.setExpanded(key, isExpanded)));
    }
    if (reply != null) {
      add(service.draftBox(editor, reply, "Reply"));
      return;
    }
    JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    row.setOpaque(false);
    row.add(new LinkButton("Reply", "Answer in this thread", () -> service.addReply(thread)));
    row.add(new LinkButton("Resolve", note == null ? "Close this thread" : "Hide this note, until it says something else", () -> service.resolve(thread)));
    if (thread.isWaiting()) {
      JLabel status = new JLabel(service.statusOf(thread));
      status.setFont(JBFont.small());
      status.setForeground(UIUtil.getContextHelpForeground());
      row.add(status);
      if (thread.isSeen) row.add(new WorkingDots());
    }
    add(row);
  }

  /** Its newest message is at the end. */
  boolean isEndVisible() {
    Rectangle visible = getVisibleRect();
    return isShowing() && !visible.isEmpty() && visible.y + visible.height >= getHeight() - JBUI.scale(10);
  }
}
