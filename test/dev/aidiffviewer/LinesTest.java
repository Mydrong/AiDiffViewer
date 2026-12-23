package dev.aidiffviewer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

/** Checks for scopes, hidden lines and the comment file. */
final class LinesTest {
  private static final List<String> CODE = List.of("""
      #include "A.h"

      void First(
          int A,
          int B)
      {
          Start();
          if (A)
          {
              Inner();
              More();
          }
          End();
      }

      class Second
      {
      public:
          void Go()
          {
              Run();
          }
      };
      """.split("\n", -1));

  static void run() throws Exception {
    ReviewTest.check("scope end: inner block", CodeLines.scopeEnd(CODE, 9) == 12);
    ReviewTest.check("scope end: then the function", CodeLines.scopeEnd(CODE, 11) == 14);
    ReviewTest.check("scope end: from the opening brace", CodeLines.scopeEnd(CODE, 5) == 14);
    ReviewTest.check("scope end: none at the outer level", CodeLines.scopeEnd(CODE, 13) == 14);
    ReviewTest.check("scope end: skips access labels", CodeLines.scopeEnd(CODE, 18) == 23);
    ReviewTest.check("scope start: header over several lines", CodeLines.scopeStart(CODE, 12) == 2);
    ReviewTest.check("scope start: if above its brace", CodeLines.scopeStart(CODE, 10) == 7);
    ReviewTest.check("scope start: from a closing brace", CodeLines.scopeStart(CODE, 11) == 7);
    ReviewTest.check("scope start: none at the outer level", CodeLines.scopeStart(CODE, 15) == 15);
    ReviewTest.check("next block", CodeLines.nextBlockEnd(CODE, 14) == 23);

    ReviewTest.check("imports", CodeLines.onlyImports(List.of("#include <a>", "", "using namespace Lumina;", "using System.Linq;", "class CWorld;", "import x from 'y'")));
    ReviewTest.check("code is not an import", !CodeLines.onlyImports(List.of("using FList = TVector<int>;"))
        && !CodeLines.onlyImports(List.of("class A { };")) && !CodeLines.onlyImports(List.of("important();")));

    // Old 40 lines, new 42: two lines removed at 10, four added at 20.
    HiddenLines split = new HiddenLines(new int[]{40, 42}, List.of(new int[]{10, 12, 10, 10}, new int[]{22, 22, 20, 24}));
    List<int[]> all = split.initial(List.of(new int[]{10, 12, 10, 10}, new int[]{22, 22, 20, 24}), List.of(), 2);
    ReviewTest.check("hides around changes", text(all).equals("[0, 8, 0, 8] [14, 20, 12, 18] [24, 40, 26, 42]"));
    List<int[]> one = split.initial(List.of(new int[]{22, 22, 20, 24}), List.of(), 2);
    ReviewTest.check("hides a change", text(one).equals("[0, 20, 0, 18] [24, 40, 26, 42]") && split.changesInside(one.getFirst(), List.of(new int[]{10, 12, 10, 10})).size() == 1);
    ReviewTest.check("keeps an old line and its change", text(split.initial(List.of(), List.of(new int[]{0, 11}), 2)).equals("[0, 8, 0, 8] [14, 40, 12, 42]"));
    ReviewTest.check("keeps an unchanged old line", text(split.initial(List.of(), List.of(new int[]{0, 30}), 1)).equals("[0, 29, 0, 31] [32, 40, 34, 42]"));
    ReviewTest.check("+10 at the file's start grows from below", Arrays.toString(split.showMore(new int[]{0, 20, 0, 18}, 10)).equals("[0, 8, 0, 8]"));
    ReviewTest.check("+10 at the file's end grows from above", Arrays.toString(split.showMore(new int[]{24, 40, 26, 42}, 10)).equals("[34, 40, 36, 42]"));
    ReviewTest.check("+10 twice as long shows all", split.showMore(new int[]{14, 20, 12, 18}, 10) == null);

    HiddenLines unified = new HiddenLines(new int[]{CODE.size()}, List.of());
    ReviewTest.check("+scope", Arrays.toString(unified.showScope(new int[]{10, 23}, CODE)).equals("[12, 23]"));
    keepsSidesAligned();
    comments();
    noteThreads();
    approvals();
  }

