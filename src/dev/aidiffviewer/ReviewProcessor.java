package dev.aidiffviewer;

import com.intellij.diff.DiffContext;
import com.intellij.diff.impl.DiffEditorViewerListener;
import com.intellij.diff.tools.combined.CombinedBlockProducer;
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessor;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.fileEditor.FileEditorStateLevel;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.vfs.VirtualFile;

import javax.swing.JComponent;
import java.util.List;

/** The app's own viewer, except that Back and Forward know which file and line they return to. */
record ReviewProcessor(CombinedDiffComponentProcessor app, ReviewService service, ReviewDiffFile tab) implements CombinedDiffComponentProcessor {
  @Override
  public FileEditorState getState(FileEditorStateLevel level) {
    ReviewService.Spot spot = level == FileEditorStateLevel.NAVIGATION ? service.spotIn(tab) : null;
    return spot == null ? app.getState(level) : spot;
  }

  @Override
  public void setState(FileEditorState state) {
    if (state instanceof ReviewService.Spot spot) service.returnTo(tab, spot);
    else app.setState(state);
  }

  @Override
  public List<CombinedBlockProducer> getBlocks() { return app.getBlocks(); }

  @Override
  public void setBlocks(List<? extends CombinedBlockProducer> blocks) { app.setBlocks(blocks); }

  @Override
  public void cleanBlocks() { app.cleanBlocks(); }

  @Override
  public CombinedBlockProducer getCurrentBlock() { return app.getCurrentBlock(); }

  @Override
  public CheckedDisposable getDisposable() { return app.getDisposable(); }

  @Override
  public DiffContext getContext() { return app.getContext(); }

  @Override
  public JComponent getComponent() { return app.getComponent(); }

  @Override
  public JComponent getPreferredFocusedComponent() { return app.getPreferredFocusedComponent(); }

  @Override
  public List<VirtualFile> getFilesToRefresh() { return app.getFilesToRefresh(); }

  @Override
  public List<Editor> getEmbeddedEditors() { return app.getEmbeddedEditors(); }

  @Override
  public void fireProcessorActivated() { app.fireProcessorActivated(); }

  @Override
  public void addListener(DiffEditorViewerListener listener, Disposable parent) { app.addListener(listener, parent); }

  @Override
  public void setToolbarVerticalSizeReferent(JComponent component) { app.setToolbarVerticalSizeReferent(component); }
}
