package com.benesquivelmusic.daw.core.export;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.SampleRateConversionCache;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.sdk.audio.ClipGainEnvelope;
import com.benesquivelmusic.daw.sdk.audio.CurveShape;
import com.benesquivelmusic.daw.sdk.audio.SampleRateConverter;
import com.benesquivelmusic.daw.sdk.audio.SourceRateMetadata;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

class TrackBouncerTest {

    private static final int SAMPLE_RATE = 44100;
    private static final double TEMPO = 120.0;

    @Test
    void shouldReturnNullWhenTrackHasNoClips() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 2);

        assertThat(result).isNull();
    }

    @Test
    void shouldReturnNullWhenClipsHaveNoAudioData() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(new AudioClip("clip1", 0.0, 4.0, null));

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 2);

        assertThat(result).isNull();
    }

    @Test
    void shouldBounceMonoClipAtBeatZero() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("clip1", 0.0, 1.0, null);
        // 1 beat at 120 BPM = 0.5 seconds = 22050 samples
        int expectedSamples = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][expectedSamples];
        for (int i = 0; i < expectedSamples; i++) {
            data[0][i] = 0.5f;
        }
        clip.setAudioData(data);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        assertThat(result.length).isEqualTo(1);
        assertThat(result[0].length).isEqualTo(expectedSamples);
        assertThat(result[0][0]).isCloseTo(0.5f, offset(0.001f));
    }

    @Test
    void shouldBounceStereoClipAtBeatZero() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("clip1", 0.0, 1.0, null);
        int frames = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[2][frames];
        for (int i = 0; i < frames; i++) {
            data[0][i] = 0.3f;
            data[1][i] = 0.7f;
        }
        clip.setAudioData(data);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 2);

        assertThat(result).isNotNull();
        assertThat(result.length).isEqualTo(2);
        assertThat(result[0][0]).isCloseTo(0.3f, offset(0.001f));
        assertThat(result[1][0]).isCloseTo(0.7f, offset(0.001f));
    }

    @Test
    void shouldPlaceClipAtCorrectBeatOffset() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        // Clip starts at beat 2
        AudioClip clip = new AudioClip("clip1", 2.0, 1.0, null);
        int clipFrames = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][clipFrames];
        for (int i = 0; i < clipFrames; i++) {
            data[0][i] = 0.8f;
        }
        clip.setAudioData(data);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        int startFrame = TrackBouncer.beatsToFrames(2.0, SAMPLE_RATE, TEMPO);
        // Silence before clip start
        assertThat(result[0][0]).isCloseTo(0.0f, offset(0.001f));
        // Audio at clip start
        assertThat(result[0][startFrame]).isCloseTo(0.8f, offset(0.001f));
    }

    @Test
    void shouldMixOverlappingClips() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        int frames = TrackBouncer.beatsToFrames(2.0, SAMPLE_RATE, TEMPO);
        float[][] data1 = new float[1][frames];
        float[][] data2 = new float[1][frames];
        for (int i = 0; i < frames; i++) {
            data1[0][i] = 0.3f;
            data2[0][i] = 0.2f;
        }

        AudioClip clip1 = new AudioClip("clip1", 0.0, 2.0, null);
        clip1.setAudioData(data1);
        AudioClip clip2 = new AudioClip("clip2", 0.0, 2.0, null);
        clip2.setAudioData(data2);

        track.addClip(clip1);
        track.addClip(clip2);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        // Overlapping clips should be summed: 0.3 + 0.2 = 0.5
        assertThat(result[0][0]).isCloseTo(0.5f, offset(0.001f));
    }

    @Test
    void shouldApplyClipGain() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        AudioClip clip = new AudioClip("clip1", 0.0, 1.0, null);
        clip.setGainDb(-6.0); // roughly halve the amplitude
        int frames = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][frames];
        for (int i = 0; i < frames; i++) {
            data[0][i] = 1.0f;
        }
        clip.setAudioData(data);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        // -6 dB ≈ 0.501
        double expectedGain = Math.pow(10.0, -6.0 / 20.0);
        assertThat((double) result[0][0]).isCloseTo(expectedGain, offset(0.01));
    }

    @Test
    void shouldClampToUnitRange() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        int frames = 100;
        float[][] data1 = new float[1][frames];
        float[][] data2 = new float[1][frames];
        for (int i = 0; i < frames; i++) {
            data1[0][i] = 0.8f;
            data2[0][i] = 0.8f;
        }

        AudioClip clip1 = new AudioClip("clip1", 0.0, 1.0, null);
        clip1.setAudioData(data1);
        AudioClip clip2 = new AudioClip("clip2", 0.0, 1.0, null);
        clip2.setAudioData(data2);

        track.addClip(clip1);
        track.addClip(clip2);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        // Sum 0.8 + 0.8 = 1.6 → clamped to 1.0
        assertThat(result[0][0]).isCloseTo(1.0f, offset(0.001f));
    }

    @Test
    void shouldSkipClipsWithoutAudioData() {
        Track track = new Track("Audio 1", TrackType.AUDIO);
        // Clip without audio data
        AudioClip clipNoData = new AudioClip("empty", 0.0, 4.0, "/some/file.wav");
        track.addClip(clipNoData);

        // Clip with audio data
        AudioClip clipWithData = new AudioClip("real", 0.0, 1.0, null);
        int frames = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][frames];
        for (int i = 0; i < frames; i++) {
            data[0][i] = 0.5f;
        }
        clipWithData.setAudioData(data);
        track.addClip(clipWithData);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result).isNotNull();
        assertThat(result[0][0]).isCloseTo(0.5f, offset(0.001f));
    }

    @Test
    void aTrimmedClipBouncesOnlyItsSourceWindowAtItsPosition() {
        int framesPerBeat = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][3 * framesPerBeat];
        for (int beat = 0; beat < 3; beat++) {
            Arrays.fill(data[0], beat * framesPerBeat, (beat + 1) * framesPerBeat, 0.1f * (beat + 1));
        }
        AudioClip clip = new AudioClip("trimmed", 2.0, 1.0, null);
        clip.setSourceOffsetBeats(1.0);
        clip.setAudioData(data);
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        assertThat(result[0]).hasSize(3 * framesPerBeat);
        for (int frame = 0; frame < 2 * framesPerBeat; frame += 101) {
            assertThat(result[0][frame]).as("silence before the clip, frame %d", frame).isZero();
        }
        for (int frame = 2 * framesPerBeat; frame < 3 * framesPerBeat; frame += 101) {
            assertThat(result[0][frame]).as("the second source beat, frame %d", frame).isCloseTo(0.2f, offset(1e-6f));
        }
    }

    @Test
    void aClipWithAGainEnvelopeBouncesWithTheEnvelopeInPlaceOfItsGain() {
        int framesPerBeat = TrackBouncer.beatsToFrames(1.0, SAMPLE_RATE, TEMPO);
        float[][] data = new float[1][2 * framesPerBeat];
        Arrays.fill(data[0], 0.5f);
        ClipGainEnvelope ride = new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(framesPerBeat, -12.0, CurveShape.LINEAR)));
        AudioClip clip = new AudioClip("ride", 0.0, 1.0, null);
        clip.setSourceOffsetBeats(0.5);
        clip.setGainDb(-6.0);
        clip.setGainEnvelope(ride);
        clip.setAudioData(data);
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 1);

        int sourceStart = framesPerBeat / 2;
        for (int frame = 0; frame < framesPerBeat; frame += 97) {
            double expected = 0.5 * ride.linearAtFrame(sourceStart + frame);
            assertThat((double) result[0][frame]).as("frame %d", frame).isCloseTo(expected, offset(1e-5));
        }
    }

    @Test
    void aTrimmedTakeAtAnotherNativeRateBouncesItsWindowConvertedToTheBounceRate() {
        int nativeRate = 48_000;
        int bounceRate = 96_000;
        float[][] take = new float[1][nativeRate];
        Arrays.fill(take[0], 0, nativeRate / 2, 0.1f);
        Arrays.fill(take[0], nativeRate / 2, nativeRate, -0.4f);
        AudioClip clip = new AudioClip("second beat", 1.0, 1.0, null);
        clip.setSourceOffsetBeats(1.0);
        clip.setGainDb(-6.0);
        clip.setAudioData(take);
        clip.setSourceRateMetadata(SourceRateMetadata.of(nativeRate, 1));
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(clip);

        float[][] result = TrackBouncer.bounce(track, bounceRate, TEMPO, 1);

        float[] converted = SampleRateConverter.of(SampleRateConverter.QualityTier.MEDIUM)
                .process(take[0], nativeRate, bounceRate);
        float gain = (float) Math.pow(10.0, -6.0 / 20.0);
        int clipStart = bounceRate / 2;
        assertThat(result[0]).hasSize(bounceRate);
        float beforePeak = 0f;
        for (int frame = 0; frame < clipStart; frame++) {
            beforePeak = Math.max(beforePeak, Math.abs(result[0][frame]));
        }
        assertThat(beforePeak).as("silence before the clip").isZero();
        float clipPeak = 0f;
        int firstMismatch = -1;
        for (int frame = clipStart; frame < bounceRate; frame++) {
            clipPeak = Math.max(clipPeak, Math.abs(result[0][frame]));
            if (firstMismatch < 0 && result[0][frame] != converted[frame] * gain) {
                firstMismatch = frame;
            }
        }
        assertThat(clipPeak).as("the clip's window is heard").isGreaterThan(0.1f);
        assertThat(firstMismatch).as("first frame that is not the converted second beat times the gain")
                .isEqualTo(-1);
    }

    /**
     * 342-R52: a take's gain points name frames of its own native buffer,
     * so a bounce at another rate keeps each point on the same audio: a
     * point at native frame N acts at bounce frame N × bounceRate / nativeRate.
     */
    @Test
    void aTakeAtAnotherNativeRateKeepsItsGainRideOnItsOwnAudio() {
        int nativeRate = 48_000;
        int bounceRate = 96_000;
        float[][] data = new float[1][nativeRate];
        Arrays.fill(data[0], 0.5f);
        AudioClip clip = new AudioClip("ride", 0.0, 2.0, null);
        clip.setAudioData(data);
        clip.setSourceRateMetadata(SourceRateMetadata.of(nativeRate, 1));
        clip.setGainEnvelope(new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(24_000L, -12.0, CurveShape.LINEAR))));
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(clip);

        SampleRateConversionCache playbackConversions = new SampleRateConversionCache();
        float[][] result = TrackBouncer.bounce(track, bounceRate, TEMPO, 1,
                playbackConversions, SampleRateConverter.QualityTier.MEDIUM);

        assertThat(playbackConversions.size()).as("the bounce stores nothing in playback's cache").isZero();
        float[] converted = SampleRateConverter.of(SampleRateConverter.QualityTier.MEDIUM)
                .process(data[0], nativeRate, bounceRate);
        assertThat(result[0][48_000]).as("native frame 24000's -12 dB acts at bounce frame 48000")
                .isCloseTo(converted[48_000] * (float) Math.pow(10.0, -12.0 / 20.0), offset(1e-6f));
        assertThat(result[0][24_000]).as("native frame 12000, half-way down the ride, at bounce frame 24000")
                .isCloseTo(converted[24_000] * (float) Math.pow(10.0, -6.0 / 20.0), offset(1e-6f));
    }

    /**
     * 342-R47: a clip without a native rate is read raw by playback and by
     * the export alike, so its points keep naming the same samples.
     */
    @Test
    void aClipWithoutANativeRateKeepsItsGainRideOnTheSameSamples() {
        Track track = rideTrack();
        ClipGainEnvelope ride = track.getClips().getFirst().getGainEnvelope();
        float[] gains = new float[2 * 48_000];
        ride.fillLinearGains(0L, gains, gains.length);

        float[][] result = TrackBouncer.bounce(track, 96_000, TEMPO, 1,
                new SampleRateConversionCache(), SampleRateConverter.QualityTier.MEDIUM);

        for (int frame : new int[] {0, 12_000, 24_000, 36_000, 48_000, 72_000, 95_999}) {
            assertThat(result[0][frame]).as("frame %d", frame).isEqualTo(0.5f * gains[frame]);
        }
    }

    /** Two beats at 96 kHz of a constant 0.5 with no native rate, ridden from 0 dB to -12 dB by frame 24000. */
    private static Track rideTrack() {
        float[][] data = new float[1][2 * 48_000];
        Arrays.fill(data[0], 0.5f);
        AudioClip clip = new AudioClip("ride", 0.0, 2.0, null);
        clip.setAudioData(data);
        clip.setGainEnvelope(new ClipGainEnvelope(List.of(
                new ClipGainEnvelope.BreakpointDb(0L, 0.0, CurveShape.LINEAR),
                new ClipGainEnvelope.BreakpointDb(24_000L, -12.0, CurveShape.LINEAR))));
        Track track = new Track("Audio 1", TrackType.AUDIO);
        track.addClip(clip);
        return track;
    }

    @Test
    void shouldConvertBeatsToFramesCorrectly() {
        // 1 beat at 120 BPM = 0.5 seconds = 22050 frames at 44100 Hz
        assertThat(TrackBouncer.beatsToFrames(1.0, 44100, 120.0)).isEqualTo(22050);
        // 4 beats at 120 BPM = 2 seconds = 88200 frames
        assertThat(TrackBouncer.beatsToFrames(4.0, 44100, 120.0)).isEqualTo(88200);
        // 1 beat at 60 BPM = 1 second = 44100 frames
        assertThat(TrackBouncer.beatsToFrames(1.0, 44100, 60.0)).isEqualTo(44100);
    }

    @Test
    void shouldRejectNullTrack() {
        assertThatThrownBy(() -> TrackBouncer.bounce(null, SAMPLE_RATE, TEMPO, 2))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("track");
    }

    @Test
    void shouldRejectNonPositiveSampleRate() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        assertThatThrownBy(() -> TrackBouncer.bounce(track, 0, TEMPO, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("sampleRate");
    }

    @Test
    void shouldRejectNonPositiveTempo() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        assertThatThrownBy(() -> TrackBouncer.bounce(track, SAMPLE_RATE, 0, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tempo");
    }

    @Test
    void shouldRejectNonPositiveChannels() {
        Track track = new Track("Audio 1", TrackType.AUDIO);

        assertThatThrownBy(() -> TrackBouncer.bounce(track, SAMPLE_RATE, TEMPO, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("channels");
    }
}
