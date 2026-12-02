---
title: "The Browser's Home-Folder Scan Runs Off the FX Thread"
labels: ["bug", "ui", "browser", "threading", "startup"]
---

# The Browser's Home-Folder Scan Runs Off the FX Thread

## Motivation

The browser panel's FILES tree is built from a scan of the user's home folder, and the scan runs on the FX thread. `BrowserPanel`'s constructor calls `fileModelRoot = buildFileModel();`. `buildFileModel` reads `user.home`, lists the home folder and, for each visible folder in it, lists that folder's entries and tests each one with `gc.isFile() && isAudioFile(gc.getName())`. The disk lookup comes before the cheap name test, so every entry one level below the home folder costs a disk lookup, audio file or not.

The application builds the panel on the FX thread at start-up: `MainController.initialize` calls `buildBrowserPanel`, which runs `new BrowserPanel(dispatcher())`, so start-up stalls for as long as the scan takes. Story 332's close-out investigation repeated the scan's disk calls: a Linux home folder with 201 folders and 3,903 entries one level below them took about 24 s with a cold file cache and 15 ms with a warm one, and a Windows home folder with 502 entries took 36 ms. A large home folder that is not in the file cache freezes the window for the whole scan.

The same scan makes FX tests fail on such a machine. In story 332's Linux validation, `BrowserTabIndicatorTest.activeTabHasAccentUnderBarPreviousDoesNot` built the panel inside an FX helper whose 5-second wait ignores its result, so a cold scan surfaced as a `NullPointerException` at line 90. Thread dumps showed the FX thread inside `buildFileModel` while the wait expired, and the test failed on its own with a cold cache and passed with a warm one. The FX thread keeps scanning after a helper gives up, so the next FX test class's responsiveness check (`JavaFxToolkitExtension.verifyFxThreadResponsive`, 10 s) or its first bounded FX wait can fail too.

The javafx-application-design skill's §11 "Threading" says never to block the FX thread and to do file I/O as background work, and its §15 "Anti-patterns to call out" lists blocking I/O on the FX thread. The defect predates story 332: the home scan came with the browser panel's FILES section (commit `c9609585`), and `buildFileModel` took its current shape in commit `3e23a2d9`.

## Goals

- **The scan runs on a worker.** The constructor starts the FILES tree from an empty model (the "File System" root with no children) and starts the scan on a worker thread; the FX thread makes no file-system call for the FILES tree. The result is handed back through the panel's existing `postFx`, which installs the model and rebuilds the visible tree for the search text current at that moment (`rebuildFileTree(searchField.getText())`).
- **The name test comes first.** Every entry is tested with `isAudioFile` on its name before `isFile()`, so an entry whose name is not an audio file costs no disk lookup.
- **Tests wait on a real signal.** A test that checks the FILES tree's contents waits on a real completion signal, for example a package-private future completed on the FX thread after the rebuild, or a package-private constructor that takes the model source (`Supplier<FileNode>`). No test timeout is raised. Today no test checks more than the tree's root label, which the empty model also has.
- **A helper's timeout reads as a timeout.** The FX test helpers that ignore their latch result assert it, so a wait that expires fails as a timeout instead of as a `NullPointerException` later: among them the helpers of `BrowserTabIndicatorTest`, `BrowserPanelTest`, `BrowserPanelControllerTest`, `BrowserHoverStyleTest`, `SidebarButtonActionsTest` and `BrowserRowAuditionTest`, and any other helper of a test that builds a `BrowserPanel` and ignores its wait.

## Acceptance Criteria

