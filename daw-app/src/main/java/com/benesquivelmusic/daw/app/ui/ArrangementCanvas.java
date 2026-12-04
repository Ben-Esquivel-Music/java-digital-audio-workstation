package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.core.automation.AutomationData;
import com.benesquivelmusic.daw.core.automation.AutomationLane;
import com.benesquivelmusic.daw.core.automation.AutomationParameter;
import com.benesquivelmusic.daw.core.comping.TakeComping;
import com.benesquivelmusic.daw.core.midi.MidiClip;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackFoldState;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;

import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import com.benesquivelmusic.daw.app.ui.theme.HardcodedColorAllowed;

/**
 * Renders horizontal track lanes with audio and MIDI clip rectangles
 * for the arrangement view.
 *
 * <p>Drawing is delegated to focused renderer utilities
 * ({@link TrackLaneRenderer}, {@link ClipOverlayRenderer},
 * {@link ClipWaveformRenderer}, {@link ClipMidiPreviewRenderer},
 * {@link TakeLaneRenderer}, {@link AutomationLaneRenderer},
 * {@link TransportOverlayRenderer}) so
 * this class is limited to state management, layout math, hit-testing,
 * and orchestration.</p>
 *
 * <p>Each track occupies a horizontal lane whose height is determined by
 * the current {@link TrackHeightZoom}. Horizontal and vertical scrolling
 * are controlled via the canvas's scroll and zoom parameters and can be
 * coordinated with higher-level navigation components by the caller.</p>
 */
@HardcodedColorAllowed("story 277 follow-up: migrate Canvas/inline paints to resolved -token CSS")
public final class ArrangementCanvas extends Pane {

    // ── Color constants (retained for existing test references) ───────────
    static final Color LOOP_HIGHLIGHT_COLOR = TransportOverlayRenderer.LOOP_HIGHLIGHT_COLOR;
    static final Color SELECTION_HIGHLIGHT_COLOR = TransportOverlayRenderer.SELECTION_HIGHLIGHT_COLOR;
    static final Color SELECTION_BORDER_COLOR = TransportOverlayRenderer.SELECTION_BORDER_COLOR;
    static final Color SELECTION_HANDLE_COLOR = TransportOverlayRenderer.SELECTION_HANDLE_COLOR;
    static final Color RUBBER_BAND_FILL_COLOR = TransportOverlayRenderer.RUBBER_BAND_FILL_COLOR;
    static final Color RUBBER_BAND_BORDER_COLOR = TransportOverlayRenderer.RUBBER_BAND_BORDER_COLOR;
    static final Color CLIP_SELECTED_BORDER_COLOR = ClipOverlayRenderer.CLIP_SELECTED_BORDER_COLOR;
    static final Color CLIP_SELECTED_OVERLAY_COLOR = ClipOverlayRenderer.CLIP_SELECTED_OVERLAY_COLOR;

    /** Width of the draggable handle zones at each selection edge, in pixels. */
    static final double SELECTION_HANDLE_WIDTH = 6.0;

    /**
     * Beats per grid column — MIDI note columns are 1/16 notes (0.25 beats)
     * at 4/4. Shared with {@link EditorView#BEATS_PER_COLUMN}.
     */
    static final double BEATS_PER_COLUMN = EditorView.BEATS_PER_COLUMN;

    /**
     * Height of one take lane drawn under a track whose
     * {@link TakeComping#isActive() comping is active} (story 328, book
     * §5.6): a 4 px-grid multiple, half the default track height. The
     * track's slot grows by {@code laneCount × TAKE_LANE_HEIGHT} through
     * the one slot-height computation ({@link #updateContentExtent()}).
     */
    static final double TAKE_LANE_HEIGHT = 40.0;

    private final Canvas canvas;

    private List<Track> tracks = List.of();
    private final ArrangementNavigator navigator;
    /** The window's peaks of every clip buffer; the canvas repaints when it installs some. */
    private final PeakCache peakCache;
    /**
     * The rate and tempo playback reads clip sources at (342-R1), read at
     * each paint so a tempo change or an Audio Settings rate change needs no
     * re-feed. {@code 0} until wired: no waveform, envelope or SRC badge.
     */
    private DoubleSupplier playbackRateHz = () -> 0.0;
    private DoubleSupplier tempoBpm = () -> 0.0;
    private double playheadBeat = -1.0;
    private boolean autoScroll = true;
    private double trimPreviewBeat = -1.0;
    private int trimPreviewTrackIndex = -1;