  /** Whatever is pressed, every visible unchanged line must sit beside its counterpart. */
  private static void keepsSidesAligned() {
    Random random = new Random(7);
    boolean aligned = true;
    for (int round = 0; round < 3000 && aligned; round++) {
      List<int[]> changes = new java.util.ArrayList<>();
      int[] old = new int[200], fresh = new int[200];
      int o = 0, n = 0, id = 1;
      while (o < 100 && n < 100) {
        for (int i = 1 + random.nextInt(12); i > 0; i--) old[o++] = fresh[n++] = id++;
        int removed = random.nextInt(4), added = random.nextInt(4);
        if (removed + added == 0) continue;
        changes.add(new int[]{o, o + removed, n, n + added});
        o += removed;
        n += added;
      }
      HiddenLines lines = new HiddenLines(new int[]{o, n}, changes);
      List<int[]> shown = changes.stream().filter(change -> random.nextInt(3) == 0).toList();
      int context = random.nextInt(5);
      List<int[]> strict = lines.initial(shown, List.of(), context);
      for (int[] change : changes) {
        boolean isHidden = strict.stream().anyMatch(range -> range[0] <= change[0] && change[1] <= range[1] && range[2] <= change[2] && change[3] <= range[3]);
        aligned &= isHidden != shown.contains(change);
      }
      aligned &= strict.stream().allMatch(range -> range[2] < range[3]);
      aligned &= visible(old, o, strict, 0).equals(visible(fresh, n, strict, 2));
      // Approving one block hides it without hiding the shown ones around it.
      if (!shown.isEmpty()) {
        int[] approved = shown.get(random.nextInt(shown.size()));
        List<int[]> rest = shown.stream().filter(change -> change != approved).toList();
        List<int[]> after = lines.merge(strict, lines.inside(lines.initial(rest, List.of(), context), lines.visibleAround(approved, strict)));
        aligned &= !lines.changesInside(new int[]{0, o, 0, n}, List.of(approved)).isEmpty() && after.stream().anyMatch(range -> !lines.changesInside(range, List.of(approved)).isEmpty());
        for (int[] change : rest) aligned &= after.stream().allMatch(range -> lines.changesInside(range, List.of(change)).isEmpty());
        aligned &= visible(old, o, after, 0).equals(visible(fresh, n, after, 2));
      }
      List<int[]> hidden = new java.util.ArrayList<>(lines.initial(shown, List.of(new int[]{random.nextInt(2), random.nextInt(Math.min(o, n))}), context));
      for (int press = 0; press < 4 && !hidden.isEmpty(); press++) {
        int index = random.nextInt(hidden.size());
        int[] left = lines.showMore(hidden.get(index), 1 + random.nextInt(10));
        if (left == null) hidden.remove(index);
        else hidden.set(index, left);
      }
      aligned &= visible(old, o, hidden, 0).equals(visible(fresh, n, hidden, 2));
    }
    ReviewTest.check("sides stay aligned", aligned);
  }

  private static List<Integer> visible(int[] lines, int count, List<int[]> hidden, int at) {
    List<Integer> ids = new java.util.ArrayList<>();
    for (int i = 0; i < count; i++) {
      int line = i;
      if (lines[i] != 0 && hidden.stream().noneMatch(range -> range[at] <= line && line < range[at + 1])) ids.add(lines[i]);
    }
    return ids;
  }