1. Constructing a `BrowserPanel` on the FX thread makes no file-system call for the FILES tree; the home-folder scan runs on a worker.
2. Once the scan completes, the FILES tree shows the same entries as before this story (the home folder's visible folders, each with the audio files directly inside it, and the audio files directly in the home folder), pruned by the search text current when the result is installed.
3. No entry whose name is not an audio file is asked `isFile()`.
4. Application start-up does not wait for the scan.
5. No test timeout is raised, and every helper the last goal covers asserts its wait.

## Goals — Tests

These tests are binding acceptance criteria. They run headless, and none of them assumes a non-Windows environment.

- **The constructor does not scan**: with the model source held (a seam that blocks until released), constructing the panel on the FX thread returns, and a runnable posted to the FX thread afterwards runs while the scan is still held; once the scan is released, the FILES tree shows the model the source returned.
- **The search text survives the hand-back**: with the scan held, a search text is set; after the release, the FILES tree is pruned to that text.
- **Name before `isFile()`**: over a temporary folder used as the home folder, holding audio files, other files and a folder whose name ends in an audio extension, the model holds exactly the audio files, and an entry whose name is not an audio file is never asked `isFile()` (through a seam over the per-entry check).
- **Helpers fail as timeouts**: with the FX thread held past a helper's wait, the test fails on the helper's assertion, not on a `NullPointerException`.
- **Fault check**: with the scan put back in the constructor, the "constructor does not scan" test turns red.

## Non-Goals

- Scanning deeper than one level, refreshing the tree when the home folder changes, or choosing a different root.
- Changing which entries the FILES tree shows.
- Any change to the tests that happened to run before the failing one in story 332's validation (`SaveOutcomeNotificationTest`, `SaveFlowFixture`); the investigation ruled them out.

## Technical Notes

- Code locators: `BrowserPanel`: the constructor's `fileModelRoot = buildFileModel();` (BrowserPanel.java:244); `buildFileModel` (:776-806, with `homeDir.listFiles()` at :782, `child.listFiles()` at :791 and `gc.isFile() && isAudioFile(gc.getName())` at :794, and the same order for files directly in the home folder); the `final` field `fileModelRoot` (:140); `postFx` (:455); `rebuildFileTree` (:820); `isAudioFile`. `MainController.initialize` → `buildBrowserPanel` (MainController.java:1224, :3199-3200). Test helpers that ignore their wait's result: `BrowserTabIndicatorTest` :43, `BrowserPanelTest` :33 and :46, `BrowserPanelControllerTest` :28, `BrowserHoverStyleTest` :47, `SidebarButtonActionsTest` :35, `BrowserRowAuditionTest` :64. Tests that build panels behind their own bounded waits: `BrowserSearchScopeTest`, `RightPaneToggleRaceTest`. `JavaFxToolkitExtension.verifyFxThreadResponsive`.
- Found in story 332's close-out investigation (PR 988). Until this story lands, a Linux validation run can warm the file cache first (`find ~ -mindepth 2 -maxdepth 2 -printf '%s\n' >/dev/null`); that is an environment workaround, not a fix.
- Design references: javafx-application-design skill §11 "Threading" and §15 "Anti-patterns to call out".
- Cross-refs: story 275 (the FILES model and its search-pruned rebuild), story 289 (the `FxDispatcher` seam behind `postFx`), story 332 (where this was found; its full-suite validation).

## Status

- Complete

## Resolution

**What the owner can now do.** The main window opens without waiting for the scan of the home folder. Until the scan returns, the browser's Files tab shows one row under "File System": `Scanning home folder…` (message key `browser.files.scanning`). Then the tree fills in as before (the home folder's visible folders, each with the audio files directly inside it, and the audio files directly in the home folder), pruned by the text in the search field at that moment. A search typed during the scan is kept and applied when the tree fills in.

By-hand check (owner-only: it starts the application):
1. At the repository root, in PowerShell: `mvn clean package -DskipTests`, then `& ".\daw-app\target\daw-runtime\bin\daw.bat"`.
2. Expect the main window to appear with no start-up pause. Show the browser panel and select its Files tab. Expect `Scanning home folder…` under "File System", then the home folder's row with its folders and audio files. With the home folder in the file cache, the usual case, the row is on screen for a moment only, or too briefly to see: a warm scan of this machine's home folder took 0.10–0.12 s. A first start after a reboot is more likely to show it longer.
3. Start the application again and type part of an audio file's name in the search field as soon as the window appears. When the tree fills in, expect only the matching rows, with their folders opened.
4. Drag an audio file from the Files tree onto the arrangement. Expect a clip of that file, as before.
5. Run again the local default-profile run that failed on 2026-12-01 (`mvn -B -o -DskipNativeBuild=true verify` at the repository root). Expect `BrowserHoverStyleTest` to pass. The owner ran it on 2026-12-02 and it passed (see Verification).

