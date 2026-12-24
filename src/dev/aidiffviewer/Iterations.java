package dev.aidiffviewer;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.io.FileUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** The rounds of a review. The skill's check.mjs saves the files each one changed, before and after, in folders of their own. */
final class Iterations {
  static final class Iteration {
    String summary = "";
    long time;
    transient int number;
    transient Path folder;
    /** What it changed, from the top of the repository. */
    transient List<String> files = List.of();

    /** Null when the file did not exist. */
    Path before(String file) { return existing(folder.resolve("old").resolve(file)); }

    Path after(String file) { return existing(folder.resolve("new").resolve(file)); }

    private static Path existing(Path path) { return Files.isRegularFile(path) ? path : null; }
  }

  static Path folderFor(Path folder, String reviewId) { return folder.resolve("iterations").resolve(reviewId); }

  /** Changes whenever a round is saved. */
  static String fingerprint(Path folder) {
    StringBuilder result = new StringBuilder();
    for (int number : numbers(folder)) result.append(number).append('|');
    return result.toString();
  }

  static List<Iteration> load(Path folder) {
    List<Iteration> result = new ArrayList<>();
    for (int number : numbers(folder)) {
      Path path = folder.resolve(String.valueOf(number));
      try {
        Iteration iteration = new Gson().fromJson(Files.readString(path.resolve("iteration.json")), Iteration.class);
        iteration.number = number;
        iteration.folder = path;
        var files = new TreeSet<String>();
        for (String side : List.of("old", "new")) files.addAll(filesIn(path.resolve(side)));
        iteration.files = List.copyOf(files);
        result.add(iteration);
      } catch (IOException | JsonSyntaxException e) {
        Logger.getInstance(Iterations.class).warn("Skipped " + path, e);
      }
    }
    return result;
  }

  /** The skill writes iteration.json last, so a folder without it is not finished. */
  private static List<Integer> numbers(Path folder) {
    if (!Files.isDirectory(folder)) return List.of();
    try (var paths = Files.list(folder)) {
      return paths.filter(path -> path.getFileName().toString().matches("\\d{1,6}") && Files.isRegularFile(path.resolve("iteration.json")))
          .map(path -> Integer.parseInt(path.getFileName().toString())).sorted().toList();
    } catch (IOException e) {
      return List.of();
    }
  }

  private static List<String> filesIn(Path folder) throws IOException {
    if (!Files.isDirectory(folder)) return List.of();
    try (var paths = Files.walk(folder)) {
      return paths.filter(Files::isRegularFile).map(path -> folder.relativize(path).toString().replace('\\', '/')).toList();
    }
  }

  static void delete(Path folder) throws IOException { FileUtil.delete(folder); }
}