    // Slip preview overlay state — set by SlipToolHandler during Ctrl+Alt drag.
    // Exactly one of {@code slipAudioClip}, {@code slipMidiClip} is non-null
    // when a slip preview is active; both null hides the overlay.
    // Story 139 — docs/user-stories/139-slip-edit-within-clip.md.
    private AudioClip slipAudioClip;
    private MidiClip slipMidiClip;
    private double slipBeatDelta;
    private boolean slipHitEdge;

    // Loop region overlay state
    private boolean loopEnabled = false;
    private double loopStartBeat = 0.0;
    private double loopEndBeat = 16.0;

    // Time selection overlay state
    private boolean selectionActive = false;
    private double selectionStartBeat = 0.0;
    private double selectionEndBeat = 0.0;

    // Rubber-band selection overlay state (pixel coordinates)
    private boolean rubberBandActive = false;
    private double rubberBandX1;
    private double rubberBandY1;
    private double rubberBandX2;
    private double rubberBandY2;

    /** Selection model used to check which clips are currently selected. */
    private SelectionModel selectionModel;

    /**
     * Story 329 (decision D18) — what each audio clip's body shows: its
     * waveform, or the {@code Loading…} / {@code Offline} placeholder.
     * {@code MainController} wires the open project's owner
     * ({@link OpenProjectAudio#stateOf}); until then nothing loads, so a
     * clip without audio that reads from a file is offline.
     */
    private Function<AudioClip, ClipAudioState> clipAudioStates = ClipAudioState::unmanaged;

    /** The gain envelope drawn on each clip: its own, or an uncommitted point drag's preview. */
    private Function<AudioClip, Optional<ClipGainEnvelope>> gainEnvelopes = AudioClip::gainEnvelope;

    /**
     * Tracks which track IDs have their automation lane expanded.
     * Key: track ID, Value: the selected {@link AutomationParameter}.
     */
    private final Map<String, AutomationParameter> automationLaneVisibility = new HashMap<>();

    /**
     * Creates an empty arrangement canvas.
     */
    public ArrangementCanvas() {
        this(new ArrangementNavigator());
    }

    ArrangementCanvas(ArrangementNavigator navigator) {
        this(navigator, PeakCache.onVirtualThreads(FxDispatcher.getDefault()));
    }

    ArrangementCanvas(ArrangementNavigator navigator, PeakCache peakCache) {
        this.navigator = Objects.requireNonNull(navigator);
        this.peakCache = Objects.requireNonNull(peakCache, "peakCache must not be null");
        this.canvas = new Canvas();
        getChildren().add(canvas);

        canvas.widthProperty().bind(widthProperty());
        canvas.heightProperty().bind(heightProperty());

        widthProperty().addListener(_ -> resizeViewport());
        heightProperty().addListener(_ -> resizeViewport());
        navigator.addChangeListener(this::redraw);
        peakCache.addDrainListener(this::redraw);
    }

    private void resizeViewport() {
        navigator.setViewportSize(getWidth(), getHeight());
        redraw();
    }

    // ── Public API ─────────────────────────────────────────────────────────

    /**
     * Updates the track list and redraws. The list is not copied — the
     * caller must ensure the reference remains valid.
     *
     * @param tracks the current project tracks
     */
    public void setTracks(List<Track> tracks) {
        this.tracks = tracks == null ? List.of() : tracks;
        if (!automationLaneVisibility.isEmpty()) {
            var validIds = this.tracks.stream()
                    .map(Track::getId)
                    .collect(java.util.stream.Collectors.toSet());
            automationLaneVisibility.keySet().retainAll(validIds);
        }
        updateContentExtent();
        redraw();
    }

    /**
     * Sets where each audio clip's body state comes from (story 329,
     * decision D18) and redraws.
     *
     * @param states answers a clip's {@link ClipAudioState}; must not be {@code null}
     */
    void setClipAudioStates(Function<AudioClip, ClipAudioState> states) {
        this.clipAudioStates = Objects.requireNonNull(states, "states must not be null");
        redraw();
    }

    void setGainEnvelopes(Function<AudioClip, Optional<ClipGainEnvelope>> envelopes) {
        this.gainEnvelopes = Objects.requireNonNull(envelopes, "envelopes must not be null");
    }

    /** Sets the horizontal scale (pixels per beat) and redraws. */
    public void setPixelsPerBeat(double pixelsPerBeat) {
        if (pixelsPerBeat <= 0) {
            return;
        }
        navigator.setPixelsPerBeat(pixelsPerBeat);
    }

