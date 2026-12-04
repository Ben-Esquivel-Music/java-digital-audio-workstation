package com.benesquivelmusic.daw.core.export;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.ClipSourceFrames;
import com.benesquivelmusic.daw.core.audio.RenderPipeline;
import com.benesquivelmusic.daw.core.audio.SampleRateConversionCache;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
 * window is read in frames of the converted buffer. A clip's gain points
 * index its own attached buffer — native frames for a take with
 * {@code SourceRateMetadata} — so bounce frame {@code r} of a converted take
 * takes the gain at native frame {@code round(r × nativeRate / bounceRate)}
 * and every point stays on its audio sample; a clip read unconverted takes
 * its points on the frames it reads. Overlapping clips are mixed by simple
 * summation, and the result is clamped to {@code [-1.0, 1.0]}. The output is
 * therefore a "raw" pre-fader summing of the track's clip audio — no
 * mixer-channel volume, pan, or insert effects are applied.</p>
 *
 * <p>A bounce can run off the thread that edits the track: take a
 * {@link #snapshot(Track)} there and hand it to
 * {@link #bounce(List, int, double, int, SampleRateConversionCache, QualityTier)},
 * which reads nothing but its arguments.</p>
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
     * A detached copy of everything a bounce reads from one clip, so the
     * bounce can run while the clip is edited.
     *
     * @param clipId             the clip's id
     * @param startBeat          the clip's position on the timeline, in beats
     * @param durationBeats      the clip's length, in beats
     * @param sourceOffsetBeats  the start of the clip's window in its source, in beats
     * @param gainDb             the clip's gain when it has no envelope
     * @param gainEnvelope       the clip's gain envelope, or {@code null}
     * @param sourceRateMetadata the native rate of {@code audioData}, or {@code null}
     * @param audioData          the clip's attached buffer, or {@code null}
     */
    public record ClipSnapshot(String clipId, double startBeat, double durationBeats, double sourceOffsetBeats,
                               double gainDb, ClipGainEnvelope gainEnvelope,
                               SourceRateMetadata sourceRateMetadata, float[][] audioData) {

        /** Validates the id. */
        public ClipSnapshot {
            Objects.requireNonNull(clipId, "clipId must not be null");
        }

        /**
         * Captures the clip's bounce inputs.
         *
         * @param clip the clip
         * @return its snapshot
         */
        public static ClipSnapshot of(AudioClip clip) {
            // An attach writes the metadata first and the buffer second, so reading the buffer
            // first means a buffer seen here comes with its metadata.
            float[][] audioData = clip.getAudioData();
            SourceRateMetadata sourceRateMetadata = clip.getSourceRateMetadata();
            return new ClipSnapshot(clip.getId(), clip.getStartBeat(), clip.getDurationBeats(),
                    clip.getSourceOffsetBeats(), clip.getGainDb(), clip.getGainEnvelope(),
                    sourceRateMetadata, audioData);
        }

        double endBeat() {
            return startBeat + durationBeats;
        }
    }

    /**
     * Captures the bounce inputs of every clip on the track, in the track's
     * clip order.
     *
     * @param track the track
     * @return the clips' snapshots
     * @throws NullPointerException if {@code track} is null
     */
    public static List<ClipSnapshot> snapshot(Track track) {
        Objects.requireNonNull(track, "track must not be null");
        List<AudioClip> clips = track.getClips();
        List<ClipSnapshot> snapshots = new ArrayList<>(clips.size());
        for (AudioClip clip : clips) {
            snapshots.add(ClipSnapshot.of(clip));
        }
        return List.copyOf(snapshots);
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
        return render(snapshot(track), sampleRate, tempo, channels, null, QualityTier.MEDIUM);
    }

    /**
     * Renders all audio clips on the given track as
     * {@link #bounce(List, int, double, int, SampleRateConversionCache, QualityTier)}
     * does.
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
     * @throws IllegalArgumentException if {@code sampleRate}, {@code tempo} or
     *                                  {@code channels} is not positive
     */
    public static float[][] bounce(Track track, int sampleRate, double tempo, int channels,
                                   SampleRateConversionCache conversionCache, QualityTier tier) {
        return bounce(snapshot(track), sampleRate, tempo, channels, conversionCache, tier);
    }

    /**
     * Renders the snapshotted clips as {@link #bounce(Track, int, double, int)}
     * does, for a bounce of what the person was just hearing: a take at
     * another native rate is served from playback's conversion when
     * {@code conversionCache} holds one, else converted here at {@code tier}
     * and not kept, so the bounce never stores into the cache. Reads nothing
     * but its arguments.
     *
     * @param clips           the clips, from {@link #snapshot(Track)}
     * @param sampleRate      the project sample rate in Hz
     * @param tempo           the project tempo in BPM
     * @param channels        the number of output channels (1 = mono, 2 = stereo)
     * @param conversionCache the cache that holds playback's conversions
     * @param tier            the conversion quality
     * @return the bounced audio as {@code [channel][sample]} in [-1.0, 1.0],
     *         or {@code null} if no clips contain audio data
     * @throws NullPointerException     if {@code clips}, {@code conversionCache}
     *                                  or {@code tier} is null
     * @throws IllegalArgumentException if {@code sampleRate}, {@code tempo} or
     *                                  {@code channels} is not positive
     */
    public static float[][] bounce(List<ClipSnapshot> clips, int sampleRate, double tempo, int channels,
                                   SampleRateConversionCache conversionCache, QualityTier tier) {
        Objects.requireNonNull(conversionCache, "conversionCache must not be null");
        Objects.requireNonNull(tier, "tier must not be null");
        return render(clips, sampleRate, tempo, channels, conversionCache, tier);
    }

    /** The bounce; {@code conversionCache} is {@code null} for a conversion that is not kept. */
    private static float[][] render(List<ClipSnapshot> clips, int sampleRate, double tempo, int channels,
                                    SampleRateConversionCache conversionCache, QualityTier tier) {
        Objects.requireNonNull(clips, "clips must not be null");
        if (sampleRate <= 0) {
            throw new IllegalArgumentException("sampleRate must be positive: " + sampleRate);
        }
        if (tempo <= 0) {
            throw new IllegalArgumentException("tempo must be positive: " + tempo);
        }
        if (channels <= 0) {
            throw new IllegalArgumentException("channels must be positive: " + channels);
        }

        if (clips.isEmpty()) {
            return null;
        }

        // Find the last beat across all clips to determine total buffer length
        double lastBeat = 0.0;
        boolean hasAudioData = false;
        for (ClipSnapshot clip : clips) {
            if (clip.audioData() != null && clip.audioData().length > 0) {
                hasAudioData = true;
                double clipEndBeat = clip.startBeat() + clip.durationBeats();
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
        double samplesPerBeat = sampleRate * 60.0 / tempo;
        Map<ConversionKey, float[][]> conversions = new HashMap<>();

        for (ClipSnapshot clip : clips) {
            addClipWindow(output, clip, sampleRate, tempo, samplesPerBeat, conversionCache, tier, conversions);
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
     * the buffer converted to {@code sampleRate} as playback reads it. The
     * gain points of a converted take name frames of its native buffer, so
     * each output frame maps back to one (342-R52).
     */
    private static void addClipWindow(float[][] output, ClipSnapshot clip, int sampleRate, double tempo,
                                      double samplesPerBeat, SampleRateConversionCache conversionCache,
                                      QualityTier tier, Map<ConversionKey, float[][]> conversions) {
        float[][] rawData = clip.audioData();
        if (ClipSourceFrames.attachedFrames(rawData) <= 0L) {
            return;
        }
        SourceRateMetadata metadata = clip.sourceRateMetadata();
        boolean converted = metadata != null && metadata.requiresConversion(sampleRate);
        float[][] clipData = converted
                ? converted(rawData, metadata, sampleRate, conversionCache, tier, conversions)
                : rawData;
        int audioLength = (int) ClipSourceFrames.attachedFrames(clipData);
        if (audioLength <= 0) {
            return;
        }
        int totalFrames = output[0].length;
        int outStart = beatsToFrames(clip.startBeat(), sampleRate, tempo);
        int outEnd = Math.min(beatsToFrames(clip.endBeat(), sampleRate, tempo), totalFrames);
        int srcStart = (int) Math.round(clip.sourceOffsetBeats() * samplesPerBeat);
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
        ClipGainEnvelope envelope = clip.gainEnvelope();
        if (envelope == null) {
            Arrays.fill(gains, (float) Math.pow(10.0, clip.gainDb() / 20.0));
        } else if (converted) {
            // 342-R46: each frame reads the stored envelope; a rescaled copy could merge two points and lose a level.
            int nativeRateHz = metadata.nativeRateHz();
            for (int f = 0; f < copyLength; f++) {
                long nativeFrame = Math.round((srcStart + f) * (double) nativeRateHz / sampleRate);
                gains[f] = (float) envelope.linearAtFrame(nativeFrame);
            }
        } else {
            envelope.fillLinearGains(srcStart, gains, copyLength);
        }

        int clipChannels = clipData.length;
        for (int ch = 0; ch < output.length; ch++) {
            float[] source = clipData[Math.min(ch, clipChannels - 1)];
            for (int f = 0; f < copyLength; f++) {
                output[ch][outStart + f] += source[srcStart + f] * gains[f];
            }
        }
    }

    /** A buffer at its native rate; arrays compare by identity, so equal keys name one array. */
    private record ConversionKey(float[][] source, int nativeRateHz) {
    }

    /**
     * The take's buffer converted to {@code sampleRate}: playback's
     * conversion when the cache holds one, else a conversion made here and
     * shared by the clips of this bounce that hold the same buffer.
     */
    private static float[][] converted(float[][] rawData, SourceRateMetadata metadata,
                                       int sampleRate, SampleRateConversionCache conversionCache, QualityTier tier,
                                       Map<ConversionKey, float[][]> conversions) {
        if (conversionCache != null) {
            float[][] cached = conversionCache.find(rawData, metadata, sampleRate, tier);
            if (cached != null) {
                return cached;
            }
        }
        return conversions.computeIfAbsent(new ConversionKey(rawData, metadata.nativeRateHz()),
                key -> SampleRateConverter.of(tier).process(rawData, metadata.nativeRateHz(), sampleRate));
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
