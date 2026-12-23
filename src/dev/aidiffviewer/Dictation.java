package dev.aidiffviewer;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.ui.EditorTextField;

import javax.swing.SwingUtilities;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Writes what the user says into a text field while they speak, using the recognizer that comes with Windows. */
final class Dictation {
  private static final Logger LOG = Logger.getInstance(Dictation.class);
  private static final String SCRIPT = "listen.ps1";
  /** A recording to listen to instead of the microphone, for tests. */
  private static final String RECORDING_PROPERTY = "ai.diff.viewer.recording";

  private static Dictation running;

  private final EditorTextField field;
  /** Gets what to show next to the button, or null once dictation has ended. */
  private final Consumer<String> onStatus;
  private Process process;
  private RangeMarker phrase;

  static boolean isAvailable() { return SystemInfo.isWindows; }

  Dictation(EditorTextField field, Consumer<String> onStatus) {
    this.field = field;
    this.onStatus = onStatus;
  }

  void toggle() {
    if (process != null) stop();
    else start();
  }

  private void start() {
    if (running != null) running.stop();
    field.requestFocusInWindow();
    try {
      process = new ProcessBuilder(command()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    } catch (IOException e) {
      LOG.warn("Dictation did not start", e);
      onStatus.accept("Voice typing did not start");
      return;
    }
    running = this;
    onStatus.accept("Starting…");
    Process started = process;
    Thread reader = new Thread(() -> read(started), "AI Diff Viewer dictation");
    reader.setDaemon(true);
    reader.start();
  }

  /** Keeps the words heard so far. */
  void stop() {
    if (process == null) return;
    process.destroyForcibly();
    process = null;
    endPhrase();
    if (running == this) running = null;
    onStatus.accept(null);
  }

  private static List<String> command() throws IOException {
    Path script = PathManager.getSystemDir().resolve("ai-diff-viewer").resolve(SCRIPT);
    Files.createDirectories(script.getParent());
    try (InputStream source = Dictation.class.getResourceAsStream("/speech/" + SCRIPT)) {
      Files.copy(source, script, StandardCopyOption.REPLACE_EXISTING);
    }
    List<String> command = new ArrayList<>(List.of(
        Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe").toString(),
        "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.toString(),
        "-RiderPid", String.valueOf(ProcessHandle.current().pid())));
    String recording = System.getProperty(RECORDING_PROPERTY);
    if (recording != null) command.addAll(List.of("-Wav", recording));
    return command;
  }

  private void read(Process source) {
    try (BufferedReader lines = source.inputReader(StandardCharsets.UTF_8)) {
      for (String line; (line = lines.readLine()) != null; ) {
        if (line.isEmpty()) continue;
        String heard = line;
        SwingUtilities.invokeLater(() -> { if (process == source) handle(heard.charAt(0), heard.substring(1)); });
      }
    } catch (IOException e) {
      LOG.debug(e);
    }
    SwingUtilities.invokeLater(() -> { if (process == source) stop(); });
  }

  private void handle(char kind, String text) {
    switch (kind) {
      case '?' -> onStatus.accept("Listening…");
      case '~' -> write(text);
      case '=' -> {
        if (!text.isEmpty()) write(text);
        endPhrase();
      }
      case '!' -> {
        LOG.warn("Dictation stopped: " + text);
        stop();
        onStatus.accept("No microphone: " + text);
      }
      default -> LOG.debug(kind + text);
    }
  }

  /** Replaces the phrase being spoken with the recognizer's newest guess. */
  private void write(String text) {
    Document document = field.getDocument();
    WriteCommandAction.runWriteCommandAction(field.getProject(), () -> {
      if (phrase == null || !phrase.isValid()) phrase = startPhrase(document);
      int start = phrase.getStartOffset();
      boolean needsSpace = start > 0 && !Character.isWhitespace(document.getCharsSequence().charAt(start - 1));
      String written = needsSpace ? " " + text : text;
      document.replaceString(start, phrase.getEndOffset(), written);
      Editor editor = field.getEditor();
      if (editor != null) editor.getCaretModel().moveToOffset(phrase.getEndOffset());
    });
  }

  private RangeMarker startPhrase(Document document) {
    Editor editor = field.getEditor();
    int offset = editor == null ? document.getTextLength() : editor.getCaretModel().getOffset();
    RangeMarker marker = document.createRangeMarker(offset, offset);
    marker.setGreedyToRight(true);
    return marker;
  }

  private void endPhrase() {
    if (phrase != null) phrase.dispose();
    phrase = null;
  }
}
