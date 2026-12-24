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
import com.intellij.diff.util.DiffUserDataKeys;
import com.intellij.diff.util.Side;
import com.intellij.icons.AllIcons;
import com.intellij.ide.IdeEventQueue;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.fileEditor.FileEditorStateLevel;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.fileEditor.ex.IdeDocumentHistory;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.FileStatus;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.VcsException;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.changes.ChangeListListener;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.ContentRevision;
import com.intellij.openapi.vcs.changes.CurrentContentRevision;
import com.intellij.openapi.vcs.changes.SimpleContentRevision;
import com.intellij.openapi.vcs.changes.actions.diff.ChangeDiffRequestProducer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.util.ui.UIUtil;
import com.intellij.vcsUtil.VcsUtil;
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
import java.awt.datatransfer.StringSelection;
import java.awt.event.AWTEventListener;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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

  /** Where the user is in a review. No place means its very top. */
  record Spot(int iteration, Place place, List<CombinedBlockId> files) implements FileEditorState {
    @Override
    public boolean canBeMergedWith(FileEditorState other, FileEditorStateLevel level) {
      return other instanceof Spot spot && iteration == spot.iteration
          && (place == null || spot.place == null ? place == spot.place : place.isSameAs(spot.place));
    }
  }

  static final class Opened {
    Review review;
    /** The round whose changes are shown, or 0 for the whole diff with the current code. */
    int iteration;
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
  private static final int ARRIVE_MS = 700;
  private static final Set<Integer> SCROLL_KEYS =
      Set.of(KeyEvent.VK_UP, KeyEvent.VK_DOWN, KeyEvent.VK_PAGE_UP, KeyEvent.VK_PAGE_DOWN, KeyEvent.VK_HOME, KeyEvent.VK_END);

  private final Project project;
  private final List<Runnable> listeners = new ArrayList<>();
  private final List<Runnable> commentListeners = new ArrayList<>();
  private final List<Runnable> updateListeners = new ArrayList<>();
  private final List<Runnable> newsListeners = new ArrayList<>();
  /** Comments still being typed, by review, so reloading or switching views does not lose them. */
  private final Map<String, List<Comments.Event>> drafts = new HashMap<>();
  /** The threads in the comments file, resolved ones included. */
  private List<Comments.Thread> written = List.of();
  private String commentsFingerprint = "";
  /** The box just opened takes the keyboard; one redrawn later must not. */
  private Comments.Event draftToFocus;
  private int draftCaret;
  private List<Iterations.Iteration> iterations = List.of();
  private String iterationsFingerprint = "";
  private News news;
  /** The messages the user opened or closed, until there is something new to read. */
  private final Map<String, Boolean> expanded = new HashMap<>();
  /** Goes up to redraw the boxes that are showing when what the user opened is forgotten. */
  private int foldRound;
  /** The threads hidden from the gutter, by what they said then. */
  private SavedSet hiddenThreads;
  private List<News.Entry> newsEntries = List.of();
  /** What the user asked to see, which is still loading when the open review shows something else. */
  private int wantedIteration;
  /** What to do once it is there. */
  private Runnable onArrival;
  /** Where the user left the whole diff, to go back there after looking at one round. */
  private Spot spotInAll;
  private final Map<String, String> fileStamps = new HashMap<>();
  private String triedStamp = "";
  private boolean isUpdating;
  private boolean isUpdateWanted;
  /** What is keeping the view in place, until it has settled or the user scrolls. */
  private Timer holding;
  private Place heldPlace;
  /** What is waiting for the file of a followed link to load. */
  private Timer arriving;
  private long arrivingSince;
  /** The review whose comments are on their way to its chat. */
  private String pushing;
  /** The newest comment that could not be sent, so that it is tried once and not every second. */
  private long triedToPush;
  private Opened opened;

  public ReviewService(Project project) {
    this.project = project;
    Timer watch = new Timer(WATCH_MS, event -> {
      if (opened == null) return;
      readComments();
      readIterations();
      seeVisibleAnswers();
      readChanges();
      pushUnheard();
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
    IdeEventQueue.getInstance().addDispatcher(this::isTooEarly, this);
    AWTEventListener onUserScroll = event -> {
      if ((holding != null || arriving != null) && isUserScroll(event)) stopHolding();
    };
    Toolkit.getDefaultToolkit().addAWTEventListener(onUserScroll, AWTEvent.MOUSE_WHEEL_EVENT_MASK | AWTEvent.MOUSE_EVENT_MASK | AWTEvent.KEY_EVENT_MASK);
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
    newsChanged();
    listeners.forEach(Runnable::run);
  }

  void onChanged(Runnable listener) { listeners.add(listener); }

  /** Loads the review and its diff in the background, then shows it at the location. */
  void open(Review review, Location location) { open(review, location, 0); }

  void open(Review review, Location location, int iteration) {
    // A link can start the app, and repositories are unknown until version control has initialized.
    ProjectLevelVcsManager.getInstance(project).runAfterInitialization(
        () -> ApplicationManager.getApplication().invokeLater(() -> load(review, location, iteration), project.getDisposed()));
  }

  private void load(Review review, Location location, int iteration) {
    if (isShown(review) && (location == null || indexOf(opened.files, location.file()) >= 0)) {
      if (location != null) goTo(location);
      else showIteration(iteration);
      return;
    }
    new Task.Backgroundable(project, "Opening review", true) {
      private Opened result;

      @Override
      public void run(ProgressIndicator indicator) {
        try {
          result = prepare(review, iteration);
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

  /** Whether its tab is open with what the review says now, so that a link does not have to load everything again. */
  private boolean isShown(Review review) {
    return opened != null && opened.review.id.equals(review.id) && opened.review.stamp.equals(review.stamp)
        && FileEditorManager.getInstance(project).isFileOpen(opened.tab);
  }

  // Updates

  /** Picks up what was written while the app is in the background, which it only looks for itself when it is used again. */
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
    int iteration = wantedIteration;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      Opened[] next = {null};
      try {
        next[0] = prepare(Review.load(before.review.id), iteration);
      } catch (Exception e) {
        // A review being written, or whose changes were all committed, keeps showing what it did.
        LOG.info("Review " + before.review.id + " was not updated: " + e.getMessage());
        if (iteration != before.iteration) warn(e.getMessage());
      }
      ApplicationManager.getApplication().invokeLater(() -> {
        isUpdating = false;
        if (opened == before && iteration == wantedIteration) {
          if (next[0] != null) apply(next[0]);
          else {
            wantedIteration = opened.iteration;
            onArrival = null;
          }
        }
        if (isUpdateWanted && opened != null) update();
      }, project.getDisposed());
    });
  }

  private void apply(Opened next) {
    boolean isSameDiff = opened.versions.equals(next.versions);
    if (isSameDiff && opened.review.stamp.equals(next.review.stamp) && opened.binaryCount == next.binaryCount
        && opened.leftOut.keySet().equals(next.leftOut.keySet())) return;

    boolean isOtherView = next.iteration != opened.iteration;
    if (!isOtherView) keepPlace(ids(next));
    else if (opened.iteration == 0) spotInAll = spotIn(opened.tab);
    opened.iteration = next.iteration;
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
    if (isOtherView) arrive();
  }

  private void arrive() {
    stopHolding();
    seeShownIteration();
    Runnable next = onArrival;
    onArrival = null;
    if (next != null) next.run();
  }

  /** Shows what one round changed, or everything for 0. */
  void showIteration(int number) {
    if (number == opened.iteration && number == wantedIteration) {
      openTab();
      return;
    }
    rememberSpot();
    openTab();
    want(number, number == 0 && spotInAll != null ? () -> restore(spotInAll) : null);
  }

  private void want(int number, Runnable then) {
    boolean isLoading = number == wantedIteration;
    wantedIteration = number;
    onArrival = then;
    if (number == opened.iteration) arrive();
    else if (!isLoading) update();
  }

  // Back and Forward

  /** Null when the tab is of a review that was replaced since. */
  Spot spotIn(ReviewDiffFile tab) {
    if (opened == null || opened.tab != tab) return null;
    CombinedDiffViewer viewer = tab.viewer();
    return new Spot(opened.iteration, heldPlace != null || viewer == null ? heldPlace : Place.in(viewer, ids(opened)), ids(opened));
  }

  void returnTo(ReviewDiffFile tab, Spot spot) {
    if (opened != null && opened.tab == tab) want(spot.iteration, () -> restore(spot));
  }

  private void restore(Spot spot) {
    Place place = spot.place == null ? Place.top(opened.blocks.getFirst().getId()) : spot.place.among(spot.files, ids(opened));
    if (place != null) keepAt(place.again());
  }

  /** Makes Back return to here. The app only does this by itself when a command moves the caret of a file. */
  private void rememberSpot() {
    CommandProcessor.getInstance().executeCommand(project, () -> {
      IdeDocumentHistory history = IdeDocumentHistory.getInstance(project);
      history.includeCurrentCommandAsNavigation();
      history.setCurrentCommandHasMoves();
    }, "Go to Code", null);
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
    if (place != null) keepAt(place.among(ids(opened), filesAfter));
  }

  private void keepAt(Place kept) {
    if (kept == null) return;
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

  /** Whether the user moves the diff themselves, which always wins over a jump or a place being kept. */
  private boolean isUserScroll(AWTEvent event) {
    if (!isInDiff(event)) return false;
    return switch (event) {
      case MouseWheelEvent wheel -> true;
      // The second press of a double click on a link must not stop the jump that the first one started.
      case MouseEvent mouse -> mouse.getID() == MouseEvent.MOUSE_PRESSED && holding != null;
      case KeyEvent key -> key.getID() == KeyEvent.KEY_PRESSED && SCROLL_KEYS.contains(key.getKeyCode());
      default -> false;
    };
  }

  /** The wheel turned right after clicking a link. Its animation would pull the view back from where the link goes. */
  private boolean isTooEarly(AWTEvent event) {
    return arriving != null && holding == null && event instanceof MouseWheelEvent && System.currentTimeMillis() - arrivingSince < ARRIVE_MS && isInDiff(event);
  }

  private boolean isInDiff(AWTEvent event) {
    CombinedDiffViewer viewer = opened == null || opened.tab == null ? null : opened.tab.viewer();
    return viewer != null && event.getSource() instanceof Component source && SwingUtilities.isDescendingFrom(source, viewer.getComponent());
  }

  private void stopHolding() {
    if (arriving != null) arriving.stop();
    arriving = null;
    if (holding != null) holding.stop();
    holding = null;
    heldPlace = null;
  }

  // Opening

  /** The app finds its repositories a little after starting, and a link can be what started it. */
  private GitRepository findRepository(VirtualFile folder) throws InterruptedException {
    GitRepositoryManager repositories = GitRepositoryManager.getInstance(project);
    for (int i = 0; i < 60 && repositories.getRepositoryForFile(folder) == null; i++) Thread.sleep(250);
    return repositories.getRepositoryForFile(folder);
  }

  private Opened prepare(Review review, int number) throws Exception {
    VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByPath(review.project.replace('\\', '/'));
    GitRepository repository = folder == null ? null : findRepository(folder);
    if (repository == null) throw new IllegalStateException("No Git repository open in " + App.name() + " for " + review.project);

    Opened result = new Opened();
    result.review = review;
    result.iteration = number;
    result.root = repository.getRoot();
    result.approvals = new Approvals(Review.FOLDER, result.root.getPath());
    List<String> mentioned = review.orderedFiles();
    // A new file is listed as changed only once the app has seen it.
    review.steps.stream().flatMap(step -> step.notes.stream()).map(note -> note.file).distinct()
        .forEach(file -> LocalFileSystem.getInstance().refreshAndFindFileByPath(result.root.getPath() + "/" + file));
    Map<String, Change> now = new HashMap<>();
    for (Change change : changes(review, repository)) now.put(relative(repository, pathOf(change)).toLowerCase(), change);
    Collection<Change> changes = number == 0 ? now.values() : changesIn(number, review, result.root);
    // A round that changed only files the review leaves out still has to show something.
    boolean isAnyMentioned = number == 0 || changes.stream().anyMatch(change -> mentioned.contains(relative(repository, pathOf(change)).toLowerCase()));
    for (Change change : sorted(review, repository, changes)) {
      FilePath path = pathOf(change);
      if (path.getFileType().isBinary()) {
        result.binaryCount++;
        continue;
      }
      ChangeDiffRequestProducer producer = ChangeDiffRequestProducer.create(project, change);
      if (producer == null) continue;
      String file = relative(repository, path);
      if (!mentioned.isEmpty() && isAnyMentioned && !mentioned.contains(file.toLowerCase())) {
        result.leftOut.put(file, producer);
        continue;
      }
      result.files.add(file);
      FileStatus status = change.getBeforeRevision() == null ? FileStatus.ADDED
          : change.getAfterRevision() == null ? FileStatus.DELETED : FileStatus.MODIFIED;
      var id = new CombinedPathBlockId(path, status, number == 0 ? null : number);
      result.blocks.add(new CombinedBlockProducer(id, new ReviewRequestProducer(producer, new ReviewDiffExtension.Target(result, file, id), number != 0, now.get(file.toLowerCase()))));
      result.versions.add(id + " " + versionOf(change.getBeforeRevision()) + " " + versionOf(change.getAfterRevision()));
    }
    if (result.blocks.isEmpty()) throw new IllegalStateException("None of the review's files differ from " + review.base + " any more");
    return result;
  }

  /** What a round changed, from the copies saved then. */
  private static List<Change> changesIn(int number, Review review, VirtualFile root) throws IOException {
    Iterations.Iteration iteration = Iterations.load(Iterations.folderFor(Review.FOLDER, review.id)).stream()
        .filter(saved -> saved.number == number).findFirst().orElseThrow(() -> new IOException("No iteration " + number + " of this review"));
    List<Change> changes = new ArrayList<>();
    for (String file : iteration.files) {
      FilePath path = VcsUtil.getFilePath(root.getPath() + "/" + file, false);
      ContentRevision before = copy(iteration.before(file), path, number == 1 ? review.base : "Iteration " + (number - 1));
      ContentRevision after = copy(iteration.after(file), path, "Iteration " + number);
      // The app colors a file on disk better than a copy.
      if (after != null && review.head == null && path.getVirtualFile() != null) {
        ContentRevision disk = new CurrentContentRevision(path);
        try {
          if (after.getContent().equals(disk.getContent())) after = disk;
        } catch (VcsException e) {
          LOG.info("Could not compare " + file + " with its copy", e);
        }
      }
      changes.add(new Change(before, after));
    }
    return changes;
  }

  private static ContentRevision copy(Path copy, FilePath path, String name) throws IOException {
    if (copy == null) return null;
    VirtualFile file = path.getVirtualFile();
    String text = Files.readString(copy, file == null ? StandardCharsets.UTF_8 : file.getCharset());
    return new SimpleContentRevision(StringUtil.convertLineSeparators(text.startsWith("\uFEFF") ? text.substring(1) : text), path, name);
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
        if (!path.isDirectory() && path.isUnder(VcsUtil.getFilePath(repository.getRoot()), true))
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
    wantedIteration = result.iteration;
    onArrival = null;
    spotInAll = null;
    commentsFingerprint = "";
    iterationsFingerprint = "";
    try {
      news = new News(News.fileFor(Review.FOLDER, result.review.id));
      hiddenThreads = new SavedSet(Comments.hiddenFileFor(Review.FOLDER, result.review.id));
    } catch (IOException e) {
      LOG.warn("What was seen or hidden in " + result.review.id + " did not load", e);
    }
    readComments();
    readIterations();
    seeShownIteration();
    listeners.forEach(Runnable::run);
    openTab();
    ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow("AI Diff Viewer");
    if (window != null) window.show();
    Location target = location != null ? location : result.iteration != 0 ? null : firstNote(result.review);
    if (target != null) goTo(target, location != null, () -> {});
  }

  /** Always a tab, whatever the app's own setting for diffs says; it can be dragged out into a window. */
  private FileEditor[] openTab() {
    // Coming back to a review starts with only the newest messages open.
    if (!FileEditorManager.getInstance(project).isFileOpen(opened.tab)) expanded.clear();
    return DiffEditorTabFilesManager.getInstance(project).showDiffFile(opened.tab, true, true);
  }

  private static Location firstNote(Review review) {
    return review.steps.stream().flatMap(step -> step.notes.stream()).findFirst().map(Location::of).orElse(null);
  }

  /** Shows a line in the open review, or in a plain editor when the review's diff does not hold its file. */
  void goTo(Location location) {
    rememberSpot();
    goTo(location, true, () -> {});
  }

  /** Shows a draft and puts the caret in it. */
  void goToDraft(Comments.Event draft) {
    rememberSpot();
    goTo(locationOf(draft), true, () -> typeIn(draft));
  }

  private void typeIn(Comments.Event draft) {
    if (draft.typed == null) {
      editDraft(draft);
      return;
    }
    for (DraftBox box : UIUtil.findComponentsOfType(opened.tab.viewer().getComponent(), DraftBox.class))
      if (box.draft == draft) box.focus(draft.typed.length());
  }

  /** Opens the file and the break the line is in only if asked to, so that opening a review does not bring back what was approved. */
  private void goTo(Location location, boolean canOpen, Runnable onShown) {
    if (canOpen) setHidden(threads().stream().filter(thread -> isHidden(thread) && thread.location().equals(location)).toList(), false);
    // Notes and links are about the current code.
    if (opened != null && (opened.iteration != 0 || wantedIteration != 0)) {
      openTab();
      want(0, () -> goTo(location, canOpen, onShown));
      return;
    }
    int index = opened == null ? -1 : indexOf(opened.files, location.file());
    if (index < 0) {
      openSource(location);
      return;
    }
    for (FileEditor editor : openTab())
      if (editor instanceof DiffEditorViewerFileEditor diff && diff.getEditorViewer() instanceof ReviewProcessor shown
          && shown.app() instanceof CombinedDiffComponentProcessorImpl processor) {
        scrollWhenReady(processor, opened.blocks.get(index), location, canOpen, onShown);
        return;
      }
  }

  private static int indexOf(List<String> files, String file) {
    for (int i = 0; i < files.size(); i++) if (files.get(i).equalsIgnoreCase(file)) return i;
    return -1;
  }

  /** The combined viewer loads a file only once it is scrolled to, so this waits for its notes to be placed. */
  private void scrollWhenReady(CombinedDiffComponentProcessorImpl processor, CombinedBlockProducer block, Location location, boolean canOpen,
      Runnable onShown) {
    stopHolding();
    int[] steps = {0};
    CombinedDiffViewer[] selectedIn = {null};
    Timer timer = new Timer(WAIT_STEP_MS, null);
    arriving = timer;
    arrivingSince = System.currentTimeMillis();
    timer.addActionListener(event -> {
      if (++steps[0] > WAIT_STEPS || processor.getDisposable().isDisposed()) {
        timer.stop();
        return;
      }
      CombinedDiffViewer viewer = processor.getContext().getUserData(CombinedDiffKeysKt.getCOMBINED_DIFF_VIEWER_KEY());
      if (viewer == null) return;
      // The app can replace the file's block, or the whole viewer, while loading.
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
      // At once, because scrolling by hand from here on ends the hold.
      scrollNearTop(position);
      hold(() -> processor.getDisposable().isDisposed() || position.editor().isDisposed(), () -> scrollNearTop(position));
      onShown.run();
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

  /** Shows a file that the review leaves out in the app's own diff. */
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

  // Iterations and news

  void onNews(Runnable listener, Disposable parent) {
    newsListeners.add(listener);
    Disposer.register(parent, () -> newsListeners.remove(listener));
  }

  List<Iterations.Iteration> iterations() { return iterations; }

  int shownIteration() { return opened == null ? 0 : opened.iteration; }

  List<News.Entry> news() { return newsEntries; }

  int newsCount() { return (int) newsEntries.stream().flatMap(entry -> entry.all().stream()).filter(this::isNew).count(); }

  boolean isNew(News.Item item) { return news != null && news.isNew(item); }

  /** The first one is the review itself, which is not news. */
  boolean isNew(Iterations.Iteration iteration) { return iteration.number > 1 && isNew(News.itemOf(iteration)); }

  /** Goes to what an entry of the bell is about. */
  void follow(News.Item item) {
    see(item);
    if (item.iteration() != null) showIteration(item.iteration().number);
    else goTo(item.thread().location());
  }

  void seeAllNews() {
    try {
      news.seeAll();
    } catch (IOException e) {
      LOG.warn("Could not save what was seen", e);
    }
    newsChanged();
  }

  private void see(News.Item item) {
    if (!isNew(item)) return;
    try {
      news.see(item);
    } catch (IOException e) {
      LOG.warn("Could not save what was seen", e);
    }
    newsChanged();
  }

  private void seeShownIteration() {
    iterations.stream().filter(iteration -> iteration.number == opened.iteration).findFirst().ifPresent(iteration -> see(News.itemOf(iteration)));
    newsChanged();
  }

  /** An answer that shows up in front of the user needs no bell. */
  private void seeVisibleAnswers() {
    CombinedDiffViewer viewer = newsCount() == 0 ? null : opened.tab.viewer();
    Window window = viewer == null ? null : SwingUtilities.getWindowAncestor(viewer.getComponent());
    if (window == null || !window.isActive()) return;
    List<String> visible = UIUtil.findComponentsOfType(viewer.getComponent(), ThreadBox.class).stream().filter(ThreadBox::isEndVisible).map(box -> box.id).toList();
    newsEntries.stream().flatMap(entry -> entry.all().stream()).filter(item -> item.thread() != null && visible.contains(item.thread().id())).forEach(this::see);
  }

  private void readIterations() {
    Path folder = Iterations.folderFor(Review.FOLDER, opened.review.id);
    String fingerprint = opened.review.id + Iterations.fingerprint(folder);
    if (fingerprint.equals(iterationsFingerprint)) return;
    iterationsFingerprint = fingerprint;
    int before = iterations.size();
    iterations = Iterations.load(folder);
    if (iterations.size() > before) {
      expanded.clear();
      foldRound++;
      commentsChanged();
    }
    newsChanged();
  }

  private void newsChanged() {
    if (opened == null) iterations = List.of();
    newsEntries = opened == null ? List.of() : News.entries(threads(), iterations);
    List.copyOf(newsListeners).forEach(Runnable::run);
    ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow("AI Diff Viewer");
    if (window != null) window.setIcon(CountIcon.of(AllIcons.Actions.Diff, newsCount()));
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

  /** The reply being typed or saved as a draft in a thread, or null. */
  Comments.Event replyTo(Comments.Thread thread) {
    return myDrafts().stream().filter(draft -> thread.id().equals(draft.to)).findFirst().orElse(null);
  }

  /** New comments in a file that are being typed or were saved as drafts. */
  List<Comments.Event> drafts(String file) {
    return opened == null ? List.of() : myDrafts().stream().filter(draft -> draft.to == null && file.equalsIgnoreCase(draft.file)).toList();
  }

  boolean isExpanded(String message, boolean byDefault) { return expanded.getOrDefault(message, byDefault); }

  void setExpanded(String message, boolean isExpanded) { expanded.put(message, isExpanded); }

  int foldRound() { return foldRound; }

  boolean isHidden(Comments.Thread thread) { return hiddenThreads != null && hiddenThreads.contains(thread.textKey()); }

  /** A hidden thread comes back once something new is written in it. */
  void setHidden(List<Comments.Thread> threads, boolean isHidden) {
    if (threads.isEmpty() || hiddenThreads == null) return;
    try {
      hiddenThreads.set(threads.stream().map(Comments.Thread::textKey).toList(), isHidden);
    } catch (IOException e) {
      warn("Could not save which threads are hidden: " + e.getMessage());
    }
    commentsChanged();
  }

  /** True once a sent comment should have been picked up but was not. */
  boolean isUnheard(Comments.Thread thread) {
    return thread.isWaiting() && !thread.isSeen && System.currentTimeMillis() - thread.lastTime > HEARD_WITHIN_MS;
  }

  /** What the user sees under a comment that is not answered yet. */
  String statusOf(Comments.Thread thread) {
    if (thread.isSeen) return "Your AI is reading this";
    if (!Push.isOn(Review.FOLDER)) return "Saved. Sending is off: turn it on in the gear menu above";
    if (!isUnheard(thread)) return "Sending";
    if (opened.review.id.equals(pushing)) return "Bringing this to the chat that made the review";
    return "Saved. No AI is listening: ask yours in chat to read your comments";
  }

  void setPushOn(boolean isOn) {
    try {
      Push.setOn(Review.FOLDER, isOn);
    } catch (IOException e) {
      warn("Could not change it: " + e.getMessage());
    }
    triedToPush = 0;
    commentsChanged();
  }

  /** An AI that listens picks comments up within a second or two, so what is left has to be brought to its chat. */
  private void pushUnheard() {
    long newest = written.stream().filter(thread -> isUnheard(thread) && !thread.isResolved).mapToLong(thread -> thread.lastTime).max().orElse(0);
    if (newest == 0 || newest == triedToPush || pushing != null || !Push.isOn(Review.FOLDER)) return;
    Push.Chat chat = Push.chatOf(Review.FOLDER, opened.review.id);
    if (chat == null) return;
    triedToPush = newest;
    String id = opened.review.id;
    pushing = id;
    commentsChanged();
    Push.start(chat, id, result -> {
      pushing = null;
      if (project.isDisposed()) return;
      if (opened != null) commentsChanged();
      switch (result.outcome()) {
        case SENT -> { }
        case OPEN_BUT_NOT_LISTENING -> askToListen(chat, id);
        case FAILED -> warn("Your comments are saved, but did not reach the chat. " + result.message());
      }
    });
  }

  private void askToListen(Push.Chat chat, String id) {
    NotificationGroupManager.getInstance().getNotificationGroup("AI Diff Viewer")
        .createNotification("The " + chat.app + " chat that made this review is open but not listening. Paste a message into it, and it reads your comments.", NotificationType.INFORMATION)
        .addAction(NotificationAction.createSimpleExpiring("Copy Message",
            () -> CopyPasteManager.getInstance().setContents(new StringSelection("Read my comments on the review " + id + " and keep listening."))))
        .notify(project);
  }

  void addDraft(Comments.Event draft) {
    myDrafts().add(draft);
    editDraft(draft);
  }

  void editDraft(Comments.Event draft) {
    draft.typed = draft.isSaved() ? draft.text : "";
    draftToFocus = draft;
    draftCaret = draft.typed.length();
    commentsChanged();
  }

  void saveDraft(Comments.Event draft) {
    draft.text = draft.typed.strip();
    draft.typed = null;
    saveDrafts();
    commentsChanged();
  }

  /** Stops typing. A draft that was saved before stays as it was. */
  void cancelDraft(Comments.Event draft) {
    draft.typed = null;
    if (!draft.isSaved()) myDrafts().remove(draft);
    commentsChanged();
  }

  void deleteDraft(Comments.Event draft) {
    myDrafts().remove(draft);
    saveDrafts();
    commentsChanged();
  }

  void deleteDraftsOf(String reviewId) throws IOException {
    drafts.remove(reviewId);
    Files.deleteIfExists(Comments.draftsFileFor(Review.FOLDER, reviewId));
  }

  /** Comments and replies saved to be sent later. */
  List<Comments.Event> savedDrafts() { return opened == null ? List.of() : myDrafts().stream().filter(Comments.Event::isSaved).toList(); }

  /** Every comment and reply with something in it that was not sent, whether saved or still being typed. */
  List<Comments.Event> pendingDrafts() { return opened == null ? List.of() : myDrafts().stream().filter(draft -> !draft.unsentText().isBlank()).toList(); }

  /** Where a draft is: for a reply, where its thread is now. */
  Location locationOf(Comments.Event draft) {
    if (draft.to == null) return new Location(draft.file, draft.line, draft.code, "old".equals(draft.side));
    return threads().stream().filter(thread -> thread.id().equals(draft.to)).findFirst().orElseGet(() -> new Comments.Thread(draft.start)).location();
  }

  /** Sends them together, each as it is on screen, so that the AI makes one round of changes out of them. */
  void send(List<Comments.Event> comments) {
    for (Comments.Event comment : comments) {
      if (comment.typed != null && !comment.typed.isBlank()) comment.text = comment.typed.strip();
      comment.typed = null;
    }
    if (write(comments)) myDrafts().removeAll(comments);
    saveDrafts();
    readComments();
    commentsChanged();
  }

  void addReply(Comments.Thread thread) {
    Comments.Event reply = new Comments.Event();
    reply.type = "reply";
    reply.to = thread.id();
    reply.from = Comments.USER;
    reply.start = thread.start;
    addDraft(reply);
  }

  InlineBox draftBox(EditorEx editor, Comments.Event draft, String placeholder) {
    if (draft.typed == null) return new SavedDraftBox(this, editor, draft);
    DraftBox box = new DraftBox(this, project, editor, draft, placeholder);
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
    write(List.of(event));
    readComments();
  }

  private List<Comments.Event> myDrafts() {
    return drafts.computeIfAbsent(opened.review.id, id -> {
      try {
        return Comments.loadDrafts(Comments.draftsFileFor(Review.FOLDER, id));
      } catch (IOException e) {
        LOG.warn("Drafts of " + id + " did not load", e);
        warn("Could not read your drafts: " + e.getMessage());
        return new ArrayList<>();
      }
    });
  }

  private void saveDrafts() {
    try {
      Comments.saveDrafts(Comments.draftsFileFor(Review.FOLDER, opened.review.id), myDrafts());
    } catch (IOException e) {
      warn("Could not save your drafts: " + e.getMessage());
    }
  }

  private boolean write(List<Comments.Event> events) {
    List<Comments.Event> lines = new ArrayList<>();
    for (Comments.Event event : events) {
      if (event.start != null && written.stream().noneMatch(thread -> thread.id().equals(event.to) && !thread.isResolved)) lines.add(event.start);
      lines.add(event);
    }
    try {
      Comments.append(Comments.fileFor(Review.FOLDER, opened.review.id), lines);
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
    keepPlace(ids(opened));
    commentsChanged();
    newsChanged();
  }

  private void commentsChanged() { List.copyOf(commentListeners).forEach(Runnable::run); }

  void warn(String message) {
    ApplicationManager.getApplication().invokeLater(() -> NotificationGroupManager.getInstance()
        .getNotificationGroup("AI Diff Viewer").createNotification("AI Diff Viewer", message, NotificationType.WARNING).notify(project));
  }

  /** Marks each request with its review so ReviewDiffExtension knows which notes to add. */
  private record ReviewRequestProducer(DiffRequestProducer source, ReviewDiffExtension.Target target, boolean isIteration, Change now) implements DiffRequestProducer {
    CombinedBlockProducer in(Opened opened) {
      return new CombinedBlockProducer(target.blockId(), new ReviewRequestProducer(source,
          new ReviewDiffExtension.Target(opened, target.file(), target.blockId()), isIteration, now));
    }

    @Override
    public String getName() { return source.getName(); }

    @Override
    public DiffRequest process(UserDataHolder context, ProgressIndicator indicator)
        throws com.intellij.diff.chains.DiffRequestProducerException {
      DiffRequest request = source.process(context, indicator);
      request.putUserData(ReviewDiffExtension.TARGET, target);
      if (isIteration) {
        request.putUserData(ReviewDiffExtension.CURRENT, new ReviewDiffExtension.Current(
            documentOf(now == null ? null : now.getBeforeRevision()), documentOf(now == null ? null : now.getAfterRevision())));
        request.putUserData(DiffUserDataKeys.FORCE_READ_ONLY, true);
      }
      return request;
    }

    private static Document documentOf(ContentRevision revision) {
      try {
        String text = revision == null ? null : revision.getContent();
        return text == null ? null : EditorFactory.getInstance().createDocument(StringUtil.convertLineSeparators(text));
      } catch (VcsException e) {
        LOG.warn("Could not read " + revision.getFile(), e);
        return null;
      }
    }
  }
}
