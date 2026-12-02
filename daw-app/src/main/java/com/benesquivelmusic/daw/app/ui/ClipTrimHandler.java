package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipEdgeTrimAction;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoManager;

import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.DoubleToIntFunction;
import java.util.function.IntSupplier;
import java.util.function.IntToDoubleFunction;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.logging.Logger;

/**
 * Handles interactive clip edge trim gestures in the arrangement view.
 *
 * <p>When the Pointer tool is active and the mouse hovers within a few pixels
 * of a clip's left or right edge, the handler activates trim mode. Dragging
 * the left edge adjusts {@code startBeat} and {@code sourceOffsetBeats}
 * simultaneously, while dragging the right edge adjusts
 * {@code durationBeats}.</p>
 *
 * <p>The handler respects snap-to-grid settings, prevents trimming beyond the
 * source audio boundary, and registers a {@link ClipEdgeTrimAction} when the drag
 * completes.</p>
 */
final class ClipTrimHandler {

    private static final Logger LOG = Logger.getLogger(ClipTrimHandler.class.getName());

    /** Number of pixels from a clip edge that triggers trim mode. */
    static final double EDGE_THRESHOLD_PIXELS = 6.0;

    /** Minimum allowed clip duration in beats after trimming. */
    static final double MIN_CLIP_DURATION_BEATS = 0.0625;

    /**
     * Identifies which edge of a clip is being trimmed.
     */
    enum TrimEdge {
        LEFT,
        RIGHT
    }

    /**
     * Story 293 — direct collaborators for arrangement state and canvas
     * updates, replacing the retired {@code Host} callback-up interface
     * (CONTROL_SYNCHRONIZATION_DESIGN_BOOK §9). This is a plain data carrier of
     * functional dependencies the owning {@link ClipInteractionController} binds
     * straight to its own state and the {@link ArrangementCanvas}, not a
     * cross-surface cascade seam.
     *
     * @param pixelsPerBeat  current horizontal zoom in pixels per beat
     * @param scrollXBeats   horizontal scroll offset in beats
     * @param mainLaneHeight the clip area height in pixels for a track index
     * @param tracks         the live track list
     * @param undoManager    the live undo manager
     * @param snapEnabled    whether snap-to-grid is active
     * @param gridResolution the active grid resolution
     * @param beatsPerBar    beats per bar
     * @param refreshCanvas  requests a canvas repaint
     * @param trackIndexAtY  resolves the track index at a canvas Y pixel
     *                       (automation-lane aware on the production path)
     * @param laneYForTrack  resolves the Y pixel offset of a track's main lane
     *                       (take- and automation-lane aware on the production
     *                       path)
     * @param sourceLengthBeats the length of a clip's source in beats as
     *                       playback reads it, {@code 0} when unknown
     */
    record Deps(DoubleSupplier pixelsPerBeat,
                DoubleSupplier scrollXBeats,
                IntToDoubleFunction mainLaneHeight,
                Supplier<List<Track>> tracks,
                Supplier<UndoManager> undoManager,
                BooleanSupplier snapEnabled,
                Supplier<GridResolution> gridResolution,
                IntSupplier beatsPerBar,
                Runnable refreshCanvas,
                DoubleToIntFunction trackIndexAtY,
                IntToDoubleFunction laneYForTrack,
                ToDoubleFunction<AudioClip> sourceLengthBeats) {
    }

    private final Deps deps;

    // ── Drag state ───────────────────────────────────────────────────────────

    private Track trimTrack;
    private AudioClip trimClip;
    private TrimEdge trimEdge;
    private double originalStartBeat;
    private double originalDurationBeats;
    private double originalSourceOffsetBeats;
    private double pressX;
    // Snapshotted so audio attached mid-drag (rehydration, relink) cannot move the bound.
    private double sourceLengthBeats;

    // ── Preview state ────────────────────────────────────────────────────────

    private double previewBeat = -1.0;
    private int previewTrackIndex = -1;

    ClipTrimHandler(Deps deps) {
        this.deps = Objects.requireNonNull(deps, "deps must not be null");
    }

    /**
     * Result of an edge hit test, pairing the detected clip with the edge
     * and the owning track.
     */
    record EdgeHit(Track track, AudioClip clip, TrimEdge edge) {}

    // ── Edge detection ───────────────────────────────────────────────────────

