package dev.aidiffviewer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Works out which lines a diff hides. A range is {start, end} per editor in a row, so {start, end} for a unified diff
 * and {oldStart, oldEnd, newStart, newEnd} for a split one. Starts are included, ends are not.
 */
final class HiddenLines {
  private static final int MIN_HIDDEN = 2;

  /** The editor whose lines are counted: the only one, or the new side. */
  private final int main;
  private final int[] lineCounts;
  private final List<int[]> changes;

  HiddenLines(int[] lineCounts, List<int[]> changes) {
    this.lineCounts = lineCounts;
    this.changes = changes;
    main = lineCounts.length - 1;
  }

  /** What to hide at first: all but the shown changes and the kept lines, each {editor, line}, with context around them. */
  List<int[]> initial(List<int[]> shownChanges, List<int[]> keptLines, int context) {
    List<int[]> visible = new ArrayList<>();
    List<int[]> keptAt = new ArrayList<>();
    List<int[]> shown = new ArrayList<>(shownChanges);
    for (int[] kept : keptLines) {
      int[] change = changeAt(kept[0], kept[1]);
      if (change != null) shown.add(change);
      else {
        int line = toMain(kept[0], kept[1]);
        visible.add(join(up(line - context), down(line + 1 + context)));
        keptAt.add(join(up(line), down(line + 1)));
      }
    }
    // Context stops at a change that is to stay hidden, or two shown changes close together would show it.
    List<int[]> hiddenChanges = changes.stream().filter(change -> !shown.contains(change)).toList();
    for (int i = 0; i < visible.size(); i++) visible.set(i, stopAtHidden(visible.get(i), keptAt.get(i), hiddenChanges));
    for (int[] change : shown)
      visible.add(stopAtHidden(join(above(start(change), context), below(end(change), context)), change, hiddenChanges));
    visible.sort(Comparator.comparingInt((int[] range) -> range[2 * main]).thenComparingInt(range -> range[2 * main + 1]));

    List<int[]> hidden = new ArrayList<>();
    int[] position = new int[main + 1];
    for (int[] range : visible) {
      add(hidden, position, start(range));
      if (isBefore(position, end(range))) position = end(range);
    }
    add(hidden, position, lineCounts.clone());
    return hidden;
  }

  /** What is left of a hidden range after showing count lines at its top, or else its bottom; null when nothing is. */
  int[] showMore(int[] hidden, int count, boolean isAtTop) {
    int start = hidden[2 * main], end = hidden[2 * main + 1];
    return isAtTop ? shrink(hidden, start + count, end) : shrink(hidden, start, end - count);
  }

  /** What is left of a hidden range after finishing the scope of the code above it, or else of the code below. */
  int[] showScope(int[] hidden, List<String> lines, boolean isAtTop) {
    int start = hidden[2 * main], end = hidden[2 * main + 1];
    // Between two functions there is no scope to finish, so this shows the next one over.
    if (isAtTop) {
      int newStart = start > 0 ? CodeLines.scopeEnd(lines, start - 1) : start;
      return shrink(hidden, newStart > start ? newStart : CodeLines.nextBlockEnd(lines, start), end);
    }
    int newEnd = end < lineCounts[main] ? CodeLines.scopeStart(lines, end) : end;
    return shrink(hidden, start, newEnd < end ? newEnd : CodeLines.previousBlockStart(lines, end));
  }

  /** The visible ranges between hidden ones, which is how the app's folding takes them. */
  List<int[]> visibleBetween(List<int[]> hidden) {
    List<int[]> visible = new ArrayList<>();
    int[] position = new int[main + 1];
    for (int[] range : hidden) {
      visible.add(join(position, start(range)));
      position = end(range);
    }
    visible.add(join(position, lineCounts.clone()));
    return visible;
  }

  int[] changeAt(int editor, int line) {
    for (int[] change : changes) if (change[2 * editor] <= line && line < change[2 * editor + 1]) return change;
    return null;
  }

  private int[] shrink(int[] hidden, int newStart, int newEnd) {
    boolean startsFile = hidden[2 * main] == 0, endsFile = hidden[2 * main + 1] == lineCounts[main];
    int[] start = startsFile || newStart <= hidden[2 * main] ? start(hidden) : down(newStart);
    int[] end = endsFile || newEnd >= hidden[2 * main + 1] ? end(hidden) : up(newEnd);
    return end[main] - start[main] < MIN_HIDDEN ? null : join(start, end);
  }

  private void add(List<int[]> hidden, int[] start, int[] end) {
    boolean holdsChange = changes.stream().anyMatch(change -> isBefore(start, start(change)) && isBefore(end(change), end));
    if (end[main] - start[main] >= MIN_HIDDEN || holdsChange) hidden.add(withLine(start, end));
  }

  /** Removed lines alone take no room on the new side, so this adds the line next to them for the break to be on. */
  private int[] withLine(int[] start, int[] end) {
    if (start[main] < end[main]) return join(start, end);
    boolean hasLineAbove = start[main] > 0 && changeAt(main, start[main] - 1) == null;
    return hasLineAbove ? join(minus(start), end) : join(start, minus(end, -1));
  }

