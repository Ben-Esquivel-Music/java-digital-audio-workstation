package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.core.audio.*;
import com.benesquivelmusic.daw.core.automation.*;
import com.benesquivelmusic.daw.core.clip.LockedClipException;
import com.benesquivelmusic.daw.core.midi.MidiClip;
import com.benesquivelmusic.daw.core.project.edit.RippleEditService;
import com.benesquivelmusic.daw.core.project.edit.RippleValidationException;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.edit.RippleMode;
import javafx.beans.value.ObservableValue;
import javafx.scene.Cursor;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Window;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Translates mouse events on the {@link ArrangementCanvas} into model
 * operations based on the currently active {@link EditTool}.
 *
 * <p>This controller follows the same extraction pattern used by
 * {@link TrackStripController} and {@link TransportController}: it is a
 * package-private final class taking a {@link Deps} record of direct functional
 * dependencies (story 293 retired the former {@code Host} callback-up
 * interface) and constructor injection of all dependencies.</p>
 */
final class ClipInteractionController {

    private static final Logger LOG = Logger.getLogger(ClipInteractionController.class.getName());
    static final String GLUE_NEEDS_SAME_AUDIO = "Glue needs two clips that continue the same audio.";
    static final String GLUE_SECOND_DOES_NOT_CONTINUE_FIRST =
            "The second clip does not start where the first clip's audio ends.";
    static final String GLUE_NEEDS_LOADED_AUDIO =
            "Glue needs these clips' audio: they play different gains and their audio is not loaded.";
    static final String PENCIL_AUDIO_TRACKS_ONLY = "Pencil adds clips to audio tracks only.";
    static final String PENCIL_MIDI_NOTES_FROM_RECORDING = "Notes on a MIDI track come from MIDI recording.";

    /**
     * How far, in pixels on either axis, the pointer may travel between press
     * and release for the gesture to count as a click rather than a drag. The
     * empty-space click (the rubber-band release) and the take-lane click use
     * it through {@link #isClick}; the clip-edge trim applies it to the
     * horizontal travel alone, since a trim moves only along the timeline. A
     * travel of exactly this many pixels is still a click.
     */
    static final double CLICK_SLOP_PX = 2.0;

    /** Default duration in beats for newly created (pencil) clips. */
    static final double DEFAULT_NEW_CLIP_DURATION = 4.0;

    /**
     * Story 293 — direct collaborators replacing the retired {@code Host}
     * callback-up interface (CONTROL_SYNCHRONIZATION_DESIGN_BOOK §9). A plain
     * data carrier of functional dependencies. This controller is init-only
     * (not reconstructed on project load), so the swappable {@code undoManager}
     * is a {@link Supplier} read fresh on every access; geometry getters,
     * tool/ripple/selection state, and the action seams are all functional
     * dependencies bound by {@link ArrangementCanvasFactory}.
     *
     * @param tracks           the live track list
     * @param activeTool       the active edit tool
     * @param undoManager      the live undo manager (swappable)
     * @param pixelsPerBeat    horizontal zoom in pixels per beat
     * @param scrollXBeats     horizontal scroll offset in beats
     * @param snapEnabled      whether snap-to-grid is active
     * @param gridResolution   the active grid resolution
     * @param beatsPerBar      beats per bar
     * @param refreshCanvas    requests a canvas repaint
     * @param seekToPosition   seeks the transport to a beat
     * @param selectionModel   the selection model
     * @param updateStatusBar  writes a status-bar message
     * @param rippleMode       the live ripple mode
     * @param showNotification surfaces a notification (level, message)
     * @param projectTempoBpm  project tempo in BPM (trim and slip source-length math)
     * @param onTimeStretchClip opens the time-stretch dialog (story 042)
     * @param onPitchShiftClip  opens the pitch-shift dialog (story 042)
     * @param projectActionsAllowed the window's edit gate, read by the clip
     *                          context menus' items, which an assistive
     *                          technology can activate without an input
     *                          event (PR #989 review 5711460812); the canvas's
     *                          pointer gestures are input events the window's
     *                          fence consumes while a close waits
     * @param playbackRateHz    the rate playback runs at (the glue's
     *                          envelope frames, trim and slip source length)
     * @param markProjectDirty  marks the live project dirty — for a change
     *                          that is not an undo entry and so escapes the
     *                          undo-history dirty path (a take audition that
     *                          discards comp edits)
     */
    record Deps(Supplier<List<Track>> tracks,
                Supplier<EditTool> activeTool,
                Supplier<UndoManager> undoManager,
                DoubleSupplier pixelsPerBeat,
                DoubleSupplier scrollXBeats,
                BooleanSupplier snapEnabled,
                Supplier<GridResolution> gridResolution,
                IntSupplier beatsPerBar,
                Runnable refreshCanvas,
                DoubleConsumer seekToPosition,
                Supplier<SelectionModel> selectionModel,
                Consumer<String> updateStatusBar,
                Supplier<RippleMode> rippleMode,
                BiConsumer<NotificationLevel, String> showNotification,
                DoubleSupplier projectTempoBpm,
                Runnable onTimeStretchClip,
                Runnable onPitchShiftClip,
                BooleanSupplier projectActionsAllowed,
                DoubleSupplier playbackRateHz,
                Runnable markProjectDirty) {
    }

    private final ArrangementCanvas canvas;
    private final Deps deps;
    private final ClipTrimHandler trimHandler;
    private final ClipFadeHandler fadeHandler;
    private final SlipToolHandler slipHandler;
    private final ClipGainEnvelopeHandler gainEnvelopeHandler;
    private final Tooltip fadeTooltip = new Tooltip();

    // Drag state for pointer tool
    private AudioClip dragClip;
    private Track dragSourceTrack;
    private int dragSourceTrackIndex = -1;
    private double dragStartBeat;
    private double dragPressX;
    private double dragPressY;
    private boolean groupDrag;
    // Time-selection snapshot captured at drag-start, before the click clears it.
    private OptionalDouble dragSelectionStart = OptionalDouble.empty();
    private OptionalDouble dragSelectionEnd = OptionalDouble.empty();

    // Time selection drag state
    private boolean selectionDragging;
    private boolean selectionDragShift;
    private double selectionDragAnchorBeat;

    // Rubber-band (marquee) clip selection drag state
    private boolean rubberBandDragging;
    private boolean rubberBandShift;
    private double rubberBandAnchorX;
    private double rubberBandAnchorY;

    // Pointer click-to-locate over a take lane or a folded automation strip: a seek-only gesture
    private boolean subLaneLocating;
    private double subLaneLocateAnchorX;
    private double subLaneLocateAnchorY;

    /**
     * Identifies which edge of the time selection is being dragged for
     * fine-tuning the selection boundaries.
     */
    enum SelectionEdge {
        LEFT,
        RIGHT
    }

    private SelectionEdge selectionHandleDrag;

    /**
     * Original clip start-beat captured at drag-begin so the advisor's
     * cancel-revert (Esc) can restore the clip's position.
     */
    private double dragClipOriginalStartBeat;

    /** Draws the clip drag from the shared advisor's state; shows nothing until both are installed. */
    private final ClipDragFeedback dragFeedback;

    /**
     * Whether the window the canvas is in now has the focus; null outside a
     * window. Held so its listener lives as long as the canvas does.
     */
    private final ObservableValue<Boolean> canvasWindowFocused;

