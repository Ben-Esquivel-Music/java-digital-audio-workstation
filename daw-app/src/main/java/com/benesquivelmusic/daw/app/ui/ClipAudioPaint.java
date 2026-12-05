package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.peaks.PeakWindow;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * What one paint of the arrangement needs, beyond geometry, to draw an
 * audio clip as it plays (342-R1): the peaks of its buffer, and the rate
 * and tempo playback reads its source at, read once per paint.
 *
 * @param peaks          the peaks of a buffer's source window, empty while
 *                       they are pending or after they failed
 * @param playbackRateHz the rate playback runs at; {@code 0} when unknown
 * @param tempoBpm       the tempo playback uses; {@code 0} when unknown
 * @param gainEnvelopes  the gain envelope drawn on a clip: its own, or the
 *                       preview of a point drag that is not committed yet
 */
record ClipAudioPaint(WindowPeaks peaks, double playbackRateHz, double tempoBpm,
                      Function<AudioClip, Optional<ClipGainEnvelope>> gainEnvelopes) {

    /** No peaks and no rate: the plain body, no envelope and no badge. */
    static final ClipAudioPaint NONE = new ClipAudioPaint((_, _, _) -> Optional.empty(), 0.0, 0.0);

    /** The peaks of the source frames {@code [firstFrame, endFrame)} of a buffer. */
    @FunctionalInterface
    interface WindowPeaks {
        Optional<PeakWindow> window(float[][] audio, double firstFrame, double endFrame);
    }

    ClipAudioPaint {
        Objects.requireNonNull(peaks, "peaks must not be null");
        Objects.requireNonNull(gainEnvelopes, "gainEnvelopes must not be null");
    }

    /** A paint that draws each clip's own gain envelope. */
    ClipAudioPaint(WindowPeaks peaks, double playbackRateHz, double tempoBpm) {
        this(peaks, playbackRateHz, tempoBpm, AudioClip::gainEnvelope);
    }

    /**
     * Returns the frames per beat of a clip's gain envelope: those of the
     * clip's own buffer, the frames its waveform is drawn from.
     *
     * @param clip the clip
     * @return the envelope frames per beat, {@code 0} when the rate or tempo is unknown or a file
     *         clip's audio is not attached
     */
    double envelopeFramesPerBeat(AudioClip clip) {
        return ClipSourceFrames.envelopeFramesPerBeat(clip, playbackRateHz, tempoBpm);
    }
}
