package com.benesquivelmusic.daw.core.export;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.core.audio.RenderPipeline;
import com.benesquivelmusic.daw.core.audio.SampleRateConversionCache;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Bounces a track's audio clips into a single contiguous audio buffer.
 *
 * <p>Each clip with in-memory audio data is placed at its beat position
 * (converted to sample frames using the project tempo and sample rate);
 * its source window (from {@code sourceOffsetBeats}, {@code durationBeats}
 * long) is read as live playback reads it, scaled by its gain envelope, or
 * by its {@code gainDb} when it has none, and summed into the output buffer.
 * A take whose {@code SourceRateMetadata} names another native rate is
 * first converted to the bounce rate, as playback converts it, and its
 * window and gain points are read in frames of the converted buffer.
 * Overlapping clips are mixed by simple summation, and the result is
 * clamped to {@code [-1.0, 1.0]}. The output is therefore a "raw" pre-fader
 * summing of the track's clip audio — no mixer-channel volume, pan, or
 * insert effects are applied.</p>
 *
 * <h2>Relationship to the unified render pipeline (story 102)</h2>
 *
 * <p>The full export path — including mixer-channel insert effects,
 * volume, pan, and master processing — is provided by
 * {@link RenderPipeline#renderOffline(
 * com.benesquivelmusic.daw.core.transport.Transport,
 * com.benesquivelmusic.daw.core.mixer.Mixer, java.util.List,
 * com.benesquivelmusic.daw.core.audio.MidiTrackRenderer,
 * com.benesquivelmusic.daw.core.mastering.MasteringChain,
 * float[][], int, int) RenderPipeline.renderOffline}. As of story 102,
 * {@link StemExporter} delegates per-track rendering to that pipeline
 * (via {@link OfflineStemRenderer}) — so the production stem-export and
 * bundle-export code paths share the unified render implementation with
 * live playback.</p>
 *
 * <p>This class deliberately stays a low-level <em>raw</em> clip-summing
 * utility because two in-tree callers
 * ({@code com.benesquivelmusic.daw.core.track.TrackFreezeService} and
 * {@code com.benesquivelmusic.daw.core.track.RenderInPlaceService}) compose
 * it with their own per-channel processing — applying insert effects and
 * volume/pan in their own well-defined order so the user can still adjust
 * faders on a frozen / rendered-in-place track. Routing those callers
 * through the full pipeline would change their observable contract and
 * is outside the scope of story 102. New offline render paths that need
 * the full mixer-channel-and-master signal must use
 * {@link RenderPipeline#renderOffline} (or {@link OfflineStemRenderer})
 * directly rather than this method.</p>
 */
public final class TrackBouncer {

    private TrackBouncer() {
        // utility class
    }

    /**
     * Renders all audio clips on the given track into a single audio buffer
     * by summing each clip at its beat position. No mixer-channel
     * processing is applied — see the class javadoc for context and
     * pointers to the full-pipeline alternative. A take at another native
     * rate is converted at {@link QualityTier#MEDIUM}, and the conversion
     * is not kept.
     *
     * @param track      the track to bounce
     * @param sampleRate the project sample rate in Hz
     * @param tempo      the project tempo in BPM
     * @param channels   the number of output channels (1 = mono, 2 = stereo)
     * @return the bounced audio as {@code [channel][sample]} in [-1.0, 1.0],
     *         or {@code null} if no clips contain audio data
     * @throws NullPointerException     if {@code track} is null
     * @throws IllegalArgumentException if {@code sampleRate}, {@code tempo},
     *                                  or {@code channels} is not positive
     */
    public static float[][] bounce(Track track, int sampleRate, double tempo, int channels) {
        return render(track, sampleRate, tempo, channels, null, QualityTier.MEDIUM);
    }

    /**
     * Renders all audio clips on the given track as
     * {@link #bounce(Track, int, double, int)} does, converting a take at
     * another native rate through {@code conversionCache} at {@code tier} —
     * for a bounce of what the person was just hearing, at the tier and
     * from the cache playback uses.
     *
     * @param track           the track to bounce
     * @param sampleRate      the project sample rate in Hz
     * @param tempo           the project tempo in BPM
     * @param channels        the number of output channels (1 = mono, 2 = stereo)
     * @param conversionCache the cache that holds playback's conversions
     * @param tier            the conversion quality
     * @return the bounced audio as {@code [channel][sample]} in [-1.0, 1.0],
     *         or {@code null} if no clips contain audio data
     * @throws NullPointerException     if {@code track}, {@code conversionCache}
     *                                  or {@code tier} is null
     * @throws IllegalArgumentException if {@code sampleRate}, {@code tempo},
     *                                  or {@code channels} is not positive
     */
    public static float[][] bounce(Track track, int sampleRate, double tempo, int channels,
                                   SampleRateConversionCache conversionCache, QualityTier tier) {
        Objects.requireNonNull(conversionCache, "conversionCache must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        return render(track, sampleRate, tempo, channels, conversionCache, tier);
    }

    /** The bounce; {@code conversionCache} is {@code null} for a conversion that is not kept. */
    private static float[][] render(Track track, int sampleRate, double tempo, int channels,
                                    SampleRateConversionCache conversionCache, QualityTier tier) {
        Objects.requireNonNull(track, "track must not be null");
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive: " + sampleRate);
        }
        if (tempo <= 0) {
            throw new IllegalArgumentException("tempo must be positive: " + tempo);
        }
        if (channels <= 0) {
            throw new IllegalArgumentException("channels must be positive: " + channels);
        }

        List<AudioClip> clips = track.getClips();
        if (clips.isEmpty()) {
            return null;
        }

        // Find the last beat across all clips to determine total buffer length
        double lastBeat = 0.0;
        boolean hasAudioData = false;
        for (AudioClip clip : clips) {
            if (clip.getAudioData() != null && clip.getAudioData().length > 0) {
                hasAudioData = true;
                double clipEndBeat = clip.getStartBeat() + clip.getDurationBeats();
                if (clipEndBeat > lastBeat) {
                    lastBeat = clipEndBeat;
                }
            }
        }

        if (!hasAudioData) {
            return null;
        }

        int totalFrames = beatsToFrames(lastBeat, sampleRate, tempo);
        if (totalFrames <= 0) {
            return null;
        }

        float[][] output = new float[channels][totalFrames];
        double samplesPerBeat = ClipSourceFrames.envelopeFramesPerBeat(sampleRate, tempo);

        for (AudioClip clip : clips) {
            addClipWindow(output, clip, sampleRate, tempo, samplesPerBeat, conversionCache, tier);
        }

        // Clamp to [-1.0, 1.0]
        for (int ch = 0; ch < channels; ch++) {
            for (int i = 0; i < totalFrames; i++) {
                output[ch][i] = Math.max(-1.0f, Math.min(1.0f, output[ch][i]));
            }
        }

        return output;
    }

    /**
     * Sums the clip's source window {@code [sourceOffsetBeats, sourceOffsetBeats
     * + durationBeats)} into the output at the clip's position, with silence
     * before the buffer's frame 0 and past its end, scaled by the gain
     * envelope when the clip has one and by {@code gainDb} otherwise — the
     * reads and the gain of {@code RenderPipeline.renderSegment}, read from
     * the buffer converted to {@code sampleRate} as playback reads it.
     */
    private static void addClipWindow(float[][] output, AudioClip clip, int sampleRate, double tempo,
                                      double samplesPerBeat, SampleRateConversionCache conversionCache,
                                      QualityTier tier) {
        float[][] rawData = clip.getAudioData();
        if (ClipSourceFrames.attachedFrames(rawData) <= 0L) {
            return;
        }
        float[][] clipData = atBounceRate(clip, rawData, sampleRate, conversionCache, tier);
        int audioLength = (int) ClipSourceFrames.attachedFrames(clipData);
        if (audioLength <= 0) {
            return;
        }
        int totalFrames = output[0].length;
        int outStart = beatsToFrames(clip.getStartBeat(), sampleRate, tempo);
        int outEnd = Math.min(beatsToFrames(clip.getEndBeat(), sampleRate, tempo), totalFrames);
        int srcStart = (int) Math.round(clip.getSourceOffsetBeats() * samplesPerBeat);
        if (srcStart < 0) {
            outStart += -srcStart;
            srcStart = 0;
        }
        if (outStart < 0) {
            srcStart += -outStart;
            outStart = 0;
        }
        int copyLength = Math.min(outEnd - outStart, audioLength - srcStart);
        if (copyLength <= 0) {
            return;
        }

        float[] gains = new float[copyLength];
        ClipGainEnvelope envelope = clip.getGainEnvelope();
        if (envelope != null) {
            envelope.fillLinearGains(srcStart, gains, copyLength);
        } else {
            Arrays.fill(gains, (float) Math.pow(10.0, clip.getGainDb() / 20.0));
        }

        int clipChannels = clipData.length;
        for (int ch = 0; ch < output.length; ch++) {
            float[] source = clipData[Math.min(ch, clipChannels - 1)];
            for (int f = 0; f < copyLength; f++) {
                output[ch][outStart + f] += source[srcStart + f] * gains[f];
            }
        }
    }

    /**
     * The clip's buffer at {@code sampleRate}: the raw buffer when the clip
     * declares no native rate or is already at that rate, else its
     * conversion, keyed by the clip id as {@code RenderPipeline} keys it.
     */
    private static float[][] atBounceRate(AudioClip clip, float[][] rawData, int sampleRate,
                                          SampleRateConversionCache conversionCache, QualityTier tier) {
        SourceRateMetadata metadata = clip.getSourceRateMetadata();
        if (metadata == null || !metadata.requiresConversion(sampleRate)) {
            return rawData;
        }
        if (conversionCache != null) {
            return conversionCache.get(clip.getId(), metadata, sampleRate, tier, () -> rawData);
        }
        return com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.of(tier)
                .process(rawData, metadata.nativeRateHz(), sampleRate);
    }

    /**
     * Converts a beat position to a sample frame index.
     *
     * @param beats      the position in beats
     * @param sampleRate the sample rate in Hz
     * @param tempo      the tempo in BPM
     * @return the frame index
     */
    static int beatsToFrames(double beats, int sampleRate, double tempo) {
        double seconds = beats * 60.0 / tempo;
        return (int) Math.round(seconds * sampleRate);
    }
}
