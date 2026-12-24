package dev.aidiffviewer;

import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.combined.CombinedBlockProducer;
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessor;
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessorImpl;
import com.intellij.diff.tools.combined.CombinedDiffKeysKt;
import com.intellij.diff.tools.combined.CombinedDiffManager;
import com.intellij.diff.tools.combined.CombinedDiffViewer;
import com.intellij.diff.tools.combined.CombinedDiffVirtualFile;
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;

import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.util.List;

/** The review's diff tab. Its own place keeps its view settings apart from the app's other diffs. */
final class ReviewDiffFile extends CombinedDiffVirtualFile {
  private static final String PLACE = "AiDiffViewer";
  private static final String DEFAULTS_SET = "ai.diff.viewer.defaults.set";

  private static final int DECORATE_MS = 30;

  private List<CombinedBlockProducer> blocks;
  private String title;
  private CombinedDiffComponentProcessor shown;

  ReviewDiffFile(Review review, List<CombinedBlockProducer> blocks) {
    super("Review: " + review.title, "ai-diff-viewer/" + review.id);
    this.blocks = blocks;
    title = review.title;
  }

  /** The base class asks before the title is set. */
  @Override
  public String getName() { return title == null ? super.getName() : "Review: " + title; }

  /** True when the tab has to be told its new name. */
  boolean setTitle(String title) {
    boolean isNew = !title.equals(this.title);
    this.title = title;
    return isNew;
  }

  /** Replaces the files shown. The app makes a new viewer for them. */
  void setBlocks(List<CombinedBlockProducer> blocks) {
    this.blocks = blocks;
    if (isShown()) shown.setBlocks(blocks);
  }

  boolean isShown() { return shown != null && !shown.getDisposable().isDisposed(); }

  /** True once this file's notes are in place. */
  boolean isReady(CombinedBlockId id) {
    if (!(shown instanceof CombinedDiffComponentProcessorImpl processor)) return false;
    DiffRequest request = processor.getModel().getLoadedRequest(id);
    return request != null && request.getUserData(ReviewDiffExtension.NOTES_READY) != null;
  }

  @Override
  public CombinedDiffComponentProcessor createViewer(Project project) {
    collapseUnchangedOnFirstUse();
    var processor = CombinedDiffManager.Companion.getInstance(project).createProcessor(PLACE, List.of(), List.of());
    ReviewService service = ReviewService.get(project);
    // The app fills its bar as soon as it has files.
    DiffBar bar = new DiffBar(service, processor.getContext(), processor.getComponent(), processor.getDisposable());
    BottomScrollBars scrollBars = new BottomScrollBars();
    processor.getComponent().add(scrollBars, BorderLayout.SOUTH);
    processor.setBlocks(blocks);
    shown = processor;
    // The app fills the viewer a little later, makes a new one when switching to unified, and announces neither.
    Timer decorate = new Timer(DECORATE_MS, null);
    decorate.addActionListener(event -> {
      if (processor.getDisposable().isDisposed()) decorate.stop();
      else if (viewer() != null) {
        Headers.decorate(viewer());
        bar.addBell();
        scrollBars.update(viewer(), blocks.stream().map(CombinedBlockProducer::getId).toList());
        scrollByLines(viewer());
      }
    });
    decorate.start();
    return new ReviewProcessor(processor, service, this);
  }

  /** Back and Forward go to places in a review whatever the app is set to do for other diffs. */
  @Override
  public boolean isIncludedInDocumentHistory(Project project) { return true; }

  /** As far per wheel notch as a normal editor tab. The app would go by the smaller UI font. */
  private static void scrollByLines(CombinedDiffViewer viewer) {
    for (Editor editor : viewer.getEditors$intellij_platform_diff_impl()) {
      if (!(SwingUtilities.getAncestorOfClass(JScrollPane.class, editor.getComponent()) instanceof JScrollPane pane)) continue;
      pane.getVerticalScrollBar().setUnitIncrement(editor.getLineHeight());
      return;
    }
  }

  /** Null until the tab has drawn itself. */
  CombinedDiffViewer viewer() {
    return !isShown() ? null : shown.getContext().getUserData(CombinedDiffKeysKt.getCOMBINED_DIFF_VIEWER_KEY());
  }

  static boolean isExpandedByDefault() { return TextDiffSettingsHolder.TextDiffSettings.getSettings(PLACE).isExpandByDefault(); }

  /** Only once, so the viewer's own toggle keeps whatever is chosen later. */
  private static void collapseUnchangedOnFirstUse() {
    if (PropertiesComponent.getInstance().getBoolean(DEFAULTS_SET)) return;
    TextDiffSettingsHolder.TextDiffSettings.getSettings(PLACE).setExpandByDefault(false);
    PropertiesComponent.getInstance().setValue(DEFAULTS_SET, true);
  }
}
