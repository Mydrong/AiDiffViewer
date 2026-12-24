package dev.aidiffviewer;

import java.util.List;
import java.util.regex.Pattern;

/** Reads code by its lines and indentation, so it works the same for every language. */
final class CodeLines {
  /** The skill's check.mjs has the same list. */
  private static final Pattern IMPORT = Pattern.compile("\\s*("
      + "#\\s*(include|import)\\b.*|#\\s*pragma\\s+once|import\\s.*|from\\s+\\S+\\s+import\\b.*|package\\s+[\\w.]+\\s*;?"
      + "|(global\\s+)?using\\s+((namespace|static)\\s+)?[\\w.:]+\\s*;|use\\s+[\\w:\\\\]+.*;"
      + "|(const|let|var)\\s+.*=\\s*require\\s*\\(.*\\)\\s*;?|(require|include)(_relative|_once)?\\s*\\(?\\s*['\"].*"
      + "|@(import|use|forward)\\s.*|Imports\\s+[\\w.]+|open\\s+[A-Z][\\w.]*"
      + "|(class|struct)\\s+\\w+\\s*;)\\s*((//|#).*)?");
  /** Written at a lower indent than the scope they are in. */
  private static final Pattern OUTDENTED = Pattern.compile("\\s*(#.*|(public|protected|private)\\s*:.*)");
  private static final Pattern CLOSING = Pattern.compile("\\s*([})\\]]|</|(end|fi|done|esac)\\b).*");
  private static final int TAB_WIDTH = 4;

  /** True when nothing but imports, forward declarations and blank lines is left. */
  static boolean onlyImports(List<String> lines) {
    return lines.stream().allMatch(line -> line.isBlank() || IMPORT.matcher(line).matches());
  }

  /** The line after the end of the scope that the line at last is in. */
  static int scopeEnd(List<String> lines, int last) {
    int from = last;
    while (from > 0 && skipped(lines.get(from))) from--;
    int limit = indent(lines.get(from)) + (opens(lines, from) ? 1 : 0);
    if (limit == 0) return last + 1;
    for (int i = last + 1; i < lines.size(); i++)
      if (!skipped(lines.get(i)) && indent(lines.get(i)) < limit && !lines.get(i).strip().equals("{")) return closes(lines.get(i)) ? i + 1 : i;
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
    boolean isInside = false;
    for (int i = from; i < lines.size(); i++) {
      String line = lines.get(i);
      if (skipped(line) || line.strip().equals("{")) continue;
      if (indent(line) > 0) isInside = true;
      else if (closes(line) && !opens(lines, i)) return i + 1;
      else if (isInside && !closes(line)) {
        // Without a closing line, as in Python, the block ends where the next one starts.
        while (lines.get(i - 1).isBlank()) i--;
        return i;
      }
    }
    return lines.size();
  }

  /** The first line of the last block at the outermost level that starts above this one, its comments included. */
  static int previousBlockStart(List<String> lines, int before) {
    for (int i = before - 1; i >= 0; i--) {
      if (skipped(lines.get(i)) || !isOutermost(lines.get(i))) continue;
      while (i > 0 && !lines.get(i - 1).isBlank() && isOutermost(lines.get(i - 1))) i--;
      return i;
    }
    return 0;
  }

  private static boolean isOutermost(String line) { return indent(line) == 0 && !closes(line) && !line.strip().equals("{"); }

  private static boolean skipped(String line) { return line.isBlank() || OUTDENTED.matcher(line).matches(); }

  /** With a brace at its end, or anything else that has more indented lines below it. */
  private static boolean opens(List<String> lines, int at) {
    if (lines.get(at).stripTrailing().endsWith("{")) return true;
    int next = at + 1;
    while (next < lines.size() && skipped(lines.get(next))) next++;
    return next < lines.size() && indent(lines.get(next)) > indent(lines.get(at));
  }

  private static boolean closes(String line) { return CLOSING.matcher(line).matches(); }

  private static int indent(String line) {
    int width = 0;
    for (int i = 0; i < line.length() && Character.isWhitespace(line.charAt(i)); i++) width += line.charAt(i) == '\t' ? TAB_WIDTH : 1;
    return width;
  }
}