    /**
     * Hit-tests the given pixel position against all clip edges on the
     * resolved track. Returns an {@link EdgeHit} containing both the clip
     * and the detected edge, or {@code null} if the position is not within
     * trim threshold of any clip edge. Only the track's main lane, where its
     * clips are drawn, has edges: a Y over the take lanes or the automation
     * lane under it never resolves to a main-lane clip.
     *
     * @param x the mouse X coordinate in canvas pixels
     * @param y the mouse Y coordinate in canvas pixels
     * @return an {@link EdgeHit}, or {@code null}
     */
    EdgeHit hitTestEdge(double x, double y) {
        int trackIndex = trackIndexAt(y);
        if (trackIndex < 0) {
            return null;
        }
        double laneY = deps.laneYForTrack().applyAsDouble(trackIndex);
        if (y < laneY || y >= laneY + deps.mainLaneHeight().applyAsDouble(trackIndex)) {
            return null;
        }
        Track track = deps.tracks().get().get(trackIndex);
        double beat = beatAt(x);

        for (AudioClip clip : track.getClips()) {
            double leftEdgeX = (clip.getStartBeat() - deps.scrollXBeats().getAsDouble()) * deps.pixelsPerBeat().getAsDouble();
            double rightEdgeX = (clip.getEndBeat() - deps.scrollXBeats().getAsDouble()) * deps.pixelsPerBeat().getAsDouble();

            if (Math.abs(x - leftEdgeX) <= EDGE_THRESHOLD_PIXELS
                    && beat >= clip.getStartBeat() - beatThreshold()
                    && beat <= clip.getEndBeat()) {
                return new EdgeHit(track, clip, TrimEdge.LEFT);
            }
            if (Math.abs(x - rightEdgeX) <= EDGE_THRESHOLD_PIXELS
                    && beat >= clip.getStartBeat()
                    && beat <= clip.getEndBeat() + beatThreshold()) {
                return new EdgeHit(track, clip, TrimEdge.RIGHT);
            }
        }
        return null;
    }

    // ── Drag lifecycle ───────────────────────────────────────────────────────

    /**
     * Begins a trim drag on the given clip edge.
     *
     * @param track the track that owns the clip
     * @param clip  the clip being trimmed
     * @param edge  the edge to drag
     * @param pressX the press X coordinate in canvas pixels
     */
    void beginTrim(Track track, AudioClip clip, TrimEdge edge, double pressX) {
        Objects.requireNonNull(track, "track must not be null");
        Objects.requireNonNull(clip, "clip must not be null");
        Objects.requireNonNull(edge, "edge must not be null");
        this.trimTrack = track;
        this.trimClip = clip;
        this.trimEdge = edge;
        this.originalStartBeat = clip.getStartBeat();
        this.originalDurationBeats = clip.getDurationBeats();
        this.originalSourceOffsetBeats = clip.getSourceOffsetBeats();
        this.pressX = pressX;
        this.sourceLengthBeats = deps.sourceLengthBeats().applyAsDouble(clip);
        LOG.fine(() -> "Begin trim: " + edge + " edge of '" + clip.getName() + "'");
    }

    /**
     * Updates the trim preview during a drag. Applies the trim in real time
     * to give visual feedback, but does not register an undo action yet.
     *
     * @param x          the current mouse X coordinate in canvas pixels
     * @param trackIndex the track index for preview rendering
     */
    void updateTrim(double x, int trackIndex) {
        if (trimClip == null) {
            return;
        }
        if (isClickAtPress(x)) {
            restoreOriginal();
        } else {
            double beat = SnapQuantizer.snapIfEnabled(beatAt(x), deps.snapEnabled().getAsBoolean(),
                    deps.gridResolution().get(), deps.beatsPerBar().getAsInt());
            // Apply the trim, which may clamp the requested beat to valid bounds.
            applyTrim(beat);
        }

        // Update preview state based on the effective edge position after clamping
        double effectiveBeat;
        if (trimEdge == TrimEdge.LEFT) {
            effectiveBeat = trimClip.getStartBeat();
        } else {
            effectiveBeat = trimClip.getStartBeat() + trimClip.getDurationBeats();
        }

        this.previewBeat = effectiveBeat;
        this.previewTrackIndex = trackIndex;
    }

    /**
     * Completes the trim drag and registers an undoable action if the clip
     * state actually changed.
     *
     * @param x the final mouse X coordinate in canvas pixels
     */
    void completeTrim(double x) {
        if (trimClip == null) {
            return;
        }

        // Reset to original state before executing the undoable action
        restoreOriginal();
        if (isClickAtPress(x)) {
            // A click on an edge must not move it, even when snap would put it on another grid line (342-R18).
            clearState();
            deps.refreshCanvas().run();
            return;
        }

        double beat = SnapQuantizer.snapIfEnabled(beatAt(x), deps.snapEnabled().getAsBoolean(),
                deps.gridResolution().get(), deps.beatsPerBar().getAsInt());

        // Compute the final trim values
        double newStartBeat;
        double newDurationBeats;
        double newSourceOffsetBeats;

        if (trimEdge == TrimEdge.LEFT) {
            double clampedBeat = clampLeftEdge(beat);
            double delta = clampedBeat - originalStartBeat;
            newStartBeat = clampedBeat;
            newDurationBeats = originalDurationBeats - delta;
            newSourceOffsetBeats = originalSourceOffsetBeats + delta;
        } else {
            double clampedBeat = clampRightEdge(beat);
            newStartBeat = originalStartBeat;
            newDurationBeats = clampedBeat - originalStartBeat;
            newSourceOffsetBeats = originalSourceOffsetBeats;
        }

        // Only register an action if the trim actually changed something
        boolean startChanged = Math.abs(newStartBeat - originalStartBeat) > 0.001;
        boolean durationChanged = Math.abs(newDurationBeats - originalDurationBeats) > 0.001;
        if (startChanged || durationChanged) {
            deps.undoManager().get().execute(new ClipEdgeTrimAction(
                    trimTrack, trimClip, newStartBeat, newDurationBeats, newSourceOffsetBeats));
            LOG.fine(() -> "Completed trim: " + trimEdge + " edge of '" + trimClip.getName()
                    + "' start=" + newStartBeat + " duration=" + newDurationBeats);
        }

        clearState();
        deps.refreshCanvas().run();
    }

