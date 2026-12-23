package dev.aidiffviewer;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The user's comments and the AI's answers, one event per line so that Rider and the AI can both append safely. */
final class Comments {
  static final String USER = "user";
  static final String AI = "AI";

  /** A line of the file. Field names are the JSON contract with the skill's comments.mjs. */
  static final class Event {
    String type;
    String id;
    String to;
    String from;
    String file;
    int line;
    String side;
    String code;
    String text;
    long time;
    /** What a reply being typed answers, written first when it is a note nobody replied to yet. */
    transient Event start;
  }

  record Message(String from, String text) {}

  static final class Thread {
    final Event start;
    final List<Message> messages = new ArrayList<>();
    /** The note this thread is about, as the review has it now. Null for one the user started. */
    Review.Note note;
    boolean isSeen;
    boolean isResolved;
    /** What the note said when it was resolved. */
    String resolvedText;
    long lastTime;

    Thread(Event start) {
      this.start = start;
      lastTime = start.time;
      messages.add(new Message(start.from == null ? USER : start.from, start.text));
    }

    String id() { return start.id; }

    ReviewService.Location location() {
      if (note != null) return ReviewService.Location.of(note);
      return new ReviewService.Location(start.file, start.line, start.code, "old".equals(start.side));
    }

    boolean hasUserMessage() { return messages.stream().anyMatch(message -> message.from().equals(USER)); }

    boolean isWaiting() { return messages.getLast().from().equals(USER); }

    /** Changes whenever the thread looks different. */
    String state() { return messages.size() + "/" + isSeen + (note == null ? "" : "/" + note.step + note.title + "/" + note.text); }
  }

  static Path fileFor(Path folder, String reviewId) { return folder.resolve("comments").resolve(reviewId + ".jsonl"); }

  /** Every thread, oldest first. A line that does not parse is skipped, as one still being written. */
  static List<Thread> load(Path file) throws IOException {
    if (!Files.isRegularFile(file)) return List.of();
    Map<String, Thread> threads = new LinkedHashMap<>();
    for (String json : Files.readAllLines(file)) {
      Event event;
      try {
        event = new Gson().fromJson(json, Event.class);
      } catch (JsonSyntaxException e) {
        continue;
      }
      if (event == null || event.type == null) continue;
      if (event.type.equals("comment")) threads.put(event.id, new Thread(event));
      Thread thread = threads.get(event.to);
      if (thread == null) continue;
      switch (event.type) {
        case "reply" -> {
          thread.messages.add(new Message(event.from, event.text));
          thread.isSeen = false;
          thread.lastTime = event.time;
        }
        case "seen" -> thread.isSeen = true;
        case "resolve" -> {
          thread.isResolved = true;
          thread.resolvedText = event.text;
        }
        default -> { }
      }
    }
    return List.copyOf(threads.values());
  }

  /** The threads to show: one for each note, then the user's own. A resolved note comes back once it says something else. */
  static List<Thread> shown(List<Thread> written, List<Review.Note> notes) {
    Map<String, Thread> others = new LinkedHashMap<>();
    for (Thread thread : written) others.put(thread.id(), thread);
    List<Thread> shown = new ArrayList<>();
    for (Review.Note note : notes) {
      Thread thread = others.remove(note.id);
      if (thread != null && thread.isResolved && note.text.equals(thread.resolvedText)) continue;
      if (thread == null || thread.isResolved) thread = new Thread(note.asComment());
      thread.note = note;
      shown.add(thread);
    }
    for (Thread thread : others.values()) {
      thread.note = null;
      if (!thread.isResolved) shown.add(thread);
    }
    return shown;
  }

  static void append(Path file, Event event) throws IOException {
    event.time = System.currentTimeMillis();
    Files.createDirectories(file.getParent());
    Files.writeString(file, new Gson().toJson(event) + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }
}
