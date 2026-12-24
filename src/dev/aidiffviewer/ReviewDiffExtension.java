package dev.aidiffviewer;

import com.intellij.diff.DiffContext;
import com.intellij.diff.DiffExtension;
import com.intellij.diff.FrameDiffTool;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.util.base.DiffViewerBase;
import com.intellij.diff.util.Side;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.Key;

/** Turns every file diff opened for a review, unified or split, into a {@link ReviewViewer}. */
public final class ReviewDiffExtension extends DiffExtension {
  /** The review is asked for each time, because it can change while its diff stays open. */
  record Target(ReviewService.Opened opened, String file, CombinedBlockId blockId) {
    Review review() { return opened.review; }
  }

  /** Both sides of the whole diff, for a request that shows one round. A side the file is not on is null. */
  record Current(Document before, Document after) {
    Document side(Side side) { return side.select(before, after); }
  }

  static final Key<Target> TARGET = Key.create("AiDiffViewer.Target");
  static final Key<Current> CURRENT = Key.create("AiDiffViewer.Current");
  static final Key<Boolean> NOTES_READY = Key.create("AiDiffViewer.NotesReady");

  @Override
  public void onViewerCreated(FrameDiffTool.DiffViewer viewer, DiffContext context, DiffRequest request) {
    Target target = request.getUserData(TARGET);
    if (target != null && context.getProject() != null && viewer instanceof DiffViewerBase base)
      new ReviewViewer(ReviewService.get(context.getProject()), base, request, target);
  }
}
