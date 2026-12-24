package dev.aidiffviewer;

import com.google.gson.Gson;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** The review file an AI writes to ~/.ai-diff-viewer/<id>.json. Field names are the JSON contract. */
public final class Review {
  public static final class Note {
    /** Ties the conversation under the note to it. Worked out from the line's text unless the AI gives one to keep across an edit. */
    public String id;
    public String file = "";
    /** 1-based line in the new version, or in the old version when side is "old". */
    public int line = 1;
    public String side = "new";
    /** Text of that line, used to find it again after later edits. */
    public String code;
    public String text = "";
    transient int step;
    transient String title = "";

    boolean isOld() { return "old".equals(side); }

    /** The note as the first message of a thread. */
    Comments.Event asComment() {
      Comments.Event event = new Comments.Event();
      event.type = "comment";
      event.id = id;
      event.from = Comments.AI;
      event.file = file;
      event.line = line;
      event.side = isOld() ? "old" : "new";
      event.code = code;
      event.text = text;
      return event;
    }
  }

  public static final class Step {
    public String title = "";
    public String summary = "";
    public List<Note> notes = new ArrayList<>();
  }

  /** Code that is the same as before in another place. */
  public static final class Move {
    /** Its first line in the old version. */
    public Note from = new Note();
    /** Its first line in the new version. */
    public Note to = new Note();
  }

  public String id;
  public String title = "";
  public String project = "";
  public String base = "HEAD";
  /** Null compares with the files on disk. */
  public String head;
  public String overview = "";
  public List<Step> steps = new ArrayList<>();
  /** Changes not worth reading, found by file and line like a note. They stay collapsed. */
  public List<Note> hide = new ArrayList<>();
  public List<Move> moves = new ArrayList<>();
  transient long modified;
  /** The state of the file this was read from. */
  transient String stamp = "";

  /** The variable gives tests a folder of their own; the skill's scripts read it too. */
  static final Path FOLDER = System.getenv("AI_DIFF_VIEWER_HOME") != null ? Path.of(System.getenv("AI_DIFF_VIEWER_HOME"))
      : Path.of(System.getProperty("user.home"), ".ai-diff-viewer");

  private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,80}");
  private static final Pattern REVISION = Pattern.compile("[A-Za-z0-9_./~^@{}][A-Za-z0-9_./~^@{}-]*");

  static Path fileFor(String id) throws IOException {
    if (id == null || !ID.matcher(id).matches()) throw new IOException("Not a review id: " + id);
    return FOLDER.resolve(id + ".json");
  }

  static Review load(String id) throws IOException {
    Path path = fileFor(id);
    if (!Files.isRegularFile(path)) throw new IOException("No review at " + path);
    return load(id, path);
  }

  private static Review load(String id, Path path) throws IOException {
    String stamp = stampOf(path);
    Review review = parse(id, Files.readString(path));
    review.stamp = stamp;
    return review;
  }

  /** Changes whenever the file is written. */
  static String stampOf(Path file) { return file.toFile().lastModified() + "/" + file.toFile().length(); }

  /** The project's saved reviews, newest first. A file that does not parse is logged and left out. */
  static List<Review> saved(Path folder, String project) {
    List<Review> found = new ArrayList<>();
    for (Path path : files(folder)) {
      try {
        String name = path.getFileName().toString();
        Review review = load(name.substring(0, name.length() - ".json".length()), path);
        review.modified = Files.getLastModifiedTime(path).toMillis();
        if (review.distanceFrom(project) >= 0) found.add(review);
      } catch (IOException e) {
        Logger.getInstance(Review.class).warn("Skipped " + path, e);
      }
    }
    found.sort(Comparator.comparingLong((Review review) -> review.modified).reversed());
    return found;
  }

  /** How many folders apart the review's repository and an open project are; -1 when neither is inside the other. */
  int distanceFrom(String openProject) {
    if (openProject == null) return -1;
    try {
      Path here = Path.of(project).normalize(), there = Path.of(openProject).normalize();
      return here.startsWith(there) || there.startsWith(here) ? Math.abs(here.getNameCount() - there.getNameCount()) : -1;
    } catch (InvalidPathException e) {
      return -1;
    }
  }

  /** Changes whenever a review file is added, removed or edited. */
  static String fingerprint(Path folder) {
    StringBuilder result = new StringBuilder();
    for (Path path : files(folder)) result.append(path.getFileName()).append(path.toFile().lastModified()).append('|');
    return result.toString();
  }

  private static List<Path> files(Path folder) {
    if (!Files.isDirectory(folder)) return List.of();
    try (var paths = Files.list(folder)) {
      return paths.filter(path -> path.toString().endsWith(".json")).sorted().toList();
    } catch (IOException e) {
      return List.of();
    }
  }

  static Review parse(String id, String json) throws IOException {
    Review review;
    try {
      review = new Gson().fromJson(json, Review.class);
    } catch (RuntimeException e) {
      throw new IOException("Review " + id + " is not valid JSON: " + e.getMessage(), e);
    }
    if (review == null || review.steps == null) throw new IOException("Review " + id + " has no steps");
    if (!REVISION.matcher(review.base).matches() || review.head != null && !REVISION.matcher(review.head).matches())
      throw new IOException("Review " + id + " has an invalid base or head");
    review.id = id;
    review.hide.forEach(note -> note.file = note.file.replace('\\', '/'));
    for (Move move : review.moves) {
      move.from.side = "old";
      move.from.file = move.from.file.replace('\\', '/');
      move.to.file = move.to.file.replace('\\', '/');
    }
    for (int i = 0; i < review.steps.size(); i++) {
      for (Note note : review.steps.get(i).notes) {
        note.file = note.file.replace('\\', '/');
        note.step = i + 1;
        note.title = review.steps.get(i).title;
        if (note.id == null) note.id = idFor(note, review.notes());
      }
    }
    return review;
  }

  /** Has to match noteId in the skill's check.mjs. */
  private static String idFor(Note note, List<Note> all) {
    String key = keyOf(note);
    long sameBefore = all.subList(0, all.indexOf(note)).stream().filter(other -> keyOf(other).equals(key)).count();
    return "n" + Approvals.hash(key + "\0" + sameBefore).substring(0, 10);
  }

  private static String keyOf(Note note) {
    String code = note.code == null || note.code.isBlank() ? "line " + note.line : note.code.strip();
    return String.join("\0", note.file.replace('\\', '/').toLowerCase(Locale.ROOT), note.isOld() ? "old" : "new", code);
  }

  List<Note> notes() { return steps.stream().flatMap(step -> step.notes.stream()).toList(); }

  List<Note> notesFor(String file) {
    return notes().stream().filter(note -> note.file.equalsIgnoreCase(file)).toList();
  }

  /** Files in the order the steps first mention them. */
  List<String> orderedFiles() {
    return notes().stream().map(note -> note.file.toLowerCase()).distinct().toList();
  }

  /** 0-based line the note belongs on now: the nearest line still holding its text, else its recorded line. */
  static int resolveLine(Document document, int line, String code) {
    int last = Math.max(0, document.getLineCount() - 1);
    int wanted = Math.min(Math.max(0, line - 1), last);
    if (code == null || code.isBlank()) return wanted;
    String text = code.strip();
    for (int distance = 0; distance <= last; distance++) {
      if (wanted - distance >= 0 && lineText(document, wanted - distance).contains(text)) return wanted - distance;
      if (wanted + distance <= last && lineText(document, wanted + distance).contains(text)) return wanted + distance;
    }
    return wanted;
  }

  static String lineText(Document document, int line) {
    return document.getText(new TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line)));
  }
}
