package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

/**
 * The beat-to-frame arithmetic by which playback reads an audio clip's
 * source, for every consumer that must show or edit what plays: the
 * waveform window, the gain envelope's frames, trim and slip bounds, glue
 * and the track bounce.
 *
 * <p>This mirrors {@code RenderPipeline.renderSegment} and
 * {@code RenderPipeline.resolveAudioData}: playback indexes a clip's buffer at
 * {@code (beatInClip + sourceOffsetBeats) × playbackRate × 60 / tempo}, after
 * converting a buffer that carries {@link SourceRateMetadata} to the playback
 * rate. It must change whenever that arithmetic changes.</p>
 *
 * <p>A gain point's frame indexes the clip's own attached buffer
 * ({@link AudioClip#getAudioData()}): native frames for a clip with
 * {@link SourceRateMetadata}, the frames its waveform is drawn from. So the
 * envelope's frames per beat are {@link #rawFramesPerBeat} (unknown, so
 * {@link #envelopeFramesPerBeat} {@code 0}, while a file clip's audio is not
 * attached), and a reader of a
 * conversion of the buffer evaluates reader frame {@code r} at native frame
 * {@code round(r × nativeRate / readerRate)}; a point stays on its audio
 * sample at any playback rate.</p>
 *
 * <p>The playback rate is the engine's live format rate where an engine
 * exists, else the project rate; the tempo is the transport's first tempo,
 * the one playback uses. A rate or tempo that is not positive yields
 * {@code 0}, never an exception.</p>
 */
public final class ClipSourceFrames {

    private ClipSourceFrames() {
    }

    /**
     * A half-open range {@code [first, lastExclusive)} of source frames.
     *
     * @param first         the first frame of the range
     * @param lastExclusive the frame after the last one
     */
    public record FrameRange(double first, double lastExclusive) {
    }

    /**
     * Frames of the clip's own buffer per beat: at the native rate when the
     * clip carries {@link SourceRateMetadata}, else at the playback rate.
     * These are also the frames of the clip's gain envelope.
     *
     * @param clip           the clip
     * @param playbackRateHz the rate playback runs at
     * @param tempoBpm       the tempo playback uses
     * @return the raw frames per beat, or {@code 0} for a rate or tempo that
     *         is not positive
     */
    public static double rawFramesPerBeat(AudioClip clip, double playbackRateHz, double tempoBpm) {
        SourceRateMetadata metadata = clip.getSourceRateMetadata();
        double rateHz = metadata != null ? metadata.nativeRateHz() : playbackRateHz;
        return framesPerBeat(rateHz, tempoBpm);
    }

    /**
     * Frames of the clip's gain envelope per beat, or {@code 0} while a clip
     * that reads from a file has neither its rate record nor its audio
     * attached: the rate its points' frames are in is unknown until the
     * audio attaches, so they may be neither drawn nor edited.
     *
     * @param clip           the clip
     * @param playbackRateHz the rate playback runs at
     * @param tempoBpm       the tempo playback uses
     * @return the envelope's frames per beat, or {@code 0} when they are
     *         unknown or the rate or tempo is not positive
     */
    public static double envelopeFramesPerBeat(AudioClip clip, double playbackRateHz, double tempoBpm) {
        boolean readsFromFile = clip.getSourceFilePath() != null || !clip.getSourceSegmentPaths().isEmpty();
        if (readsFromFile && clip.getSourceRateMetadata() == null && clip.getAudioData() == null) {
            return 0.0;
        }
        return rawFramesPerBeat(clip, playbackRateHz, tempoBpm);
    }

    /**
     * The length of the clip's source in beats: the metadata's frames at the
     * native rate, else the attached buffer's shortest channel at the rate
     * its frames are in.
     *
     * @param clip           the clip
     * @param playbackRateHz the rate playback runs at
     * @param tempoBpm       the tempo playback uses
     * @return the source length in beats, or {@code 0.0} when it is unknown
     */
    public static double sourceLengthBeats(AudioClip clip, double playbackRateHz, double tempoBpm) {
        if (!(tempoBpm > 0.0)) {
            return 0.0;
        }
        SourceRateMetadata metadata = clip.getSourceRateMetadata();
        long frames = metadata != null && metadata.framesPerChannel() > 0L
                ? metadata.framesPerChannel()
                : attachedFrames(clip.getAudioData());
        // An attached buffer of a clip with metadata is still at its native rate.
        double rateHz = metadata != null ? metadata.nativeRateHz() : playbackRateHz;
        if (frames <= 0L || !(rateHz > 0.0)) {
            return 0.0;
        }
        return frames / rateHz * tempoBpm / 60.0;
    }

    /**
     * The raw frames the clip's window {@code [sourceOffsetBeats,
     * sourceOffsetBeats + durationBeats)} reads from its own buffer, before
     * any clamping to the buffer.
     *
     * @param clip           the clip
     * @param playbackRateHz the rate playback runs at
     * @param tempoBpm       the tempo playback uses
     * @return the window's frame range, empty when the rate or tempo is not
     *         positive
     */
    public static FrameRange rawFrameRange(AudioClip clip, double playbackRateHz, double tempoBpm) {
        return frameRange(clip.getSourceOffsetBeats(), clip.getDurationBeats(),
                rawFramesPerBeat(clip, playbackRateHz, tempoBpm));
    }

    /**
     * The frames a window of a source covers at the given frames per beat.
     *
     * @param sourceOffsetBeats the window's start in the source, in beats
     * @param durationBeats     the window's length in beats
     * @param framesPerBeat     the source's frames per beat
     * @return the frame range {@code [first, lastExclusive)}
     */
    public static FrameRange frameRange(double sourceOffsetBeats, double durationBeats, double framesPerBeat) {
        double first = sourceOffsetBeats * framesPerBeat;
        return new FrameRange(first, first + durationBeats * framesPerBeat);
    }

    /**
     * The frame count of a buffer: its shortest channel, so no channel is
     * read past its end.
     *
     * @param audioData the buffer, may be {@code null}
     * @return the frames every channel holds, or {@code 0} for no buffer
     */
    public static long attachedFrames(float[][] audioData) {
        if (audioData == null || audioData.length == 0) {
            return 0L;
        }
        long shortest = Long.MAX_VALUE;
        for (float[] channel : audioData) {
            shortest = Math.min(shortest, channel == null ? 0L : channel.length);
        }
        return shortest;
    }

    private static double framesPerBeat(double rateHz, double tempoBpm) {
        if (!(rateHz > 0.0) || !(tempoBpm > 0.0)) {
            return 0.0;
        }
        return rateHz * 60.0 / tempoBpm;
    }
}