  private static void comments() throws Exception {
    Path file = Comments.fileFor(Files.createTempDirectory("comments"), "r");
    ReviewTest.check("no comments yet", Comments.load(file).isEmpty());
    for (String id : new String[]{"a", "b"}) {
      Comments.Event event = new Comments.Event();
      event.type = "comment";
      event.id = id;
      event.text = "Why \"this\"?\nü";
      Comments.append(file, event);
    }
    Files.writeString(file, "{\"type\":\"seen\",\"to\":\"a\"}\n{\"type\":\"reply\",\"to\":\"a\",\"from\":\"Claude\",\"text\":\"Because\"}\n"
        + "{\"type\":\"resolve\",\"to\":\"b\"}\n{\"type\":\"rep", java.nio.file.StandardOpenOption.APPEND);
    List<Comments.Thread> threads = Comments.load(file);
    ReviewTest.check("threads: answered, resolved, half-written line", Comments.shown(threads, List.of()).size() == 1 && !threads.getFirst().isWaiting()
        && threads.getFirst().messages.getFirst().text().endsWith("ü") && threads.getFirst().messages.getLast().from().equals("Claude"));
  }

  private static void noteThreads() throws Exception {
    String note = "{\"file\":\"Source/A.cpp\",\"line\":3,\"code\":\" int A;\",\"text\":\"%s\"}";
    java.util.function.Function<String, List<Review.Note>> review = text -> {
      try {
        return Review.parse("r", "{\"steps\":[{\"title\":\"T\",\"notes\":[" + note.formatted(text) + "," + note.formatted("Other") + "]}]}").notes();
      } catch (java.io.IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    };
    List<Review.Note> notes = review.apply("Why");
    // The same ids come out of noteId in the skill's check.mjs.
    System.out.println("ids " + notes.get(0).id + " " + notes.get(1).id);
    ReviewTest.check("notes on equal lines have their own ids", !notes.get(0).id.equals(notes.get(1).id));
    ReviewTest.check("a note is a thread the AI started", Comments.shown(List.of(), notes).size() == 2
        && !Comments.shown(List.of(), notes).getFirst().isWaiting() && !Comments.shown(List.of(), notes).getFirst().hasUserMessage());

    Path file = Comments.fileFor(Files.createTempDirectory("notes"), "r");
    Comments.append(file, notes.getFirst().asComment());
    Files.writeString(file, "{\"type\":\"reply\",\"to\":\"" + notes.getFirst().id + "\",\"from\":\"user\",\"text\":\"Hm\"}\n", java.nio.file.StandardOpenOption.APPEND);
    List<Comments.Thread> replied = Comments.shown(Comments.load(file), review.apply("Reworded"));
    ReviewTest.check("a reply stays with its reworded note", replied.size() == 2 && replied.getFirst().isWaiting() && replied.getFirst().note.text.equals("Reworded"));
    List<Comments.Thread> orphaned = Comments.shown(Comments.load(file), List.of());
    ReviewTest.check("a conversation outlives its note", orphaned.size() == 1 && orphaned.getFirst().note == null && orphaned.getFirst().messages.getFirst().from().equals(Comments.AI));

    Files.writeString(file, "{\"type\":\"resolve\",\"to\":\"" + notes.getFirst().id + "\",\"text\":\"Why\"}\n", java.nio.file.StandardOpenOption.APPEND);
    ReviewTest.check("a resolved note goes away", Comments.shown(Comments.load(file), notes).size() == 1);
    List<Comments.Thread> back = Comments.shown(Comments.load(file), review.apply("Reworded"));
    ReviewTest.check("a resolved note comes back when it says something else", back.size() == 2 && back.getFirst().messages.size() == 1);
  }

  private static void approvals() throws Exception {
    Path folder = Files.createTempDirectory("approvals");
    String key = Approvals.key("A.cpp", List.of("old"), List.of("new"), "{", "}");
    new Approvals(folder, "C:/x").set(key, true);
    ReviewTest.check("LGTM is remembered for the project", new Approvals(folder, "c:\\X").contains(key) && !new Approvals(folder, "C:/y").contains(key));
    ReviewTest.check("LGTM ends when the code changes", !new Approvals(folder, "C:/x").contains(Approvals.key("A.cpp", List.of("old"), List.of("newer"), "{", "}")));
    new Approvals(folder, "C:/x").set(key, false);
    ReviewTest.check("LGTM can be taken back", !new Approvals(folder, "C:/x").contains(key));
  }

  private static String text(List<int[]> ranges) { return String.join(" ", ranges.stream().map(Arrays::toString).toList()); }
}
