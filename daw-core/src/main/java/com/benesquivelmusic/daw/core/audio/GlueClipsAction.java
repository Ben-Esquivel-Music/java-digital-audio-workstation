package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.event.EventBusPublisher;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoableAction;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope.BreakpointDb;
import com.benesquivelmusic.daw.sdk.audio.CurveShape;
import com.benesquivelmusic.daw.sdk.event.ClipEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * An undoable action that glues (merges) two adjacent {@link AudioClip}s on
 * the same track into a single clip.
 *
 * <p>Executing this action removes both clips from the track and adds a new
 * merged clip that spans from the start of the first clip to the end of the
 * second clip. Undoing restores the original two clips. A redo puts back the
 * same merged clip, with the first clip's source as it is then, so every
 * redone edit after the glue lands on the clip that plays.</p>
 *
 * <p>The merged clip is comp output only if both clips are output of the
 * same comp ({@link AudioClip#compOutputOwner()}) — two halves of a split
 * comp clip glued back — so the next recompile replaces it; a glue of
 * anything else is a user clip.</p>
 *
 * <p>A glue whose clips are not both on the track when it runs does
 * nothing, and its undo does nothing unless the merged clip is still on the
 * track. A recompile in between can have replaced them: glue two comp
 * halves, swipe, undo the swipe — the swipe's undo recompiled the main
 * lane, so the merged clip is gone. The defence against the comp then
 * playing twice is {@link Track#addClip}, which refuses comp output a
 * recompile replaced; these guards keep off-track clips unmutated and the
 * clip events honest — no merged clip is built, and nothing is announced,
 * for clips that are not there.</p>
 */
public final class GlueClipsAction implements UndoableAction {

    private final Track track;
    private final AudioClip first;
    private final AudioClip second;
    private final double envelopeFramesPerBeat;

    private AudioClip merged;
    /** Whether the last {@link #execute()} glued the clips; its undo reverts only then. */
    private boolean applied;

    /** Tolerance for comparing beat positions (accommodates floating-point imprecision). */
    private static final double BEAT_EPSILON = 0.001;

    /**
     * Creates a new glue-clips action.
     *
     * @param track          the track containing both clips
     * @param first          the earlier clip (by start beat)
     * @param second         the later clip (by start beat)
     * @param playbackRateHz the rate playback runs at; the merged gain
     *                       envelope is built in frames of the clips' own
     *                       buffer, so this matters only for a clip without
     *                       a native rate, whose buffer is at this rate
     * @param tempoBpm       the tempo playback uses
     * @throws IllegalArgumentException if the clips are the same instance, are not
     *         in order, are not adjacent (i.e. the first clip's end beat does not
     *         approximately equal the second clip's start beat), do not share
     *         the same source file path, source segment list and audio data
     *         buffer, the second does not continue the first's source
     *         ({@link #continuesSource}), or their gain junction is not
     *         known ({@link #gainJunctionIsKnown})
     */
    public GlueClipsAction(Track track, AudioClip first, AudioClip second,
                           double playbackRateHz, double tempoBpm) {
        this.track = Objects.requireNonNull(track, "track must not be null");
        this.first = Objects.requireNonNull(first, "first must not be null");
        this.second = Objects.requireNonNull(second, "second must not be null");
        this.envelopeFramesPerBeat = ClipSourceFrames.envelopeFramesPerBeat(first, playbackRateHz, tempoBpm);

        if (first == second) {
            throw new IllegalArgumentException("first and second must be distinct clip instances");
        }
        if (first.getStartBeat() > second.getStartBeat()) {
            throw new IllegalArgumentException(
                    "first clip must start before or at the same beat as second clip");
        }
        if (Math.abs(first.getEndBeat() - second.getStartBeat()) > BEAT_EPSILON) {
            throw new IllegalArgumentException(
                    "clips must be adjacent: first ends at " + first.getEndBeat()
                            + " but second starts at " + second.getStartBeat());
        }
        if (!Objects.equals(first.getSourceFilePath(), second.getSourceFilePath())) {
            throw new IllegalArgumentException(
                    "clips must share the same source file path to be glued");
        }
        // A recorded take's source is its whole segment list, of which the
        // source file path is only the first element (story 323).
        if (!first.getSourceSegmentPaths().equals(second.getSourceSegmentPaths())) {
            throw new IllegalArgumentException(
                    "clips must share the same source segment list to be glued");
        }
        if (first.getAudioData() != second.getAudioData()) {
            throw new IllegalArgumentException(
                    "clips must share the same audio data buffer to be glued");
        }
        if (!continuesSource(first, second)) {
            throw new IllegalArgumentException(
                    "second clip must continue the first's source to be glued");
        }
        if (!gainJunctionIsKnown(first, second, playbackRateHz, tempoBpm)) {
            throw new IllegalArgumentException(
                    "clips that play different gains cannot be glued before their audio is attached");
        }
    }

    /**
     * Whether the merged clip's gain can be built: it needs no junction (one
     * envelope both share, or none and the same {@code gainDb}), or the
     * frames the junction is counted in are known
     * ({@link ClipSourceFrames#envelopeFramesPerBeat}).
     *
     * @param first          the earlier clip
     * @param second         the later clip
     * @param playbackRateHz the rate playback runs at
     * @param tempoBpm       the tempo playback uses
     * @return whether a glue would keep each half's gain where it plays
     */
    public static boolean gainJunctionIsKnown(AudioClip first, AudioClip second,
                                              double playbackRateHz, double tempoBpm) {
        return needsNoJunction(first, second)
                || ClipSourceFrames.envelopeFramesPerBeat(first, playbackRateHz, tempoBpm) > 0.0;
    }

    private static boolean needsNoJunction(AudioClip first, AudioClip second) {
        ClipGainEnvelope firstEnvelope = first.getGainEnvelope();
        return firstEnvelope == second.getGainEnvelope()
                && (firstEnvelope != null || first.getGainDb() == second.getGainDb());
    }

    /**
     * Whether the two clips hold the same source: the same source file path,
     * source segment list and audio data buffer.
     *
     * @param first  the earlier clip
     * @param second the later clip
     * @return whether a glue would keep reading one source
     */
    public static boolean sharesSource(AudioClip first, AudioClip second) {
        return Objects.equals(first.getSourceFilePath(), second.getSourceFilePath())
                && first.getSourceSegmentPaths().equals(second.getSourceSegmentPaths())
                && first.getAudioData() == second.getAudioData();
    }

    /**
     * Whether the second clip's source window starts where the first's ends,
     * so the merged clip plays what the two played. Clips that hold no
     * source play nothing either way and always continue each other.
     *
     * @param first  the earlier clip
     * @param second the later clip
     * @return whether the second continues the first's source (342-R13)
     */
    public static boolean continuesSource(AudioClip first, AudioClip second) {
        boolean holdsSource = first.getAudioData() != null
                || first.getSourceFilePath() != null
                || !first.getSourceSegmentPaths().isEmpty();
        if (!holdsSource) {
            return true;
        }
        double firstSourceEnd = first.getSourceOffsetBeats() + first.getDurationBeats();
        return Math.abs(second.getSourceOffsetBeats() - firstSourceEnd) <= BEAT_EPSILON;
    }

    @Override
    public String description() {
        return "Glue Clips";
    }

    @Override
    public void execute() {
        applied = track.getClips().contains(first) && track.getClips().contains(second);
        if (!applied) {
            return;
        }
        if (merged == null) {
            merged = buildMerged();
        } else {
            // Off the track since the undo, the merged clip missed what
            // re-pointed the halves on it meanwhile (a relink, a finished load).
            merged.takeSourceFrom(first);
        }

        track.removeClip(first);
        track.removeClip(second);
        track.addClip(merged);
        UUID trackId = UUID.fromString(track.getId());
        Instant now = Instant.now();
        EventBusPublisher.publish(new ClipEvent.Removed(
                trackId, UUID.fromString(first.getId()), now));
        EventBusPublisher.publish(new ClipEvent.Removed(
                trackId, UUID.fromString(second.getId()), now));
        EventBusPublisher.publish(new ClipEvent.Added(
                trackId, UUID.fromString(merged.getId()), now));
    }

    @Override
    public void undo() {
        if (!applied) {
            return;
        }
        applied = false;
        if (!track.removeClip(merged)) {
            // A recompile replaced the merged clip: its halves are not put
            // back over the comp the main lane holds now.
            return;
        }
        boolean firstAdded = track.addClip(first);
        boolean secondAdded = track.addClip(second);
        UUID trackId = UUID.fromString(track.getId());
        Instant now = Instant.now();
        EventBusPublisher.publish(new ClipEvent.Removed(
                trackId, UUID.fromString(merged.getId()), now));
        if (firstAdded) {
            EventBusPublisher.publish(new ClipEvent.Added(
                    trackId, UUID.fromString(first.getId()), now));
        }
        if (secondAdded) {
            EventBusPublisher.publish(new ClipEvent.Added(
                    trackId, UUID.fromString(second.getId()), now));
        }
    }

    private AudioClip buildMerged() {
        double mergedStart = first.getStartBeat();
        double mergedDuration = second.getEndBeat() - first.getStartBeat();
        AudioClip clip = new AudioClip(first.getName(), mergedStart, mergedDuration,
                first.getSourceFilePath());
        // Both halves reference the same segments (checked at construction);
        // the merged clip must keep referencing every one of them.
        clip.setSourceSegmentPaths(first.getSourceSegmentPaths());
        clip.setSourceOffsetBeats(first.getSourceOffsetBeats());
        clip.setGainDb(first.getGainDb());
        clip.setGainEnvelope(mergedEnvelope());
        // One shared buffer, so one native rate: without it a take at another
        // rate would play unconverted.
        clip.setSourceRateMetadata(first.getSourceRateMetadata());
        clip.setReversed(first.isReversed());
        clip.setFadeInBeats(first.getFadeInBeats());
        clip.setFadeInCurveType(first.getFadeInCurveType());
        clip.setFadeOutBeats(second.getFadeOutBeats());
        clip.setFadeOutCurveType(second.getFadeOutCurveType());
        clip.setTimeStretchRatio(first.getTimeStretchRatio());
        clip.setPitchShiftSemitones(first.getPitchShiftSemitones());
        clip.setStretchQuality(first.getStretchQuality());
        clip.setAudioData(first.getAudioData());
        // Comp output only when both clips are the same comp's output.
        clip.setCompOutputOwner(sameCompOutputOwner(first, second));
        return clip;
    }

    /**
     * The gain the merged clip plays (342-R13): one envelope both halves
     * share, or none when both play the same {@code gainDb}; otherwise an
     * envelope that plays each half's own gain over its own window, stepping
     * from the first's level at frame {@code J - 1} to the second's at the
     * junction frame {@code J}, the second's first frame of the shared buffer.
     *
     * <p>Exact for {@code LINEAR} segments only. A curved segment
     * ({@code EXPONENTIAL} or {@code S_CURVE}, which only a project file can
     * hold) cut by the junction is not kept: the second half's restarts at
     * {@code J}, and a cut {@code S_CURVE} in the first half is reshaped up to
     * {@code J - 1} (342-R39).</p>
     */
    private ClipGainEnvelope mergedEnvelope() {
        ClipGainEnvelope firstEnvelope = first.getGainEnvelope();
        ClipGainEnvelope secondEnvelope = second.getGainEnvelope();
        if (needsNoJunction(first, second)) {
            return firstEnvelope;
        }
        long junction = Math.round(second.getSourceOffsetBeats() * envelopeFramesPerBeat);
        if (junction < 1L) {
            // The first half reads no frame of the source: only the second's gain is heard.
            return secondEnvelope != null ? secondEnvelope : ClipGainEnvelope.constant(second.getGainDb());
        }
        long lastOfFirst = junction - 1L;
        List<BreakpointDb> points = new ArrayList<>();
        double firstLevel = first.getGainDb();
        if (firstEnvelope != null) {
            for (BreakpointDb point : firstEnvelope.breakpoints()) {
                if (point.frameOffsetInClip() < lastOfFirst) {
                    points.add(point);
                }
            }
            firstLevel = firstEnvelope.dbAtFrame(lastOfFirst);
        }
        points.add(new BreakpointDb(lastOfFirst, firstLevel, CurveShape.LINEAR));
        if (secondEnvelope == null) {
            points.add(new BreakpointDb(junction, second.getGainDb(), CurveShape.LINEAR));
            return new ClipGainEnvelope(points);
        }
        points.add(new BreakpointDb(junction, secondEnvelope.dbAtFrame(junction),
                curveAt(secondEnvelope, junction)));
        for (BreakpointDb point : secondEnvelope.breakpoints()) {
            if (point.frameOffsetInClip() > junction) {
                points.add(point);
            }
        }
        return new ClipGainEnvelope(points);
    }

    /** The curve of the envelope's segment that holds {@code frame}. */
    private static CurveShape curveAt(ClipGainEnvelope envelope, long frame) {
        CurveShape curve = CurveShape.LINEAR;
        for (BreakpointDb point : envelope.breakpoints()) {
            if (point.frameOffsetInClip() > frame) {
                break;
            }
            curve = point.curve();
        }
        return curve;
    }

    /**
     * The comp both clips are output of, or {@code null} unless they share
     * one. The owner is a comp's compile pass, so one owner means one
     * comping and one compile: on that comping's own track, pieces of the
     * comp it holds now; on another track, where a moved comp clip keeps its
     * owner, pieces of that pass's output, whose tag is inert there.
     */
    private static CompOutputOwner sameCompOutputOwner(AudioClip first, AudioClip second) {
        CompOutputOwner owner = first.compOutputOwner().orElse(null);
        return owner != null && second.isCompOutputOf(owner) ? owner : null;
    }
}