    /**
     * Cancels an in-progress trim, restoring the clip to its original state.
     */
    void cancelTrim() {
        if (trimClip != null) {
            trimClip.setStartBeat(originalStartBeat);
            trimClip.setDurationBeats(originalDurationBeats);
            trimClip.setSourceOffsetBeats(originalSourceOffsetBeats);
            clearState();
            deps.refreshCanvas().run();
        }
    }

    /**
     * Returns {@code true} if a trim drag is currently in progress.
     */
    boolean isTrimming() {
        return trimClip != null;
    }

    /**
     * Returns the current preview beat position, or a negative value if
     * no preview is active.
     */
    double getPreviewBeat() {
        return previewBeat;
    }

    /**
     * Returns the current preview track index, or {@code -1} if no
     * preview is active.
     */
    int getPreviewTrackIndex() {
        return previewTrackIndex;
    }

    /**
     * Returns the edge currently being trimmed, or {@code null} if no
     * trim is in progress.
     */
    TrimEdge getActiveEdge() {
        return trimEdge;
    }

    // ── Private helpers ──────────────────────────────────────────────────────

    private boolean isClickAtPress(double x) {
        return Math.abs(x - pressX) <= ClipInteractionController.CLICK_SLOP_PX;
    }

    private void restoreOriginal() {
        trimClip.setStartBeat(originalStartBeat);
        trimClip.setDurationBeats(originalDurationBeats);
        trimClip.setSourceOffsetBeats(originalSourceOffsetBeats);
    }

    private void applyTrim(double beat) {
        if (trimEdge == TrimEdge.LEFT) {
            double clampedBeat = clampLeftEdge(beat);
            double delta = clampedBeat - originalStartBeat;
            trimClip.setSourceOffsetBeats(originalSourceOffsetBeats + delta);
            trimClip.setStartBeat(clampedBeat);
            trimClip.setDurationBeats(originalDurationBeats - delta);
        } else {
            double clampedBeat = clampRightEdge(beat);
            trimClip.setDurationBeats(clampedBeat - originalStartBeat);
        }
    }

    /**
     * Clamps a left-edge position so the clip cannot be trimmed shorter
     * than {@link #MIN_CLIP_DURATION_BEATS}, cannot start before beat 0,
     * and cannot extend the source offset below 0 (i.e. before the audio
     * source boundary).
     */
    private double clampLeftEdge(double beat) {
        double originalEndBeat = originalStartBeat + originalDurationBeats;
        // Cannot exceed the right edge minus minimum duration
        double maxBeat = originalEndBeat - MIN_CLIP_DURATION_BEATS;
        // Cannot extend before the source boundary
        double minBeat = originalStartBeat - originalSourceOffsetBeats;
        // Cannot go below 0
        minBeat = Math.max(0.0, minBeat);
        return Math.max(minBeat, Math.min(beat, maxBeat));
    }

    /**
     * Clamps a right-edge position so the clip cannot be trimmed shorter
     * than {@link #MIN_CLIP_DURATION_BEATS} and cannot extend past where its
     * source runs out. A clip already longer than its source keeps its end
     * as the bound, so a plain click changes nothing; a clip whose source
     * length is unknown cannot extend past its end at the start of this drag
     * (342-R18).
     */
    private double clampRightEdge(double beat) {
        double minBeat = originalStartBeat + MIN_CLIP_DURATION_BEATS;
        double dragStartEnd = originalStartBeat + originalDurationBeats;
        double maxBeat = sourceLengthBeats > 0.0
                ? Math.max(dragStartEnd, originalStartBeat + sourceLengthBeats - originalSourceOffsetBeats)
                : dragStartEnd;
        return Math.max(minBeat, Math.min(beat, maxBeat));
    }

    private void clearState() {
        trimTrack = null;
        trimClip = null;
        trimEdge = null;
        previewBeat = -1.0;
        previewTrackIndex = -1;
    }

    private int trackIndexAt(double y) {
        return deps.trackIndexAtY().applyAsInt(y);
    }

    private double beatAt(double x) {
        return x / deps.pixelsPerBeat().getAsDouble() + deps.scrollXBeats().getAsDouble();
    }

    /**
     * Returns the edge detection threshold in beats (derived from the pixel
     * threshold and the current zoom level).
     */
    private double beatThreshold() {
        return EDGE_THRESHOLD_PIXELS / deps.pixelsPerBeat().getAsDouble();
    }
}