  private static int[] minus(int[] position) { return minus(position, 1); }

  private static int[] minus(int[] position, int lines) { return java.util.Arrays.stream(position).map(line -> line - lines).toArray(); }

  private int[] stopAtHidden(int[] visible, int[] inside, List<int[]> hiddenChanges) {
    int[] start = start(visible), end = end(visible);
    for (int[] change : hiddenChanges) {
      if (isBefore(end(change), start(inside)) && isBefore(start, end(change))) start = end(change);
      if (isBefore(end(inside), start(change)) && isBefore(start(change), end)) end = start(change);
    }
    return join(start, end);
  }

  private static boolean isBefore(int[] a, int[] b) { return a[0] <= b[0] && a[a.length - 1] <= b[b.length - 1]; }

  /** The parts of the ranges that are inside another one. */
  List<int[]> inside(List<int[]> ranges, int[] outer) {
    List<int[]> result = new ArrayList<>();
    for (int[] range : ranges) {
      int[] start = isBefore(start(range), start(outer)) ? start(outer) : start(range);
      int[] end = isBefore(end(outer), end(range)) ? end(outer) : end(range);
      if (isBefore(start, end) && !java.util.Arrays.equals(start, end)) result.add(join(start, end));
    }
    return result;
  }

  /** One list of ranges, with those that touch joined. */
  List<int[]> merge(List<int[]> a, List<int[]> b) {
    List<int[]> all = new ArrayList<>(a);
    all.addAll(b);
    // The second pass joins what the line added for removed code made touch.
    return joined(joined(all).stream().map(range -> withLine(start(range), end(range))).toList());
  }

  private List<int[]> joined(List<int[]> ranges) {
    List<int[]> result = new ArrayList<>();
    for (int[] range : ranges.stream().sorted(Comparator.comparingInt((int[] range) -> range[0]).thenComparingInt(range -> range[2 * main])).toList()) {
      int[] last = result.isEmpty() ? null : result.getLast();
      if (last == null || !isBefore(start(range), end(last))) result.add(range);
      else if (isBefore(end(last), end(range))) result.set(result.size() - 1, join(start(last), end(range)));
    }
    return result;
  }

  /** The visible range a change is in, between the hidden ranges around it. */
  int[] visibleAround(int[] change, List<int[]> hidden) {
    return visibleBetween(hidden).stream().filter(range -> isBefore(start(range), start(change)) && isBefore(end(change), end(range))).findFirst().orElse(change);
  }

  /** Only the change itself, for when the whole file is shown. */
  int[] alone(int[] change) { return withLine(start(change), end(change)); }

  List<int[]> changesInside(int[] hidden, List<int[]> someChanges) {
    return someChanges.stream().filter(change -> isBefore(start(hidden), start(change)) && isBefore(end(change), end(hidden))).toList();
  }

  private int[] above(int[] position, int count) { return count <= 0 ? position : up(position[main] - count); }

  private int[] below(int[] position, int count) { return count <= 0 ? position : down(position[main] + count); }

  /** The place above this line in every editor, moved down past a change it would cut in two. */
  private int[] down(int line) {
    int wanted = Math.min(line, lineCounts[main]);
    if (wanted == lineCounts[main]) return lineCounts.clone();
    for (int[] change : changes) if (change[2 * main] < wanted && wanted < change[2 * main + 1]) wanted = change[2 * main + 1];
    return aligned(wanted, true);
  }

  private int[] up(int line) {
    int wanted = Math.max(line, 0);
    if (wanted == 0) return new int[main + 1];
    for (int[] change : changes) if (change[2 * main] < wanted && wanted < change[2 * main + 1]) wanted = change[2 * main];
    return aligned(wanted, false);
  }

  /** Lines removed exactly here stay hidden: they are below a place reached going down, above one reached going up. */
  private int[] aligned(int line, boolean goingDown) {
    int[] position = new int[main + 1];
    position[main] = line;
    if (main == 0) return position;
    position[0] = line;
    for (int[] change : changes) {
      boolean removedHere = change[2] == change[3] && change[3] == line;
      if (change[3] < line || change[3] == line && !(removedHere && goingDown)) position[0] = line - change[3] + change[1];
    }
    return position;
  }

  private int toMain(int editor, int line) {
    if (editor == main) return line;
    int result = line;
    for (int[] change : changes) if (change[1] <= line) result = line - change[1] + change[3];
    return result;
  }

  private int[] start(int[] range) { return main == 0 ? new int[]{range[0]} : new int[]{range[0], range[2]}; }

  private int[] end(int[] range) { return main == 0 ? new int[]{range[1]} : new int[]{range[1], range[3]}; }

  private int[] join(int[] start, int[] end) {
    return main == 0 ? new int[]{start[0], end[0]} : new int[]{start[0], end[0], start[1], end[1]};
  }
}
