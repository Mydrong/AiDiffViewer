package dev.aidiffviewer;

import com.intellij.diff.DiffDialogHints;
import com.intellij.diff.DiffManager;
import com.intellij.diff.FrameDiffTool;
import com.intellij.diff.chains.DiffRequestProducer;
import com.intellij.diff.chains.SimpleDiffRequestChain;
import com.intellij.diff.editor.DiffEditorTabFilesManager;
import com.intellij.diff.editor.DiffEditorViewerFileEditor;
import com.intellij.diff.requests.DiffRequest;
import com.intellij.diff.tools.combined.CombinedBlockId;
import com.intellij.diff.tools.combined.CombinedBlockProducer;
import com.intellij.diff.tools.combined.CombinedDiffComponentProcessorImpl;
import com.intellij.diff.tools.combined.CombinedDiffKeysKt;
import com.intellij.diff.tools.combined.CombinedDiffViewer;
import com.intellij.diff.tools.combined.CombinedPathBlockId;
import com.intellij.diff.util.Side;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListListener;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.actions.diff.ChangeDiffRequestProducer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import git4idea.changes.GitChangeUtils;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;

import javax.swing.JComponent;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Opens reviews in a project and moves between their notes. */
public final class ReviewService implements Disposable {
  /** A line to show; a null file means the review's first note. */
  record Location(String file, int line, String code, boolean isOld) {
    private static final Pattern LINK = Pattern.compile("(.+?):(\\d+)(:old)?#(.*)");

    static Location of(Review.Note note) { return new Location(note.file, note.line, note.code, note.isOld()); }

    /** A link from {@link Markup}: File.cpp:12#text of that line, or File.cpp:12:old#text. */
    static Location ofLink(String link) {
      var parts = LINK.matcher(link);
      if (!parts.matches()) return null;
      return new Location(parts.group(1).replace('\\', '/'), Integer.parseInt(parts.group(2)), parts.group(4), parts.group(3) != null);
    }
  }

  static final class Opened {
    Review review;
    VirtualFile root;
    List<String> files = new ArrayList<>();
    Approvals approvals;
    /** Changed files no step mentions, which the panel lists instead. */
    Map<String, ChangeDiffRequestProducer> leftOut = new LinkedHashMap<>();
    int binaryCount;
    /** Each file shown and the two versions compared, to tell whether the diff itself is still the right one. */
    List<String> versions = new ArrayList<>();
    ReviewDiffFile tab;
    List<CombinedBlockProducer> blocks = new ArrayList<>();
  }

  private static final Logger LOG = Logger.getInstance(ReviewService.class);
  private static final int WAIT_STEP_MS = 100;
  private static final int WAIT_STEPS = 150;
  private static final int HOLD_STEPS = 50;
  private static final int STABLE_STEPS = 10;
  private static final int WATCH_MS = 1000;
  private static final int HEARD_WITHIN_MS = 4000;

  private final Project project;
  private final List<Runnable> listeners = new ArrayList<>();
  private final List<Runnable> commentListeners = new ArrayList<>();
  private final List<Runnable> updateListeners = new ArrayList<>();
  /** Comments still being typed, by review, so reloading or switching views does not lose them. */
  private final Map<String, List<Comments.Event>> drafts = new HashMap<>();
  /** The threads in the comments file, resolved ones included. */
  private List<Comments.Thread> written = List.of();
  private String commentsFingerprint = "";
  /** The box just opened takes the keyboard; one redrawn later must not. */
  private Comments.Event draftToFocus;
  private int draftCaret;
  private final Map<String, String> fileStamps = new HashMap<>();
  private String triedStamp = "";
  private boolean isUpdating;
  private boolean isUpdateWanted;
  /** What is keeping the view in place, until it has settled or the user scrolls. */
  private Timer holding;
  private Place heldPlace;
  private Opened opened;

