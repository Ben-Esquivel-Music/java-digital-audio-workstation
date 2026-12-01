---
title: "Arrangement Navigation: Zoom That Zooms, Scrolling, Minimap"
labels: ["bug", "ui", "arrangement-view", "navigation"]
---

# Arrangement Navigation: Zoom That Zooms, Scrolling, Minimap

## Motivation

Every zoom control in the arrangement is dead. Ctrl+scroll (`ViewNavigationController.java:847-858`), the keyboard zoom bindings, the track context menu's "Zoom In"/"Zoom Out" items (`TrackStripController.java:1089/:1102`), and Home (`MainController.java:4302-4304`) all converge on `onZoomIn()/onZoomOut()/onZoomToFit()` (`ViewNavigationController.java:863-885`), which mutate a `ZoomLevel` object and write "Zoom in: 125%" to the status bar — and nothing reads that object. `ArrangementCanvas.setPixelsPerBeat` (`ArrangementCanvas.java:162`) and `TimelineRuler.setPixelsPerBeat` (`TimelineRuler.java:159`) have **zero production callers**: the canvas is pinned at 40 px/beat forever while the status bar reports a fiction.

There is no scrolling at all. `setScrollXBeats`/`setScrollYPixels` (`ArrangementCanvas.java:191/:197`) have zero production callers; only playhead auto-scroll ever moves the horizontal offset and nothing moves the vertical one. The arrangement pane in `main-view.fxml:144` is a bare StackPane with no ScrollPane and no pan handler.

The story-021 navigation layer was built and never plugged in: `ArrangementNavigator` (`ArrangementNavigator.java:23`) — self-described "central point for handling all navigation interactions", owning `ZoomLevel`, `TrackHeightZoom`, `ScrollPosition`, and `MinimapModel`, with a `ViewportState` persistence snapshot — is never instantiated in production. Only its `BASE_PIXELS_PER_BEAT` constant is referenced (`ArrangementCanvas.java:64`), and `MinimapModel` has no view component anywhere.

For a studio engineer: any session taller than ~8 tracks or longer than one screen is uneditable — the tracks and bars beyond the first viewport are unreachable by any gesture, and the zoom percentage on screen is a lie. The inner editing loop (trim/fade/slip/split/glue/clipboard/nudge/automation) is genuinely good; the shell around it is theatre.

## Goals

