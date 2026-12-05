package com.benesquivelmusic.daw.app.ui.peaks;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class PeakPyramidTest {

    private static final int FRAMES = 10_000;

    @Test
    void aBucketAlignedRangeReadsTheSamePeaksAsAScanOfEverySample() {
        float[][] audio = noise(2, FRAMES, 7L);
        PeakPyramid pyramid = PeakPyramid.of(audio);

        assertThat(pyramid.frames()).isEqualTo(FRAMES);
        // The base level (64 frames per bucket) and level 2 (256 frames per bucket).
        assertMatchesScan(pyramid, audio, 128, 384, 64);
        assertMatchesScan(pyramid, audio, 512, 1536, 256);
        assertMatchesScan(pyramid, audio, 9_984, FRAMES, 64);
    }

    @Test
    void aTransientOnTheRightChannelOnlyIsInThePeaks() {
        float[][] audio = new float[2][FRAMES];
        audio[1][5_000] = 0.9f;
        audio[1][5_001] = -0.8f;

        PeakPyramid.Peak peak = PeakPyramid.of(audio).read(4_096, 6_144, 2_048).orElseThrow();

        assertThat(peak.max()).isEqualTo(0.9f);
        assertThat(peak.min()).isEqualTo(-0.8f);
    }

    @Test
    void nothingIsReadPastTheEndOfTheSourceOrBeforeItsStart() {
        PeakPyramid pyramid = PeakPyramid.of(noise(1, FRAMES, 3L));

        assertThat(pyramid.read(FRAMES, FRAMES + 640, 64)).isEmpty();
        assertThat(pyramid.read(-640, 0, 64)).isEmpty();
        assertThat(PeakPyramid.of(new float[][]{new float[100], null}).isEmpty())
                .as("a malformed buffer summarises to nothing, never an exception").isTrue();
    }

    @Test
    void aNonFiniteSampleCountsAsSilenceInTheMeanSquareAtEveryZoom() {
        float[][] audio = new float[1][128];
        audio[0][0] = 1.0f;
        for (int frame = 1; frame < 64; frame++) {
            audio[0][frame] = Float.NaN;
        }
        PeakPyramid pyramid = PeakPyramid.of(audio);

        for (int framesPerColumn : new int[]{128, 64}) {
            assertThat(pyramid.read(0, 128, framesPerColumn).orElseThrow().meanSquare())
                    .as("mean square at %d frames per column", framesPerColumn)
                    .isCloseTo(1.0 / 128, within(1e-9));
        }
    }

    private static void assertMatchesScan(PeakPyramid pyramid, float[][] audio, int from, int to, int framesPerColumn) {
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        double squares = 0.0;
        for (float[] channel : audio) {
            for (int frame = from; frame < to; frame++) {
                min = Math.min(min, channel[frame]);
                max = Math.max(max, channel[frame]);
                squares += (double) channel[frame] * channel[frame];
            }
        }
        PeakPyramid.Peak peak = pyramid.read(from, to, framesPerColumn).orElseThrow();
        assertThat(peak.min()).as("min of [%d, %d)", from, to).isEqualTo(min);
        assertThat(peak.max()).as("max of [%d, %d)", from, to).isEqualTo(max);
        assertThat(peak.meanSquare()).as("mean square of [%d, %d)", from, to)
                .isCloseTo(squares / (audio.length * (double) (to - from)), within(1e-6));
    }

    private static float[][] noise(int channels, int frames, long seed) {
        Random random = new Random(seed);
        float[][] audio = new float[channels][frames];
        for (float[] channel : audio) {
            for (int frame = 0; frame < frames; frame++) {
                channel[frame] = random.nextFloat() * 2.0f - 1.0f;
            }
        }
        return audio;
    }
}
