package dev.aidiffviewer;

import com.intellij.ide.impl.ProjectUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;

import java.io.IOException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Map;

/** Opens what a link names: <id>, <id>?step=N, <id>?iteration=N, or <id>?file=PATH&line=N[&side=old]. */
final class ReviewLinks {
  static void open(String id, Map<String, String> query) throws IOException {
    Review review = Review.load(id);
    Project project = projectFor(review);
    if (project == null) throw new IOException("Open " + review.project + " in " + App.name() + " first");

    ReviewService.Location location = locationOf(review, query);
    int iteration = query.get("iteration") == null || location != null ? 0 : number(query, "iteration");
    ApplicationManager.getApplication().invokeLater(() -> {
      ProjectUtil.focusProjectWindow(project, true);
      ReviewService.get(project).open(review, location, iteration);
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

  private static Project projectFor(Review review) {
    return Arrays.stream(ProjectManager.getInstance().getOpenProjects()).filter(project -> review.distanceFrom(project.getBasePath()) >= 0)
        .min(Comparator.comparingInt(project -> review.distanceFrom(project.getBasePath()))).orElse(null);
  }
}