- **Instantiate `ArrangementNavigator` as the single viewport transform** (book §3.1): one instance per arrangement owns `pixelsPerBeat`, `scrollXBeats`/`scrollYPixels`, `rowLayout`, and `contentExtent`. The canvas, ruler, strip panel, minimap, and every hit-test read the *same* instance; no surface keeps a private copy of any of its facts (book §2.3, rejection #5).
- **Every zoom/scroll gesture routes through the transform** (book §5.1): Ctrl+wheel zoom is **cursor-anchored** (the beat under the pointer stays under the pointer); wheel scrolls vertically (clamped to `contentExtent`); Shift+wheel scrolls horizontally in beats; Alt+wheel drives track-height zoom via `rowLayout`; +/− keys, menu zoom, and the context-menu zoom items share one code path (anchor = view centre); Home / zoom-to-fit frames `contentExtent` exactly.
- **Strips scroll in lock-step with lanes**: the strip panel renders from the transform's `rowLayout` (base track heights) and vertical offset, so row N sits beside lane N at every scroll position.
- **Scrollbars** appear when content exceeds the viewport, two-way bound to the transform with ranges derived from `contentExtent`.
- **Minimap view built over `MinimapModel`**: click/drag scrolls to the framed region; the viewport box position derives from the transform and tracks it live.
- **Status-bar zoom truth by construction**: the reported percentage reads the transform's actual `pixelsPerBeat` ratio.
- **`ViewportState` persists per project** (the model already defines the snapshot) and restores on open — reopening a project restores zoom and scroll.
- **Harness-B ledger shrink**: the wiring-seam ledger entries for the viewport setters this story wires (`ArrangementCanvas.setPixelsPerBeat/:162`, `setScrollXBeats/:191`, `setScrollYPixels/:197`, `TimelineRuler.setPixelsPerBeat/:159`) are deleted as they gain production callers (harness B lands with story 345, the preceding stage).

## Goals — Tests

- **Cursor-anchor test**: Ctrl+wheel over the arrangement changes `pixelsPerBeat` and the beat under the pointer is identical before and after; canvas, ruler, and minimap update together.
- **Reachability test**: a 40-track, 200-bar session is fully reachable — every track by wheel/scrollbar, every bar by Shift+wheel/scrollbar/minimap; nothing beyond the first viewport is unreachable.
- **Lock-step test**: at every vertical offset, strip row N aligns with canvas lane N; hit-testing resolves the same track the row appears beside.
- **Horizontal-agreement test**: after Shift+wheel, the ruler origin and the canvas origin agree (same `scrollXBeats`).
- **Single-path test**: +/− keys, the menu items, and the context-menu zoom items all mutate the transform through the same route as Ctrl+wheel (view-centre anchor) — no second zoom code path exists.
- **Zoom-to-fit test**: Home/fit frames `contentExtent` exactly — the first and last clip are both visible.
- **Minimap test**: clicking/dragging the minimap scrolls the viewport; the viewport box position is computed from the transform (no private copy).
- **Status-truth test**: the status-bar percentage equals the transform's `pixelsPerBeat` ratio after any zoom route.
- **Persistence round-trip test**: zoom in, scroll to bar 90, save, reopen — the viewport restores; `ViewportState` round-trips through the project save path.
- **Ledger test**: harness B's seam list no longer contains the wired viewport setters — the scan fails if any of them loses its production caller again.

## Non-Goals

- **The ruler's stale-Transport rebind** (`ArrangementCanvasFactory.java:49`, `TimelineRuler.java:118`) — Book 1's story 315 owns it. This story keeps all ruler *geometry* reads on the transform and must not capture project state by value anywhere new (book §8 Stage 3).
- **Strip/lane height unification for automation-lane expansion and fold state** (and the "Expand Track" context item) — story 342 completes `rowLayout` coverage; this story lands base-height lock-step scrolling.
- **`samplesPerBeat`/`sessionRateHz` feeds, waveform windowing, and everything else in the visual-truth contract** — story 342.
- **Drag ghost/snap rendering** — story 343 (its presenter translates positions through this transform).
- **Ledger-driven repaint economy** — story 347 (viewport changes become invalidation-ledger causes there; until then the existing repaint path repaints on transform change).
- **Marker/locator ruler flags and jump navigation** — existing story 032 (this story unblocks it; ruler flags only make sense once the ruler scrolls and zooms).
- **Browser waveform thumbnails** — existing story 027 (deferred scope).

## Technical Notes

- **Implements Stage 3 of `docs/design/INTERACTION_COMPLETENESS_DESIGN_BOOK.md` — "Arrangement Navigation: Zoom That Zooms, Scrolling, Minimap"** (§3.1 the viewport transform, §4.1 the arrangement rendering stack, §5.1 the navigation gesture contract). The book's stages run in **dependency order 344 → 345 → 341 → 342 → 343 → 346 → 347**: this story assumes story 344's focus-guarded shortcuts and story 345's harness-B wiring-seam ledger are in place.
- **Completes existing story 021 — "Waveform Zoom and Scroll with Minimap Navigation"** (its commit landed model classes and tests only; the models are well designed and are consumed as-is, per book §1.10).
- Files: `ViewNavigationController.java:847-885` (gesture routes retargeted to the navigator), `TrackStripController.java:1089/:1102` (context zoom), `MainController.java:4302-4304` (Home), `ArrangementCanvas.java:64/:162/:191/:197`, `TimelineRuler.java:159`, `main-view.fxml:144` (scroll/viewport container), `ArrangementNavigator.java:23` + `ZoomLevel`/`TrackHeightZoom`/`ScrollPosition`/`MinimapModel`/`ViewportState` (existing, dormant); new minimap view component.
- The load-bearing property of §4.1 is **one arrow direction**: gestures write the transform, every surface reads it, nothing else stores geometry. `ZoomLevel`'s status-bar reporting stays — it just becomes true.
- `ViewportState` persistence goes through the project save/load path (the book hands the expectation to `PERSISTENCE_INTEGRITY_DESIGN_BOOK.md` in §7); no format work beyond round-tripping the snapshot the model already defines. Atomic-write mechanics are story 331's.
- Unblocks: story 342 (peak-cache keys and waveform windows need live pixels-per-beat), story 343 (ghost/snap positions translate through the transform), story 347 (viewport changes become ledger causes), and existing story 032.
- Research backing: the `research-daw` skill's DAW-architecture analysis (Ardour/Audacity/LMMS editor-viewport patterns informing §3.1, per the book's Appendix B).
- Cross-refs: existing 021 (completed here), 315 (ruler transport rebind, Book 1), 342/343/346/347 (later stages), 344/345 (preceding stages), 331 (save mechanics), 032/027 (unblocked/adjacent).