    /**
     * Sets where each paint reads the playback rate and tempo from, once,
     * and redraws.
     *
     * @param playbackRateHz the engine's live rate, else the project rate
     * @param tempoBpm       the transport's tempo, the one playback uses
     */
    void setTimebase(DoubleSupplier playbackRateHz, DoubleSupplier tempoBpm) {
        this.playbackRateHz = Objects.requireNonNull(playbackRateHz, "playbackRateHz must not be null");
        this.tempoBpm = Objects.requireNonNull(tempoBpm, "tempoBpm must not be null");
        redraw();
    }

    /** The playback rate the canvas draws with, for hit tests that must agree with it. */
    double playbackRateHz() {
        return playbackRateHz.getAsDouble();
    }

    /** The tempo the canvas draws with. */
    double tempoBpm() {
        return tempoBpm.getAsDouble();
    }

    /**
     * The frames per beat the canvas places the clip's gain-envelope points at: those of its own buffer,
     * {@code 0} while a file clip's audio is not attached.
     */
    double envelopeFramesPerBeat(AudioClip clip) {
        return ClipSourceFrames.envelopeFramesPerBeat(clip, playbackRateHz(), tempoBpm());
    }

    /** Sets the horizontal scroll offset in beats and redraws. */
    public void setScrollXBeats(double scrollXBeats) {
        navigator.setScrollXBeats(scrollXBeats);
    }

    /** Sets the vertical scroll offset in pixels and redraws. */
    public void setScrollYPixels(double scrollYPixels) {
        navigator.setScrollYPixels(scrollYPixels);
    }

    /** Sets the track lane height in pixels and redraws. */
    public void setTrackHeight(double trackHeight) {
        navigator.setTrackHeight(trackHeight);
    }

    /** Sets the playhead position in beats (negative hides it) and redraws. */
    public void setPlayheadBeat(double beat) {
        if (Double.compare(this.playheadBeat, beat) == 0) {
            return;
        }
        this.playheadBeat = beat;
        if (autoScroll && beat >= 0) {
            ensurePlayheadVisible();
        }
        redraw();
    }

    /** Enables/disables auto horizontal scrolling to keep the playhead visible. */
    public void setAutoScroll(boolean autoScroll) {
        this.autoScroll = autoScroll;
    }

    /** Keep a rolling or parked transport position reachable beyond the end of the arrangement. */
    void setTransportPlayhead(double beat, boolean rolling) {
        navigator.updatePlayheadExtent(beat, autoScroll && (rolling || beat != playheadBeat));
        setPlayheadBeat(beat);
    }

    /** Forces a full redraw of the arrangement canvas. */
    public void refresh() {
        updateContentExtent();
        redraw();
    }

    /** Updates the loop region overlay state and redraws. */
    public void setLoopRegion(boolean enabled, double startBeat, double endBeat) {
        this.loopEnabled = enabled;
        this.loopStartBeat = startBeat;
        this.loopEndBeat = endBeat;
        redraw();
    }

    /** Returns {@code true} if the loop region overlay is enabled. */
    public boolean isLoopEnabled() {
        return loopEnabled;
    }

    /** Returns the loop start beat for the overlay. */
    public double getLoopStartBeat() {
        return loopStartBeat;
    }

    /** Returns the loop end beat for the overlay. */
    public double getLoopEndBeat() {
        return loopEndBeat;
    }

    // ── Time selection overlay ─────────────────────────────────────────────

    /** Updates the time selection overlay state and redraws. */
    public void setSelectionRange(boolean active, double startBeat, double endBeat) {
        this.selectionActive = active;
        this.selectionStartBeat = startBeat;
        this.selectionEndBeat = endBeat;
        redraw();
    }

    /** Returns {@code true} if the time selection overlay is active. */
    public boolean isSelectionActive() {
        return selectionActive;
    }

    /** Returns the selection start beat for the overlay. */
    public double getSelectionStartBeat() {
        return selectionStartBeat;
    }

    /** Returns the selection end beat for the overlay. */
    public double getSelectionEndBeat() {
        return selectionEndBeat;
    }

    /** Sets the trim preview ghost-line position (negative hides it). */
    void setTrimPreview(double beat, int trackIndex) {
        this.trimPreviewBeat = beat;
        this.trimPreviewTrackIndex = trackIndex;
    }