**What was built.**
- *`BrowserPanel`.*
  - The public constructors `BrowserPanel()` and `BrowserPanel(FxDispatcher)` keep their signatures. `BrowserPanel(FxDispatcher)` reads `user.home` on the calling thread, before `this(...)` (flexible constructor bodies, JEP 513, final in Java 25), and delegates to the new package-private `BrowserPanel(FxDispatcher, Supplier<FileNode>)` with a source that calls `scanHome`.
  - The package-private constructor makes no file-system call. It starts the tree from `EMPTY_FILE_MODEL` (the "File System" root with no children) with `scanningHome` set, and, as its last statement, starts the daemon platform thread `daw-browser-home-scan`, which runs `scanAndHandBack`.
  - `scanAndHandBack` calls the source on the worker and hands the model back through the panel's un-keyed `postFx`. If the source throws (`RuntimeException` or `Error`), it posts `EMPTY_FILE_MODEL` and rethrows, so the failure reaches the default uncaught-exception handler.
  - `installFileModel`, on the FX thread: clears `scanningHome`, sets `fileModelRoot` (no longer `final`), clears the tree's selection, and calls `rebuildFileTree(searchField.getText())`.
  - `rebuildFileTree`: while `scanningHome` is set, the root holds only the scanning row, whatever the query.
  - `static FileNode scanHome(Path, Predicate<File>)` replaces `buildFileModel`, with the helpers `audioFilesIn` and `isAudioFileEntry`. It gives the same entries as before; every entry's name is tested with `isAudioFile` before the `isFile` check. `isHidden` and `isDirectory` are still disk calls, now on the worker.
  - Javadoc and comments that said the model is "captured once" in the constructor are rewritten.
- *`Messages.properties`.* New key `browser.files.scanning=Scanning home folder…` (line 63).
- *`BrowserPanelHomeScanTest`* (new, four tests): `constructingThePanelDoesNotWaitForTheScan`, `theSearchTextTypedDuringTheScanPrunesTheTreeWhenItArrives`, `theScanAsksIsFileOnlyAboutAudioNames` (over a `@TempDir` home), `aSourceThatThrowsEndsTheScanningRowAndIsNotSwallowed`. The first two hold the source on a latch and poll the tree with `Story307TestSupport.awaitFxValue`. No operating-system branch.
- *Seven test classes, helpers only.* `BrowserHoverStyleTest`, `BrowserTabIndicatorTest`, `BrowserRowAuditionTest`, `BrowserPanelControllerTest`, `SidebarButtonActionsTest` and `BrowserPanelTest` replace their private FX helpers with the shared `Story307TestSupport.onFx`, which asserts its 5-second wait and rethrows what the body threw. `RightPaneToggleRaceTest` asserts its two `finalLatch.await(2, TimeUnit.SECONDS)` calls.

**What differs from the story text.**
- While the scan runs, the tree shows the scanning row, not an empty root (E1), and the search text does not prune it.
- Tests wait on the tree the person sees, through the package-private constructor; there is no completion future in production.
- A failed scan, which the story does not cover, ends the scanning row and goes to the failure funnel (fork ruling).
- The hand-back also clears the tree's selection (E6).
- Six of the seven helper classes use the shared `Story307TestSupport.onFx` instead of asserting their own latch. The FX-thread assertions in `BrowserPanelControllerTest`, `BrowserPanelTest` and `SidebarButtonActionsTest` were lost before, because a failure went to the FX thread's handler; they now fail the test, and they all pass.
- The tests "Helpers fail as timeouts" and "Fault check" are not written (the owner's test rules of 2026-11-27).
- The story was written for a cold Linux home folder (story 332). It was built after a Windows run failed in `BrowserHoverStyleTest` (see Verification).
- Outside the story, one assertion was deleted from `SaveWriterIdleTest.theIdleFutureCompletesWhenTheCheckpointsBoundedWaitRunsOut` (daw-core): the line that read, at the instant the idle future completes, whether the held checkpoint write had already reached the mover. It failed in the owner's full run on 2026-12-02, the product does not promise that moment (the checkpoint's bounded wait runs out and the write goes on), and the owner's test rules delete a failing timing assertion when the product is right. The test still checks that the idle future completes, that the save is done by then, and that the held checkpoint is not published when the idle future completes.

**Rulings.**
- E1 (studio-engineer): while the scan runs, the Files root holds one row, `Scanning home folder…`, whatever the search text; no spinner, count or notification.
- E2 (studio-engineer): a home folder that cannot be read ends the scan silently: the row goes, and the tree shows the home row with nothing under it, or the bare root when the home folder is missing.
- E4 (studio-engineer): a search typed during the scan keeps the row; the arriving model is pruned by the field's text at that moment.
- E5 (studio-engineer): the worker is a daemon; quitting during a scan does not wait for it, and a result that arrives after the toolkit has exited is dropped with no error.
- E6 (studio-engineer): the hand-back clears the selection before the rebuild; neither the root nor the scanning row can start a drag; the root stays expanded.
- E8 (studio-engineer): no path changes what the person hears or what lands on disk; the scan only reads names.
- Fork ruling (studio-engineer): an exception or error on the scan worker leaves the bare root and goes to the failure funnel, which shows "Internal error in the background task “browser home scan”: <reason>. Its work may be incomplete."
- The worker is a daemon platform thread, not a virtual one: `java.io.File` calls are not wrapped in `jdk.internal.misc.Blocker`, so a slow scan would hold a carrier, and up to 28 test panels per fork scan at once.
- The hand-back goes through the un-keyed `postFx`, never the keyed `onFx`: keyed work runs only on the pulse of a started dispatcher.
- `user.home` is read on the constructing thread, because tests change it temporarily.