## Resolution

**What the owner can now do.** Every track and bar of a session is reachable. Zoom zooms, and the status bar shows the zoom that is really on screen. Two scrollbars and a minimap move the view. Each project reopens at the zoom, track height and scroll it was saved with. While a close waits on disk work, the arrangement refuses every user navigation, an assistive technology's included.

By-hand check (owner-only: it starts the application):
1. `mvn clean package -DskipTests`, then `& ".\daw-app\target\daw-runtime\bin\daw.bat"`. Open a project with more tracks than the window shows and clips past the first screen, in the Arrangement view.
2. Hold Ctrl and turn the wheel over the lanes or the ruler: the beat under the pointer stays under it, and the ruler, the lanes and the minimap's frame change together. The status bar reads "Zoom in: 125%" from 100%, and "Zoom out: …" the other way. Over the track strips, Ctrl+wheel zooms about the view's centre. A trackpad pinch zooms about the pinch and shows "Zoom: …".
3. Turn the wheel: the tracks scroll up and down, and each strip stays beside its lane. Shift+wheel scrolls along the timeline, and the ruler and the lanes move together. Alt+wheel changes the track height, and the strips and lanes resize together.
4. With no text field focused, press + (also Shift+= or keypad +) and − (also keypad −). They zoom about the view's centre, as Ctrl+=, Ctrl+− and Window > Zoom In / Zoom Out do. A track strip's right-click menu offers Zoom In and Zoom Out, with the same result.
5. Press Home, or choose Window > Zoom to Fit. The width shows beat 0 to the last clip, MIDI note or automation point. The track height returns to the default and the view goes to the first track. The status bar reads "Zoom to fit: …" and the horizontal scrollbar goes away. In the Mixer view, Home moves the playhead to the start, and Ctrl+Home does that in every view.
6. A scrollbar shows on the right or along the bottom only when the content overflows the view. Dragging a scrollbar moves the view, and zooming or scrolling by any other route moves the scrollbar.
7. The minimap is the strip above the ruler. It shows each track's clips in the track's colour and frames the visible beats. Clicking outside the frame centres the view on that point. Dragging pans the view. A click inside the frame that doesn't move centres the view when you let go.
8. Zoom in, scroll to about bar 90, save, close and reopen the project: it opens at the same zoom, track height and position. Scrolling or zooming alone marks the project modified, so a close offers to save it (a read-only project never does).
9. Press Home on a very long session: the ruler's bar labels are a power of two bars apart, counted from bar 1, and never run into each other. Only a project whose content ends millions of beats out shows the fix. Below the old 65,536-bar stride the labels draw as before.
10. While a close waits on disk work, the window already holds off the mouse and the keys. A screen reader's action on the "Scroll through beats" or "Scroll through tracks" scrollbar is refused too: the view doesn't move, the scrollbar returns to its place, the status bar keeps its text, and the saved view is unchanged. Checking this by hand needs an assistive technology during a slow close. Otherwise `ArrangementNavigationAcceptanceTest.aClosedEditGateRefusesUserNavigationButNotTransportFollow` covers it.

