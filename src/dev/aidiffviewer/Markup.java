package dev.aidiffviewer;

import com.intellij.lexer.Lexer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.SyntaxHighlighter;
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory;
import com.intellij.openapi.fileTypes.UnknownFileType;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.ColorUtil;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Renders the Markdown notes and comments use: paragraphs, headings, lists, **bold**, `code`, fenced code and [links](File.cpp:12). */
final class Markup {
  /** The whole target is kept as the link; {@link ReviewService.Location#ofLink} reads it. */
  private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\(([^\\s()'<>]+:\\d+(?::old)?)\\)");

  private static final Pattern FENCE = Pattern.compile("\\s*(```|~~~)\\s*([\\w#+-]*).*");
  private static final Pattern HEADING = Pattern.compile("#{1,6}\\s+(.*)");
  private static final Pattern ITEM = Pattern.compile("(\\s*)([-*]|\\d+[.)])\\s+(.*)");
  /** Both stars touch the words, so that *.cpp and a * b stay as written. */
  private static final Pattern ITALIC = Pattern.compile("(?<![\\w*])\\*(?![\\s*])([^*]+?)(?<![\\s*])\\*(?![\\w*])");
  /** Fence names that are not the language's file extension. */
  private static final Map<String, String> EXTENSIONS = Map.of("c++", "cpp", "c#", "cs", "csharp", "cs", "javascript", "js",
      "typescript", "ts", "python", "py", "kotlin", "kt", "rust", "rs", "bash", "sh", "powershell", "ps1");

  static String toHtml(String text) {
    StringBuilder html = new StringBuilder(), paragraph = new StringBuilder();
    var lines = (text == null ? "" : text).strip().lines().iterator();
    while (lines.hasNext()) {
      String line = lines.next();
      var fence = FENCE.matcher(line);
      var item = ITEM.matcher(line);
      var heading = HEADING.matcher(line);
      if (fence.matches()) {
        endParagraph(html, paragraph);
        StringBuilder code = new StringBuilder();
        for (String next; lines.hasNext() && !(next = lines.next()).strip().startsWith(fence.group(1)); ) code.append(next).append('\n');
        html.append(codeBlock(fence.group(2), code.toString().stripTrailing()));
      } else if (line.isBlank()) {
        endParagraph(html, paragraph);
      } else if (heading.matches()) {
        endParagraph(html, paragraph);
        paragraph.append("<b>").append(inlineHtml(heading.group(1))).append("</b>");
        endParagraph(html, paragraph);
      } else if (item.matches()) {
        if (!paragraph.isEmpty()) paragraph.append("<br>");
        String marker = item.group(2).length() == 1 ? "&bull;" : item.group(2);
        paragraph.append("&nbsp;".repeat(item.group(1).length())).append(marker).append(' ').append(inlineHtml(item.group(3)));
      } else {
        if (!paragraph.isEmpty()) paragraph.append(' ');
        paragraph.append(inlineHtml(line.strip()));
      }
    }
    endParagraph(html, paragraph);
    return html.toString();
  }

  private static void endParagraph(StringBuilder html, StringBuilder paragraph) {
    if (paragraph.isEmpty()) return;
    html.append("<p style='margin:0 0 4px 0'>").append(paragraph).append("</p>");
    paragraph.setLength(0);
  }

  /** A fenced block in the editor's colors. Indentation is kept, and long lines still wrap. */
  private static String codeBlock(String language, String code) {
    // There is no scheme in the tests, which run without an app.
    EditorColorsScheme scheme = ApplicationManager.getApplication() == null ? null : EditorColorsManager.getInstance().getGlobalScheme();
    // A div, since a pre would cut long lines off.
    StringBuilder html = new StringBuilder("<div style='margin:2px 0 6px 0; padding:6px");
    if (scheme != null) html.append("; background-color:#").append(ColorUtil.toHex(scheme.getDefaultBackground()))
        .append("; color:#").append(ColorUtil.toHex(scheme.getDefaultForeground()))
        .append("; font-family:\"").append(scheme.getEditorFontName()).append('"');
    html.append("'>");
    boolean isAfterSpace = true;
    for (Token token : tokens(scheme, language, code.replace("\t", "    "))) {
      if (token.color() != null) html.append("<font color='#").append(ColorUtil.toHex(token.color())).append("'>");
      for (char c : token.text().toCharArray()) {
        if (c == '\n') html.append("<br>");
        else if (c == ' ') html.append(isAfterSpace ? "&nbsp;" : " ");
        else html.append(StringUtil.escapeXmlEntities(String.valueOf(c)));
        isAfterSpace = c == ' ' || c == '\n';
      }
      if (token.color() != null) html.append("</font>");
    }
    return html.append("</div>").toString();
  }

  private record Token(String text, Color color) {}

  /** The code in one piece when the app has no colors for the language. */
  private static List<Token> tokens(EditorColorsScheme scheme, String language, String code) {
    String name = language.toLowerCase(Locale.ROOT);
    FileType type = scheme == null || name.isEmpty() ? null
        : FileTypeManager.getInstance().getFileTypeByExtension(EXTENSIONS.getOrDefault(name, name));
    SyntaxHighlighter highlighter = type == null || type == UnknownFileType.INSTANCE ? null
        : SyntaxHighlighterFactory.getSyntaxHighlighter(type, null, null);
    if (highlighter == null) return List.of(new Token(code, null));
    List<Token> tokens = new ArrayList<>();
    Lexer lexer = highlighter.getHighlightingLexer();
    for (lexer.start(code); lexer.getTokenType() != null; lexer.advance()) {
      Color color = null;
      for (TextAttributesKey key : highlighter.getTokenHighlights(lexer.getTokenType())) {
        TextAttributes attributes = scheme.getAttributes(key);
        if (attributes != null && attributes.getForegroundColor() != null) color = attributes.getForegroundColor();
      }
      tokens.add(new Token(lexer.getTokenText(), color));
    }
    return tokens;
  }

  /** The first line of a message without its marks, to stand for a closed one. */
  static String preview(String text) {
    for (String line : (text == null ? "" : text).lines().toList()) {
      if (line.isBlank() || FENCE.matcher(line).matches()) continue;
      String words = line.strip().replaceFirst("^(#{1,6}|[-*]|\\d+[.)])\\s+", "");
      return words.replaceAll("\\[([^\\]]*)]\\([^)]*\\)", "$1").replace("**", "").replace("`", "");
    }
    return "";
  }

  static String inlineHtml(String line) {
    StringBuilder out = new StringBuilder();
    var link = LINK.matcher(line);
    int end = 0;
    for (; link.find(); end = link.end()) {
      out.append(styled(line.substring(end, link.start())));
      out.append("<a href='").append(StringUtil.escapeXmlEntities(link.group(2) + "#" + link.group(1).replace("`", "")))
          .append("'>").append(styled(link.group(1))).append("</a>");
    }
    return out.append(styled(line.substring(end))).toString();
  }

  private static String styled(String line) {
    StringBuilder out = new StringBuilder();
    String[] parts = StringUtil.escapeXmlEntities(line).split("`", -1);
    for (int i = 0; i < parts.length; i++) {
      boolean isCode = i % 2 == 1 && i < parts.length - 1;
      if (isCode) out.append("<code>").append(parts[i]).append("</code>");
      else out.append(i % 2 == 1 ? "`" : "").append(ITALIC.matcher(parts[i].replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>")).replaceAll("<i>$1</i>"));
    }
    return out.toString();
  }
}
