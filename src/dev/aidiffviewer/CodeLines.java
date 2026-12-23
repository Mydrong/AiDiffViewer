package dev.aidiffviewer;

import java.util.List;
import java.util.regex.Pattern;

/** Reads code by its lines and indentation, so it works the same for every language. */
final class CodeLines {
  private static final Pattern IMPORT = Pattern.compile("\\s*("
      + "#\\s*include\\b.*|#\\s*pragma\\s+once|import\\s.*|from\\s+\\S+\\s+import\\b.*|package\\s+[\\w.]+\\s*;?"
      + "|(global\\s+)?using\\s+((namespace|static)\\s+)?[\\w.:]+\\s*;|use\\s+[\\w:]+.*;"
      + "|(class|struct)\\s+\\w+\\s*;)\\s*(//.*)?");
  /** Written at a lower indent than the scope they are in. */
  private static final Pattern OUTDENTED = Pattern.compile("\\s*(#.*|(public|protected|private)\\s*:.*)");
  private static final int TAB_WIDTH = 4;

  /** True when nothing but imports, forward declarations and blank lines is left. */
  static boolean onlyImports(List<String> lines) {
    return lines.stream().allMatch(line -> line.isBlank() || IMPORT.matcher(line).matches());
  }

  /** The line after the end of the scope that the line at last is in. */
  static int scopeEnd(List<String> lines, int last) {
    int from = last;
    while (from > 0 && skipped(lines.get(from))) from--;
    int limit = indent(lines.get(from)) + (opens(lines.get(from)) ? 1 : 0);
    if (limit == 0) return last + 1;
    for (int i = last + 1; i < lines.size(); i++)
      if (!skipped(lines.get(i)) && indent(lines.get(i)) < limit) return closes(lines.get(i)) ? i + 1 : i;
    return lines.size();
  }

  /** The first line of the scope that the line at first is in, its header included. */
  static int scopeStart(List<String> lines, int first) {
    int from = first;
    while (from < lines.size() - 1 && skipped(lines.get(from))) from++;
    if (from >= lines.size()) return first;
    int limit = indent(lines.get(from)) + (closes(lines.get(from)) || lines.get(from).strip().equals("{") ? 1 : 0);
    if (limit == 0) return first;
    for (int i = Math.min(first, from) - 1; i >= 0; i--) {
      if (skipped(lines.get(i)) || indent(lines.get(i)) >= limit) continue;
      int brace = indent(lines.get(i));
      if (!lines.get(i).strip().equals("{")) return i;
      // The header is above its brace and can run over several lines, each indented further than the first.
      while (i > 0 && !lines.get(i - 1).isBlank()) if (indent(lines.get(--i)) <= brace) break;
      return i;
    }
    return 0;
  }

  /** The line after the next block that ends at the outermost level. */
  static int nextBlockEnd(List<String> lines, int from) {
    for (int i = from; i < lines.size(); i++) if (indent(lines.get(i)) == 0 && closes(lines.get(i))) return i + 1;
    return lines.size();
  }

  private static boolean skipped(String line) { return line.isBlank() || OUTDENTED.matcher(line).matches(); }

  private static boolean opens(String line) { return line.stripTrailing().endsWith("{"); }

  private static boolean closes(String line) { return line.strip().startsWith("}"); }

  private static int indent(String line) {
    int width = 0;
    for (int i = 0; i < line.length() && Character.isWhitespace(line.charAt(i)); i++) width += line.charAt(i) == '\t' ? TAB_WIDTH : 1;
    return width;
  }
}