  public ReviewService(Project project) {
    this.project = project;
    Timer watch = new Timer(WATCH_MS, event -> {
      if (opened == null) return;
      readComments();
      readChanges();
    });
    watch.start();
    Disposer.register(this, watch::stop);
    // Files that start or stop being changed, such as a new one or after a commit.
    project.getMessageBus().connect(this).subscribe(ChangeListListener.TOPIC, new ChangeListListener() {
      @Override
      public void changeListUpdateDone() {
        ApplicationManager.getApplication().invokeLater(() -> {
          if (opened != null && opened.review.head == null) update();
        }, project.getDisposed());
      }
    });
    ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
      @Override
      public void beforeFileContentReload(VirtualFile file, Document document) {
        String path = opened == null ? null : VfsUtilCore.getRelativePath(file, opened.root);
        if (path != null && indexOf(opened.files, path) >= 0) keepPlace(ids(opened));
      }
    });
    AWTEventListener onUserScroll = event -> {
      if (heldPlace != null && (event.getID() == MouseEvent.MOUSE_WHEEL || event.getID() == MouseEvent.MOUSE_PRESSED)) stopHolding();
    };
    Toolkit.getDefaultToolkit().addAWTEventListener(onUserScroll, AWTEvent.MOUSE_WHEEL_EVENT_MASK | AWTEvent.MOUSE_EVENT_MASK);
    Disposer.register(this, () -> Toolkit.getDefaultToolkit().removeAWTEventListener(onUserScroll));
  }

  @Override
  public void dispose() {}

  static ReviewService get(Project project) { return project.getService(ReviewService.class); }

  Opened opened() { return opened; }

  /** Closes the review's tab, leaving its file for later. */
  void close() {
    if (opened == null) return;
    FileEditorManager.getInstance(project).closeFile(opened.tab);
    opened = null;
    listeners.forEach(Runnable::run);
  }

  void onChanged(Runnable listener) { listeners.add(listener); }

  /** Loads the review and its diff in the background, then shows it at the location. */
  void open(Review review, Location location) {
    // A link can start Rider, and repositories are unknown until version control has initialized.
    ProjectLevelVcsManager.getInstance(project).runAfterInitialization(
        () -> ApplicationManager.getApplication().invokeLater(() -> load(review, location), project.getDisposed()));
  }

  private void load(Review review, Location location) {
    new Task.Backgroundable(project, "Opening review", true) {
      private Opened result;

      @Override
      public void run(ProgressIndicator indicator) {
        try {
          result = prepare(review);
        } catch (Exception e) {
          LOG.warn("Review " + review.id + " did not open", e);
          warn(e.getMessage());
        }
      }

      @Override
      public void onSuccess() {
        if (result != null) show(result, location);
      }
    }.queue();
  }

  // Updates

  /** Picks up what was written while Rider is in the background, which Rider itself only looks for when it is used again. */
  private void readChanges() {
    List<Path> edited = new ArrayList<>();
    for (String file : opened.files) {
      Path path = Path.of(opened.root.getPath(), file);
      String stamp = Review.stampOf(path), before = fileStamps.put(path.toString(), stamp);
      if (before != null && !before.equals(stamp)) edited.add(path);
    }
    if (!edited.isEmpty()) LocalFileSystem.getInstance().refreshNioFiles(edited, true, false, null);

    String stamp = Review.stampOf(Review.FOLDER.resolve(opened.review.id + ".json"));
    if (stamp.equals(opened.review.stamp) || stamp.equals(triedStamp)) return;
    triedStamp = stamp;
    update();
  }

  /** Reads the review and its files again and changes only what is different. */
  private void update() {
    isUpdateWanted = isUpdating;
    if (isUpdating) return;
    isUpdating = true;
    Opened before = opened;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      Opened[] next = {null};
      try {
        next[0] = prepare(Review.load(before.review.id));
      } catch (Exception e) {
        // A review being written, or whose changes were all committed, keeps showing what it did.
        LOG.info("Review " + before.review.id + " was not updated: " + e.getMessage());
      }
      ApplicationManager.getApplication().invokeLater(() -> {
        isUpdating = false;
        if (next[0] != null && opened == before) apply(next[0]);
        if (isUpdateWanted && opened != null) update();
      }, project.getDisposed());
    });
  }

  private void apply(Opened next) {
    boolean isSameDiff = opened.versions.equals(next.versions);
    if (isSameDiff && opened.review.stamp.equals(next.review.stamp) && opened.binaryCount == next.binaryCount
        && opened.leftOut.keySet().equals(next.leftOut.keySet())) return;

    keepPlace(ids(next));
    opened.review = next.review;
    opened.leftOut = next.leftOut;
    opened.binaryCount = next.binaryCount;
    if (opened.tab.setTitle(next.review.title)) FileEditorManager.getInstance(project).updateFilePresentation(opened.tab);
    if (!isSameDiff) {
      keepDraftFocus(opened.tab.isShown() && opened.tab.viewer() != null ? opened.tab.viewer().getComponent() : null);
      opened.files = next.files;
      opened.versions = next.versions;
      opened.blocks = next.blocks.stream().map(block -> ((ReviewRequestProducer) block.getProducer()).in(opened)).toList();
      opened.tab.setBlocks(opened.blocks);
    }
    List.copyOf(updateListeners).forEach(Runnable::run);
  }

  void onReviewUpdated(Runnable listener, Disposable parent) {
    updateListeners.add(listener);
    Disposer.register(parent, () -> updateListeners.remove(listener));
  }

  private static List<CombinedBlockId> ids(Opened opened) { return opened.blocks.stream().map(CombinedBlockProducer::getId).toList(); }

  /** Call before something changes above what the user is reading. */
  private void keepPlace(List<CombinedBlockId> filesAfter) {
    CombinedDiffViewer viewer = opened.tab.viewer();
    if (viewer == null) return;
    // While still settling, the view is not where the user left it.
    Place place = heldPlace != null ? heldPlace : holding != null ? null : Place.in(viewer, ids(opened));
    if (place != null) place = place.among(ids(opened), filesAfter);
    if (place == null) return;
    Place kept = place;
    ReviewDiffFile tab = opened.tab;
    hold(() -> !tab.isShown(), () -> tab.viewer() == null || kept.restore(tab.viewer(), tab.isReady(kept.file())));
    heldPlace = kept;
  }

  /** Scrolls again until nothing moves any more, because files load, resize and get their notes one after the other. */
  private void hold(BooleanSupplier isGone, BooleanSupplier scroll) {
    stopHolding();
    int[] state = {0, 0};
    Timer timer = new Timer(WAIT_STEP_MS, null);
    timer.setInitialDelay(0);
    timer.addActionListener(event -> {
      if (holding != timer) return;
      if (isGone.getAsBoolean() || ++state[0] > HOLD_STEPS) {
        stopHolding();
        return;
      }
      state[1] = scroll.getAsBoolean() ? 0 : state[1] + 1;
      if (state[1] >= STABLE_STEPS) stopHolding();
    });
    holding = timer;
    timer.start();
  }

  private void stopHolding() {
    if (holding != null) holding.stop();
    holding = null;
    heldPlace = null;
  }

  // Opening

  /** Rider finds its repositories a little after starting, and a link can be what started it. */
  private GitRepository findRepository(VirtualFile folder) throws InterruptedException {
    GitRepositoryManager repositories = GitRepositoryManager.getInstance(project);
    for (int i = 0; i < 60 && repositories.getRepositoryForFile(folder) == null; i++) Thread.sleep(250);
    return repositories.getRepositoryForFile(folder);
  }

  private Opened prepare(Review review) throws Exception {
    VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByPath(review.project.replace('\\', '/'));
    GitRepository repository = folder == null ? null : findRepository(folder);
    if (repository == null) throw new IllegalStateException("No Git repository open in Rider for " + review.project);

    Opened result = new Opened();
    result.review = review;
    result.root = repository.getRoot();
    result.approvals = new Approvals(Review.FOLDER, review.project);
    List<String> mentioned = review.orderedFiles();
    // Rider lists a new file as changed only once it has seen it.
    review.steps.stream().flatMap(step -> step.notes.stream()).map(note -> note.file).distinct()
        .forEach(file -> LocalFileSystem.getInstance().refreshAndFindFileByPath(result.root.getPath() + "/" + file));
    for (Change change : sorted(review, repository, changes(review, repository))) {
      FilePath path = pathOf(change);
      if (path.getFileType().isBinary()) {
        result.binaryCount++;
        continue;
      }
      ChangeDiffRequestProducer producer = ChangeDiffRequestProducer.create(project, change);
      if (producer == null) continue;
      String file = relative(repository, path);
      if (!mentioned.isEmpty() && !mentioned.contains(file.toLowerCase())) {
        result.leftOut.put(file, producer);
        continue;
      }
      result.files.add(file);
      FileStatus status = change.getBeforeRevision() == null ? FileStatus.ADDED
          : change.getAfterRevision() == null ? FileStatus.DELETED : FileStatus.MODIFIED;
      var id = new CombinedPathBlockId(path, status, null);
      result.blocks.add(new CombinedBlockProducer(id, new ReviewRequestProducer(producer, new ReviewDiffExtension.Target(result, file, id))));
      result.versions.add(id + " " + versionOf(change.getBeforeRevision()) + " " + versionOf(change.getAfterRevision()));
    }
    if (result.blocks.isEmpty()) throw new IllegalStateException("None of the review's files differ from " + review.base + " any more");
    return result;
  }

  /** A file on disk is always shown as it is now, so it counts as one version. */
  private static String versionOf(ContentRevision revision) {
    return revision == null ? "none" : revision instanceof CurrentContentRevision ? "disk" : revision.getRevisionNumber().asString();
  }

  private Collection<Change> changes(Review review, GitRepository repository) throws Exception {
    Collection<Change> found = review.head == null
        ? GitChangeUtils.getDiffWithWorkingTree(repository, review.base, true)
        : GitChangeUtils.getDiff(repository, review.base, review.head, true);
    if (found == null) throw new IllegalStateException("Git could not compare with " + review.base);

    List<Change> all = new ArrayList<>(found);
    if (review.head == null)
      for (FilePath path : ChangeListManager.getInstance(project).getUnversionedFilesPaths())
        if (!path.isDirectory() && path.isUnder(com.intellij.vcsUtil.VcsUtil.getFilePath(repository.getRoot()), true))
          all.add(new Change(null, new CurrentContentRevision(path)));
    return all;
  }

  private static List<Change> sorted(Review review, GitRepository repository, Collection<Change> changes) {
    List<String> order = review.orderedFiles();
    return changes.stream().sorted(Comparator
        .comparingInt((Change change) -> {
          int index = order.indexOf(relative(repository, pathOf(change)).toLowerCase());
          return index < 0 ? Integer.MAX_VALUE : index;
        })
        .thenComparing(change -> relative(repository, pathOf(change)))).toList();
  }

  private static FilePath pathOf(Change change) {
    return (change.getAfterRevision() != null ? change.getAfterRevision() : change.getBeforeRevision()).getFile();
  }

  private static String relative(GitRepository repository, FilePath path) {
    String relative = FileUtil.getRelativePath(repository.getRoot().getPath(), path.getPath(), '/');
    return relative == null ? path.getPath() : relative;
  }

  private void show(Opened result, Location location) {
    if (opened != null && opened.tab != null) FileEditorManager.getInstance(project).closeFile(opened.tab);
    result.tab = new ReviewDiffFile(result.review, result.blocks);
    opened = result;
    commentsFingerprint = "";
    readComments();
    listeners.forEach(Runnable::run);
    openTab();
    ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow("AI Diff Viewer");
    if (window != null) window.show();
    Location target = location != null ? location : firstNote(result.review);
    if (target != null) goTo(target, location != null);
  }

  /** Always a tab, whatever Rider's own setting for diffs says; it can be dragged out into a window. */
  private FileEditor[] openTab() { return DiffEditorTabFilesManager.getInstance(project).showDiffFile(opened.tab, true, true); }

  private static Location firstNote(Review review) {
    return review.steps.stream().flatMap(step -> step.notes.stream()).findFirst().map(Location::of).orElse(null);
  }

  /** Shows a line in the open review, or in a plain editor when the review's diff does not hold its file. */
  void goTo(Location location) { goTo(location, true); }

  /** Opens the file and the break the line is in only if asked to, so that opening a review does not bring back what was approved. */
  private void goTo(Location location, boolean canOpen) {
    int index = opened == null ? -1 : indexOf(opened.files, location.file());
    if (index < 0) {
      openSource(location);
      return;
    }
    for (FileEditor editor : openTab())
      if (editor instanceof DiffEditorViewerFileEditor diff && diff.getEditorViewer() instanceof CombinedDiffComponentProcessorImpl processor) {
        scrollWhenReady(processor, opened.blocks.get(index), location, canOpen);
        return;
      }
  }

  private static int indexOf(List<String> files, String file) {
    for (int i = 0; i < files.size(); i++) if (files.get(i).equalsIgnoreCase(file)) return i;
    return -1;
  }

  /** The combined viewer loads a file only once it is scrolled to, so this waits for its notes to be placed. */
  private void scrollWhenReady(CombinedDiffComponentProcessorImpl processor, CombinedBlockProducer block, Location location, boolean canOpen) {
    stopHolding();
    int[] steps = {0};
    CombinedDiffViewer[] selectedIn = {null};
    Timer timer = new Timer(WAIT_STEP_MS, null);
    timer.addActionListener(event -> {
      if (++steps[0] > WAIT_STEPS || processor.getDisposable().isDisposed()) {
        timer.stop();
        return;
      }
      CombinedDiffViewer viewer = processor.getContext().getUserData(CombinedDiffKeysKt.getCOMBINED_DIFF_VIEWER_KEY());
      if (viewer == null) return;
      // Rider can replace the file's block, or the whole viewer, while loading.
      if (canOpen) Headers.expand(viewer, block.getId());
      if (selectedIn[0] != viewer) viewer.selectDiffBlock(block.getId(), true, CombinedDiffViewer.ScrollPolicy.SCROLL_TO_BLOCK);
      selectedIn[0] = viewer;

      DiffRequest request = processor.getModel().getLoadedRequest(block.getId());
      FrameDiffTool.DiffViewer shown = viewer.getDiffViewerForId$intellij_platform_diff_impl(block.getId());
      if (shown == null || request == null || request.getUserData(ReviewDiffExtension.NOTES_READY) == null) return;

      timer.stop();
      var position = ReviewViewer.locate(shown, location.isOld() ? Side.LEFT : Side.RIGHT, location.line(), location.code());
      if (position == null) return;
      int offset = position.editor().getDocument().getLineStartOffset(position.line());
      if (canOpen) Folds.open(position.editor(), offset);
      else if (position.editor().getFoldingModel().isOffsetCollapsed(offset)) return;
      position.editor().getCaretModel().moveToLogicalPosition(new LogicalPosition(position.line(), 0));
      viewer.scrollToEditor(position.editor(), true);
      hold(() -> processor.getDisposable().isDisposed() || position.editor().isDisposed(), () -> scrollNearTop(position));
    });
    timer.start();
  }

  /** Puts the line a quarter of the way down, leaving room below it for its note. True when it had to move. */
  private static boolean scrollNearTop(ReviewViewer.Position position) {
    JViewport view = Place.viewOf(position.editor().getComponent());
    return view != null && Place.scrollTo(view, Place.yOf(position, view) - view.getHeight() / 4);
  }

  private void openSource(Location location) {
    VirtualFile root = opened != null ? opened.root : LocalFileSystem.getInstance().findFileByPath(project.getBasePath());
    VirtualFile file = root == null ? null : root.findFileByRelativePath(location.file());
    if (file == null) warn("No file " + location.file());
    else new OpenFileDescriptor(project, file, Math.max(0, location.line() - 1), 0).navigate(true);
  }

  /** Follows a link written in a note or an answer. */
  void follow(String link) {
    Location location = Location.ofLink(link);
    if (location != null) goTo(location);
  }

  /** Shows a file that the review leaves out in Rider's own diff. */
  void showLeftOut(String file) {
    DiffManager.getInstance().showDiff(project, SimpleDiffRequestChain.fromProducer(opened.leftOut.get(file)), DiffDialogHints.DEFAULT);
  }

  void setHeaderButtons(CombinedBlockId id, Supplier<JComponent> create) {
    CombinedDiffViewer viewer = opened == null ? null : opened.tab.viewer();
    if (viewer != null) Headers.setButtons(viewer, id, create);
  }

  int fileHeaderHeight(CombinedBlockId id) {
    CombinedDiffViewer viewer = opened == null ? null : opened.tab.viewer();
    return viewer == null ? 0 : Headers.height(viewer, id);
  }

  void returnTo(CombinedBlockId id) {
    CombinedDiffViewer viewer = opened == null ? null : opened.tab.viewer();
    if (viewer != null) Headers.returnTo(viewer, id);
  }

  void setFileCollapsed(CombinedBlockId id, boolean isCollapsed) {
    CombinedDiffViewer viewer = opened == null ? null : opened.tab.viewer();
    if (viewer != null) Headers.setCollapsed(viewer, id, isCollapsed);
  }

  boolean isApproved(String key) { return opened != null && opened.approvals.contains(key); }

  void setApproved(String key, boolean isApproved) {
    try {
      opened.approvals.set(key, isApproved);
    } catch (IOException e) {
      warn("Could not save the LGTM: " + e.getMessage());
    }
  }

  // Comments

  void onCommentsChanged(Runnable listener, Disposable parent) {
    commentListeners.add(listener);
    Disposer.register(parent, () -> commentListeners.remove(listener));
  }

  /** The threads to show in the review, its notes first. */
  List<Comments.Thread> threads() {
    if (opened == null) return List.of();
    List<Comments.Thread> threads = Comments.shown(written, opened.review.notes());
    // A reply being typed stays when the AI takes away the note it is for.
    for (Comments.Event draft : myDrafts())
      if (draft.start != null && threads.stream().noneMatch(thread -> thread.id().equals(draft.to))) threads.add(new Comments.Thread(draft.start));
    return threads;
  }

  /** The threads the user wrote in. */
  List<Comments.Thread> conversations() { return threads().stream().filter(Comments.Thread::hasUserMessage).toList(); }

  List<Comments.Thread> threads(String file) {
    return threads().stream().filter(thread -> file.equalsIgnoreCase(thread.location().file())).toList();
  }

  /** The reply being typed in a thread, or null. */
  Comments.Event replyTo(Comments.Thread thread) {
    return myDrafts().stream().filter(draft -> thread.id().equals(draft.to)).findFirst().orElse(null);
  }

  /** New comments being typed in a file. */
  List<Comments.Event> drafts(String file) {
    return opened == null ? List.of() : myDrafts().stream().filter(draft -> draft.to == null && file.equalsIgnoreCase(draft.file)).toList();
  }

  /** True once a sent comment should have been picked up but was not. */
  boolean isUnheard(Comments.Thread thread) {
    return thread.isWaiting() && !thread.isSeen && System.currentTimeMillis() - thread.lastTime > HEARD_WITHIN_MS;
  }

  void addDraft(Comments.Event draft) {
    myDrafts().add(draft);
    draftToFocus = draft;
    draftCaret = draft.text.length();
    commentsChanged();
  }

  void addReply(Comments.Thread thread) {
    Comments.Event reply = new Comments.Event();
    reply.type = "reply";
    reply.to = thread.id();
    reply.from = Comments.USER;
    reply.start = thread.start;
    reply.text = "";
    addDraft(reply);
  }

  DraftBox draftBox(EditorEx editor, Comments.Event draft, String placeholder) {
    DraftBox box = new DraftBox(project, editor, draft, placeholder, text -> draft.text = text, text -> {
      draft.text = text;
      if (append(draft)) myDrafts().remove(draft);
      readComments();
      commentsChanged();
    }, () -> {
      myDrafts().remove(draft);
      commentsChanged();
    });
    if (draft == draftToFocus) {
      box.focus(draftCaret);
      draftToFocus = null;
    }
    return box;
  }

  /** Call before a box may be redrawn, so that whoever is typing in it can go on. */
  void keepDraftFocus(JComponent diff) {
    Window window = diff == null ? null : SwingUtilities.getWindowAncestor(diff);
    Component typing = window == null ? null : window.getMostRecentFocusOwner();
    if (typing == null || !(SwingUtilities.getAncestorOfClass(DraftBox.class, typing) instanceof DraftBox box)) return;
    draftToFocus = box.draft;
    draftCaret = box.caret();
  }

  void resolve(Comments.Thread thread) {
    Comments.Event event = new Comments.Event();
    event.type = "resolve";
    event.to = thread.id();
    event.start = thread.start;
    if (thread.note != null) event.text = thread.note.text;
    append(event);
    readComments();
  }

  private List<Comments.Event> myDrafts() { return drafts.computeIfAbsent(opened.review.id, id -> new ArrayList<>()); }

  private boolean append(Comments.Event event) {
    try {
      Path file = Comments.fileFor(Review.FOLDER, opened.review.id);
      if (event.start != null && written.stream().noneMatch(thread -> thread.id().equals(event.to) && !thread.isResolved)) Comments.append(file, event.start);
      Comments.append(file, event);
      return true;
    } catch (IOException e) {
      warn("Could not save the comment: " + e.getMessage());
      return false;
    }
  }

  private void readComments() {
    Path file = Comments.fileFor(Review.FOLDER, opened.review.id);
    String fingerprint = opened.review.id + file.toFile().lastModified() + "/" + file.toFile().length()
        + written.stream().filter(this::isUnheard).count();
    if (fingerprint.equals(commentsFingerprint)) return;
    commentsFingerprint = fingerprint;
    try {
      written = Comments.load(file);
    } catch (IOException e) {
      LOG.warn("Comments of " + opened.review.id + " did not load", e);
      return;
    }
    commentsChanged();
  }

  private void commentsChanged() { List.copyOf(commentListeners).forEach(Runnable::run); }

  void warn(String message) {
    ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
        .getNotificationGroup("AI Diff Viewer").createNotification("AI Diff Viewer", message, NotificationType.WARNING).notify(project));
  }

  /** Marks each request with its review so ReviewDiffExtension knows which notes to add. */
  private record ReviewRequestProducer(DiffRequestProducer source, ReviewDiffExtension.Target target) implements DiffRequestProducer {
    CombinedBlockProducer in(Opened opened) {
      return new CombinedBlockProducer(target.blockId(), new ReviewRequestProducer(source, new ReviewDiffExtension.Target(opened, target.file(), target.blockId())));
    }

    @Override
    public String getName() { return source.getName(); }

    @Override
    public DiffRequest process(UserDataHolder context, ProgressIndicator indicator)
        throws com.intellij.diff.chains.DiffRequestProducerException {
      DiffRequest request = source.process(context, indicator);
      request.putUserData(ReviewDiffExtension.TARGET, target);
      return request;
    }
  }
}
