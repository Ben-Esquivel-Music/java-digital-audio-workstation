---
title: "Waveform and Clip Visual Truth"
labels: ["bug", "ui", "arrangement-view", "rendering", "editing"]
---

# Waveform and Clip Visual Truth

## Motivation

The arrangement's visuals misrepresent the session — an engineer makes cut decisions from pixels that lie:

- **Waveforms ignore the clip's source window.** `ClipWaveformRenderer` always stretches the *entire* source buffer across the clip's on-timeline width — it takes no source-offset or source-length parameter (`ClipWaveformRenderer.java:83-85`). But `AudioClip.splitAt` gives *both* halves the full buffer, distinguished only by `sourceOffsetBeats` (`AudioClip.java:471/:484`), and playback honours the offset. So every split draws the whole waveform squeezed into each half, every trim redraws the wrong window, and a committed slip edit produces **zero visible change** — the feature looks broken because the renderer lies. The adjacent gain-envelope renderer call *does* receive `getSourceOffsetBeats` (`ClipOverlayRenderer.java:155-160`), proving an omission, not an architectural obstacle.
- **Two landed overlays never render because their feed was never wired.** The per-clip gain envelope is gated on `samplesPerBeat > 0` and the SRC-mismatch badge on `sessionRateHz > 0` (`ClipOverlayRenderer.java:155/:86-90`); the corresponding canvas setters (`ArrangementCanvas.java:175/:185`) have zero production callers — stories 140 and 126 are invisible dead weight.
- **The Editor view's "Audio Waveform" panel is permanently empty.** `AudioEditorView` constructs a `WaveformDisplay` under that header (`AudioEditorView.java:44-52,92`) and never loads clip samples into it; `WaveformDisplay.setWaveformData` (`WaveformDisplay.java:64`) has zero production callers repo-wide — Trim/Fade operate on a selection the user cannot see. Album Assembly's per-track "waveform preview" boxes are empty for the same reason (`AlbumAssemblyView.java:533/:538`, only ever iterated to dispose at `:296-303`).
- **The header shows a fake ruler.** Eight static Labels "1"…"8" styled as beat markers sit in `main-view.fxml:135` directly above the real `TimelineRuler` — two timelines on screen, the top one decoration that tracks nothing.
- **Geometry lies.** Left-panel strip rows are content-sized HBoxes while canvas lanes are a uniform 80 px (`ArrangementCanvas.java:75`) plus 60 px per expanded automation lane; "Expand Track" resizes only the strip to 120 px (`TrackStripController.java:1145-1148`), desynchronising every row below it, and clicks land on a different track than the row they appear beside. Folded automation lanes hit-test with the fixed `AUTOMATION_LANE_HEIGHT` constant (`ClipInteractionController.java:365/:528/:601`) instead of the canvas's fold-aware `automationLaneHeight(trackIndex)` (`ArrangementCanvas.java:616`) — a click in the 3 px folded summary strip creates a near-maximum breakpoint.
- **Edits behave dishonestly at the edges.** Right-edge trim caps at the drag-start duration even when source audio remains (`ClipTrimHandler.java:337-344`) — non-destructive trim behaves destructively. The pencil deposits a silent `AudioClip` on MIDI tracks (`ClipInteractionController.java:1004`) — drawn by the canvas, never played by the MIDI path.
- **The ruler converts frames at the wrong sample rate.** `sampleRate` defaults to 44.1 kHz (`TimelineRuler.java:105`), `setSampleRate` (`:244-257`) has zero production callers, and the default project is 96 kHz — a deserialized punch region (only production writer: `ProjectDeserializer.java:385`) draws ~2.18× too far right (`:461`).

## Goals

