package dev.aidiffviewer;

import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.UIUtil;

import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.FlowLayout;

/** A note or a comment, with its answers. */
final class ThreadBox extends InlineBox {
  ThreadBox(ReviewService service, EditorEx editor, Comments.Thread thread, Comments.Event reply) {
    super(editor, thread.note == null ? COMMENT_ACCENT : NOTE_ACCENT, thread.note == null ? COMMENT_BACKGROUND : NOTE_BACKGROUND);
    Review.Note note = thread.note;
    if (note != null)
      add(html("<b>" + note.step + ". " + Markup.inlineHtml(note.title) + "</b><br>" + Markup.toHtml(note.text), service::follow));
    for (Comments.Message message : thread.messages.subList(note == null ? 0 : 1, thread.messages.size())) {
      boolean isUser = message.from().equals(Comments.USER);
      add(html("<b>" + (isUser ? "You" : StringUtil.escapeXmlEntities(message.from())) + "</b><br>" + Markup.toHtml(message.text()), service::follow));
    }
    if (reply != null) {
      DraftBox draft = service.draftBox(editor, reply, "Reply");
      add(draft);
      return;
    }
    JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    row.setOpaque(false);
    row.add(new LinkButton("Reply", "Answer in this thread", () -> service.addReply(thread)));
    row.add(new LinkButton("Resolve", note == null ? "Close this thread" : "Hide this note, until it says something else", () -> service.resolve(thread)));
    if (thread.isWaiting()) {
      JLabel status = new JLabel(thread.isSeen ? "Your AI is reading this"
          : service.isUnheard(thread) ? "Saved. No AI is listening: ask yours in chat to read your comments" : "Sending");
      status.setFont(JBFont.small());
      status.setForeground(UIUtil.getContextHelpForeground());
      row.add(status);
    }
    add(row);
  }
}
