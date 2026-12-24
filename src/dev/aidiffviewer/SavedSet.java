package dev.aidiffviewer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Keys kept in a file, where each line adds (+) or removes (-) one. */
class SavedSet {
  private final Path file;
  private final Set<String> keys = new HashSet<>();

  SavedSet(Path file) throws IOException {
    this.file = file;
    if (!Files.isRegularFile(file)) return;
    for (String line : Files.readAllLines(file)) {
      if (line.startsWith("+")) keys.add(line.substring(1));
      else if (line.startsWith("-")) keys.remove(line.substring(1));
    }
  }

  boolean contains(String key) { return keys.contains(key); }

  void set(String key, boolean isIn) throws IOException { set(List.of(key), isIn); }

  void set(List<String> changed, boolean isIn) throws IOException {
    StringBuilder lines = new StringBuilder();
    for (String key : changed) if (isIn != keys.contains(key)) lines.append(isIn ? '+' : '-').append(key).append('\n');
    Files.createDirectories(file.getParent());
    Files.writeString(file, lines, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    if (isIn) keys.addAll(changed);
    else changed.forEach(keys::remove);
  }
}
