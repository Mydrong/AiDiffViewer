package dev.aidiffviewer;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Sends comments that no AI picked up to the chat that made the review, through the skill's comments.mjs. */
final class Push {
  /** What ~/.ai-diff-viewer/chats/<id>.json holds. Field names are the JSON contract with the skill's chat.mjs. */
  static final class Chat {
    String app;
    String node;
    String script;
  }

  enum Outcome { SENT, OPEN_BUT_NOT_LISTENING, FAILED }

  record Result(Outcome outcome, String message) {}

  private static final Logger LOG = Logger.getInstance(Push.class);
  /** Its exit code for a chat that is open without waiting for comments. */
  private static final int NOT_LISTENING = 4;

  private Push() {}

  /** Exists while the user has sending turned off, which the skill's scripts also go by. */
  private static Path offFile(Path folder) { return folder.resolve("push-off"); }

  static boolean isOn(Path folder) { return !Files.exists(offFile(folder)); }

  static void setOn(Path folder, boolean isOn) throws IOException {
    Files.createDirectories(folder);
    if (isOn) Files.deleteIfExists(offFile(folder));
    else Files.writeString(offFile(folder), "");
  }

  static Path fileFor(Path folder, String reviewId) { return folder.resolve("chats").resolve(reviewId + ".json"); }

  /** The chat that made the review or last listened to it. Null when its AI does not say which chat that is. */
  static Chat chatOf(Path folder, String reviewId) {
    Path file = fileFor(folder, reviewId);
    if (!Files.isRegularFile(file)) return null;
    try {
      return new Gson().fromJson(Files.readString(file), Chat.class);
    } catch (IOException | JsonParseException e) {
      LOG.warn("The chat of " + reviewId + " did not load", e);
      return null;
    }
  }

  /** Calls back on the UI thread once the AI has answered, which can take minutes. */
  static void start(Chat chat, String reviewId, Consumer<Result> onEnd) {
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      Result result = run(chat, reviewId);
      ApplicationManager.getApplication().invokeLater(() -> onEnd.accept(result));
    });
  }

  private static Result run(Chat chat, String reviewId) {
    try {
      Process process = new ProcessBuilder(chat.node, chat.script, "push", reviewId).redirectErrorStream(true).start();
      process.getOutputStream().close();
      String said = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
      int code = process.waitFor();
      if (code != 0) LOG.info("Push of " + reviewId + " ended with " + code + ": " + said);
      return new Result(code == 0 ? Outcome.SENT : code == NOT_LISTENING ? Outcome.OPEN_BUT_NOT_LISTENING : Outcome.FAILED, said);
    } catch (IOException e) {
      LOG.warn("Push of " + reviewId + " did not start", e);
      return new Result(Outcome.FAILED, e.getMessage());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Result(Outcome.FAILED, "Interrupted");
    }
  }
}