**What was built.**
- *The transform.* One `ArrangementNavigator` lives in `ViewNavigationController` and is shared by `ArrangementCanvas`, `TimelineRuler`, the strips, the minimap and every hit test. It owns:
  - the horizontal zoom (`ZoomLevel`), the track height (`TrackHeightZoom`), the scroll (`ScrollPosition`) and the `MinimapModel`;
  - the row layout: per-row offsets, take-lane and automation sub-lane heights, and header height overrides;
  - the content extent, plus headroom while the playhead runs past the last clip.
- *Content extent.* `ArrangementOverview` gives the extent and the minimap the same beat ranges: clips, take-lane clips, MIDI notes, and automation points for the extent.
- *Strips.* `ArrangementTrackRows` (FXML) places each strip at the navigator's `rowTop` and clips it. The "TRACKS" header sits outside the rows.
- *Gestures.* `ArrangementViewportControls` adds the wheel and pinch filters to the canvas, ruler and strips, and two-way binds the two `ScrollBar`s.
- *Minimap.* `ArrangementMinimap` paints the overview and its frame.
- *Zoom routes and keys.* `ViewNavigationController.zoomArrangementAt`/`zoomArrangement`/`fitArrangement` are the zoom routes, and the status text comes from the navigator. In `KeyboardShortcutController`, bare +, − and Home act in the Arrangement and Workshop views, and the detached arrangement window gets its own zoom keys. `MenuConstructionService` adds Window > Zoom In / Zoom Out / Zoom to Fit. `TrackStripController`'s context zoom calls `zoomArrangement`. `DawAction.SKIP_TO_START` defaults to Ctrl+Home, and `HelpDialog` shows the new keys.
- *Persistence.* `ViewportState` moved to `daw.core.project`, and `DawProject` holds it. `ProjectSerializer` writes `<arrangement-viewport>` when the view differs from the default, and `ProjectDeserializer` reads it. `MainController.bindArrangementViewport` restores it, records each change, and marks the project dirty after a user navigation unless the project is read-only.
- *Layout.* `main-view.fxml` gains the minimap, a ruler host and both scrollbars, and loses the eight fixed beat labels.
- *Edit gate (this round).*
  - `ArrangementNavigator` takes a `BooleanSupplier`. `ViewNavigationController` passes `host::projectActionsAllowed`, read at each gesture. `userNavigation` returns `false` and runs nothing when the gate refuses.
  - `zoomArrangementAt`, `zoomArrangement`, `fitArrangement` and the pinch write the status bar only when the gesture ran. A refused scrollbar change calls `syncScrollbars()`.
  - The dirty-mark listener of `bindArrangementViewport` keeps its gate read at the top, as `ProjectActionGateScanTest` requires in the lambda that holds a dirty mark. It never refuses a navigation the navigator admitted: it runs only after `userNavigation` found the gate open, on the same FX call.
- *Ruler (this round).* `TimelineRuler.barLabelStride` returns a `long`, the 65,536-bar cap is gone, and the doubling stops only before overflow.
- *Time text (this round).* `TimelineRulerModel.formatTime` carries a 60th second into the minutes.

**What differs from the story text.**
- Harness B (story 345) isn't built, so there is no ledger to shrink. `ArrangementViewportWiringTest` reads production bytecode instead. `ArrangementCanvas.setPixelsPerBeat` and `TimelineRuler.setPixelsPerBeat` still have no production caller, but they now write the shared navigator.
- Story 344's focus guard isn't built. Bare +, − and Home have their own guard (`KeyboardShortcutController.editingText`, `arrangementAlias`): they do nothing in a text field or an editable spinner or combo box, when the key is bound to another action, or when the zoom action was rebound.
- Home was Skip to Start; its default is now Ctrl+Home (`DawAction`). Bare Home still skips to the start outside the Arrangement and Workshop views.
- Fit fits the width, not all the rows: it resets the track height and the vertical scroll (`ArrangementNavigator.fitAll`).
- Into story 342's Non-Goals: Expand Track / Collapse Track set the track's header height override, at least 120 px and scaled up with the track zoom (`TrackStripController.setTrackExpanded`), and the canvas and strips both follow it.
- Added: pinch zoom, horizontal scrolling for a horizontal-only wheel, the detached window's zoom keys, the playhead headroom, the dirty mark on navigation, and the edit-gate refusal.

