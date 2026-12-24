package dev.aidiffviewer;

import com.google.gson.GsonBuilder;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** The JetBrains app this runs in. Notes the projects opened in it, so that the skill can make links to the right app. */
public final class App implements ProjectActivity {
  /** What ~/.ai-diff-viewer/apps/<app>.json holds. Field names are the JSON contract with the skill's check.mjs. */
  static final class Entry {
    String name;
    String link;
    /** When each project was last opened. */
    Map<String, Long> projects = new TreeMap<>();
  }

  private static final int MAX_PROJECTS = 100;
  /** The apps that jetbrains:// links call something else than their launcher, as in the platform's own CopyTBXReferenceAction. */
  private static final Map<String, String> LINK_NAMES = Map.of("PS", "php-storm", "WS", "web-storm", "DB", "dbe");

  static String name() { return ApplicationNamesInfo.getInstance().getFullProductName(); }

  @Override
  public Object execute(Project project, Continuation<? super Unit> continuation) {
    String launcher = ApplicationNamesInfo.getInstance().getScriptName().toLowerCase(Locale.ROOT);
    String linkName = LINK_NAMES.getOrDefault(ApplicationInfo.getInstance().getBuild().getProductCode(), launcher);
    try {
      if (project.getBasePath() != null) record(Review.FOLDER.resolve("apps"), linkName, name(), project.getBasePath(), System.currentTimeMillis());
    } catch (IOException e) {
      Logger.getInstance(App.class).warn("Links to this app may not work", e);
    }
    return Unit.INSTANCE;
  }

  static synchronized void record(Path folder, String linkName, String name, String project, long time) throws IOException {
    Path file = folder.resolve(linkName + ".json");
    Entry entry = null;
    try {
      if (Files.isRegularFile(file)) entry = new GsonBuilder().create().fromJson(Files.readString(file), Entry.class);
    } catch (RuntimeException e) {
      Logger.getInstance(App.class).info("Starting " + file + " over: " + e.getMessage());
    }
    if (entry == null || entry.projects == null) entry = new Entry();
    entry.name = name;
    entry.link = "jetbrains://" + linkName + "/ai-diff-viewer/";
    entry.projects.put(project, time);
    while (entry.projects.size() > MAX_PROJECTS)
      entry.projects.remove(entry.projects.entrySet().stream().min(Map.Entry.comparingByValue()).orElseThrow().getKey());
    Files.createDirectories(folder);
    Path written = Files.createTempFile(folder, linkName, ".tmp");
    Files.writeString(written, new GsonBuilder().setPrettyPrinting().create().toJson(entry));
    Files.move(written, file, StandardCopyOption.REPLACE_EXISTING);
  }
}