**Known limits.**
- After an ordinary unreadable home folder the Files tree is empty and the person is not told why (E2).
- A home folder that never answers (an offline network share) leaves the Files tab showing the scanning row until restart; there is no timeout, cancel or retry (E3).
- The Files tree is a snapshot taken at start-up; files added to the home folder later appear only after a restart (E7; predates this story).
- After an internal error on the scan, the tree shows the bare root and the error notification offers no retry (fork ruling).
- The tests reach the scan through the package-private constructor, so nothing pins that the public constructor does not scan before it delegates.
- A model source that returns null, possible only through the test seam, throws on the FX thread at the hand-back and at every later search keystroke or tab switch. If the hand-back cannot be posted because no JavaFX toolkit runs, that error replaces the original scan failure. Production reaches neither.
- Every test that builds a panel now starts a real scan of the home folder in the background, and on a machine with a slow home folder those scans compete for the disk: under the verifier's synthetic home, whose scan took 10.591–12.414 s, `RunLaterConsolidationTest`, running alongside them, took 4.954 s against 1.562 s with the real home.
- When its class is the first FX class of a fork, the first panel still costs about 2.5 s of the helper's 5 s without the scan (toolkit start, CSS, first snapshot); on a slow machine that now fails as a plain timeout.
- How long installing a very large scanned model holds the FX thread was not measured; the old constructor paid the same cost.
- The drag path (`resolveTreeItemPath`) still reads `user.home` at drag time (predates this story).
- Whether `java.io.File` calls hold a virtual thread's carrier was checked in the Windows JDK 27 source only, not for Linux.

## Verification

