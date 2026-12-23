package dev.aidiffviewer;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.io.FileUtil;

import java.io.IOException;
import java.util.Map;

/** Opens what a link names: <id>, <id>?step=N, or <id>?file=PATH&line=N[&side=old]. */
final class ReviewLinks {
  static void open(String id, Map<String, String> query) throws IOException {
    Review review = Review.load(id);
    Project project = projectFor(review.project);
    if (project == null) throw new IOException("Open " + review.project + " in Rider first");

    ReviewService.Location location = locationOf(review, query);
    ApplicationManager.getApplication().invokeLater(() -> {
      ProjectUtil.focusProjectWindow(project, true);
      ReviewService.get(project).open(review, location);
    });
  }

  static ReviewService.Location locationOf(Review review, Map<String, String> query) throws IOException {
    if (query.get("file") != null)
      return new ReviewService.Location(query.get("file").replace('\\', '/'), number(query, "line"), null, "old".equals(query.get("side")));
    if (query.get("step") == null) return null;
    int step = number(query, "step");
    if (step < 1 || step > review.steps.size()) throw new IOException("Review " + review.id + " has no step " + step);
    var notes = review.steps.get(step - 1).notes;
    return notes.isEmpty() ? null : ReviewService.Location.of(notes.getFirst());
  }

  private static int number(Map<String, String> query, String name) throws IOException {
    try {
      return Integer.parseInt(query.getOrDefault(name, "1"));
    } catch (NumberFormatException e) {
      throw new IOException(name + " is not a number: " + query.get(name));
    }
  }

  private static Project projectFor(String folder) {
    for (Project project : ProjectManager.getInstance().getOpenProjects())
      if (project.getBasePath() != null && FileUtil.pathsEqual(project.getBasePath(), folder)) return project;
    return null;
  }
}
