package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.ClipGainEnvelopeRenderer.FrameWindow;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.SetClipGainEnvelopeAction;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope.BreakpointDb;
import com.benesquivelmusic.daw.sdk.audio.CurveShape;

import javafx.scene.input.MouseButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.DoubleSupplier;
import java.util.function.DoubleToIntFunction;
import java.util.function.IntToDoubleFunction;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * Edits a clip's gain envelope with pointer gestures on the clip's main-lane
 * body (342-R10, R11). Under the Pencil a press on a point drags it, and a
 * press anywhere else on the body adds a point on the current curve, so the
 * level heard does not change. A right-click with any tool, or the Eraser,
 * on a point deletes it.
 *
 * <p>A drag never writes into the clip: the canvas paints the preview
 * through {@link #envelopeOf}, and the release commits one
 * {@link SetClipGainEnvelopeAction}. A drag whose release never comes (a
 * new press, a tool change, a close that fences the window) therefore
 * leaves the clip's envelope as it was, with nothing unrecorded to save.</p>
 *
 * <p>Envelope frames are converted at the frames per beat the canvas draws
 * the line with. A point can be hit only inside the clip's window, the frames
 * the canvas draws handles for, and only at a pixel no clip drawn later on
 * the track covers; the others still shape the line.</p>
 */
final class ClipGainEnvelopeHandler {

    static final String ADD_POINT = "Add Clip Gain Point";
    static final String MOVE_POINT = "Move Clip Gain Point";
    static final String DELETE_POINT = "Delete Clip Gain Point";

    /**
     * Collaborators bound by the owning {@link ClipInteractionController} to
     * its state and the {@link ArrangementCanvas}.
     *
     * @param pixelsPerBeat         horizontal zoom in pixels per beat
     * @param scrollXBeats          horizontal scroll offset in beats
     * @param envelopeFramesPerBeat the frames per beat the canvas draws a clip's envelope at,
     *                              those of the clip's own buffer; {@code 0} when the rate or
     *                              tempo is unknown
     * @param tracks                the live track list
     * @param activeTool            the active edit tool
     * @param undoManager           the live undo manager
     * @param refreshCanvas         requests a canvas repaint
     * @param trackIndexAtY         resolves the track index at a canvas Y pixel
     * @param laneYForTrack         the top of a track's row in canvas pixels
     * @param mainLaneHeight        the height of a track's main lane in pixels
     */
    record Deps(DoubleSupplier pixelsPerBeat,
                DoubleSupplier scrollXBeats,
                ToDoubleFunction<AudioClip> envelopeFramesPerBeat,
                Supplier<List<Track>> tracks,
                Supplier<EditTool> activeTool,
                Supplier<UndoManager> undoManager,
                Runnable refreshCanvas,
                DoubleToIntFunction trackIndexAtY,
                IntToDoubleFunction laneYForTrack,
                IntToDoubleFunction mainLaneHeight) {
    }

    private record PointHit(Track track, AudioClip clip, ClipGainEnvelope envelope, int index) {
    }

    private record ClipBody(double top, double height) {
    }

    private final Deps deps;

    private Track dragTrack;
    private AudioClip dragClip;
    private ClipGainEnvelope dragOriginal;
    private int dragIndex;
    private double dragPressX;
    private double dragPressY;
    private ClipGainEnvelope dragPreview;

    ClipGainEnvelopeHandler(Deps deps) {
        this.deps = Objects.requireNonNull(deps, "deps must not be null");
    }

    /**
     * Handles a press on the canvas: deletes, starts a drag of, or adds a
     * gain point when the press is one of those gestures.
     *
     * @param x      the press X in canvas pixels
     * @param y      the press Y in canvas pixels
     * @param button the pressed button
     * @return {@code true} when the press was a gain-point gesture and must
     *         reach no other gesture
     */
    boolean handlePress(double x, double y, MouseButton button) {
        EditTool tool = deps.activeTool().get();
        boolean deletes = button == MouseButton.SECONDARY
                || (button == MouseButton.PRIMARY && tool == EditTool.ERASER);
        boolean pencil = button == MouseButton.PRIMARY && tool == EditTool.PENCIL;
        if (!deletes && !pencil) {
            return false;
        }
        PointHit hit = hitTestPoint(x, y);
        if (deletes) {
            if (hit == null) {
                return false;
            }
            deletePoint(hit);
            return true;
        }
        if (hit != null) {
            beginDrag(hit, x, y);
            return true;
        }
        return addPoint(x, y);
    }

    /** Returns {@code true} while a point drag is in progress. */
    boolean isDragging() {
        return dragClip != null;
    }

    /**
     * Moves the dragged point's preview to the pointer.
     *
     * @param x the pointer X in canvas pixels
     * @param y the pointer Y in canvas pixels
     */
    void updateDrag(double x, double y) {
        if (!isDragging()) {
            return;
        }
        if (!dragStillApplies()) {
            abandonDrag();
            return;
        }
        dragPreview = movedEnvelope(x, y);
        deps.refreshCanvas().run();
    }

    /**
     * Completes the drag: one undo entry when the point moved, none when the
     * press was a click on the point.
     *
     * @param x the release X in canvas pixels
     * @param y the release Y in canvas pixels
     */
    void completeDrag(double x, double y) {
        if (!isDragging()) {
            return;
        }
        if (!dragStillApplies()) {
            abandonDrag();
            return;
        }
        AudioClip clip = dragClip;
        ClipGainEnvelope original = dragOriginal;
        ClipGainEnvelope moved = movedEnvelope(x, y);
        clearDrag();
        if (!moved.equals(original)) {
            deps.undoManager().get().execute(new SetClipGainEnvelopeAction(clip, moved, MOVE_POINT));
        }
        deps.refreshCanvas().run();
    }

    /** Drops a drag in progress without committing anything; the clip was never changed. */
    void abandonDrag() {
        if (!isDragging()) {
            return;
        }
        boolean previewed = dragPreview != null;
        clearDrag();
        if (previewed) {
            deps.refreshCanvas().run();
        }
    }

    /**
     * Returns the envelope the canvas draws on a clip: the preview of the
     * point being dragged on that clip, else the clip's own.
     *
     * @param clip the clip being painted
     * @return the envelope to draw, empty when the clip has none
     */
    Optional<ClipGainEnvelope> envelopeOf(AudioClip clip) {
        if (clip == dragClip && dragPreview != null) {
            return Optional.of(dragPreview);
        }
        return clip.gainEnvelope();
    }

    private void beginDrag(PointHit hit, double x, double y) {
        dragTrack = hit.track();
        dragClip = hit.clip();
        dragOriginal = hit.envelope();
        dragIndex = hit.index();
        dragPressX = x;
        dragPressY = y;
        dragPreview = null;
    }

    private void clearDrag() {
        dragTrack = null;
        dragClip = null;
        dragOriginal = null;
        dragPreview = null;
        dragIndex = -1;
    }

    /**
     * Whether the drag can still commit: the Pencil is still the tool, the
     * clip is still on its track, and nothing (an undo, say) replaced the
     * envelope the drag started from.
     */
    private boolean dragStillApplies() {
        return deps.activeTool().get() == EditTool.PENCIL
                && deps.envelopeFramesPerBeat().applyAsDouble(dragClip) > 0.0
                && indexOfTrack(dragTrack) >= 0
                && containsClip(dragTrack, dragClip)
                && dragClip.gainEnvelope().orElse(null) == dragOriginal;
    }

    private ClipGainEnvelope movedEnvelope(double x, double y) {
        List<BreakpointDb> points = new ArrayList<>(dragOriginal.breakpoints());
        BreakpointDb grabbed = points.get(dragIndex);
        double framesPerBeat = deps.envelopeFramesPerBeat().applyAsDouble(dragClip);

        FrameWindow window = windowOf(dragClip, framesPerBeat);
        long lowest = window.first();
        long highest = window.last();
        if (dragIndex > 0) {
            lowest = Math.max(lowest, points.get(dragIndex - 1).frameOffsetInClip() + 1);
        }
        if (dragIndex < points.size() - 1) {
            highest = Math.min(highest, points.get(dragIndex + 1).frameOffsetInClip() - 1);
        }
        long frameDelta = Math.round((x - dragPressX) / deps.pixelsPerBeat().getAsDouble() * framesPerBeat);
        long frame = grabbed.frameOffsetInClip();
        if (lowest <= highest) {
            frame = Math.clamp(frame + frameDelta, lowest, highest);
        }

        // Relative to the press, so grabbing a point off its centre does not jump it.
        ClipBody body = bodyOf(indexOfTrack(dragTrack));
        double dbDelta = ClipGainEnvelopeRenderer.yDeltaToDb(y - dragPressY, body.height());
        double db = dbDelta == 0.0
                ? grabbed.dbGain()
                : Math.clamp(grabbed.dbGain() + dbDelta,
                        ClipGainEnvelopeRenderer.MIN_DB, ClipGainEnvelopeRenderer.MAX_DB);

        points.set(dragIndex, new BreakpointDb(frame, db, grabbed.curve()));
        return new ClipGainEnvelope(points);
    }

    private boolean addPoint(double x, double y) {
        int trackIndex = deps.trackIndexAtY().applyAsInt(y);
        if (trackIndex < 0) {
            return false;
        }
        ClipBody body = bodyOf(trackIndex);
        if (y < body.top() || y > body.top() + body.height()) {
            return false;
        }
        double beat = x / deps.pixelsPerBeat().getAsDouble() + deps.scrollXBeats().getAsDouble();
        AudioClip clip = clipAt(deps.tracks().get().get(trackIndex), beat);
        if (clip == null) {
            return false;
        }
        double framesPerBeat = deps.envelopeFramesPerBeat().applyAsDouble(clip);
        if (framesPerBeat <= 0.0) {
            return false;
        }
        FrameWindow window = windowOf(clip, framesPerBeat);
        if (window.first() > window.last()) {
            return true;
        }
        long frame = Math.clamp(ClipGainEnvelopeRenderer.xToFrame(x, framesPerBeat,
                        deps.pixelsPerBeat().getAsDouble(), deps.scrollXBeats().getAsDouble(),
                        clip.getStartBeat(), clip.getSourceOffsetBeats()),
                window.first(), window.last());

        ClipGainEnvelope envelope = clip.gainEnvelope().orElse(null);
        ClipGainEnvelope added;
        if (envelope == null) {
            // Playback ignores gainDb once an envelope exists, so the first point carries it.
            added = new ClipGainEnvelope(List.of(new BreakpointDb(frame, clip.getGainDb(), CurveShape.LINEAR)));
        } else {
            if (hasPointAt(envelope, frame)) {
                return true;
            }
            added = envelope.withBreakpoint(
                    new BreakpointDb(frame, envelope.dbAtFrame(frame), curveBefore(envelope, frame)));
        }
        deps.undoManager().get().execute(new SetClipGainEnvelopeAction(clip, added, ADD_POINT));
        deps.refreshCanvas().run();
        return true;
    }

    private void deletePoint(PointHit hit) {
        ClipGainEnvelope envelope = hit.envelope();
        // withoutBreakpoint refuses the last point; clearing returns the clip to its gainDb.
        ClipGainEnvelope remaining = envelope.breakpoints().size() == 1
                ? null
                : envelope.withoutBreakpoint(hit.index());
        deps.undoManager().get().execute(new SetClipGainEnvelopeAction(hit.clip(), remaining, DELETE_POINT));
        deps.refreshCanvas().run();
    }

    private PointHit hitTestPoint(double x, double y) {
        int trackIndex = deps.trackIndexAtY().applyAsInt(y);
        if (trackIndex < 0) {
            return null;
        }
        double laneY = deps.laneYForTrack().applyAsDouble(trackIndex);
        if (y < laneY || y >= laneY + deps.mainLaneHeight().applyAsDouble(trackIndex)) {
            return null;
        }
        ClipBody body = bodyOf(trackIndex);
        double pixelsPerBeat = deps.pixelsPerBeat().getAsDouble();
        double scrollXBeats = deps.scrollXBeats().getAsDouble();
        Track track = deps.tracks().get().get(trackIndex);
        double pointerBeat = x / pixelsPerBeat + scrollXBeats;
        PointHit closest = null;
        double closestDistanceSq = ClipGainEnvelopeRenderer.HIT_TOLERANCE * ClipGainEnvelopeRenderer.HIT_TOLERANCE;
        List<AudioClip> clips = track.getClips();
        for (int c = 0; c < clips.size(); c++) {
            AudioClip clip = clips.get(c);
            ClipGainEnvelope envelope = clip.gainEnvelope().orElse(null);
            double framesPerBeat = deps.envelopeFramesPerBeat().applyAsDouble(clip);
            if (envelope == null || framesPerBeat <= 0.0) {
                continue;
            }
            FrameWindow window = windowOf(clip, framesPerBeat);
            List<BreakpointDb> points = envelope.breakpoints();
            for (int i = 0; i < points.size(); i++) {
                BreakpointDb point = points.get(i);
                if (!window.contains(point.frameOffsetInClip())) {
                    continue;
                }
                double pointX = ClipGainEnvelopeRenderer.frameToX(point.frameOffsetInClip(), framesPerBeat,
                        pixelsPerBeat, scrollXBeats, clip.getStartBeat(), clip.getSourceOffsetBeats());
                double dx = x - pointX;
                double dy = y - ClipGainEnvelopeRenderer.dbToY(point.dbGain(), body.top(), body.height());
                double distanceSq = dx * dx + dy * dy;
                // Only the part of a handle not under a clip drawn later can be hit; on a tie the later
                // clip wins (342-R103).
                if (distanceSq <= closestDistanceSq && !coveredByALaterClip(clips, c, pointerBeat)) {
                    closestDistanceSq = distanceSq;
                    closest = new PointHit(track, clip, envelope, i);
                }
            }
        }
        return closest;
    }

    private ClipBody bodyOf(int trackIndex) {
        double laneY = deps.laneYForTrack().applyAsDouble(trackIndex);
        double mainLaneHeight = deps.mainLaneHeight().applyAsDouble(trackIndex);
        return new ClipBody(laneY + ClipOverlayRenderer.CLIP_INSET,
                mainLaneHeight - 2 * ClipOverlayRenderer.CLIP_INSET);
    }

    private static FrameWindow windowOf(AudioClip clip, double framesPerBeat) {
        return FrameWindow.of(clip.getSourceOffsetBeats(), clip.getDurationBeats(), framesPerBeat);
    }

    /** The clip drawn on top at {@code beat}: the canvas paints the track's clips in list order. */
    private static AudioClip clipAt(Track track, double beat) {
        List<AudioClip> clips = track.getClips();
        for (int i = clips.size() - 1; i >= 0; i--) {
            AudioClip clip = clips.get(i);
            if (holds(clip, beat)) {
                return clip;
            }
        }
        return null;
    }

    private static boolean coveredByALaterClip(List<AudioClip> clips, int index, double beat) {
        for (int i = index + 1; i < clips.size(); i++) {
            if (holds(clips.get(i), beat)) {
                return true;
            }
        }
        return false;
    }

    private static boolean holds(AudioClip clip, double beat) {
        return beat >= clip.getStartBeat() && beat < clip.getEndBeat();
    }

    private static boolean hasPointAt(ClipGainEnvelope envelope, long frame) {
        for (BreakpointDb point : envelope.breakpoints()) {
            if (point.frameOffsetInClip() == frame) {
                return true;
            }
        }
        return false;
    }

    /** The shape of the segment the new point splits, so a curved segment stays curved. */
    private static CurveShape curveBefore(ClipGainEnvelope envelope, long frame) {
        CurveShape curve = CurveShape.LINEAR;
        for (BreakpointDb point : envelope.breakpoints()) {
            if (point.frameOffsetInClip() >= frame) {
                break;
            }
            curve = point.curve();
        }
        return curve;
    }

    private int indexOfTrack(Track track) {
        List<Track> tracks = deps.tracks().get();
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i) == track) {
                return i;
            }
        }
        return -1;
    }

    private static boolean containsClip(Track track, AudioClip clip) {
        for (AudioClip candidate : track.getClips()) {
            if (candidate == clip) {
                return true;
            }
        }
        return false;
    }
}