**Rulings** (studio engineer).
- 341-R1: while the edit gate says no, every user navigation is refused outright, and nothing greys. The gate is read live in `ArrangementNavigator.userNavigation`, and the dirty-mark listener in `MainController.bindArrangementViewport` reads it again for the gate sentinel, a read that never refuses what the navigator admitted.
- 341-R2: transport follow, restore, layout and content-extent changes stay ungated. They still reach the saved view and never mark the project dirty. The scroll setters themselves are not gated.
- 341-R3: a read-only project allows navigation and is never marked dirty.
- 341-R4: a refused scrollbar change re-syncs the bar from the navigator at once.
- 341-R5: a refused zoom or fit writes no status text.
- 341-R6: bar labels are a power of two bars apart, counted from bar 1, doubled until neighbours don't touch, with only an overflow bound. The same rule applies in time display mode.
- 341-R7: the stride is a `long`. The `int` cast was a crash or hang path at extreme zoom-out.
- 341-R12: time display mode carries a 60th second into the minutes ("01:00:000", never "00:60:000") on bar labels and loop and punch tooltips.

**Known limits.**
- At any zoom, the tempo text and bar 1's label can overlap at the ruler's left edge (R9).
- A session extent above about 1e15 beats makes the window stop responding: the ruler's tick loop no longer advances (R13).
- The mixer and editor zoom levels aren't part of the saved view (R10).

## Verification

