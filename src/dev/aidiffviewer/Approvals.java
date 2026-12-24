package dev.aidiffviewer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** The blocks marked LGTM in a project, known by their code, so they stay approved in later reviews until it changes. */
final class Approvals extends SavedSet {
  Approvals(Path folder, String project) throws IOException {
    super(folder.resolve("approved").resolve(hash(project.replace('\\', '/').toLowerCase()).substring(0, 16) + ".txt"));
  }

  /** The lines around the block tell two equal edits in one file apart. */
  static String key(String path, List<String> oldLines, List<String> newLines, String lineAbove, String lineBelow) {
    return hash(String.join("\0", path.toLowerCase(), String.join("\n", oldLines), String.join("\n", newLines), lineAbove.strip(), lineBelow.strip()));
  }

  static String hash(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