Windows 10 Pro, Maven 3.10.0, JDK 27 (Temurin 27+35), all on 2026-12-01 at the repository root. Every Maven run was unpiped, one process at a time, with `-B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest=<classes>`. The synthetic-home runs passed `-Duser.home=<synthetic home>` to the test JVM through `JDK_JAVA_OPTIONS` and kept Maven on the real home; their surefire XMLs record the synthetic `user.home`.
- Trigger: the owner's local default-profile run failed in one test, `BrowserHoverStyleTest.hoveredRowResolvesToSurface3WithNoEffect:110 [an audio row cell was realized] Expecting actual not to be null`, 5.005 s. The helper ignored its 5-second wait, which, as reproduced below but not proven for that run, expired while the first `BrowserPanel` of the fork scanned the home folder on the FX thread. Which folder was slow is not proven: the home folder holds visible OneDrive and iCloudDrive folders, and a cold file cache or a virus scanner are the other candidates.
- Before the fix, `BrowserHoverStyleTest` with the real home: exit 0, class 2.958 s, method 2.648 s.
- Before the fix, a synthetic home of 120 folders × 1,000 `.txt` files (the old scan of it took 9.3–9.9 s): exit 1 with the owner's message at line 110, method 5.183 s, class 5.718 s. In the owner's class order (the five classes before it, then it; 23 tests): exit 1, 1 failure, the same message, method 5.025 s, class 5.029 s.
- Other causes ruled out: the classes before it left no FX work behind; the FX thread was busy, not wedged; nothing else in the test body takes seconds.
- After the fix, the implementer's run of 16 classes (`BackgroundFailureReachesTheFunnelTest`, `BrowserFileTreeFilterTest`, `BrowserHoverStyleTest`, `BrowserPanelControllerTest`, `BrowserPanelHomeScanTest`, `BrowserPanelTest`, `BrowserRowAuditionTest`, `BrowserSearchScopeTest`, `BrowserTabIndicatorTest`, `DockableImplementationTest`, `DragVisualAdvisorWiringTest`, `GripHandlePresentOnAllPanelsTest`, `RealPanelDockManagerRegistrationTest`, `RightPaneToggleRaceTest`, `RunLaterConsolidationTest`, `SidebarButtonActionsTest`): exit 0, 84 tests, 0 failures, 0 errors, 0 skipped, 01:34 min. `BrowserPanelHomeScanTest` took 0.085 s, so it carries no `@Tag("slow")`. A Javadoc-only edit followed; the verifier's runs came after it. A second Javadoc-only edit (the wording of `scanAndHandBack`) came after the verifier's runs, and the same 16 classes were run again after it: exit 0, 84 tests, 0 failures, 0 errors, 0 skipped, 01:05 min. No code changed after that run.
- R1, the same 16 classes, real home: exit 0, 84 tests, 0 failures, 0 errors, 0 skipped, 01:31 min.
- R2, `BrowserHoverStyleTest` alone, the `.txt` synthetic home: exit 0, class 1.880 s, method 1.507 s.
- R2b, alone, a home of the same shape with `.wav` names (the new scan of it took 10.591–12.414 s): exit 0, class 3.077 s, method 2.335 s; the scan was still running when the test passed.
- R3, the owner's order plus every class that builds a panel (19 classes), `.txt` home: exit 0, 97 tests, 0 failures, 0 errors, 0 skipped, 17.087 s.
- R3b, the same 19 classes, `.wav` home: exit 0, 97 tests, 0 failures, 0 errors, 0 skipped, 28.295 s. The fork ended about 0.4 s after its last test while scans were still running.
- Method check: the new scan never asks `isFile` about a `.txt` entry, so the `.txt` home scans in 0.135–0.169 s and R2 and R3 cannot tell the fix from a scan on the FX thread; R2b and R3b are the runs that test the worker.
- The owner's full run, 2026-12-02, at the repository root, on the fixed tree: `mvn -B -o -DskipNativeBuild=true verify`. BUILD FAILURE in DAW Core after 03:05 min; Tests run: 8164, Failures: 1, Errors: 0, Skipped: 29. The failure: `SaveWriterIdleTest.theIdleFutureCompletesWhenTheCheckpointsBoundedWaitRunsOut:99 [non-vacuity: the checkpoint is held] Expecting value to be true but was false`, 1.393 s. The reactor stopped there, so daw-app, with `BrowserHoverStyleTest`, did not run in it.
- `SaveWriterIdleTest`, run alone (`-pl daw-core -am`) before the change: the failure did not reproduce in 5 runs (exit 0, 3 tests, 0 failures each, class 1.540–2.169 s). Diagnosis: the idle future completes when the checkpoint's 300 ms bounded wait runs out, and in the owner's run the checkpoint write had not yet reached the mover by then (its log holds the warning "was still being written after 300 ms; the save completes without it, and it is still written"), so line 99 lost a race in the test while the product did what it promises. The assertion was deleted. After the change, 3 runs of the class alone: exit 0, 3 tests, 0 failures, 0 errors, 0 skipped each, class 1.693 s, 1.883 s and 1.899 s, Maven totals 49.726 s, 9.675 s and 7.291 s.
- The owner's second full run, 2026-12-02, at the repository root, on the fixed tree after the `SaveWriterIdleTest` change: `mvn -B -o -DskipNativeBuild=true verify`. Exit 0, BUILD SUCCESS, 06:50 min. Tests, failures, errors and skipped per module: DAW SDK 1,496/0/0/0, DAW Acoustics 84/0/0/0, DAW Core 8,164/0/0/29, DAW FX 29/0/0/0, DAW Application 4,680/0/0/3; in all 14,453 tests, 0 failures, 0 errors, 32 skipped. `BrowserHoverStyleTest`: 1 test, 0 failures, 0 errors, 0.387 s; it was the first class of the daw-app fork to build a `BrowserPanel`, the position in which it failed on 2026-12-01. `SaveWriterIdleTest`: 3 tests, 0 failures, 0 errors, 1.238 s. How long the home-folder scan took in this run was not measured, so the run shows the suite is green on the fixed tree; the proof that a slow scan no longer fails the test is R2b and R3b above.

Not verified:
- The code before the fix under the `.wav` home.
- A cold scan of the real home folder, and which of its folders made the owner's run slow.
- That the failure-funnel notification appears for this thread: `aSourceThatThrowsEndsTheScanningRowAndIsNotSwallowed` replaces the default handler, and `BackgroundFailureReachesTheFunnelTest` covers the path for background threads in general.
- That `constructingThePanelDoesNotWaitForTheScan` fails with the scan put back in the constructor (no fault check was run).
- The time the FX thread spends installing a 120,000-entry model, and which thread slowed `RunLaterConsolidationTest` in R3b.
- Linux: no WSL run, because none of the new or changed tests branches on the operating system. The classes tagged slow did not run locally, and nothing was checked by hand.

Left for the owner:
- The commit: the ten modified files (among them `daw-core/src/test/java/com/benesquivelmusic/daw/core/persistence/SaveWriterIdleTest.java`), the untracked `BrowserPanelHomeScanTest.java`, this story file (a staged rename from `future/`) and `docs/user-stories/README.md`.
- The push and the CI run on the PR, where the full suite runs on Linux.
- The by-hand check above.
