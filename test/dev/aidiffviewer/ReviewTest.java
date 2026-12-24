package dev.aidiffviewer;

import com.intellij.openapi.editor.impl.DocumentImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Plain checks for what runs without an IDE; test.ps1 runs it. */
public final class ReviewTest {
  private static int failures;

  public static void main(String[] args) throws Exception {
    Review review = Review.parse("r", """
        {"title":"T","project":"C:/x","steps":[
          {"title":"One","notes":[{"file":"B.cpp","line":2,"text":"b"},{"file":"Dir\\\\A.cpp","line":1,"side":"old","text":"a"}]},
          {"title":"Empty"},
          {"title":"Two","notes":[{"file":"b.cpp","line":9,"text":"b2"}]}]}""");
    check("base defaults to HEAD", review.base.equals("HEAD") && review.head == null);
    check("files keep step order", review.orderedFiles().toString().equals("[b.cpp, dir/a.cpp]"));
    check("notes from every step", review.notesFor("B.cpp").size() == 2 && review.notesFor("B.cpp").get(1).step == 3);
    check("old side", review.notesFor("Dir/A.cpp").getFirst().isOld());
    check("step link", ReviewLinks.locationOf(review, Map.of("step", "3")).line() == 9);
    check("step without notes", ReviewLinks.locationOf(review, Map.of("step", "2")) == null);
    check("line link", ReviewLinks.locationOf(review, Map.of("file", "x\\y.h", "line", "7")).equals(new ReviewService.Location("x/y.h", 7, null, false)));
    fails("step out of range", () -> ReviewLinks.locationOf(review, Map.of("step", "4")));
    fails("line not a number", () -> ReviewLinks.locationOf(review, Map.of("file", "x", "line", "z")));
    fails("path in id", () -> Review.fileFor("../settings"));
    fails("option as base", () -> Review.parse("r", "{\"base\":\"--output=x\"}"));
    fails("broken JSON", () -> Review.parse("r", "{"));

    Path folder = Files.createTempDirectory("reviews");
    String empty = Review.fingerprint(folder);
    Files.writeString(folder.resolve("old.json"), "{\"title\":\"Old\",\"project\":\"C:/x\"}");
    Files.writeString(folder.resolve("new.json"), "{\"title\":\"New\",\"project\":\"C:/x\"}");
    Files.writeString(folder.resolve("other.json"), "{\"title\":\"Other\",\"project\":\"C:/y\"}");
    folder.resolve("old.json").toFile().setLastModified(1000);
    check("saved reviews, this project only, newest first",
        Review.saved(folder, "C:/x").stream().map(saved -> saved.id).toList().toString().equals("[new, old]"));
    check("fingerprint sees new files", !empty.equals(Review.fingerprint(folder)));
    Review repo = Review.parse("r", "{\"project\":\"C:/work/repo/\",\"steps\":[]}");
    check("review of the repository around, in or above the open project", repo.distanceFrom("C:/work/repo") == 0 && repo.distanceFrom("C:/work/repo/web/app") == 2 && repo.distanceFrom("C:/work") == 1);
    check("review of another repository", repo.distanceFrom("C:/work/repo2") < 0 && repo.distanceFrom(null) < 0);
    App.record(folder.resolve("apps"), "web-storm", "WebStorm", "C:/a", 1);
    App.record(folder.resolve("apps"), "web-storm", "WebStorm", "C:/b", 2);
    String app = Files.readString(folder.resolve("apps/web-storm.json"));
    check("app is noted with its link and projects", app.contains("jetbrains://web-storm/ai-diff-viewer/") && app.contains("\"C:/a\": 1") && app.contains("\"C:/b\": 2"));
    check("no folder means no reviews", Review.saved(folder.resolve("none"), "C:/x").isEmpty());

    var document = new DocumentImpl("a\nfoo();\nb\nc\nfoo();\n");
    check("exact line", Review.resolveLine(document, 2, "foo();") == 1);
    check("moved line finds nearest", Review.resolveLine(document, 4, "foo();") == 4);
    check("missing text keeps line", Review.resolveLine(document, 3, "gone") == 2);
    check("past the end clamps", Review.resolveLine(document, 99, null) == 5);

    check("markup escapes", Markup.toHtml("a `x<y>` **b**").contains("<code>x&lt;y&gt;</code> <b>b</b>"));
    check("markup unmatched tick", Markup.toHtml("a ` b").contains("a ` b"));
    check("markup keeps bold out of code", Markup.toHtml("`a**b**`").contains("<code>a**b**</code>"));
    String fenced = Markup.toHtml("Try:\n```cpp\nif (a<b)\n\n  **x**;\n```\nDone");
    check("markup fence", fenced.contains(">if (a&lt;b)<br><br>&nbsp;&nbsp;**x**;</div>") && fenced.endsWith("Done</p>"));
    check("markup preview", Markup.preview("\n```cpp\n## **Yes**, see [`Run`](src/a.cpp:3)\nmore").equals("Yes, see Run"));
    check("markup italics", Markup.toHtml("*so* in *.cpp and *.h, a * b").contains("<i>so</i> in *.cpp and *.h, a * b"));
    check("markup lists", Markup.toHtml("## Why\n1. one\n2. two\n  * sub").contains("<b>Why</b></p><p style='margin:0 0 4px 0'>1. one<br>2. two<br>&nbsp;&nbsp;&bull; sub</p>"));
    LinesTest.run();
    System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
    System.exit(failures == 0 ? 0 : 1);
  }

  private interface Body { void run() throws IOException; }

  private static void fails(String name, Body body) {
    try { body.run(); check(name, false); } catch (IOException e) { check(name, true); }
  }

  static void check(String name, boolean passed) {
    if (!passed) failures++;
    System.out.println((passed ? "ok    " : "FAIL  ") + name);
  }
}
