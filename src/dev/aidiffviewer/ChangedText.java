package dev.aidiffviewer;

import com.intellij.diff.util.TextDiffType;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.editor.ex.RangeHighlighterEx;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.ui.JBColor;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;

/** Narrows the app's diff colors from whole lines to the text that changed; the gutter keeps its marker. */
final class ChangedText {
  /** Darcula draws deletions gray, which reads as disabled rather than removed. */
  private static final Color DELETED = new JBColor(0xFFD3D0, 0x6B3434);

  /** Returns the highlighters it added, for the caller to remove before the next diff. */
  static List<RangeHighlighter> narrow(EditorEx editor) {
    RangeHighlighter[] all = editor.getMarkupModel().getAllHighlighters();
    List<RangeHighlighter> added = new ArrayList<>();
    for (RangeHighlighter line : all) {
      Color color = background(editor, line);
      if (TextDiffType.DELETED.getColor(editor).equals(color)) color = DELETED;
      if (color == DELETED && line.getTargetArea() == HighlighterTargetArea.EXACT_RANGE)
        ((RangeHighlighterEx) line).setTextAttributes(filled(color));
      if (line.getTargetArea() != HighlighterTargetArea.LINES_IN_RANGE || color == null) continue;
      // With no words marked inside it, the whole block is new or gone, so all its text changed.
      if (!hasChangedWords(editor, all, line)) addText(editor, line, color, added);
      ((RangeHighlighterEx) line).setTextAttributes(new TextAttributes());
    }
    // After the blocks, which look at their words' colors. A word range over a line break paints to the window's edge.
    for (RangeHighlighter word : all) {
      Color color = background(editor, word);
      if (word.getTargetArea() != HighlighterTargetArea.EXACT_RANGE || color == null || !spansLines(editor, word)) continue;
      addText(editor, word, color, added);
      ((RangeHighlighterEx) word).setTextAttributes(new TextAttributes());
    }
    return added;
  }

  private static Color background(EditorEx editor, RangeHighlighter highlighter) {
    TextAttributes attributes = highlighter.getTextAttributes(editor.getColorsScheme());
    return attributes == null ? null : attributes.getBackgroundColor();
  }

  private static TextAttributes filled(Color color) {
    TextAttributes attributes = new TextAttributes();
    attributes.setBackgroundColor(color);
    return attributes;
  }

  private static boolean hasChangedWords(EditorEx editor, RangeHighlighter[] all, RangeHighlighter line) {
    for (RangeHighlighter word : all)
      if (word.getTargetArea() == HighlighterTargetArea.EXACT_RANGE && background(editor, word) != null
          && word.getStartOffset() >= line.getStartOffset() && word.getEndOffset() <= line.getEndOffset()) return true;
    return false;
  }

  private static boolean spansLines(EditorEx editor, RangeHighlighter word) {
    Document document = editor.getDocument();
    return document.getLineNumber(word.getStartOffset()) != document.getLineNumber(word.getEndOffset());
  }

  /** Colors the text on each of the range's lines, without the space around it. */
  private static void addText(EditorEx editor, RangeHighlighter range, Color color, List<RangeHighlighter> added) {
    Document document = editor.getDocument();
    CharSequence text = document.getCharsSequence();
    TextAttributes attributes = filled(color);
    for (int offset = range.getStartOffset(); offset < range.getEndOffset(); ) {
      int line = document.getLineNumber(offset);
      int start = offset;
      int end = Math.min(document.getLineEndOffset(line), range.getEndOffset());
      offset = document.getLineEndOffset(line) + 1;
      while (start < end && Character.isWhitespace(text.charAt(start))) start++;
      while (end > start && Character.isWhitespace(text.charAt(end - 1))) end--;
      if (start < end) added.add(editor.getMarkupModel().addRangeHighlighter(
          start, end, range.getLayer() + 1, attributes, HighlighterTargetArea.EXACT_RANGE));
    }
  }
}
