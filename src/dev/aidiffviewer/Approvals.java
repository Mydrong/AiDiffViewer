package dev.aidiffviewer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The blocks marked LGTM in a project, known by their code, so they stay approved in later reviews until it changes. */
final class Approvals {
  private final Path file;
  private final Set<String> approved = new HashSet<>();

  /** Each line of the file approves (+) or takes back (-) one block. */
  Approvals(Path folder, String project) throws IOException {
    file = folder.resolve("approved").resolve(hash(project.replace('\\', '/').toLowerCase()).substring(0, 16) + ".txt");
    if (!Files.isRegularFile(file)) return;
    for (String line : Files.readAllLines(file)) {
      if (line.startsWith("+")) approved.add(line.substring(1));
      else if (line.startsWith("-")) approved.remove(line.substring(1));
    }
  }

  /** The lines around the block tell two equal edits in one file apart. */
  static String key(String path, List<String> oldLines, List<String> newLines, String lineAbove, String lineBelow) {
    return hash(String.join("\0", path.toLowerCase(), String.join("\n", oldLines), String.join("\n", newLines), lineAbove.strip(), lineBelow.strip()));
  }

  boolean contains(String key) { return approved.contains(key); }

  void set(String key, boolean isApproved) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, (isApproved ? "+" : "-") + key + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    if (isApproved) approved.add(key);
    else approved.remove(key);
  }

  static String hash(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
