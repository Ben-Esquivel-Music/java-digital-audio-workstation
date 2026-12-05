package com.benesquivelmusic.daw.core.audio;

import com.benesquivelmusic.daw.core.audio.health.AudioHealthRecord;
import com.benesquivelmusic.daw.core.mastering.MasteringChain;

import com.benesquivelmusic.daw.core.mixer.Mixer;
import com.benesquivelmusic.daw.core.mixer.MixerChannel;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.transport.Transport;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter.QualityTier;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Story 126's sample-rate conversion at the bus boundary: {@link RenderPipeline}
 * plays the conversion stored ahead in the {@link SampleRateConversionCache}
 * when a clip's {@link SourceRateMetadata} reports a native rate unlike the
 * session rate, is silent for that clip while the conversion is not stored,
 * and never converts on the render thread.
 */
class RenderPipelineSampleRateConversionTest {

    private static final int CHANNELS = 1;
    private static final int BUFFER_SIZE = 64;
    private static final double TEMPO = 60.0;  // one beat per second

    private static AudioFormat format(int sessionRateHz) {
        return new AudioFormat(sessionRateHz, CHANNELS, 16, BUFFER_SIZE);
    }

    private static float[] makeSine(int frames, double freqHz, double rateHz) {
        float[] out = new float[frames];
        for (int i = 0; i < frames; i++) {
            out[i] = (float) Math.sin(2.0 * Math.PI * freqHz * i / rateHz);
        }
        return out;
    }

    private static float[][] runPipeline(int sessionRateHz, AudioClip clip,
                                          SampleRateConversionCache cache,
                                          int totalFrames) {
        Transport transport = new Transport();
        transport.setTempo(TEMPO);
        Mixer mixer = new Mixer();
        Track track = new Track("T", TrackType.AUDIO);
        track.addClip(clip);
        mixer.addChannel(new MixerChannel("T"));
        mixer.prepareForPlayback(CHANNELS, BUFFER_SIZE);
        transport.play();

        MasteringChain master = new MasteringChain(CHANNELS);
        master.allocateIntermediateBuffers(CHANNELS, BUFFER_SIZE);

        RenderPipeline pipeline = new RenderPipeline(format(sessionRateHz),
                AudioEngine.MAX_TRACKS, BUFFER_SIZE, new AudioHealthRecord());
        pipeline.setSampleRateConversionCache(cache);
        pipeline.setSrcQualityTier(QualityTier.MEDIUM);

        float[][] out = new float[CHANNELS][totalFrames];
        pipeline.renderOffline(transport, mixer, List.of(track), null,
                master, out, totalFrames, BUFFER_SIZE);
        return out;
    }

    private static AudioClip clipAt44k(String name) {
        int nativeRate = 44_100;
        AudioClip clip = new AudioClip(name, 0.0, 1.0, null);
        clip.setSourceRateMetadata(new SourceRateMetadata(nativeRate, 1, nativeRate));
        clip.setAudioData(new float[][]{ makeSine(nativeRate, 440.0, nativeRate) });
        return clip;
    }

    @Test
    void clipNativeRateMatchingSessionRateProducesNoPitchShift() {
        int sessionRate = 48_000;
        int frames = 48_000;  // 1 s
        float[][] data = new float[][]{ makeSine(frames, 440.0, sessionRate) };

        AudioClip clip = new AudioClip("clip-eq", 0.0, frames / (double) sessionRate * (TEMPO / 60.0), null);
        clip.setAudioData(data);
        clip.setSourceRateMetadata(new SourceRateMetadata(sessionRate, 1, frames));

        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] out = runPipeline(sessionRate, clip, cache, frames);