- **Source-window-correct waveform rendering**: the clip waveform renders exactly the window `[sourceOffset, sourceOffset + duration)` of the source buffer — splits, trims, and slips visibly change what is drawn, matching what plays.
- **The peak cache** (book §3.2): a per-clip pyramid of min/max summaries at power-of-two decimations, computed once per source buffer on a background thread, with the source window applied at paint time (slip/trim change the window, not the pyramid). Painting reads the level nearest the current pixels-per-beat and **never scans raw samples on the FX thread**. One cache serves the arrangement, the Editor panel, and Album previews.
- **The Editor "Audio Waveform" panel is fed** from the peak cache on selection change and after every destructive edit, with the playhead cursor bound.
- **Album Assembly previews are fed** per entry from the same cache.
- **`samplesPerBeat` and `sessionRateHz` are wired** on init, project load, and tempo change — the per-clip gain envelope renders (completing the feed half of existing story 140) and gains its editing gestures (breakpoint add/move/delete with undo — 140's remaining goal), and the SRC-mismatch badge appears on mismatched clips (completing existing story 126's badge feed).
- **The fake header beat-label row is deleted** — the live `TimelineRuler` is the only timeline on screen.
- **Strip/lane heights unify on the story-341 transform's `rowLayout`**: automation-lane expansion and fold state are mirrored, and "Expand Track" resizes through `rowLayout` so both surfaces move together — misalignment becomes structurally impossible, not carefully avoided.
- **Fold-aware automation hit heights**: interaction hit-testing uses `automationLaneHeight(trackIndex)`; the folded summary strip is read-only.
- **Right-edge trim re-extends** up to the true source length (the slip handler already computes it — reuse that computation), never beyond.
- **Pencil respects track kind**: on a MIDI track it creates/extends MIDI content or declines with a visible status reason — never a phantom `AudioClip` (silent no-ops are the defect class, book §9.8).
- **Ruler frame→beat honesty**: the ruler consumes the live session rate, so deserialized punch regions draw at their true position. (Punch *arming* stays with Book 2 — see Non-Goals.)

## Goals — Tests