Windows, Maven 3.10.0, JDK 27, one process at a time:
- Run of record of the gate-sentinel fix (the dirty-mark listener's gate read restored), after that change. The scan was first reproduced failing, before the fix, with the same offender CI reported (`MainController.java:6946 markDirty()`).
  - `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ProjectActionGateScanTest,ExitWiringSourceTest,ArrangementViewportWiringTest,ArrangementNavigationAcceptanceTest,ArrangementNavigatorTest,ArrangementEditsAreRefusedWhileProjectActionsAreNotAllowedTest,ViewNavigationControllerTest,UndoHistoryWiringSentinelTest,OpenProjectAudioWiringTest,RelinkAndRenderGuardWiringTest,SourcePinnedWiringTest,MainControllerShrinkTest,MainControllerInitializationOrderTest,TransportSingleClockScanTest,AccessibleActionsWhileACloseWaitsEditNothingTest`
  - BUILD SUCCESS, 02:19 min.
  - daw-app "Tests run: 104, Failures: 0, Errors: 0, Skipped: 0"; the other modules ran no tests. `ProjectActionGateScanTest`: 2 tests, 0 failures.
  - No WSL run (no test branches on the operating system) and no Windows-only slow class (`MainController.java` is not on CONTRIBUTING.md's list). No test file changed.
- Run of record of the earlier round (ruler, time text, edit gate), after that round's last change: `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ArrangementNavigatorTest,ArrangementNavigationAcceptanceTest,ArrangementViewportWiringTest,ArrangementTimeExtentTest,ArrangementEditsAreRefusedWhileProjectActionsAreNotAllowedTest,ProjectInstallationInputFenceTest,ExitWiringSourceTest,UiScaleCanvasTextTest,TimelineRulerTest,TimelineRulerModelTest,LiveMasteringViewTest,MixerPluginLifetimeTest,PerformanceStageActivationTest,PerformanceStageDeactivationTest`
  - BUILD SUCCESS, 02:18 min.
  - 178 tests, 0 failures, 0 errors, 0 skipped: daw-core 30, daw-app 148.
- Tests added in the earlier round:
  - `ArrangementNavigatorTest.aClosedEditGateRefusesTheGestureUntilItOpens`
  - `ArrangementNavigationAcceptanceTest.aClosedEditGateRefusesUserNavigationButNotTransportFollow`
  - `UiScaleCanvasTextTest.aFittedFourMillionBeatSessionDrawsBarLabelsThatNeverRunIntoOneAnother`
  - `UiScaleCanvasTextTest.aFitWhoseMarksLieMoreThanTwoToTheThirtyTwoBarsApartStillDrawsItsLabels`
  - `TimelineRulerModelTest.shouldCarryARoundedLastMillisecondIntoTheMinutes`

  No existing assertion was deleted or changed.
- An earlier run of the same command had two failures:
  - in the new acceptance test, from a fault in the test, fixed before the run of record;
  - in `ProjectInstallationInputFenceTest.saveUndoDeleteAndAutosaveCannotCaptureOutgoingModelAfterTheTargetLeaseIsInstalled`, a class this round didn't touch, with a Mockito stubbing error at line 393. It passed in the run of record and alone afterwards (8 tests, 0 failures).
- Test times: `ArrangementNavigationAcceptanceTest` took 39.58 s for 8 tests. Each test builds the real arrangement from `main-view.fxml` with the production controller wiring (`ArrangementNavigationFixture`). It and `UiScaleCanvasTextTest` (2.956 s) carry `@Tag("slow")`. This round created no test class.
- The change to `TimelineRulerModel` falls under CONTRIBUTING.md's "When to run the slow classes locally" list (the transport), so the slow classes that test a Windows-only path were run on this machine, same command form with `-Dtest=ActiveProjectAliasTest,EveryOpenDoorRunsRecoveryFirstTest,AtomicFileWriterTest,OwnRetiringLockReopenTest,ProjectFileSymbolicLinkTest,ProjectRelativePersistenceContractTest,SaveAsCopiesTheProjectTest,JournalSessionRecoveryTest,TakeRecoveryAfterJvmKillContractTest,TakeRecoveryTest,AsioFormatChangeShimTest`: BUILD SUCCESS, 01:42 min.
  - Tests run, failures, errors, skipped: daw-sdk 21, 0, 0, 2; daw-core 176, 0, 0, 10; daw-app 39, 0, 0, 0.
  - Skipped by the classes themselves: `AsioFormatChangeShimTest` 2 (no `asioshim.dll` on this host); `AtomicFileWriterTest` 7, `JournalSessionRecoveryTest` 1 and `SaveAsCopiesTheProjectTest` 1 (they need POSIX permissions); `ProjectRelativePersistenceContractTest` 1 (disabled on Windows).
- CI: the PR's "Build & Test" check passed at b57579b5 (9m42s) and failed at 55749f00 with one failure, `ProjectActionGateScanTest.everyEditAWindowRaisesReadsTheProjectActionGate`, because the dirty-mark listener's gate read had been removed and the earlier targeted run did not name that sentinel (a source scan). This fix restores the read. The fix is uncommitted and CI hasn't seen it.

Not verified:
- Established only by reading the JavaFX 27 sources: `ScrollBar.executeAccessibleAction` turns INCREMENT, DECREMENT, BLOCK_INCREMENT, BLOCK_DECREMENT and SET_VALUE into `setValue` calls, which reach the gated value listener, and `ScrollBarSkin.positionThumb` places the thumb from the live `getValue()`. Not verified: that the operating system's accessibility layer maps its scroll actions onto these JavaFX actions; nothing was run with an assistive technology.
- The installation-pending half of `projectActionsAllowed()`; the new test closes the gate through the exit coordinator only.
- Time display mode at the extreme fits; both ruler tests draw bars/beats/ticks.
- No WSL run (no test branches on the operating system), no local full suite (this round changes no pom, no surefire setup and no shared test helper, so the full suite runs on CI after the push), no owner-only test.

Left for the owner:
- The commit and the push.
- The CI run on the PR.
- The by-hand check above.
- Replying to and resolving the two review comments on PR #998.
