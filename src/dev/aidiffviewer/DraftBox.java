package dev.aidiffviewer;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonShortcuts;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBFont;
import com.intellij.util.ui.JBUI;

import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.function.Consumer;

/** Where a comment or a reply is typed. */
final class DraftBox extends InlineBox {
  private static final int MIN_ROWS = 3;

  final Comments.Event draft;
  private final EditorTextField field;
  /** Null where there is no recognizer. */
  private final Dictation dictation;

  DraftBox(Project project, EditorEx editor, Comments.Event draft, String placeholder,
           Consumer<String> onEdit, Consumer<String> onSend, Runnable onCancel) {
    super(editor, COMMENT_ACCENT, COMMENT_BACKGROUND);
    this.draft = draft;
    field = new EditorTextField(draft.text, project, PlainTextFileType.INSTANCE);
    field.setOneLineMode(false);
    field.setPlaceholder(placeholder);
    field.setShowPlaceholderWhenFocused(true);
    field.addSettingsProvider(inner -> {
      inner.getSettings().setUseSoftWraps(true);
      inner.setBorder(JBUI.Borders.empty(4));
    });
    JPanel frame = new JPanel(new BorderLayout()) {
      @Override
      public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        return new Dimension(size.width, Math.max(size.height, editor.getLineHeight() * MIN_ROWS));
      }
    };
    frame.setOpaque(false);
    frame.add(field, BorderLayout.CENTER);
    add(frame);

    Runnable send = () -> {
      if (!field.getText().isBlank()) onSend.accept(field.getText().strip());
    };
    JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
    buttons.setOpaque(false);
    buttons.add(new LinkButton("Send", "Send (Ctrl+Enter)", send));
    buttons.add(new LinkButton("Cancel", "Throw this away (Esc)", onCancel));
    dictation = Dictation.isAvailable() ? addMicrophone(buttons) : null;
    add(buttons);

    shortcut(send, CommonShortcuts.getCtrlEnter());
    shortcut(onCancel, CommonShortcuts.ESCAPE);
    field.addDocumentListener(new DocumentListener() {
      @Override
      public void documentChanged(DocumentEvent event) {
        onEdit.accept(field.getText());
        javax.swing.SwingUtilities.invokeLater(DraftBox.this::resized);
      }
    });
  }

  private Dictation addMicrophone(JPanel buttons) {
    JLabel status = new JLabel();
    status.setFont(JBFont.small());
    status.setForeground(JBColor.GRAY);
    Dictation started = new Dictation(field, text -> {
      status.setText(text == null ? "" : text);
      resized();
    });
    LinkButton microphone = new LinkButton("", "Speak instead of typing; click again to stop", started::toggle);
    microphone.setIcon(new MicIcon());
    microphone.getAccessibleContext().setAccessibleName("Voice typing");
    buttons.add(microphone);
    buttons.add(status);
    return started;
  }

  @Override
  public void removeNotify() {
    if (dictation != null) dictation.stop();
    super.removeNotify();
  }

  int caret() { return field.getEditor() == null ? 0 : field.getEditor().getCaretModel().getOffset(); }

  void focus(int caret) {
    javax.swing.SwingUtilities.invokeLater(() -> {
      field.requestFocusInWindow();
      if (caret <= field.getText().length()) field.setCaretPosition(caret);
    });
  }

  private void shortcut(Runnable run, com.intellij.openapi.actionSystem.ShortcutSet keys) {
    new DumbAwareAction() {
      @Override
      public void actionPerformed(AnActionEvent event) { run.run(); }
    }.registerCustomShortcutSet(keys, field);
  }
}
