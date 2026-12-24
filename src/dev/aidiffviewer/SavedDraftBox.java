package dev.aidiffviewer;

import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.ui.ColorUtil;
import com.intellij.util.ui.UIUtil;

import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.util.List;

/** A comment or reply the user saved to send later. */
final class SavedDraftBox extends InlineBox {
  SavedDraftBox(ReviewService service, EditorEx editor, Comments.Event draft) {
    super(editor, COMMENT_ACCENT, COMMENT_BACKGROUND);
    String gray = "#" + ColorUtil.toHex(UIUtil.getContextHelpForeground());
    add(html("<b>You</b> &nbsp;<font color='" + gray + "'>Draft, not sent yet</font><br>" + Markup.toHtml(draft.text), service::follow));
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    buttons.setOpaque(false);
    buttons.add(new LinkButton("Send", "Send only this one", () -> service.send(List.of(draft))));
    buttons.add(new LinkButton("Edit", "Change this draft", () -> service.editDraft(draft)));
    buttons.add(new LinkButton("Delete", "Throw this draft away", () -> service.deleteDraft(draft)));
    add(buttons);
  }
}
