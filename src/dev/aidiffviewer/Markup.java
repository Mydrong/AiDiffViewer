package dev.aidiffviewer;

import com.intellij.openapi.util.text.StringUtil;

import java.util.regex.Pattern;

/** Renders the small Markdown subset notes use: paragraphs, "- " lists, **bold**, `code` and [links](File.cpp:12). */
final class Markup {
  /** The whole target is kept as the link; {@link ReviewService.Location#ofLink} reads it. */
  private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)]\\(([^\\s()'<>]+:\\d+(?::old)?)\\)");

  static String toHtml(String text) {
    StringBuilder html = new StringBuilder();
    for (String block : (text == null ? "" : text).strip().split("\\n\\s*\\n")) {
      html.append("<p style='margin:0 0 4px 0'>");
      boolean first = true;
      for (String line : block.split("\\n")) {
        if (!first) html.append(line.startsWith("- ") ? "<br>" : " ");
        html.append(line.startsWith("- ") ? "&bull; " + inlineHtml(line.substring(2)) : inlineHtml(line));
        first = false;
      }
      html.append("</p>");
    }
    return html.toString();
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
      else out.append(i % 2 == 1 ? "`" : "").append(parts[i].replaceAll("\\*\\*(.+?)\\*\\*", "<b>$1</b>"));
    }
    return out.toString();
  }
}