    /**
     * Updates the slip preview overlay. Pass {@code (null, null, ...)} to
     * hide the overlay. Exactly one of {@code audioClip} or {@code midiClip}
     * should be non-null when a slip is in progress.
     *
     * <p>Story 139 — {@code docs/user-stories/139-slip-edit-within-clip.md}.</p>
     */
    void setSlipPreview(AudioClip audioClip, MidiClip midiClip,
                        double appliedBeatDelta, boolean hitEdge) {
        this.slipAudioClip = audioClip;
        this.slipMidiClip = midiClip;
        this.slipBeatDelta = appliedBeatDelta;
        this.slipHitEdge = hitEdge;
    }

    /** Returns the audio clip currently being slipped, or {@code null}. */
    AudioClip getSlipAudioClip() {
        return slipAudioClip;
    }

    /** Returns the MIDI clip currently being slipped, or {@code null}. */
    MidiClip getSlipMidiClip() {
        return slipMidiClip;
    }

    /** Returns the current slip preview beat delta. */
    double getSlipBeatDelta() {
        return slipBeatDelta;
    }

    /** Returns whether the slip preview has hit the source window edge. */
    boolean isSlipHitEdge() {
        return slipHitEdge;
    }

    // ── Rubber-band selection overlay ──────────────────────────────────────

    /** Sets the rubber-band rectangle state (pixel coords) and redraws. */
    void setRubberBand(boolean active, double x1, double y1, double x2, double y2) {
        this.rubberBandActive = active;
        this.rubberBandX1 = x1;
        this.rubberBandY1 = y1;
        this.rubberBandX2 = x2;
        this.rubberBandY2 = y2;
        redraw();
    }

    /** Returns {@code true} if the rubber-band overlay is currently active. */
    boolean isRubberBandActive() {
        return rubberBandActive;
    }

    /** Sets the selection model used for clip highlighting. */
    void setSelectionModel(SelectionModel selectionModel) {
        this.selectionModel = selectionModel;
    }

    // ── Automation lane visibility ─────────────────────────────────────────

    /**
     * Toggles the visibility of the automation lane for the given track.
     * When shown, the lane defaults to {@link AutomationParameter#VOLUME}.
     */
    void toggleAutomationLane(Track track) {
        String id = track.getId();
        if (automationLaneVisibility.containsKey(id)) {
            automationLaneVisibility.remove(id);
        } else {
            automationLaneVisibility.put(id, AutomationParameter.VOLUME);
        }
        updateContentExtent();
        redraw();
    }

    /** Returns whether the automation lane is visible for the given track. */
    boolean isAutomationLaneVisible(Track track) {
        return automationLaneVisibility.containsKey(track.getId());
    }

    /** Sets the automation parameter displayed in the given track's lane. */
    void setAutomationParameter(Track track, AutomationParameter parameter) {
        if (automationLaneVisibility.containsKey(track.getId())) {
            automationLaneVisibility.put(track.getId(), parameter);
            redraw();
        }
    }

    /**
     * Returns the currently selected automation parameter for the given
     * track's lane, or {@code null} if the lane is not visible.
     */
    AutomationParameter getAutomationParameter(Track track) {
        return automationLaneVisibility.get(track.getId());
    }

    // ── Lane folding (Issue 568) ───────────────────────────────────────────

    /**
     * Listeners notified after any fold-state change applied through this
     * canvas. Track-strip controllers use this to refresh their disclosure
     * triangles when fold state is mutated by a shortcut, menu action, or
     * "fold all" toggle (rather than by clicking the strip's own button).
     */
    private final List<Runnable> foldChangeListeners = new ArrayList<>();

    /**
     * Registers a callback fired whenever any fold-state change is
     * applied through this canvas (single track, multi-track, or master
     * toggle). Used to keep external UI such as track-header disclosure
     * triangles in sync.
     *
     * @return an unsubscribe handle — callers <strong>must</strong> invoke
     *         {@link Runnable#run()} when the dependent UI is disposed
     *         (e.g. when its track strip is removed) so the listener and
     *         the nodes it captures can be garbage-collected. Returns a
     *         no-op handle when {@code listener} is {@code null}.
     */
    Runnable addFoldChangeListener(Runnable listener) {
        if (listener == null) {
            return () -> { };
        }
        foldChangeListeners.add(listener);
        return () -> foldChangeListeners.remove(listener);
    }

    /**
     * Explicitly unregisters a previously-added fold-change listener.
     * Equivalent to invoking the handle returned by
     * {@link #addFoldChangeListener(Runnable)}; provided for callers that
     * prefer to hold a reference to the listener directly.
     */
    void removeFoldChangeListener(Runnable listener) {
        if (listener != null) {
            foldChangeListeners.remove(listener);
        }
    }