- **Split-window test**: split a clip — each half draws its own source window (fails today: both halves draw the full buffer squeezed).
- **Slip-visibility test**: commit a slip edit — the drawn waveform visibly shifts by the slip amount (fails today: zero visible change).
- **Trim-window test**: left-trim a clip — the drawn peaks start at the new source offset, not at sample zero.
- **Peak-cache correctness test**: pyramid levels agree with a direct min/max computation over the same window; the paint path reads decimated levels only — a scan asserts no raw-sample access from the FX-thread painting code for waveforms.
- **Editor-panel test**: select a clip — the Editor waveform panel renders its window from the cache; a destructive edit refreshes it (fails today: `setWaveformData` never called).
- **Album-preview test**: each Album Assembly entry renders a waveform preview from the cache.
- **Gain-envelope test**: with a project loaded, the envelope renders; adding/moving/deleting a breakpoint round-trips through undo (completes story 140's editing goal).
- **SRC-badge test**: a 44.1 kHz import into a 96 kHz session shows the badge on the clip; matching-rate clips show none.
- **Header-deletion test**: a source/FXML scan asserts the static beat-label row is gone from `main-view.fxml`.
- **Alignment test**: with an automation lane expanded and a track "expanded", strip row N still aligns with lane N and hit-testing agrees (fails today).
- **Folded-lane test**: a click in a folded automation summary strip creates no breakpoint (fails today: near-max breakpoint).
- **Re-extend test**: trim a clip's right edge in, release, then drag it back out — it re-extends up to the true source length and clamps there.
- **Pencil-guard test**: pencil on a MIDI track never creates an `AudioClip`; the decline (or MIDI creation) is observable, with a status reason on decline.
- **Ruler-rate test**: in a 96 kHz project, a deserialized punch region draws at its correct beat position (fails today: ~2.18× too far right).

## Non-Goals

- **MIDI operation parity** (move/cut/copy/paste/duplicate/delete/split/glue/nudge/eraser) — story 346 owns op parity; this story owns only the pencil track-kind fix, and 346 asserts the guard holds across every op (binding scope split).
- **Punch arming, gestures, and capture gating** — story 328 and existing story 131 (`RECORDING_RELIABILITY_DESIGN_BOOK.md`); this story only makes the ruler's *drawing* honest.
- **Audio data existing after project reopen** — story 329 (`PERSISTENCE_INTEGRITY_DESIGN_BOOK.md` audio reload); until it lands, reopened projects have no samples for the cache to summarise.
- **Retiring the per-frame repaint loop and the no-raw-scan *harness* rule** — story 347 (this story lands the cache; 347 deletes the 60 fps rescan and enforces the pattern).
- **Browser row waveform thumbnails** — existing story 027 (deferred scope; becomes a small consumer of this cache).
- **The viewport transform itself** — story 341 (prerequisite; `rowLayout` lives there).
- **The ruler's stale-Transport rebind** — Book 1's story 315.

## Technical Notes

- **Implements Stage 4 of `docs/design/INTERACTION_COMPLETENESS_DESIGN_BOOK.md` — "Waveform and Clip Visual Truth"** (§3.2 the peak cache, §5.2 the visual truth contract). Dependency order 344 → 345 → **341 → 342** → 343 → 346 → 347: requires story 341's live viewport transform (peak-cache level selection and `rowLayout` both key off it).
- Files: `ClipWaveformRenderer.java:83-107` (windowed rendering; the per-pixel raw scan at `:93` is replaced by cache reads), `ClipOverlayRenderer.java:86-90/:155-160`, `AudioClip.java:471/:484` (model already correct — consumed, not changed), `ArrangementCanvas.java:75/:175/:185/:616`, `AudioEditorView.java:44-52,92`, `WaveformDisplay.java:64`, `AlbumAssemblyView.java:296-303/:533/:538`, `TrackStripController.java:1145-1148`, `ClipInteractionController.java:365/:528/:601/:1004`, `ClipTrimHandler.java:337-344`, `TimelineRuler.java:105/:244-257/:461`, `main-view.fxml:135` (delete the label row). New: the peak-cache store beside the waveform renderer.
- Peak-cache compute runs on a background thread and marshals results to the FX thread via the story-289 `FxDispatcher` seam; invalidation on destructive edits only (slip/trim re-window at paint time). Keyed on the source buffer so split halves share one pyramid.
- Harness-B ledger entries deleted by this story: `ArrangementCanvas.setSamplesPerBeat/:175`, `setSessionRateHz/:185`, `WaveformDisplay.setWaveformData/:64`, `TimelineRuler.setSampleRate/:244-257`.
- Research backing: the `research-daw` skill's DAW-architecture analysis — Audacity and Ardour both persist decimated peak summaries rather than rescanning samples; §3.2 follows that precedent.
- Cross-refs: story 341 (prerequisite), existing 140 + 126 (completed here), existing 027 (unblocked), story 328 / existing 131 (punch arming, Book 2), story 329 (audio reload, Book 3), story 346 (op parity + guard sweep), story 347 (render economy consumes the cache), story 315 (ruler rebind, Book 1). Honest take-lane rendering hooks here serve Book 2's comping story 328.

## Resolution

**What the owner can now do.** Audio clips, take lanes and the Editor's Audio Waveform panel draw the audio that plays, with gain envelope and rate badge. Editor Trim and Fades act on the shown clip alone; the Pencil edits gain points; trims, slips, Glue and the track renders keep to that audio; folded automation strips take no edit. A redone split, glue, duplicate, paste, Paste Over or Crop puts back the same clips, so redone later edits of them come back, and Export as WAV writes a take recorded at another rate at the right pitch and place.

By-hand check (owner-only: every step starts the application). Build and start it as README.md gives it: `mvn clean package -DskipTests`, then `& ".\daw-app\target\daw-runtime\bin\daw.bat"`.
1. Scissors-split a drum loop at a hit: each half shows its part. Ctrl+Alt-slip the second half a beat: its peaks follow on release; the hit heard at the split is the one drawn. Left trim: peaks start at the new edge. Tempo change: waveforms re-window; none past a source's end. A right-channel-only stereo hit shows. Fully zoomed in: flat blocks a few pixels wide, onset placeable to about a millisecond, smooth during playback.
2. Long import: plain body (colour and name), then waveform; no "Loading…" on a playing clip. Three takes, lanes shown: each draws its own.
3. Take recorded at 48 kHz, Audio Settings at 96 kHz: "↻ 48→96" bottom-left, clear of name and fade-in handle. Split and glue it: same pitch, same badge. Back at 48 kHz: no badge.
4. Select an audio clip, Ctrl+3 (Editor): the panel names it, showing only its window. Back in the Arrangement (Ctrl+1), split it: first half shown; undo: whole clip. Moved to another track: still shown. MIDI clip: "Select an audio clip to show its waveform". Cursor only while the playhead is in the clip.
5. Two clips on a track, one shown: Trim cuts 10 % off each end of it only, notification naming it; Fade In and Fade Out give it alone a 2-beat fade. Split the other clip, Ctrl+Z four times: split, fades, trim undone, nothing else moves. Remove its track: "No track or clip selected"; Trim, Fade In and Fade Out no longer shown.
6. Pencil-click an audio clip: a point on a flat line, level unchanged. Drag the middle of three points down 12 dB: on release, quieter there. Dragged into a neighbour, a point stops a frame short. Ctrl+Z undoes one gesture. Right-click the only point: gone, level unchanged. Envelope survives save and reopen.
7. Fold an automation lane holding a point with the strip's fold triangle: project marked modified. In the 3 px folded strip no tool's click, right-click or erase adds or removes a point; a Pointer click moves the playhead. Unfolded, Ctrl+Shift+F during a point drag: point back, no move in Edit > Undo.
8. Imported clip's right edge dragged in, released, dragged out: stops exactly at the audio's end, may overlap the next clip. A plain edge click changes nothing, even with snap on and the edge off grid. A Ctrl+Alt-slip stops at the source end.
9. Pencil on empty MIDI track space: no clip; status bar: "Pencil adds clips to audio tracks only. Notes on a MIDI track come from MIDI recording." Aux track: "Pencil adds clips to audio tracks only." Audio track: a clip.
10. Glue-click the seam of a split clip, one half slipped (or a clip and its Ctrl+D copy): nothing glued, no history entry; status bar: "Glue needs two clips that continue the same audio. The second clip does not start where the first clip's audio ends." A split vocal, one half gain-dipped, sounds the same glued. Glue a split clip, Pencil-add three points, drag the middle one down, Ctrl+Z five times, Ctrl+Shift+Z five times: the dip is drawn and heard again. Split a clip, erase the second half, Ctrl+Z twice, Ctrl+Shift+Z twice: the half stays erased.
11. Export as WAV (track's right-click menu) of trimmed, split, gain-dipped clips, played elsewhere: same sound, edges and dip. A take recorded with Audio Settings at 48 kHz (new projects are 96 kHz), trimmed to its second half: the file plays that half at the right pitch, from the clip's start to its end (not silence, and not an octave up ending halfway). (Freeze's audio is never played; see Known limits.)
12. Real audio device: play a dense session while opening a project with several 10-minute clips: no more dropouts than without waveforms (342-R21).

**What was built.**
- *Frame arithmetic.* New `ClipSourceFrames` (daw-core `core.audio`) mirrors the unchanged `RenderPipeline`'s frames per beat, source length and frame range, at the native rate (`SourceRateMetadata`) or the playback rate (`ArrangementCanvasFactory.Host.playbackRateHz`), tempo from `Transport.getTempo()`.
- *Bounce and glue.* `TrackBouncer.bounce` (Freeze, render-in-place, Export as WAV) applies each clip's window and gain as playback does, after converting a take at another native rate to the bounce rate (at Medium, kept nowhere; Export as WAV calls the overload taking the engine's `SampleRateConversionCache` and SRC Quality tier); `GlueClipsAction` follows 342-R13, and the Glue tool in `ClipInteractionController` refuses with a reason; `SetClipGainEnvelopeAction` can name its history entry.
- *Redo.* `GlueClipsAction`, `SplitClipAction`, `DuplicateClipsAction` and `PasteClipsAction` create their clips on the first applied execute and put the same instances back on redo, each first taking its origin's source through the new `AudioClip.takeSourceFrom` (path, segments, rate metadata, buffer); `ClipEditOperations.Result.redo` does the same for `TrackStripController`'s Paste Over and Crop, which run afresh when a clip they removed is no longer on the track.
- *Peaks* (new package `com.benesquivelmusic.daw.app.ui.peaks`). `PeakPyramid`: 64-frame base, power-of-two levels of min, max and mean square across channels. `PeakCache`: weakly keyed per buffer, one bounded virtual-thread compute per buffer, one `FxDispatcher` drain; `MainController.peakCache()` shares one per window.
- *Drawing.* `ClipWaveformRenderer.draw` takes a `PeakPyramid`, never a `float[][]`; `ClipOverlayRenderer.drawAudioClip` windows each clip through `ClipSourceFrames` and the new `ClipAudioPaint` record; new `TakeLaneRenderer` (out of `ArrangementCanvas`) draws take windows; `SourceRateMetadata.badgeLabel` formats kHz exactly.
- *Rate and tempo feed.* `ArrangementCanvas.setSamplesPerBeat` and `setSessionRateHz` are gone; `ArrangementCanvasFactory.create` takes the `PeakCache` and sets the canvas's timebase, read at every paint and hit test; `MainController` repaints on tempo changes and Audio Settings reconfigures.
- *Editor.* `SelectionModel.getClipFocus()` returns the new sealed `ClipFocus`; new `EditorWaveformFeed` feeds the shown clip's waveform and cursor; `EditorView` and `AudioEditorView` name the clip; `WaveformDisplay` gained a cursor; `ClipEditController`'s Editor Trim and Fade act on that clip alone; `ClipEditorFactory` passes its clip to the Workshop slot.
- *Gain points.* New pointer-only `ClipGainEnvelopeHandler` adds, drags and deletes, one `SetClipGainEnvelopeAction` per gesture, previewed through `ArrangementCanvas.setGainEnvelopes`; `ClipGainEnvelopeRenderer.addBreakpointAt` is removed.
- *Fold, trim, slip, Pencil.* `ArrangementCanvas.editableAutomationLane` gives no `AutomationLaneBounds` for a hidden or folded lane, and `ClipInteractionController` consumes presses in the folded strip and drops a point drag whose lane folds; `TrackStripController`'s fold triangle marks the project modified; `ClipTrimHandler` (`ClipTrimHandler.Deps`), `SlipToolHandler` and `ClipEditController`'s keyboard slip bound at `ClipSourceFrames.sourceLengthBeats` (342-R18); a trim released within 2 px commits nothing; `ClipInteractionController.handlePencilPress` applies 342-R20.

**What differs from the story text.**
- Already delivered: the ruler's rate (story 328; `ArrangementCanvasFactoryRulerRateTest`), the beat-label row's deletion, strip and lane alignment and Expand Track (story 341; `ArrangementTrackExpansionTest`, extended for a folded lane).
- No Album Assembly previews (342-R9).
- The badge test uses a take with rate metadata: imports are converted and carry none.
- No raw-sample source scan: the renderer takes pyramid data by type.
- A 64-frame base (342-R3); no invalidation: an audio edit installs a new buffer with its own pyramid.
- No Harness-B ledger (story 345 is not built); `ArrangementViewportWiringTest` reads production bytecode instead.
- Right-edge trim doesn't reuse the slip handler's length (it gave 0 for every imported clip); one helper serves trim, slip and keyboard slip.
- The Pencil declines on a MIDI track; it creates no notes.
- Added: Freeze, render-in-place and Export as WAV honour window and envelope and convert takes at another native rate; split, glue, duplicate, paste, Paste Over and Crop redo with the same clips; Glue keeps envelope and native rate and refuses a non-continuing pair; take lanes draw waveforms; the Editor follows the selection (it used to stay empty, and Trim and Fade hit every clip of a track); slip stops at the source end; a plain edge click changes nothing; the fold triangle marks the project modified.

**Rulings** (studio engineer).
- 342-R1: waveforms at the native rate with rate metadata, else the playback rate; gain points and badge at the playback rate; the transport's first tempo.
- 342-R2: one waveform folded across channels; never a mono sum.
- 342-R3: 64-frame base; coarsest level no wider than a pixel; flat blocks below the base.
- 342-R4: pending or failed peaks: plain body, no word; nothing outside the source.
- 342-R6: take lanes draw windowed waveforms through the same renderer and cache.
- 342-R7: the Editor shows the last selected audio clip in its own window; cursor only while the playhead is inside it.
- 342-R8: Editor Trim and fades act on the shown clip only, one undo entry each.
- 342-R10: Pencil adds a point on the curve or drags one within 8 px; right-click or Eraser on a point deletes it.
- 342-R11: deleting the last point restores `gainDb`; moves clamp between neighbours; abandoned drags commit nothing.
- 342-R13: glue keeps rate metadata and gain; refuses a second clip not continuing the first's source.
- 342-R15: badge names playback rate, bottom-left clear of trim zone and name, kHz exact.
- 342-R16: folded strip takes no automation edit; Pointer click locates; a fold abandons a drag.
- 342-R18: one source-length helper; right edge: the later of drag-start end and source end; a plain click changes nothing.
- 342-R20: Pencil clips only on AUDIO, BED_CHANNEL and AUDIO_OBJECT tracks; elsewhere a status-bar reason.
- 342-R21: one bounded compute per buffer, like `ClipRehydrator.defaultPermits()`; FX-only markers, no retry; no completion lost.
- 342-R26: the bounce (Freeze, render-in-place, Export as WAV) converts a take at another native rate to the bounce rate before its window and gain points, as playback does.
- 342-R27: Export as WAV converts through the engine's cache at its SRC Quality tier; Freeze and render-in-place convert at Medium; no bounce picks High on its own.
- 342-R28: window, length and gain points are taken in converted bounce-rate frames; a frame short stays silent, a frame long is cut.
- 342-R29: takes with no rate metadata or at the bounce rate are read as they are; out of memory, conversion time on the UI thread, stem export, the clamp and the mono spread stay Known limits.
- 342-R30: a redone glue puts back the same glued clip, so every redone later edit lands on it.
- 342-R31: a redone glue takes its source and audio from the first half as it is then; tempo or rate changes and comp recompiles in between stay Known limits.
- 342-R32: Split, Duplicate, Paste, Paste Over and Crop put back the same clips on redo, each taking its origin's source again.

**Known limits.**
- Waveforms ignore clip gain and gain points; no per-channel view; slip drags show a rectangle ghost.
- A window-edge pixel column can include up to one peak bucket of neighbouring audio; waveform length is the shortest channel's, playback's channel 0's.
- No badge on clips under about 29 px tall or on take lanes; on narrow clips it can reach the right trim zone.
- Peak computes queued for a closed project still run once, uncoordinated with audio-loading permits; an Error other than OutOfMemoryError in one leaves the plain body.
- Album Assembly previews stay empty (342-R9; story 345).
- Rate and tempo (342-R25): waveforms, gain points and trim bounds follow the first tempo, as playback does; gain points stay at their stored frame counts, so rate switches move them against the audio, and with an Audio Settings rate unlike the project's they sit against other audio in playback than in the track renders; a glue redone after a tempo change keeps its junction point's frame.
- Track renders (342-R29): Freeze and render-in-place convert at Medium; Export as WAV converts on the UI thread, holding the window for a long take the engine has not converted yet, and out of memory there writes nothing; with a project rate unlike the engine's, each exported take leaves a converted copy in the engine's conversion cache until the cache is next cleared, and an export's conversion can hold up playback's first conversion of another take; renders clamp to ±1.0 and put mono clips on every output channel; stem export doesn't convert takes at another native rate.
- Freeze renders audio nothing plays: no production code reads a track's frozen audio, so a frozen track keeps playing its clips through its inserts, and the project file keeps no frozen state.
- Reverse, time-stretch and fades change picture or status text, not sound (342-R22): nothing plays or renders reversed, stretched or faded.
- Strip and lane layout: strip panel blank beside sub-lanes; "Toggle Lane Fold" reports "Folded" while take lanes stay full height; Expand Track height ignores later vertical zoom.
- A right edge re-extended over the next clip overlaps it, summed, uncrossfaded; a clip slipped past its source end jumps back on its next slip.
- Glue treats slips under 0.001 beat as continuous, approximates curved envelope segments at the junction; when a comp recompile has replaced its halves since the undo, a redone glue does nothing, yet a redone move of its glued clip to another track still lands that clip there.
- A relink, a Save As or audio that finishes loading reaches only the clips on a track or its take lanes at that moment: a clip an undo puts back keeps the files and audio it had, and a redone copy whose origin is itself off the track (a paste after a cut) takes that origin's, which missed them too.
- A redone Copy Track is a new track, so redone edits of its clips don't come back.
- Gain points: range [-24, +12] dB (a file's point outside draws at the edge, jumping there when first moved vertically); points added on curves reshape their halves slightly; the next comp edit replaces a comp output clip's envelope.
- Gain-point hits: the 8 px radius reaches a neighbouring clip's edge point, deletable by Eraser or right-click; a drag cut off by the close fence stays drawn uncommitted until the next click; Pencil on an audio clip an old file saved on a MIDI track adds a point.
- While a gain point is dragged its new level is drawn but not heard: playback changes at the release.
- The hidden Editor redraws its cursor on playhead changes inside the shown clip; the unreachable Workshop clip-detail slot has no waveform and unhandled Trim and Fade buttons.

## Verification

Windows, Maven 3.10.0, JDK 27, one Maven process at a time, each run after the last change it covers:
- Run of record, 70 classes (added or changed classes, sentinels of changed files, existing users of changed APIs):
  - `mvn -B -o -pl daw-app -am test -DskipNativeBuild=true -Dsurefire.failIfNoSpecifiedTests=false -Dtest=ClipSourceFramesTest,GlueClipsActionTest,TrackBouncerTest,SourceRateMetadataTest,TakeCompingCompileTest,SupersededCompOutputTest,AssetRelinkerTest,ClipRehydratorTest,TrackFreezeServiceTest,TrackFreezeServiceCacheTest,RenderInPlaceServiceTest,BatchFreezeTracksActionTest,TrackFreezeControllerTest,BundleExportServiceTest,StemExporterTest,SetClipGainEnvelopeActionTest,SlipEditServiceTest,ClipInteractionControllerTest,ArrangementCanvasFactoryRulerRateTest,PeakPyramidTest,PeakCacheTest,ClipWaveformRendererTest,ClipOverlayRendererTest,ClipPlaceholderRenderingTest,ArrangementCanvasWaveformTest,ArrangementCanvasTest,RestoredTakeLanesCanvasTest,ClipGainEnvelopeRendererTest,ProjectOpenRehydratesAudioTest,FailureSpineWiringSourceTest,ArrangementTimeExtentTest,ArrangementNavigationAcceptanceTest,ArrangementNavigatorTest,ArrangementCanvasSnapshotTest,EditorWaveformFeedTest,AudioEditorViewTest,EditorViewTest,EditorViewSnapshotTest,SelectionModelTest,ToolbarAndEditorEditsAreRefusedWhileProjectActionsAreNotAllowedTest,ClipEditorFactoryTest,ViewNavigationControllerTest,PerformanceStageActivationTest,PerformanceStageDeactivationTest,CloseProjectResetsToUntitledTest,GpuCanvasWaveformMigrationTest,LiveAnalyzerIdleDisplayTest,VisualizationDockablesRegisteredTest,VisualizationInDockManifestTest,WorkshopClipDetailHostWiringTest,WorkshopClipDetailTest,MidiEditorViewTest,OpenProjectAudioWiringTest,ClipTrimHandlerTest,ClipEditControllerTest,AutomationLaneCanvasTest,ArrangementTrackExpansionTest,ArrangementEditsAreRefusedWhileProjectActionsAreNotAllowedTest,TrackStripControllerTest,RelinkAndRenderGuardWiringTest,ProjectActionGateScanTest,UndoHistoryWiringSentinelTest,ExitWiringSourceTest,SourcePinnedWiringTest,MainControllerShrinkTest,MainControllerInitializationOrderTest,HostCallbackRemovalTest,LegacyHardcodedColorAuditTest,RunLaterConsolidationTest,ArrangementViewportWiringTest`
  - BUILD SUCCESS, 02:09 min. Tests run, failures, errors, skipped: daw-sdk 15, 0, 0, 0; daw-core 247, 0, 0, 0; daw-app 603, 0, 0, 0. Both snapshot classes passed, goldens unchanged.
- The story changes `core.audio`, `core.export` and `sdk.audio`, on CONTRIBUTING.md's "When to run the slow classes locally" list, so the Windows-only slow classes ran, same command form with `-Dtest=ActiveProjectAliasTest,EveryOpenDoorRunsRecoveryFirstTest,AtomicFileWriterTest,OwnRetiringLockReopenTest,ProjectFileSymbolicLinkTest,ProjectRelativePersistenceContractTest,SaveAsCopiesTheProjectTest,JournalSessionRecoveryTest,TakeRecoveryAfterJvmKillContractTest,TakeRecoveryTest,AsioFormatChangeShimTest`.
  - BUILD SUCCESS, 01:10 min. Tests run, failures, errors, skipped: daw-sdk 21, 0, 0, 2; daw-core 176, 0, 0, 10; daw-app 39, 0, 0, 0.
  - Skipped by the classes themselves: `AsioFormatChangeShimTest` 2 (no `asioshim.dll` on the library path and no asioshim registered on this host; not forced); `AtomicFileWriterTest` 7, `JournalSessionRecoveryTest` 1 and `SaveAsCopiesTheProjectTest` 1 (need POSIX permissions); `ProjectRelativePersistenceContractTest` 1 (disabled on Windows).
- `ClipOverlayRendererTest.java` and `ClipWaveformRendererTest.java` were converted to CRLF, with no other change, before the run of record.
- No story test branches on the operating system: no WSL run needed.
- New test classes (surefire times in the run of record): `ArrangementCanvasWaveformTest` 0.425 s, tagged slow because it took 1.707 s in one targeted run; `ClipSourceFramesTest` 0.232 s, `EditorWaveformFeedTest` 0.121 s, `PeakCacheTest` 0.008 s, `PeakPyramidTest` 0.008 s, none at 1.5 s.
- Deleted assertions: `ClipGainEnvelopeRendererTest`'s two `addBreakpointAt` tests (the clicked-dB add that 342-R10 replaces; the helper is gone). `ClipWaveformRendererTest`'s four smoke tests of the old `float[][]` API became three pixel tests of the pyramid API. Other changed tests only adapt to the new signatures or to 342-R8.
- Same-instance redo and bounce conversion (342-R26 to 342-R32), run after their last change:
  - Run of record, 71 classes (`AudioClipTest` and `UndoManagerTest` each name one class in daw-sdk and one in daw-core): same command form with `-Dtest=AudioClipTest,UndoManagerTest,RealTimeSafeContractTest,ClipSourceFramesTest,DuplicateClipsActionTest,GlueClipsActionTest,LiveMasterBusTest,PasteClipsActionTest,SampleRateConversionCacheTest,SetClipGainEnvelopeActionTest,SplitClipActionTest,SupersededCompOutputTest,TakeCompingCompileTest,BundleExportServiceTest,StemExporterTest,TrackBouncerTest,AssetRelinkerTest,ClipRehydratorTest,ProjectContextNoThreadLocalTest,BatchFreezeTracksActionTest,RenderInPlaceServiceTest,TrackFreezeServiceCacheTest,TrackFreezeServiceTest,FailureSpineStaysOffTheRenderPathTest,AppProjectWritesGoThroughTheAtomicWriterTest,ArpeggiatorOrphanViewRetiredTest,ArrangementEditsAreRefusedWhileProjectActionsAreNotAllowedTest,CheckpointRetentionSettingsWiringTest,ClipEditOperationsTest,ClipInteractionControllerTest,CloseThenContinueIsNotALayoutPresetTest,CompToolHandlerTest,DefaultAudioEngineControllerTest,EveryRawDialogCanBeClosedTest,EditorWaveformFeedTest,EngineBinderConformanceTest,ExitCoordinatorSourceTest,ExitWiringSourceTest,FailureSpineWiringSourceTest,HostCallbackRemovalTest,InputBlockPublishersShareTheDropHandlerScanTest,ClipDialogRemovedTest,LegacyHardcodedColorAuditTest,MainControllerShrinkTest,NoSyntheticLevelFeedScanTest,MixerControlTruthScanTest,NoInlineLiteralsInSettingsShellTest,NoNoopNotificationManagerInProductionTest,NoSurfaceHostInterfaceRemainsTest,NoSwitchOnPluginIdTest,NoSyntheticAnalyzerFeedScanTest,NumericClassAuditTest,NoClassNameFieldAnywhereTest,ProjectActionGateScanTest,ProjectNameChangesMarkNothingDirtyTest,RecordPathStorageLocationScanTest,ReentrancyGuardRemovalTest,RelinkAndRenderGuardWiringTest,RemovedViewClassesGoneTest,RescuedTakeRegistryRoleScanTest,RunLaterConsolidationTest,SaveAsWiringSourceTest,SourcePinnedWiringTest,UiScaleSourceSheetsTest,TrackFreezeControllerTest,TrackStripControllerTest,TransportTimeSourceRetiredTest,UndoHistoryWiringSentinelTest,VmFxThreadQueryScanTest`. BUILD SUCCESS, 02:56 min; daw-sdk 12, 0, 0, 0; daw-core 519, 0, 0, 0; daw-app 380, 0, 0, 0.
  - The Windows-only slow classes, same list as above: BUILD SUCCESS, 01:11 min; daw-sdk 21, 0, 0, 2; daw-core 176, 0, 0, 10; daw-app 39, 0, 0, 0; the same skips by the classes themselves, `AsioFormatChangeShimTest`'s not forced.
  - Before the change, `TrackBouncerTest.aTrimmedTakeAtAnotherNativeRateBouncesItsWindowConvertedToTheBounceRate` failed at line 288: "Expecting actual: 0.0f to be greater than: 0.1f".
  - Tests added: `AudioClipTest.takeSourceFromSwapsASegmentedSourceAndAPlainOneEitherWay`; `GlueClipsActionTest.aRedoneGainEditAfterARedoneGlueLandsOnTheMergedClipThatPlays` and `aRedoneGlueTakesTheAudioThatLandedOnItsHalvesWhileItWasUndone`; `SplitClipActionTest.aRedoneDeleteOfTheSecondHalfAfterARedoneSplitKeepsThatHalfOffTheTrack` and `aRedoneSplitPutsBackItsSecondHalfWithTheAudioRelinkedWhileItWasUndone`; `DuplicateClipsActionTest.aRedoneDeleteOfTheCopyAfterARedoneDuplicateKeepsTheCopyOffTheTrack` and `aRedoneDuplicatePutsBackTheCopyWithTheAudioRelinkedWhileItWasUndone`; `PasteClipsActionTest.aRedoneDeleteOfThePastedClipAfterARedonePasteKeepsItOffTheTrack` and `aRedonePastePutsBackThePastedClipWithTheAudioRelinkedWhileItWasUndone`; `ClipEditOperationsTest.aRedonePasteOverPutsBackItsClipsWithTheAudioRelinkedWhileItWasUndone` and `aRedoneCropPutsBackItsTrimmedCopyWithTheAudioRelinkedWhileItWasUndone`; `TrackBouncerTest.aTrimmedTakeAtAnotherNativeRateBouncesItsWindowConvertedToTheBounceRate`; `ArrangementEditsAreRefusedWhileProjectActionsAreNotAllowedTest.anExportedTakeAtAnotherNativeRateIsHeardInItsTrimmedWindow`. No assertion deleted, no new test class.
  - The export test shows the converted window in the WAV, not which cache or tier converted it.

Not verified: no by-hand step was run (owner-only), and no run used a real audio device. The ordering after Remove Track (the panel empties when the queued track-list update arrives) was traced in the code, not tested through the production supplier.

Left for the owner:
- The commit (one commit) and the push.
- Replying to and resolving the two review threads on PR 999 (discussion_r4773347120 and discussion_r4773347166).
- The CI run on the PR: the full suite runs there, not locally.
- The by-hand checks of the Resolution, including step 12 on a real audio device.