    // Drag state for automation breakpoint moves
    private AutomationPoint dragAutomationPoint;
    private AutomationLane dragAutomationLane;
    private int dragAutomationTrackIndex = -1;
    private double dragAutomationOriginalBeat;
    private double dragAutomationOriginalValue;

    // Comp tool drag state
    private CompToolHandler compToolHandler;

    ClipInteractionController(ArrangementCanvas canvas, Deps deps) {
        this.canvas = Objects.requireNonNull(canvas, "canvas must not be null");
        this.deps = Objects.requireNonNull(deps, "deps must not be null");
        this.trimHandler = new ClipTrimHandler(new ClipTrimHandler.Deps(
                deps.pixelsPerBeat(),
                deps.scrollXBeats(),
                canvas::mainLaneHeight,
                deps.tracks(),
                deps.undoManager(),
                deps.snapEnabled(),
                deps.gridResolution(),
                deps.beatsPerBar(),
                deps.refreshCanvas(),
                canvas::trackIndexAtY,
                canvas::computeLaneY,
                this::sourceLengthBeats));
        this.fadeHandler = new ClipFadeHandler(new ClipFadeHandler.Deps(
                deps.pixelsPerBeat(),
                deps.scrollXBeats(),
                deps.tracks(),
                deps.undoManager(),
                deps.snapEnabled(),
                deps.gridResolution(),
                deps.beatsPerBar(),
                deps.refreshCanvas(),
                canvas::trackIndexAtY,
                canvas::computeLaneY));
        this.slipHandler = new SlipToolHandler(new SlipToolHandler.Deps(
                deps.pixelsPerBeat(),
                deps.undoManager(),
                this::sourceLengthBeats,
                deps.refreshCanvas(),
                deps.showNotification(),
                canvas::setSlipPreview));
        this.gainEnvelopeHandler = new ClipGainEnvelopeHandler(new ClipGainEnvelopeHandler.Deps(
                deps.pixelsPerBeat(),
                deps.scrollXBeats(),
                canvas::envelopeFramesPerBeat,
                deps.tracks(),
                deps.activeTool(),
                deps.undoManager(),
                deps.refreshCanvas(),
                canvas::trackIndexAtY,
                canvas::computeLaneY,
                canvas::mainLaneHeight));
        canvas.setGainEnvelopes(gainEnvelopeHandler::envelopeOf);
        this.dragFeedback = new ClipDragFeedback(canvas, deps.tracks());
        this.canvasWindowFocused = canvas.sceneProperty()
                .flatMap(Scene::windowProperty)
                .flatMap(Window::focusedProperty);
    }