    private void fireFoldChanged() {
        for (Runnable r : foldChangeListeners) {
            r.run();
        }
    }

    /**
     * Toggles the {@code automationFolded} flag on the given track.
     * When folded, the automation sub-lane (if visible) collapses to a
     * thin summary strip but the underlying automation data is left
     * untouched.
     */
    void toggleAutomationFold(Track track) {
        TrackFoldState s = track.getFoldState();
        track.setFoldState(s.withAutomationFolded(!s.automationFolded()));
        updateContentExtent();
        redraw();
        fireFoldChanged();
    }

    /**
     * Toggles every foldable lane group ({@code automation}, {@code takes},
     * {@code midi}) on the given track. When already partly folded this
     * collapses everything; when fully folded this expands everything.
     * Used by the {@code Shift+F} per-track shortcut.
     */
    void toggleAllFoldsForTrack(Track track) {
        TrackFoldState s = track.getFoldState();
        boolean targetFolded = !s.isFullyFolded();
        track.setFoldState(new TrackFoldState(
                targetFolded, targetFolded, targetFolded, s.headerHeightOverride()));
        updateContentExtent();
        redraw();
        fireFoldChanged();
    }

    /**
     * Toggles every foldable lane group on each given track. The target
     * fold state mirrors {@link #toggleAllFoldsForTrack(Track)}: when all
     * given tracks are already fully folded they unfold, otherwise they
     * fold. Used by the {@code Alt+Shift+F} multi-track shortcut so the
     * lane caches stay consistent with single-track toggles.
     *
     * @return {@code true} if the resulting state is "folded", {@code
     *         false} if "unfolded"; {@code false} when {@code tracks} is
     *         empty
     */
    boolean toggleAllFoldsForTracks(List<Track> tracks) {
        if (tracks == null || tracks.isEmpty()) {
            return false;
        }
        boolean allFullyFolded = tracks.stream()
                .allMatch(t -> t.getFoldState().isFullyFolded());
        boolean targetFolded = !allFullyFolded;
        for (Track t : tracks) {
            t.setFoldState(new TrackFoldState(
                    targetFolded, targetFolded, targetFolded,
                    t.getFoldState().headerHeightOverride()));
        }
        updateContentExtent();
        redraw();
        fireFoldChanged();
        return targetFolded;
    }

    /**
     * Folds (or, when already folded, unfolds) the automation lane group
     * on every track. Used by the master "Fold all automation" toolbar
     * button. If at least one track is currently expanded, all are
     * folded; otherwise all are unfolded.
     */
    void toggleFoldAllAutomation() {
        boolean anyExpanded = tracks.stream()
                .anyMatch(t -> !t.getFoldState().automationFolded());
        for (Track t : tracks) {
            t.setFoldState(t.getFoldState().withAutomationFolded(anyExpanded));
        }
        updateContentExtent();
        redraw();
        fireFoldChanged();
    }

    private void updateContentExtent() {
        double[] extras = new double[tracks.size()];
        double[] headerOverrides = new double[tracks.size()];
        double endBeat = 0;
        for (int i = 0; i < tracks.size(); i++) {
            Track track = tracks.get(i);
            extras[i] = takeLanesHeight(track) + automationLaneRenderHeight(track);
            headerOverrides[i] = track.getFoldState().headerHeightOverride();
            endBeat = Math.max(endBeat, ArrangementOverview.endBeat(track));
        }
        navigator.setContentExtent(endBeat > 0 ? endBeat : ArrangementNavigator.DEFAULT_SESSION_BEATS, extras, headerOverrides);
    }

    // ── Getters (for testing) ──────────────────────────────────────────────

    double getPixelsPerBeat() {
        return navigator.currentPixelsPerBeat();
    }

    double getScrollXBeats() {
        return navigator.getScrollXBeats();
    }

    double getScrollYPixels() {
        return navigator.getScrollYPixels();
    }

    double getTrackHeight() {
        return navigator.getTrackHeight();
    }

    double mainLaneHeight(int trackIndex) {
        return navigator.mainLaneHeight(trackIndex);
    }

    double getPlayheadBeat() {
        return playheadBeat;
    }

    double getTrimPreviewBeat() {
        return trimPreviewBeat;
    }

    int getTrimPreviewTrackIndex() {
        return trimPreviewTrackIndex;
    }

