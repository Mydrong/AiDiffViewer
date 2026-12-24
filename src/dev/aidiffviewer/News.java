package dev.aidiffviewer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** What the AI did in a review, and which of it the user has seen. */
final class News {
  /** An answer to the user, or a round when the thread is null. */
  record Item(String key, long time, Comments.Thread thread, Iterations.Iteration iteration) {}

  /** A round with the answers that led to it, or one answer that no round followed. */
  record Entry(Item item, List<Item> answers) {
    List<Item> all() {
      List<Item> all = new ArrayList<>(answers);
      all.add(item);
      return all;
    }
  }

  private final Path file;
  private final Set<String> seen = new HashSet<>();
  private long seenUntil;

  /** Each line of the file is the key of something seen, or a time before which everything was. */
  News(Path file) throws IOException {
    this.file = file;
    if (!Files.isRegularFile(file)) {
      // What was there before the review was first opened is not news.
      seeAll();
      return;
    }
    for (String line : Files.readAllLines(file)) {
      if (line.startsWith("until ")) seenUntil = Long.parseLong(line.substring("until ".length()));
      else seen.add(line);
    }
  }

  static Path fileFor(Path folder, String reviewId) { return folder.resolve("seen").resolve(reviewId + ".txt"); }

  /** Newest first. */
  static List<Entry> entries(List<Comments.Thread> threads, List<Iterations.Iteration> iterations) {
    List<Item> answers = threads.stream().filter(thread -> thread.messages.size() > 1 && !thread.isWaiting())
        .map(thread -> new Item(thread.id() + "@" + thread.lastTime, thread.lastTime, thread, null))
        .sorted(Comparator.comparingLong(Item::time)).toList();
    List<Entry> entries = new ArrayList<>();
    long before = 0;
    for (Iterations.Iteration iteration : iterations) {
      long start = before, end = iteration.time;
      List<Item> led = answers.stream().filter(answer -> start < answer.time && answer.time <= end).toList();
      // The first one is the review itself.
      if (iteration.number > 1) entries.add(new Entry(itemOf(iteration), led));
      else led.forEach(answer -> entries.add(new Entry(answer, List.of())));
      before = end;
    }
    long last = before;
    answers.stream().filter(answer -> answer.time > last).forEach(answer -> entries.add(new Entry(answer, List.of())));
    entries.sort(Comparator.comparingLong((Entry entry) -> entry.item.time).reversed());
    return entries;
  }

  static Item itemOf(Iterations.Iteration iteration) { return new Item("iteration " + iteration.number, iteration.time, null, iteration); }

  boolean isNew(Item item) { return item.time > seenUntil && !seen.contains(item.key); }

  void see(Item item) throws IOException {
    if (isNew(item)) write(item.key);
    seen.add(item.key);
  }

  void seeAll() throws IOException {
    seenUntil = System.currentTimeMillis();
    write("until " + seenUntil);
  }

  private void write(String line) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  }
}