    /**
     * Installs mouse event handlers on the arrangement canvas.
     */
    void install() {
        canvas.setOnMousePressed(this::onMousePressed);
        canvas.setOnMouseDragged(this::onMouseDragged);
        canvas.setOnMouseReleased(this::onMouseReleased);
        canvas.setOnMouseMoved(this::onMouseMoved);
        canvas.setSelectionModel(deps.selectionModel().get());
        // Ensure the canvas can receive key events so the Esc filter fires.
        canvas.setFocusTraversable(true);
        // Esc cancels the in-progress clip drag with the cancel-revert
        // animation timings from the shared AnimationProfile (story 197).
        canvas.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, ev -> {
            if (ev.getCode() == javafx.scene.input.KeyCode.ESCAPE && dragClip != null) {
                cancelClipDragInProgress();
                ev.consume();
            }
        });
        // A window that loses the pointer or the focus (Alt+Tab mid-drag) sends
        // no mouse release on Windows; the drag ends as Esc ends it.
        canvasWindowFocused.addListener((observable, wasFocused, focused) -> {
            if (!Boolean.TRUE.equals(focused)) {
                cancelClipDragInProgress();
            }
        });
        updateCursor();
    }

    /**
     * Updates the cursor on the arrangement canvas based on the active tool.
     */
    void updateCursor() {
        if (deps.activeTool().get() != EditTool.PENCIL) {
            gainEnvelopeHandler.abandonDrag();
        }
        if (deps.activeTool().get() != EditTool.POINTER) {
            // A tool change ends a clip drag in progress as Esc does; the rest of its gesture moves nothing.
            cancelClipDragInProgress();
        }
        showToolCursor();
    }

    private void showToolCursor() {
        Cursor cursor = switch (deps.activeTool().get()) {
            case POINTER -> Cursor.DEFAULT;
            case PENCIL -> Cursor.CROSSHAIR;
            case ERASER -> Cursor.HAND;
            case SCISSORS -> Cursor.CROSSHAIR;
            case GLUE -> Cursor.HAND;
            case COMP -> Cursor.CROSSHAIR;
        };
        canvas.setCursor(cursor);
    }

    // ── Hit testing ──────────────────────────────────────────────────────────

    /**
     * Resolves the track index at the given Y pixel coordinate.
     *
     * @return the track index, or -1 if outside all lanes
     */
    int trackIndexAt(double y) {
        return canvas.trackIndexAtY(y);
    }

    /**
     * Resolves the beat position at the given X pixel coordinate.
     */
    double beatAt(double x) {
        return x / deps.pixelsPerBeat().getAsDouble() + deps.scrollXBeats().getAsDouble();
    }

    /** Where the clip's source runs out, in beats, as playback reads it; {@code 0} when unknown (342-R18). */
    private double sourceLengthBeats(AudioClip clip) {
        return ClipSourceFrames.sourceLengthBeats(clip,
                deps.playbackRateHz().getAsDouble(), deps.projectTempoBpm().getAsDouble());
    }

    /**
     * Finds the audio clip at the given beat on the specified track,
     * or {@code null} if none.
     */
    AudioClip clipAt(Track track, double beat) {
        for (AudioClip clip : track.getClips()) {
            if (beat >= clip.getStartBeat() && beat < clip.getEndBeat()) {
                return clip;
            }
        }
        return null;
    }

    /**
     * Finds the MIDI clip at the given beat on the specified MIDI track,
     * or {@code null} if the track is not a MIDI track or the beat is
     * outside the MIDI clip's rendered bounds.
     */
    MidiClip midiClipAt(Track track, double beat) {
        if (track.getType() != TrackType.MIDI) {
            return null;
        }
        MidiClip midiClip = track.getMidiClip();
        if (midiClip.isEmpty()) {
            return null;
        }
        double startBeat = SelectionModel.midiClipStartBeat(midiClip);
        double endBeat = SelectionModel.midiClipEndBeat(midiClip);
        if (beat >= startBeat && beat < endBeat) {
            return midiClip;
        }
        return null;
    }

    /**
     * Returns whether {@code y} is over one of the take lanes under track
     * {@code trackIndex} while a tool other than {@link EditTool#COMP} is
     * active. Take lanes are the COMP tool's surface (story 328, book §5.6):
     * their auditions are COMP gestures too, and every other tool would
     * resolve the main-lane clip at the pointer's beat ({@link #clipAt}),
     * which is the comp drawn above the lane, not the take under it.
     */
    private boolean isOverTakeLaneOutsideCompTool(int trackIndex, double y) {
        return deps.activeTool().get() != EditTool.COMP
                && canvas.takeLaneIndexAtY(trackIndex, y) >= 0;
    }

    private boolean isOverFoldedAutomationStrip(int trackIndex, double y) {
        return trackIndex >= 0 && canvas.isYInAutomationLane(y)
                && canvas.editableAutomationLane(trackIndex).isEmpty();
    }

    /**
     * Arms the seek-only click of a read-only sub-lane: the Pointer's
     * primary click without Shift, as on empty space, where the rubber-band
     * release never seeks under Shift.
     */
    private void armSubLaneLocate(MouseEvent event) {
        if (deps.activeTool().get() == EditTool.POINTER && event.getButton() == MouseButton.PRIMARY
                && !event.isShiftDown()) {
            subLaneLocating = true;
            subLaneLocateAnchorX = event.getX();
            subLaneLocateAnchorY = event.getY();
        }
    }

    private void restoreDraggedAutomationPoint() {
        dragAutomationPoint.setTimeInBeats(dragAutomationOriginalBeat);
        dragAutomationPoint.setValue(dragAutomationOriginalValue);
        dragAutomationLane.sortPoints();
    }

    private void endAutomationDrag() {
        dragAutomationPoint = null;
        dragAutomationLane = null;
        dragAutomationTrackIndex = -1;
        updateCursor();
    }

    /**
     * Tests whether the given X coordinate is within the draggable handle
     * zone of either selection edge. Returns the hit edge, or {@code null}
     * if no handle was hit.
     */
    SelectionEdge hitTestSelectionHandle(double x) {
        SelectionModel sm = deps.selectionModel().get();
        if (!sm.hasSelection()) {
            return null;
        }
        double leftX = (sm.getStartBeat() - deps.scrollXBeats().getAsDouble()) * deps.pixelsPerBeat().getAsDouble();
        double rightX = (sm.getEndBeat() - deps.scrollXBeats().getAsDouble()) * deps.pixelsPerBeat().getAsDouble();
        double threshold = ArrangementCanvas.SELECTION_HANDLE_WIDTH;
        if (Math.abs(x - leftX) <= threshold) {
            return SelectionEdge.LEFT;
        }
        if (Math.abs(x - rightX) <= threshold) {
            return SelectionEdge.RIGHT;
        }
        return null;
    }

    /**
     * Snaps a beat position to the grid if snap-to-grid is enabled.
     */
    private double snapBeat(double beat) {
        if (deps.snapEnabled().getAsBoolean()) {
            return SnapQuantizer.quantize(beat, deps.gridResolution().get(), deps.beatsPerBar().getAsInt());
        }
        return Math.max(0.0, beat);
    }

    /**
     * Updates the selection model, arrangement canvas overlay, and status bar
     * to reflect the given selection range.
     */
    private void applySelection(double startBeat, double endBeat) {
        SelectionModel sm = deps.selectionModel().get();
        if (startBeat < endBeat) {
            sm.setSelection(startBeat, endBeat);
            canvas.setSelectionRange(true, startBeat, endBeat);
            double duration = endBeat - startBeat;
            deps.updateStatusBar().accept(String.format(
                    "Selection: %.2f – %.2f (%.2f beats)", startBeat, endBeat, duration));
        } else {
            sm.clearSelection();
            canvas.setSelectionRange(false, 0, 0);
            deps.updateStatusBar().accept("");
        }
    }

    /**
     * Clears the current time selection and updates the canvas overlay and
     * status bar. Does not trigger a full canvas refresh — the caller is
     * responsible for invoking {@link Deps#refreshCanvas()} if needed.
     */
    private void clearTimeSelection() {
        deps.selectionModel().get().clearSelection();
        canvas.setSelectionRange(false, 0, 0);
        deps.updateStatusBar().accept("");
    }

    // ── Mouse event handlers ─────────────────────────────────────────────────

    private void onMousePressed(MouseEvent event) {
        // Ensure the canvas has focus so Esc key events are received.
        if (!canvas.isFocused()) {
            canvas.requestFocus();
        }
        // Neither a clip drag nor a take-lane locate outlives its gesture: one
        // whose release never came through (or that the tool changed under)
        // does not carry into this one — it would otherwise take over this
        // gesture's release. The other gesture states are not reset here.
        cancelClipDragInProgress();
        dragFeedback.finishRevert();
        subLaneLocating = false;
        gainEnvelopeHandler.abandonDrag();
        int trackIndex = trackIndexAt(event.getY());
        double beat = beatAt(event.getX());

        // A folded automation lane is a 3 px summary of points the person
        // cannot see: no tool edits through it, and the press never reaches
        // the clip tools below. The Pointer's click still locates (342-R16).
        if (isOverFoldedAutomationStrip(trackIndex, event.getY())) {
            armSubLaneLocate(event);
            event.consume();
            return;
        }

        // ── Automation lane interaction ─────────────────────────────────────
        if (trackIndex >= 0 && canvas.isYInAutomationLane(event.getY())) {
            Track track = deps.tracks().get().get(trackIndex);
            AutomationParameter param = canvas.getAutomationParameter(track);
            Optional<ArrangementCanvas.AutomationLaneBounds> bounds = canvas.editableAutomationLane(trackIndex);
            if (param != null && bounds.isPresent()) {
                AutomationLane lane = track.getAutomationData().getLane(param);
                double autoLaneY = bounds.get().top();
                double autoLaneH = bounds.get().height();

                AutomationPoint hitPoint = lane == null ? null
                        : AutomationLaneRenderer.hitTestBreakpoint(
                                lane, event.getX(), event.getY(), param,
                                autoLaneY, autoLaneH,
                                deps.pixelsPerBeat().getAsDouble(), deps.scrollXBeats().getAsDouble());

                if (event.getButton() == MouseButton.SECONDARY
                        || deps.activeTool().get() == EditTool.ERASER) {
                    // Right-click or Eraser tool → remove breakpoint
                    if (hitPoint != null) {
                        deps.undoManager().get().execute(
                                new RemoveAutomationPointAction(lane, hitPoint));
                        deps.refreshCanvas().run();
                    }
                    return;
                }

                if (event.getButton() != MouseButton.PRIMARY) {
                    return;
                }

                if (hitPoint != null) {
                    // Start dragging an existing breakpoint
                    dragAutomationPoint = hitPoint;
                    dragAutomationLane = lane;
                    dragAutomationTrackIndex = trackIndex;
                    dragAutomationOriginalBeat = hitPoint.getTimeInBeats();
                    dragAutomationOriginalValue = hitPoint.getValue();
                    canvas.setCursor(Cursor.MOVE);
                } else {
                    // Click on empty area → add a new breakpoint
                    double value = AutomationLaneRenderer.yToValue(
                            event.getY(), param, autoLaneY, autoLaneH);
                    value = Math.max(param.getMinValue(),
                            Math.min(param.getMaxValue(), value));
                    AutomationPoint newPoint = new AutomationPoint(
                            Math.max(0, beat), value);
                    AutomationLane addLane = track.getAutomationData()
                            .getOrCreateLane(param);
                    deps.undoManager().get().execute(
                            new AddAutomationPointAction(addLane, newPoint));
                    deps.refreshCanvas().run();
                }
                return;
            }
        }

        // ── Take lanes: COMP only ─────────────────────────────────────────────
        // Every other tool resolves main-lane clips by beat alone, so a press
        // here would edit the comp drawn above the lane rather than the take
        // under the pointer. Inert, and consumed so it never reaches them —
        // except that the Pointer's primary click still locates the playhead
        // (seek on a release without drag): no selection, no drag, no menu.
        // Shift-click does not seek, as on empty space, where the rubber-band
        // release never seeks under Shift. The two paths tell a click from a
        // drag with the same travel test (isClick), but they do not agree in
        // full: empty space also seeks on a drag that covers no beats (a
        // purely vertical one), where a take lane seeks only on a click.
        if (isOverTakeLaneOutsideCompTool(trackIndex, event.getY())) {
            armSubLaneLocate(event);
            event.consume();
            return;
        }

        // ── Normal clip interaction ──────────────────────────────────────────

        // A gain point under the pointer wins over the fade, trim and clip
        // gestures and menus (342-R10).
        if (gainEnvelopeHandler.handlePress(event.getX(), event.getY(), event.getButton())) {
            if (gainEnvelopeHandler.isDragging()) {
                canvas.setCursor(Cursor.MOVE);
            }
            return;
        }

        // Right-click on a fade handle → show curve type context menu
        if (event.getButton() == MouseButton.SECONDARY
                && deps.activeTool().get() == EditTool.POINTER && trackIndex >= 0) {
            ClipFadeHandler.HandleHit fadeHit = fadeHandler.hitTestHandle(event.getX(), event.getY());
            if (fadeHit != null) {
                showFadeCurveContextMenu(fadeHit, event);
                return;
            }
        }

        // Right-click on a clip body → show clip context menu (Story 042 —
        // entry point for Time-Stretch / Pitch-Shift dialogs).
        if (event.getButton() == MouseButton.SECONDARY
                && deps.activeTool().get() == EditTool.POINTER && trackIndex >= 0) {
            Track ctxTrack = deps.tracks().get().get(trackIndex);
            AudioClip ctxClip = clipAt(ctxTrack, beat);
            if (ctxClip != null) {
                // Ensure the right-clicked clip is part of the selection so
                // the controller acts on it (mirrors common DAW behaviour).
                SelectionModel sm = deps.selectionModel().get();
                boolean alreadySelected = sm.getSelectedClips().stream()
                        .anyMatch(e -> e.clip() == ctxClip);
                if (!alreadySelected) {
                    sm.clearClipSelection();
                    sm.selectClip(ctxTrack, ctxClip);
                    deps.refreshCanvas().run();
                }
                showClipContextMenu(event);
                return;
            }
        }

        if (event.getButton() != MouseButton.PRIMARY) {
            return;
        }

        // Check for slip-edit activation: Ctrl+Alt+drag inside a clip body.
        // Slip must win over trim/fade so Ctrl+Alt near an edge still slips.
        // Story 139 — docs/user-stories/139-slip-edit-within-clip.md.
        if (deps.activeTool().get() == EditTool.POINTER && trackIndex >= 0
                && event.isShortcutDown() && event.isAltDown()) {
            Track slipTrack = deps.tracks().get().get(trackIndex);
            AudioClip audioHit = clipAt(slipTrack, beat);
            if (audioHit != null) {
                slipHandler.beginAudioSlip(slipTrack, audioHit, event.getX());
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
            MidiClip midiHit = midiClipAt(slipTrack, beat);
            if (midiHit != null) {
                slipHandler.beginMidiSlip(midiHit, event.getX());
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
        }

        // Check for fade handle activation before trim edges
        if (deps.activeTool().get() == EditTool.POINTER && trackIndex >= 0) {
            ClipFadeHandler.HandleHit fadeHit = fadeHandler.hitTestHandle(event.getX(), event.getY());
            if (fadeHit != null) {
                fadeHandler.beginFade(fadeHit.clip(), fadeHit.handle());
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
        }

        // Check for trim edge activation before normal tool handling
        if (deps.activeTool().get() == EditTool.POINTER && trackIndex >= 0) {
            ClipTrimHandler.EdgeHit hit = trimHandler.hitTestEdge(event.getX(), event.getY());
            if (hit != null) {
                trimHandler.beginTrim(hit.track(), hit.clip(), hit.edge(), event.getX());
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
        }

        // Check for selection handle activation (pointer tool)
        if (deps.activeTool().get() == EditTool.POINTER) {
            SelectionEdge handleHit = hitTestSelectionHandle(event.getX());
            if (handleHit != null) {
                selectionHandleDrag = handleHit;
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
        }

        if (trackIndex < 0) {
            if (deps.activeTool().get() == EditTool.POINTER) {
                // Click below all tracks: start selection or clear
                beginTimeSelectionDrag(beat, event.isShiftDown());
            }
            return;
        }
        Track track = deps.tracks().get().get(trackIndex);

        switch (deps.activeTool().get()) {
            case POINTER -> handlePointerPress(track, trackIndex, beat, event);
            case PENCIL -> handlePencilPress(track, beat);
            case ERASER -> handleEraserPress(track, beat);
            case SCISSORS -> handleScissorsPress(track, beat);
            case GLUE -> handleGluePress(track, beat);
            case COMP -> handleCompPress(track, trackIndex, beat, event);
        }
    }

    private void onMouseDragged(MouseEvent event) {
        if (gainEnvelopeHandler.isDragging()) {
            gainEnvelopeHandler.updateDrag(event.getX(), event.getY());
            return;
        }

        // Automation breakpoint dragging
        if (dragAutomationPoint != null && dragAutomationLane != null) {
            Track track = deps.tracks().get().get(dragAutomationTrackIndex);
            AutomationParameter param = canvas.getAutomationParameter(track);
            Optional<ArrangementCanvas.AutomationLaneBounds> bounds =
                    canvas.editableAutomationLane(dragAutomationTrackIndex);
            if (param != null && bounds.isPresent()) {
                double autoLaneY = bounds.get().top();
                double autoLaneH = bounds.get().height();
                double newBeat = Math.max(0, beatAt(event.getX()));
                double newValue = AutomationLaneRenderer.yToValue(
                        event.getY(), param, autoLaneY, autoLaneH);
                newValue = Math.max(param.getMinValue(),
                        Math.min(param.getMaxValue(), newValue));
                dragAutomationPoint.setTimeInBeats(newBeat);
                dragAutomationPoint.setValue(newValue);
                dragAutomationLane.sortPoints();
                deps.refreshCanvas().run();
            } else {
                // The lane was hidden or folded under the drag: abandon it (342-R16).
                restoreDraggedAutomationPoint();
                deps.refreshCanvas().run();
                endAutomationDrag();
            }
            return;
        }

        if (slipHandler.isSlipping()) {
            slipHandler.updateSlip(event.getX());
            return;
        }

        if (fadeHandler.isFading()) {
            fadeHandler.updateFade(event.getX());
            deps.refreshCanvas().run();
            return;
        }

        if (trimHandler.isTrimming()) {
            int trackIndex = trackIndexAt(event.getY());
            // updateTrim applies the trim and computes the clamped preview beat
            // but does not trigger a redraw — we do a single refresh below.
            trimHandler.updateTrim(event.getX(), trackIndex);
            canvas.setTrimPreview(trimHandler.getPreviewBeat(), trimHandler.getPreviewTrackIndex());
            deps.refreshCanvas().run();
            return;
        }

        // Selection handle drag
        if (selectionHandleDrag != null) {
            updateSelectionHandleDrag(event.getX());
            return;
        }

        // Rubber-band clip selection drag
        if (rubberBandDragging) {
            canvas.setRubberBand(true, rubberBandAnchorX, rubberBandAnchorY,
                    event.getX(), event.getY());
            return;
        }

        // Time selection drag
        if (selectionDragging) {
            double snappedBeat = snapBeat(beatAt(event.getX()));
            double lo = Math.min(selectionDragAnchorBeat, snappedBeat);
            double hi = Math.max(selectionDragAnchorBeat, snappedBeat);
            if (lo < hi) {
                applySelection(lo, hi);
            }
            deps.refreshCanvas().run();
            return;
        }

        if (dragClip == null) {
            return;
        }
        if (deps.activeTool().get() != EditTool.POINTER) {
            cancelClipDragInProgress();
            return;
        }
        // The model moves only at the release; this draws where it would land.
        dragFeedback.show(clipDragDestinationAt(event.getX(), event.getY()), dragSnap(), event.getY());
    }

    private void onMouseReleased(MouseEvent event) {
        // Complete a take-lane click-to-locate: seek as an empty-space click
        // does, unless the pointer moved — a drag there does nothing — or the
        // tool changed under the gesture, which abandons it.
        if (subLaneLocating) {
            subLaneLocating = false;
            if (deps.activeTool().get() == EditTool.POINTER
                    && isClick(subLaneLocateAnchorX, subLaneLocateAnchorY, event.getX(), event.getY())) {
                deps.seekToPosition().accept(snapBeat(beatAt(event.getX())));
                deps.refreshCanvas().run();
            }
            return;
        }

        if (gainEnvelopeHandler.isDragging()) {
            gainEnvelopeHandler.completeDrag(event.getX(), event.getY());
            updateCursor();
            return;
        }

        // Complete automation breakpoint drag — register undo action
        if (dragAutomationPoint != null && dragAutomationLane != null) {
            Track track = deps.tracks().get().get(dragAutomationTrackIndex);
            AutomationParameter param = canvas.getAutomationParameter(track);
            Optional<ArrangementCanvas.AutomationLaneBounds> bounds =
                    canvas.editableAutomationLane(dragAutomationTrackIndex);
            if (param != null && bounds.isPresent()) {
                double autoLaneY = bounds.get().top();
                double autoLaneH = bounds.get().height();
                double newBeat = Math.max(0, beatAt(event.getX()));
                double newValue = AutomationLaneRenderer.yToValue(
                        event.getY(), param, autoLaneY, autoLaneH);
                newValue = Math.max(param.getMinValue(),
                        Math.min(param.getMaxValue(), newValue));
                // Restore original position so MoveAutomationPointAction can
                // capture the correct before/after state
                restoreDraggedAutomationPoint();
                deps.undoManager().get().execute(new MoveAutomationPointAction(
                        dragAutomationLane, dragAutomationPoint,
                        newBeat, newValue));
                deps.refreshCanvas().run();
            } else {
                // Lane hidden, folded or parameter cleared mid-drag — restore
                // the point to its original position to avoid leaving it
                // stranded at the preview position with no undo action.
                restoreDraggedAutomationPoint();
                deps.refreshCanvas().run();
            }
            endAutomationDrag();
            return;
        }

        if (slipHandler.isSlipping()) {
            slipHandler.completeSlip(event.getX());
            updateCursor();
            return;
        }

        // Complete comp tool swipe
        if (compToolHandler != null && compToolHandler.isSwipeActive()) {
            double beat = Math.max(0.0, beatAt(event.getX()));
            compToolHandler.endSwipe(beat);
            compToolHandler = null;
            deps.refreshCanvas().run();
            updateCursor();
            return;
        }

        if (fadeHandler.isFading()) {
            fadeHandler.completeFade(event.getX());
            updateCursor();
            return;
        }

        if (trimHandler.isTrimming()) {
            // Clear the visual trim preview before completing the trim so that
            // any refresh triggered inside completeTrim() does not render a
            // stale cyan preview line.
            canvas.setTrimPreview(-1.0, -1);
            trimHandler.completeTrim(event.getX());
            updateCursor();
            return;
        }

        // Complete selection handle drag
        if (selectionHandleDrag != null) {
            updateSelectionHandleDrag(event.getX());
            selectionHandleDrag = null;
            updateCursor();
            return;
        }

        // Complete rubber-band clip selection drag
        if (rubberBandDragging) {
            canvas.setRubberBand(false, 0, 0, 0, 0);
            double x1 = rubberBandAnchorX;
            double y1 = rubberBandAnchorY;
            double x2 = event.getX();
            double y2 = event.getY();
            double beatStart = beatAt(Math.min(x1, x2));
            double beatEnd = beatAt(Math.max(x1, x2));
            boolean dragged = !isClick(x1, y1, x2, y2);
            if (dragged && beatStart < beatEnd) {
                List<Track> coveredTracks = tracksInYRange(y1, y2);
                if (!coveredTracks.isEmpty()) {
                    if (rubberBandShift) {
                        deps.selectionModel().get().addClipsInRegion(coveredTracks, beatStart, beatEnd);
                    } else {
                        deps.selectionModel().get().selectClipsInRegion(coveredTracks, beatStart, beatEnd);
                    }
                }
            } else if (!rubberBandShift) {
                // Click without drag (non-shift) — clear selections and seek
                deps.selectionModel().get().clearClipSelection();
                clearTimeSelection();
                double snappedBeat = snapBeat(beatAt(event.getX()));
                deps.seekToPosition().accept(snappedBeat);
            }
            rubberBandDragging = false;
            rubberBandShift = false;
            deps.refreshCanvas().run();
            return;
        }

        // Complete time selection drag
        if (selectionDragging) {
            double snappedBeat = snapBeat(beatAt(event.getX()));
            double lo = Math.min(selectionDragAnchorBeat, snappedBeat);
            double hi = Math.max(selectionDragAnchorBeat, snappedBeat);
            if (lo < hi) {
                applySelection(lo, hi);
            } else if (!selectionDragShift) {
                // Click without drag (non-shift) — clear selection and seek
                clearTimeSelection();
                deps.seekToPosition().accept(snappedBeat);
            }
            // When shift was held and lo == hi, the existing selection is
            // preserved (no-op) rather than unexpectedly cleared.
            selectionDragging = false;
            selectionDragShift = false;
            deps.refreshCanvas().run();
            return;
        }

        if (deps.activeTool().get() != EditTool.POINTER || dragClip == null) {
            // A clip drag the tool changed under is abandoned with its
            // gesture, not left armed for a later release to complete.
            cancelClipDragInProgress();
            return;
        }
        // The same computation drew the ghost: the clips land where it was.
        ClipDragDestination destination = clipDragDestinationAt(event.getX(), event.getY());
        if (!destination.valid()) {
            deps.updateStatusBar().accept(destination.reason());
            cancelClipDragInProgress();
            return;
        }
        boolean landed;
        try {
            landed = commitClipDrag(destination);
        } catch (LockedClipException e) {
            deps.updateStatusBar().accept(e.getMessage());
            landed = false;
        }
        if (!landed) {
            cancelClipDragInProgress();
            return;
        }

        dragClip = null;
        dragSourceTrack = null;
        dragSourceTrackIndex = -1;
        groupDrag = false;
        dragSelectionStart = OptionalDouble.empty();
        dragSelectionEnd = OptionalDouble.empty();
        dragFeedback.commit();
        showToolCursor();
    }

    /** Where the clip drag in progress would land with the pointer at {@code (x, y)}. */
    private ClipDragDestination clipDragDestinationAt(double x, double y) {
        ClipDragDestination.Gesture gesture = new ClipDragDestination.Gesture(dragClip, dragSourceTrack,
                dragSourceTrackIndex, dragStartBeat - dragClip.getStartBeat(), groupDrag,
                groupDrag ? deps.selectionModel().get().getSelectedClips() : List.of());
        return ClipDragDestination.compute(gesture, beatAt(x), trackIndexAt(y), isClick(dragPressX, dragPressY, x, y),
                deps.tracks().get(), dragSnap());
    }

    private DragSnap dragSnap() {
        boolean enabled = deps.snapEnabled().getAsBoolean();
        return new DragSnap(enabled, enabled ? deps.gridResolution().get() : null, deps.beatsPerBar().getAsInt());
    }

    /**
     * Moves the dragged clips to {@code destination}, a valid one.
     *
     * @return whether the release landed: {@code false} when a ripple move was refused
     */
    private boolean commitClipDrag(ClipDragDestination destination) {
        if (groupDrag) {
            // Group move: move all selected clips by the same delta
            int trackDelta = destination.trackDelta();
            double beatDelta = destination.beatDelta();
            List<ClipboardEntry> selected = deps.selectionModel().get().getSelectedClips();
            if (destination.moves()) {
                List<Map.Entry<Track, AudioClip>> entries = new ArrayList<>();
                for (ClipboardEntry entry : selected) {
                    entries.add(Map.entry(entry.sourceTrack(), entry.clip()));
                }
                deps.undoManager().get().execute(new GroupMoveClipsAction(
                        entries, beatDelta, trackDelta, deps.tracks().get()));
                // After cross-track move, update the selection's track mapping
                // so that subsequent operations reference the correct tracks.
                if (trackDelta != 0) {
                    var movedClips = new java.util.HashSet<AudioClip>(entries.size());
                    for (Map.Entry<Track, AudioClip> e : entries) {
                        movedClips.add(e.getValue());
                    }
                    deps.selectionModel().get().clearClipSelection();
                    for (Track t : deps.tracks().get()) {
                        for (AudioClip c : t.getClips()) {
                            if (movedClips.contains(c)) {
                                deps.selectionModel().get().toggleClipSelection(t, c);
                            }
                        }
                    }
                }
                deps.refreshCanvas().run();
            } else {
                // Click without drag on a multi-selected clip — collapse to single selection
                deps.selectionModel().get().selectClip(dragSourceTrack, dragClip);
                deps.refreshCanvas().run();
            }
            return true;
        }
        Track targetTrack = destination.grabbedTarget();
        if (targetTrack == dragSourceTrack) {
            // Same track — only move the beat position
            return !destination.moves() || executeMove(dragClip, dragSourceTrack, destination.snappedStart());
        }
        // Cross-track move: remove from source, update position, add to target
        // (Ripple semantics do not apply to cross-track moves — the source
        // track closes the gap only when an explicit delete occurs.)
        deps.undoManager().get().execute(new CrossTrackMoveAction(
                dragSourceTrack, targetTrack, dragClip, destination.snappedStart()));
        deps.refreshCanvas().run();
        return true;
    }

    /**
     * Executes a same-track clip move, routing through the {@link RippleEditService}
     * when the project's {@link RippleMode} is active. Falls back to a plain
     * {@link MoveClipAction} when ripple is {@link RippleMode#OFF}.
     *
     * @return {@code false} when ripple validation refused the move (the user
     *         is notified), {@code true} when it moved
     */
    private boolean executeMove(AudioClip clip, Track track, double newStartBeat) {
        RippleMode mode = deps.rippleMode().get();
        if (mode == RippleMode.OFF) {
            deps.undoManager().get().execute(new MoveClipAction(track, clip, newStartBeat));
            deps.refreshCanvas().run();
            return true;
        }
        try {
            deps.undoManager().get().execute(RippleEditService.buildRippleMove(
                    clip, track, newStartBeat, mode, deps.tracks().get(),
                    dragSelectionStart, dragSelectionEnd));
            deps.refreshCanvas().run();
            return true;
        } catch (RippleValidationException e) {
            deps.showNotification().accept(NotificationLevel.ERROR,
                    "Move cancelled — ripple would overlap clips: " + e.getMessage());
            return false;
        }
    }

    private void onMouseMoved(MouseEvent event) {
        int trackIndex = trackIndexAt(event.getY());
        if (isOverTakeLaneOutsideCompTool(trackIndex, event.getY())
                || isOverFoldedAutomationStrip(trackIndex, event.getY())) {
            // No handle or clip a press could act on (see onMousePressed):
            // the default cursor, not the tool's, which would promise one.
            Tooltip.uninstall(canvas, fadeTooltip);
            canvas.setCursor(Cursor.DEFAULT);
            return;
        }
        if (deps.activeTool().get() == EditTool.POINTER) {
            // Check fade handles first
            ClipFadeHandler.HandleHit fadeHit = fadeHandler.hitTestHandle(event.getX(), event.getY());
            if (fadeHit != null) {
                canvas.setCursor(Cursor.H_RESIZE);
                fadeTooltip.setText(ClipFadeHandler.tooltipFor(fadeHit));
                Tooltip.install(canvas, fadeTooltip);
                return;
            }
            Tooltip.uninstall(canvas, fadeTooltip);

            ClipTrimHandler.EdgeHit hit = trimHandler.hitTestEdge(event.getX(), event.getY());
            if (hit != null) {
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }

            // Check selection handles
            SelectionEdge handleHit = hitTestSelectionHandle(event.getX());
            if (handleHit != null) {
                canvas.setCursor(Cursor.H_RESIZE);
                return;
            }
        } else {
            Tooltip.uninstall(canvas, fadeTooltip);
        }
        updateCursor();
    }

    // ── Tool-specific handlers ───────────────────────────────────────────────

    private void handlePointerPress(Track track, int trackIndex, double beat, MouseEvent event) {
        AudioClip clip = clipAt(track, beat);
        if (clip != null) {
            // Snapshot the time selection before clearing it so executeMove
            // can still honour selection-gated ripple on mouse-release.
            SelectionModel sm = deps.selectionModel().get();
            dragSelectionStart = sm.hasSelection()
                    ? OptionalDouble.of(sm.getStartBeat()) : OptionalDouble.empty();
            dragSelectionEnd = sm.hasSelection()
                    ? OptionalDouble.of(sm.getEndBeat()) : OptionalDouble.empty();
            // Click on an audio clip
            clearTimeSelection();
            if (event.isShiftDown()) {
                deps.selectionModel().get().toggleClipSelection(track, clip);
                deps.refreshCanvas().run();
            } else if (deps.selectionModel().get().isClipSelected(clip)
                       && deps.selectionModel().get().getSelectedClips().size() > 1) {
                // Clip is already part of a multi-selection — start group drag
                // without resetting the selection
                groupDrag = true;
                dragClip = clip;
                dragSourceTrack = track;
                dragSourceTrackIndex = trackIndex;
                dragStartBeat = beat;
                dragPressX = event.getX();
                dragPressY = event.getY();
                dragClipOriginalStartBeat = clip.getStartBeat();
                dragFeedback.begin(clip, event.getScreenX(), event.getScreenY());
            } else {
                deps.selectionModel().get().selectClip(track, clip);
                deps.refreshCanvas().run();
                groupDrag = false;
                dragClip = clip;
                dragSourceTrack = track;
                dragSourceTrackIndex = trackIndex;
                dragStartBeat = beat;
                dragPressX = event.getX();
                dragPressY = event.getY();
                dragClipOriginalStartBeat = clip.getStartBeat();
                dragFeedback.begin(clip, event.getScreenX(), event.getScreenY());
            }
            LOG.fine(() -> "Pointer: selected clip '" + clip.getName() + "' at beat " + beat);
            return;
        }
        // Check for MIDI clip hit
        MidiClip midiClip = midiClipAt(track, beat);
        if (midiClip != null) {
            clearTimeSelection();
            if (event.isShiftDown()) {
                deps.selectionModel().get().toggleMidiClipSelection(track, midiClip);
            } else {
                deps.selectionModel().get().selectMidiClip(track, midiClip);
            }
            deps.refreshCanvas().run();
            LOG.fine(() -> "Pointer: selected MIDI clip on track '" + track.getName() + "' at beat " + beat);
            return;
        }
        // Empty space in a track lane — begin rubber-band clip selection
        beginRubberBandDrag(event.getX(), event.getY(), event.isShiftDown());
    }

    /**
     * Begins a time selection drag. If Shift is held and a selection exists,
     * extends the existing selection to the new beat; otherwise starts a new
     * selection from the clicked beat.
     *
     * <p>The playhead is also moved to the clicked position so that the user
     * gets immediate feedback (consistent with the prior seek-on-click
     * behavior).</p>
     */
    private void beginTimeSelectionDrag(double beat, boolean shiftDown) {
        double snappedBeat = snapBeat(beat);
        SelectionModel sm = deps.selectionModel().get();
        selectionDragShift = shiftDown && sm.hasSelection();
        if (selectionDragShift) {
            // Extend selection: anchor is the farther existing edge
            double distToStart = Math.abs(snappedBeat - sm.getStartBeat());
            double distToEnd = Math.abs(snappedBeat - sm.getEndBeat());
            if (distToStart <= distToEnd) {
                selectionDragAnchorBeat = sm.getEndBeat();
            } else {
                selectionDragAnchorBeat = sm.getStartBeat();
            }
            double lo = Math.min(selectionDragAnchorBeat, snappedBeat);
            double hi = Math.max(selectionDragAnchorBeat, snappedBeat);
            if (lo < hi) {
                applySelection(lo, hi);
            }
        } else {
            // Clear previous selection and start new drag
            clearTimeSelection();
            selectionDragAnchorBeat = snappedBeat;
        }
        selectionDragging = true;
        // Seek immediately so the playhead moves to the click position
        deps.seekToPosition().accept(snappedBeat);
    }

    /**
     * Begins a rubber-band (marquee) clip selection drag. The anchor pixel
     * coordinates are stored and updated as the user drags to form a 2D
     * selection rectangle. On release, all clips that overlap the rectangle
     * are selected via the selection model.
     *
     * <p>If Shift is held, the rubber-band selection is additive — clips
     * within the rectangle are added to the existing selection.</p>
     */
    private void beginRubberBandDrag(double x, double y, boolean shiftDown) {
        rubberBandDragging = true;
        rubberBandShift = shiftDown;
        rubberBandAnchorX = x;
        rubberBandAnchorY = y;
        if (!shiftDown) {
            deps.selectionModel().get().clearClipSelection();
            clearTimeSelection();
        }
    }

    /**
     * Returns all tracks whose clip lanes overlap the vertical pixel range
     * between {@code y1} and {@code y2} (in canvas space).
     */
    private List<Track> tracksInYRange(double y1, double y2) {
        double topY = Math.min(y1, y2);
        double bottomY = Math.max(y1, y2);
        List<Track> result = new java.util.ArrayList<>();
        for (int i = 0; i < deps.tracks().get().size(); i++) {
            double laneTop = canvas.computeLaneY(i);
            double laneBottom = laneTop + canvas.mainLaneHeight(i);
            if (laneTop < bottomY && laneBottom > topY) {
                result.add(deps.tracks().get().get(i));
            }
        }
        return result;
    }

    /**
     * Updates the selection boundary corresponding to the active handle drag.
     */
    private void updateSelectionHandleDrag(double x) {
        double beat = snapBeat(beatAt(x));
        SelectionModel sm = deps.selectionModel().get();
        double start = sm.getStartBeat();
        double end = sm.getEndBeat();
        if (selectionHandleDrag == SelectionEdge.LEFT) {
            start = beat;
        } else {
            end = beat;
        }
        // Ensure start < end; if the handle crosses the opposite edge, swap
        double lo = Math.min(start, end);
        double hi = Math.max(start, end);
        if (lo < hi) {
            applySelection(lo, hi);
        }
        deps.refreshCanvas().run();
    }

    private void handlePencilPress(Track track, double beat) {
        // A clip drawn where no audio can ever play it would be false (342-R20).
        String refusal = switch (track.getType()) {
            case AUDIO, BED_CHANNEL, AUDIO_OBJECT -> null;
            case MIDI -> PENCIL_AUDIO_TRACKS_ONLY + " " + PENCIL_MIDI_NOTES_FROM_RECORDING;
            case AUX, MASTER, FOLDER, REFERENCE -> PENCIL_AUDIO_TRACKS_ONLY;
        };
        if (refusal != null) {
            deps.updateStatusBar().accept(refusal);
            return;
        }
        // Only create a clip if there's no existing clip at this position
        if (clipAt(track, beat) != null) {
            return;
        }
        double startBeat = Math.max(0.0, beat);
        AudioClip newClip = new AudioClip("New Clip", startBeat, DEFAULT_NEW_CLIP_DURATION, null);
        deps.undoManager().get().execute(new AddClipAction(track, newClip));
        deps.refreshCanvas().run();
        LOG.fine(() -> "Pencil: created clip at beat " + startBeat);
    }

    private void handleEraserPress(Track track, double beat) {
        AudioClip clip = clipAt(track, beat);
        if (clip == null) {
            return;
        }
        SelectionModel sm = deps.selectionModel().get();
        if (sm.isClipSelected(clip) && sm.getSelectedClips().size() > 1) {
            // Group delete: remove all selected clips as a single undoable action
            List<Map.Entry<Track, AudioClip>> entries = new ArrayList<>();
            for (ClipboardEntry entry : sm.getSelectedClips()) {
                entries.add(Map.entry(entry.sourceTrack(), entry.clip()));
            }
            deps.undoManager().get().execute(new CutClipsAction(entries));
            sm.clearClipSelection();
            deps.refreshCanvas().run();
            LOG.fine(() -> "Eraser: removed " + entries.size() + " selected clips");
        } else {
            deps.undoManager().get().execute(new RemoveClipAction(track, clip));
            deps.refreshCanvas().run();
            LOG.fine(() -> "Eraser: removed clip '" + clip.getName() + "'");
        }
    }

    private void handleScissorsPress(Track track, double beat) {
        AudioClip clip = clipAt(track, beat);
        if (clip == null) {
            return;
        }
        // Only split if the beat is strictly inside the clip
        if (beat <= clip.getStartBeat() || beat >= clip.getEndBeat()) {
            return;
        }
        deps.undoManager().get().execute(new SplitClipAction(track, clip, beat));
        deps.refreshCanvas().run();
        LOG.fine(() -> "Scissors: split clip '" + clip.getName() + "' at beat " + beat);
    }

    private void handleGluePress(Track track, double beat) {
        // Find two adjacent clips: the clip that ends closest to the beat
        // and the clip that starts closest to the beat, on the same track.
        List<AudioClip> clips = track.getClips().stream()
                .sorted(Comparator.comparingDouble(AudioClip::getStartBeat))
                .toList();

        for (int i = 0; i < clips.size() - 1; i++) {
            AudioClip left = clips.get(i);
            AudioClip right = clips.get(i + 1);
            // Check if the click is near the boundary between adjacent clips
            double boundary = left.getEndBeat();
            double tolerance = 0.5; // half a beat
            if (Math.abs(beat - boundary) <= tolerance
                    && Math.abs(boundary - right.getStartBeat()) < 0.001) {
                if (!GlueClipsAction.sharesSource(left, right)) {
                    deps.updateStatusBar().accept(GLUE_NEEDS_SAME_AUDIO);
                    return;
                }
                if (!GlueClipsAction.continuesSource(left, right)) {
                    deps.updateStatusBar().accept(GLUE_NEEDS_SAME_AUDIO + " " + GLUE_SECOND_DOES_NOT_CONTINUE_FIRST);
                    return;
                }
                double playbackRateHz = deps.playbackRateHz().getAsDouble();
                double tempoBpm = deps.projectTempoBpm().getAsDouble();
                if (!GlueClipsAction.gainJunctionIsKnown(left, right, playbackRateHz, tempoBpm)) {
                    deps.updateStatusBar().accept(GLUE_NEEDS_LOADED_AUDIO);
                    return;
                }
                deps.undoManager().get().execute(new GlueClipsAction(track, left, right,
                        playbackRateHz, tempoBpm));
                deps.refreshCanvas().run();
                LOG.fine(() -> "Glue: merged clips '" + left.getName()
                        + "' and '" + right.getName() + "'");
                return;
            }
        }
    }

    /**
     * Handles a press with the {@link EditTool#COMP} tool (story 328, book
     * §5.6). The pointer's Y resolves the take lane under the track's main
     * lane ({@link ArrangementCanvas#takeLaneIndexAtY}): a press on the main
     * lane clears any lane solo (composite playback); Alt+Click on a take
     * lane solos it for auditioning; a regular press on a take lane begins a
     * comp swipe on that lane, committed on release. The beat is clamped to
     * {@code >= 0} to avoid negative-position exceptions.
     */
    private void handleCompPress(Track track, int trackIndex, double beat, MouseEvent event) {
        if (!track.getTakeComping().isActive()) {
            return;
        }
        int laneIndex = canvas.takeLaneIndexAtY(trackIndex, event.getY());
        double clampedBeat = Math.max(0.0, beat);
        if (laneIndex < 0) {
            new CompToolHandler(track, deps.undoManager().get()).clickMainLane();
            deps.refreshCanvas().run();
        } else if (event.isAltDown()) {
            // An audition is not an undo entry, so the undo-history dirty path
            // does not see it: when it discards hand edits to the comp output,
            // the saved comp changed — mark dirty here and say why (PR #984 review).
            if (new CompToolHandler(track, deps.undoManager().get()).altClickLane(laneIndex)) {
                deps.markProjectDirty().run();
                deps.updateStatusBar().accept(
                        "Audition discarded edits to comp clips on " + track.getName());
            }
            deps.refreshCanvas().run();
        } else {
            compToolHandler = new CompToolHandler(track, deps.undoManager().get());
            compToolHandler.beginSwipe(laneIndex, clampedBeat);
        }
    }

    // ── Fade curve context menu ──────────────────────────────────────────────

    private void showFadeCurveContextMenu(ClipFadeHandler.HandleHit hit, MouseEvent event) {
        AudioClip clip = hit.clip();
        boolean isFadeIn = hit.handle() == ClipFadeHandler.FadeHandle.FADE_IN;

        ContextMenu menu = new ContextMenu();
        for (FadeCurveType curveType : FadeCurveType.values()) {
            MenuItem item = new MenuItem(curveLabel(curveType));
            item.setOnAction(e -> {
                if (!deps.projectActionsAllowed().getAsBoolean()) {
                    return;
                }
                FadeCurveType currentIn = clip.getFadeInCurveType();
                FadeCurveType currentOut = clip.getFadeOutCurveType();
                FadeCurveType newIn = isFadeIn ? curveType : currentIn;
                FadeCurveType newOut = isFadeIn ? currentOut : curveType;
                if (newIn != currentIn || newOut != currentOut) {
                    deps.undoManager().get().execute(new FadeClipAction(
                            clip, clip.getFadeInBeats(), clip.getFadeOutBeats(),
                            newIn, newOut));
                    deps.refreshCanvas().run();
                }
            });
            menu.getItems().add(item);
        }
        menu.show(canvas, event.getScreenX(), event.getScreenY());
    }

    private static String curveLabel(FadeCurveType curveType) {
        return switch (curveType) {
            case LINEAR -> "Linear";
            case EQUAL_POWER -> "Equal Power";
            case S_CURVE -> "S-Curve";
        };
    }

    // ── Clip body context menu (Story 042) ───────────────────────────────────

    /**
     * Shows the clip right-click context menu — currently exposes the
     * Time-Stretch and Pitch-Shift dialogs from Story 042. Additional clip
     * actions can be added here as new stories arrive.
     */
    private void showClipContextMenu(MouseEvent event) {
        ContextMenu menu = new ContextMenu();

        MenuItem timeStretch = new MenuItem("Time-Stretch\u2026");
        timeStretch.setOnAction(_ -> deps.onTimeStretchClip().run());
        MenuItem pitchShift = new MenuItem("Pitch-Shift\u2026");
        pitchShift.setOnAction(_ -> deps.onPitchShiftClip().run());

        menu.getItems().addAll(timeStretch, pitchShift);
        menu.show(canvas, event.getScreenX(), event.getScreenY());
    }

    // ── DragVisualAdvisor wiring (Story 197) ────────────────────────────────

    /**
     * Installs the shared {@link DragVisualAdvisor}. When set, every clip
     * drag in the arrangement view will consult the advisor so the
     * application's drag-feedback layer (ghost preview, drop-zone
     * highlight, snap indicator, modifier-key cursor) renders over the
     * gesture. Esc cancels the in-progress drag and restores the clip
     * to its original beat.
     *
     * @param advisor the shared advisor, or {@code null} to disable
     */
    void setDragVisualAdvisor(DragVisualAdvisor advisor) {
        dragFeedback.setAdvisor(advisor);
    }

    /** Returns the advisor, primarily for tests. */
    DragVisualAdvisor getDragVisualAdvisor() {
        return dragFeedback.advisor();
    }

    /** Installs the arrangement's drag layer, on which a clip drag is drawn. */
    void setDragLayer(ArrangementDragLayer layer) {
        dragFeedback.setLayer(layer);
    }

    /**
     * Returns whether a press at {@code (anchorX, anchorY)} released at
     * {@code (x, y)} is a click: the pointer stayed within
     * {@link #CLICK_SLOP_PX} on both axes.
     */
    private static boolean isClick(double anchorX, double anchorY, double x, double y) {
        return Math.abs(x - anchorX) <= CLICK_SLOP_PX && Math.abs(y - anchorY) <= CLICK_SLOP_PX;
    }

    /**
     * Cancels the clip drag in progress (Esc key handler; also a drag whose
     * gesture ended without completing it, so it never outlives that
     * gesture). Restores the
     * dragged clip to its original beat and notifies the advisor so the
     * cancel-revert animation runs with the shared
     * {@link com.benesquivelmusic.daw.app.ui.drag.AnimationProfile}
     * timings. No-op when no clip drag is in progress.
     */
    void cancelClipDragInProgress() {
        if (dragClip == null) {
            return;
        }
        try {
            dragClip.setStartBeat(dragClipOriginalStartBeat);
        } catch (RuntimeException ignored) {
            // Restoration is best-effort; underlying model may have changed.
        }
        dragClip = null;
        dragSourceTrack = null;
        dragSourceTrackIndex = -1;
        groupDrag = false;
        dragSelectionStart = OptionalDouble.empty();
        dragSelectionEnd = OptionalDouble.empty();
        deps.refreshCanvas().run();
        dragFeedback.revert();
        // The cursor the press found may belong to a tool changed since.
        showToolCursor();
    }

}