    /**
     * Resolves the track index at the given Y pixel coordinate, accounting
     * for expanded automation lanes.
     *
     * @param y the Y pixel coordinate (in canvas space)
     * @return the track index, or {@code -1} if outside all track lanes
     */
    int trackIndexAtY(double y) {
        return navigator.trackIndexAtY(y);
    }

    /**
     * Returns {@code true} if the given Y coordinate falls within an
     * automation sub-lane (below the track lane proper) rather than in
     * the clip area of a track.
     */
    boolean isYInAutomationLane(double y) {
        int trackIndex = trackIndexAtY(y);
        if (trackIndex < 0) {
            return false;
        }
        if (!automationLaneVisibility.containsKey(tracks.get(trackIndex).getId())) {
            return false;
        }
        double rowY = y - navigator.rowTop(trackIndex);
        return rowY >= mainLaneHeight(trackIndex) + takeLanesHeight(tracks.get(trackIndex));
    }

    /**
     * Resolves the take lane under the pointer for the COMP tool (story
     * 328, book §5.6): the track's take lanes are stacked under its main
     * lane, {@link #TAKE_LANE_HEIGHT} each, in {@link TakeComping} order.
     * Every other tool uses it to stay inert over a take lane rather than
     * act on the main-lane clip at the same beat.
     *
     * @param trackIndex the track the pointer is over ({@link #trackIndexAtY(double)})
     * @param y          the Y pixel coordinate (in canvas space)
     * @return the zero-based take lane index, or {@code -1} for the main
     *         lane, a Y outside the take lanes (the automation lane below),
     *         a track without active comping, or an invalid track index
     */
    int takeLaneIndexAtY(int trackIndex, double y) {
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            return -1;
        }
        TakeComping comping = tracks.get(trackIndex).getTakeComping();
        if (!comping.isActive()) {
            return -1;
        }
        double rowY = y - navigator.rowTop(trackIndex);
        double offset = rowY - mainLaneHeight(trackIndex);
        if (offset < 0) {
            return -1;
        }
        int lane = (int) Math.floor(offset / TAKE_LANE_HEIGHT);
        return lane < comping.getTakeLaneCount() ? lane : -1;
    }

    /**
     * Returns the Y pixel coordinate of the automation sub-lane top for
     * the given track index (in canvas space, accounting for scroll).
     */
    double automationLaneY(int trackIndex) {
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            return -1;
        }
        if (!automationLaneVisibility.containsKey(tracks.get(trackIndex).getId())) {
            return -1;
        }
        return computeLaneY(trackIndex) + mainLaneHeight(trackIndex) + takeLanesHeight(tracks.get(trackIndex));
    }

    /**
     * Returns the height the take lanes of {@code track} add to its slot:
     * {@code laneCount × }{@link #TAKE_LANE_HEIGHT} while its comping is
     * active, else {@code 0}. The one place a take lane's height enters
     * the layout (story 328).
     */
    double takeLanesHeight(Track track) {
        TakeComping comping = track.getTakeComping();
        return comping.isActive() ? comping.getTakeLaneCount() * TAKE_LANE_HEIGHT : 0.0;
    }

    /**
     * Returns the rendered height in pixels of the automation sub-lane
     * for the given track index, honouring fold state. Returns
     * {@code 0} when the track has no visible automation lane.
     */
    double automationLaneHeight(int trackIndex) {
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            return 0.0;
        }
        return automationLaneRenderHeight(tracks.get(trackIndex));
    }

    /** The top and height of an automation lane a press may edit, in canvas space. */
    record AutomationLaneBounds(double top, double height) {}

    /** The track's expanded automation lane; empty when it is hidden or folded to its summary strip (342-R16). */
    Optional<AutomationLaneBounds> editableAutomationLane(int trackIndex) {
        if (automationLaneHeight(trackIndex) <= 0.0 || tracks.get(trackIndex).getFoldState().automationFolded()) {
            return Optional.empty();
        }
        return Optional.of(new AutomationLaneBounds(automationLaneY(trackIndex), automationLaneHeight(trackIndex)));
    }

    // ── Rendering ──────────────────────────────────────────────────────────

    double computeLaneY(int trackIndex) {
        return navigator.rowTop(trackIndex);
    }

    /**
     * Returns the rendered height (pixels) of the automation sub-lane
     * for the given track. Honours per-track {@link TrackFoldState}: a
     * folded lane collapses to {@link TrackFoldState#SUMMARY_STRIP_HEIGHT_PX}
     * (a 3 px summary strip) so the user still sees that automation
     * data exists; an unfolded lane uses
     * {@link AutomationLaneRenderer#AUTOMATION_LANE_HEIGHT}; a track
     * whose automation lane is not currently visible contributes 0.
     */
    private double automationLaneRenderHeight(Track track) {
        if (!automationLaneVisibility.containsKey(track.getId())) {
            return 0.0;
        }
        boolean folded = track.getFoldState().automationFolded();
        return TrackFoldState.effectiveLaneHeight(folded,
                AutomationLaneRenderer.AUTOMATION_LANE_HEIGHT);
    }

    private void redraw() {
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        if (w <= 0 || h <= 0) {
            return;
        }

        GraphicsContext gc = canvas.getGraphicsContext2D();
        gc.clearRect(0, 0, w, h);

        int n = tracks.size();
        TrackLaneRenderer.draw(gc, navigator, n, w, h);

        TransportOverlayRenderer.drawLoopHighlight(gc, loopEnabled,
                loopStartBeat, loopEndBeat, getScrollXBeats(), getPixelsPerBeat(), w, h);

        drawClips(gc, w, h);
        drawAutomationLanes(gc, w, h);

        TransportOverlayRenderer.drawSelectionHighlight(gc, selectionActive,
                selectionStartBeat, selectionEndBeat, getScrollXBeats(), getPixelsPerBeat(), w, h);
        TransportOverlayRenderer.drawRubberBand(gc, rubberBandActive,
                rubberBandX1, rubberBandY1, rubberBandX2, rubberBandY2, w, h);

        drawTrimPreviewIfVisible(gc, w, h);
        drawSlipPreviewIfVisible(gc, w, h);

        TransportOverlayRenderer.drawPlayhead(gc, playheadBeat,
                getScrollXBeats(), getPixelsPerBeat(), w, h);
    }

    private void drawClips(GraphicsContext gc, double canvasWidth, double canvasHeight) {
        ClipAudioPaint paint = new ClipAudioPaint(peakCache::window, playbackRateHz(), tempoBpm(), gainEnvelopes);
        TakeLaneRenderer.Viewport viewport = new TakeLaneRenderer.Viewport(
                getPixelsPerBeat(), getScrollXBeats(), canvasWidth, canvasHeight);
        for (int i = 0; i < tracks.size(); i++) {
            Track track = tracks.get(i);
            double laneY = navigator.rowTop(i);
            // The track's clip area is its main lane plus the take lanes
            // under it, sized by the same height the hit-test resolves
            // against: a main lane scrolled above the viewport can leave
            // its take lanes on screen.
            double mainHeight = mainLaneHeight(i);
            double takeLanesTop = laneY + mainHeight;
            if (takeLanesTop + takeLanesHeight(track) < 0 || laneY > canvasHeight) {
                continue;
            }

            Color trackColor = parseTrackColor(track);

            if (takeLanesTop >= 0) {
                for (AudioClip clip : track.getClips()) {
                    ClipOverlayRenderer.drawAudioClip(gc, clip, trackColor,
                            laneY, mainHeight, getPixelsPerBeat(), getScrollXBeats(),
                            canvasWidth, canvasHeight, selectionModel,
                            paint, clipAudioStates.apply(clip));
                }

                MidiClip midiClip = track.getMidiClip();
                if (!midiClip.isEmpty() && track.getType() == TrackType.MIDI) {
                    ClipOverlayRenderer.drawMidiClip(gc, track, midiClip, trackColor,
                            laneY, mainHeight, getPixelsPerBeat(), getScrollXBeats(),
                            canvasWidth, canvasHeight, selectionModel);
                }
            }

            TakeLaneRenderer.draw(gc, track, trackColor, takeLanesTop, viewport, paint);
        }
    }

    private void drawAutomationLanes(GraphicsContext gc, double canvasWidth, double canvasHeight) {
        for (int i = 0; i < tracks.size(); i++) {
            Track track = tracks.get(i);
            AutomationParameter param = automationLaneVisibility.get(track.getId());
            if (param == null) {
                continue;
            }

            double autoLaneY = automationLaneY(i);
            double autoLaneHeight = automationLaneRenderHeight(track);
            if (autoLaneHeight <= 0
                    || autoLaneY + autoLaneHeight < 0
                    || autoLaneY > canvasHeight) {
                continue;
            }

            // When the automation lane group is folded, replace the full
            // envelope render with a thin summary strip so the user can
            // see that data exists without consuming vertical real estate.
            // (Issue 568 — the renderer collapses the lane's height to
            // SUMMARY_STRIP_HEIGHT_PX (3 px) and paints a tinted strip
            // showing that folded automation data exists.)
            if (track.getFoldState().automationFolded()) {
                AutomationLaneSummaryRenderer.draw(gc, autoLaneY, canvasWidth, autoLaneHeight);
                continue;
            }

            AutomationData automationData = track.getAutomationData();
            AutomationLane lane = automationData.getLane(param);
            if (lane == null) {
                lane = new AutomationLane(param);
            }
            AutomationLaneRenderer.draw(gc, lane, autoLaneY, canvasWidth,
                    autoLaneHeight, getPixelsPerBeat(), getScrollXBeats());
        }
    }

    private void drawTrimPreviewIfVisible(GraphicsContext gc,
                                          double canvasWidth, double canvasHeight) {
        if (trimPreviewBeat < 0 || trimPreviewTrackIndex < 0
                || trimPreviewTrackIndex >= tracks.size()) {
            return;
        }
        ClipOverlayRenderer.drawTrimPreview(gc, trimPreviewBeat, getScrollXBeats(),
                getPixelsPerBeat(), navigator.rowTop(trimPreviewTrackIndex), mainLaneHeight(trimPreviewTrackIndex),
                canvasWidth, canvasHeight);
    }

    /**
     * Draws the slip-edit preview overlay — a translucent ghost of the clip
     * shifted by the in-progress beat delta, with a red flash when the drag
     * has hit the source-window edge.
     *
     * <p>Story 139 — {@code docs/user-stories/139-slip-edit-within-clip.md}.</p>
     */
    private void drawSlipPreviewIfVisible(GraphicsContext gc,
                                          double canvasWidth, double canvasHeight) {
        if (slipAudioClip == null && slipMidiClip == null) {
            return;
        }
        int trackIndex = findTrackIndexForSlipClip();
        if (trackIndex < 0 || trackIndex >= tracks.size()) {
            return;
        }
        double laneY = navigator.rowTop(trackIndex);
        if (slipAudioClip != null) {
            ClipOverlayRenderer.drawSlipGhost(gc,
                    slipAudioClip.getStartBeat(), slipAudioClip.getDurationBeats(),
                    slipBeatDelta, slipHitEdge,
                    getScrollXBeats(), getPixelsPerBeat(), laneY, mainLaneHeight(trackIndex),
                    canvasWidth, canvasHeight);
        } else {
            double startBeat = SelectionModel.midiClipStartBeat(slipMidiClip);
            double endBeat = SelectionModel.midiClipEndBeat(slipMidiClip);
            ClipOverlayRenderer.drawSlipGhost(gc,
                    startBeat, endBeat - startBeat,
                    slipBeatDelta, slipHitEdge,
                    getScrollXBeats(), getPixelsPerBeat(), laneY, mainLaneHeight(trackIndex),
                    canvasWidth, canvasHeight);
        }
    }

    /**
     * Resolves the track index that contains the clip currently being slipped,
     * by scanning the arrangement's track list. Returns -1 if the clip cannot
     * be located (e.g. it was removed mid-drag).
     */
    private int findTrackIndexForSlipClip() {
        for (int i = 0; i < tracks.size(); i++) {
            Track track = tracks.get(i);
            if (slipAudioClip != null && track.getClips().contains(slipAudioClip)) {
                return i;
            }
            if (slipMidiClip != null && track.getMidiClip() == slipMidiClip) {
                return i;
            }
        }
        return -1;
    }

    static Color parseTrackColor(Track track) {
        String hex = track.getColor().getHexColor();
        try {
            return Color.web(hex);
        } catch (IllegalArgumentException e) {
            return Color.web("#3498DB");
        }
    }

    /**
     * Auto-scrolls the horizontal offset to keep the playhead in view.
     * Uses the same approach as {@link TimelineRuler#ensurePlayheadVisible()}.
     */
    private void ensurePlayheadVisible() {
        double viewWidthBeats = canvas.getWidth() / getPixelsPerBeat();
        if (viewWidthBeats <= 0) {
            return;
        }
        if (playheadBeat < getScrollXBeats()) {
            setScrollXBeats(playheadBeat);
        } else if (playheadBeat > getScrollXBeats() + viewWidthBeats * 0.9) {
            setScrollXBeats(playheadBeat - viewWidthBeats * 0.1);
        }
    }
}