        // Cache short-circuits when rates match; nothing inserted.
        assertThat(cache.size()).isZero();
        // No SRC means the rendered samples equal the source samples.
        for (int i = 0; i < 1024; i++) {
            assertThat(out[0][i]).isEqualTo(data[0][i]);
        }
    }

    @Test
    void aClipConvertedAheadPlaysAtItsOwnPitch() {
        int sessionRate = 48_000;
        int nativeRate = 44_100;
        AudioClip clip = clipAt44k("clip-44k");
        float[] sine44k = clip.getAudioData()[0];
        SampleRateConversionCache cache = new SampleRateConversionCache();
        float[][] converted = SampleRateConverter.of(QualityTier.MEDIUM)
                .process(clip.getAudioData(), nativeRate, sessionRate);
        assertThat(cache.store(clip.getAudioData(), nativeRate, sessionRate, QualityTier.MEDIUM, converted,
                cache.generation())).isTrue();

        float[][] out = runPipeline(sessionRate, clip, cache, sessionRate);

        // The rendered output, resampled back to 44.1kHz with the same
        // tier, should match the original within the documented MEDIUM
        // tier passband ripple (≤ 0.1 dB ≈ 1.16% amplitude).
        SampleRateConverter back = new SampleRateConverter.Medium();
        float[] roundTrip = back.process(out[0], sessionRate, nativeRate);

        // Skip the filter-warmup transient at both ends and compare RMS.
        int skip = 1_000;
        int compareFrames = Math.min(nativeRate, roundTrip.length) - 2 * skip;
        double sumSq = 0.0;
        double sumOrigSq = 0.0;
        for (int i = 0; i < compareFrames; i++) {
            float a = sine44k[skip + i];
            float b = roundTrip[skip + i];
            double d = a - b;
            sumSq += d * d;
            sumOrigSq += a * a;
        }
        double rmsError = Math.sqrt(sumSq / compareFrames);
        double rmsSignal = Math.sqrt(sumOrigSq / compareFrames);
        // An actual pitch shift would produce an RMS error close to the signal RMS (≈ 0.7).
        assertThat(rmsError / rmsSignal).isLessThan(0.25);
    }

    @Test
    void aClipWhoseConversionIsNotReadyIsSilentAndTheRenderStoresNothing() {
        SampleRateConversionCache cache = new SampleRateConversionCache();

        float[][] out = runPipeline(48_000, clipAt44k("clip-unready"), cache, 4_800);

        for (float sample : out[0]) {
            assertThat(sample).isZero();
        }
        assertThat(cache.size()).as("the render thread converts nothing").isZero();
    }

    @Test
    void cacheIsInvalidatedWhenSessionRateChanges() {
        AudioClip clip = clipAt44k("clip-rate-change");
        AudioEngine engine = new AudioEngine(format(48_000));
        SampleRateConversionCache cache = engine.getSampleRateConversionCache();
        cache.store(clip.getAudioData(), 44_100, 48_000, QualityTier.MEDIUM, new float[1][48_000],
                cache.generation());
        assertThat(cache.size()).isEqualTo(1);

        // Changing the session rate must drop every cached conversion.
        engine.setFormat(format(44_100));
        assertThat(cache.size()).isZero();
    }

    @Test
    void anEngineConvertsItsClipsAheadAndAgainAtAChangedTier() throws InterruptedException {
        AudioClip clip = clipAt44k("clip-engine");
        Track track = new Track("T", TrackType.AUDIO);
        track.addClip(clip);
        AudioEngine engine = new AudioEngine(format(48_000));
        engine.setTracks(List.of(track));
        SampleRateConversionCache cache = engine.getSampleRateConversionCache();
        CountDownLatch medium = new CountDownLatch(1);
        CountDownLatch high = new CountDownLatch(1);
        engine.setPlaybackPreparationListener(new PlaybackConversionPreparer.Listener() {
            @Override
            public void stateChanged() {
                if (cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM) != null) {
                    medium.countDown();
                }
                if (cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.HIGH) != null) {
                    high.countDown();
                }
            }

            @Override
            public void conversionFailed(String firstClipName, int otherClipsSharing, int targetRateHz,
                                         String reason) {
            }
        });

        engine.preparePlaybackConversions();
        assertThat(medium.await(30, TimeUnit.SECONDS)).as("converted at the engine's tier").isTrue();
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM)[0])
                .hasSize(48_000);

        engine.setSrcQualityTier(QualityTier.HIGH);
        assertThat(cache.find(clip.getAudioData(), clip.getSourceRateMetadata(), 48_000, QualityTier.MEDIUM))
                .as("the old tier's conversion is dropped").isNull();
        assertThat(high.await(30, TimeUnit.SECONDS)).as("converted again at the new tier").isTrue();
    }
}
