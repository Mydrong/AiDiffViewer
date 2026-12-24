package dev.aidiffviewer;

import com.intellij.openapi.application.JBProtocolCommand;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;

/** Answers jetbrains://<app>/ai-diff-viewer/<id>, which starts the app when it is closed. */
public final class ReviewProtocolCommand extends JBProtocolCommand {
  public ReviewProtocolCommand() { super("ai-diff-viewer"); }

  @Override
  public Future<String> perform(String target, Map<String, String> parameters, String fragment) {
    try {
      ReviewLinks.open(target, parameters);
      return CompletableFuture.completedFuture(null);
    } catch (Exception e) {
      return CompletableFuture.completedFuture(e.getMessage());
    }
  }
}
