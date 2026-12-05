package com.benesquivelmusic.daw.app.ui.peaks;

import com.benesquivelmusic.daw.sdk.visualization.WaveformData;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * A clip's peaks hold only the frames inside its source window, to the
 * frame, at every zoom (342-R33 to R36).
 */
class PeakWindowTest {

    private static final int FRAMES = 4_096;
    /** Off the 64-frame grid at both ends; 2048 splits it in two columns on the 1024-frame level. */
    private static final int FIRST = 1_000;
    private static final int END = 3_096;
    private static final float OUTSIDE = 0.9f;
    private static final float INSIDE_AT_START = 0.5f;
    private static final float INSIDE_AT_END = -0.6f;

    @Test
    void onlyTheFramesInsideTheWindowReachItsEdgeColumnsAndItsOverview() {
        float[][] audio = quietNoise();
        audio[0][FIRST - 1] = OUTSIDE;
        audio[1][FIRST] = INSIDE_AT_START;
        audio[0][END - 1] = INSIDE_AT_END;
        audio[1][END] = -OUTSIDE;

        PeakWindow window = settledCache().window(audio, FIRST + 0.4, END - 0.3).orElseThrow();

        for (double framesPerColumn : new double[]{16.0, 512.0}) {
            assertThat(window.read(FIRST, FIRST + framesPerColumn, framesPerColumn).orElseThrow().max())
                    .as("first column at %s frames per column", framesPerColumn).isEqualTo(INSIDE_AT_START);
            assertThat(window.read(END - framesPerColumn, END, framesPerColumn).orElseThrow().min())
                    .as("last column at %s frames per column", framesPerColumn).isEqualTo(INSIDE_AT_END);
        }

        WaveformData overview = window.waveform(2);
        assertThat(overview.maxValues()[0]).isEqualTo(INSIDE_AT_START);
        assertThat(overview.minValues()[1]).isEqualTo(INSIDE_AT_END);
        assertThat(overview.rmsValues()[0]).isCloseTo(scannedRms(audio, FIRST, 2_048), within(1e-6f));
        assertThat(overview.rmsValues()[1]).isCloseTo(scannedRms(audio, 2_048, END), within(1e-6f));
        assertThat(overview.minValues()[0]).isGreaterThan(-OUTSIDE);
        assertThat(overview.maxValues()[1]).isLessThan(OUTSIDE);
    }

    @Test
    void anImpulseBeforeAWindowInsideItsFirstBucketIsNotReported() {
        float[][] audio = new float[1][FRAMES];
        audio[0][0] = 1.0f;

        PeakWindow window = settledCache().window(audio, 32, 64).orElseThrow();

        assertThat(window.read(32, 64, 32).orElseThrow().max()).isZero();
        assertThat(window.read(32, 33, 1).orElseThrow().max()).isZero();
        assertThat(window.waveform(4).maxValues()).containsOnly(0.0f);
    }

    @Test
    void theEditorOverviewOfAWindowCarriesEachColumnsPeaksAndTrueRms() {
        float[][] audio = new float[1][10_000];
        for (int frame = 2_048; frame < 4_096; frame++) {
            audio[0][frame] = frame % 2 == 0 ? 0.5f : -0.5f;
        }

        WaveformData overview = settledCache().window(audio, 0, 4_096).orElseThrow().waveform(2);

        assertThat(overview.columns()).isEqualTo(2);
        assertThat(overview.maxValues()[0]).as("the silent first half").isZero();
        assertThat(overview.maxValues()[1]).isEqualTo(0.5f);
        assertThat(overview.minValues()[1]).isEqualTo(-0.5f);
        assertThat(overview.rmsValues()[1]).isCloseTo(0.5f, within(1e-6f));
    }

    @Test
    void aNonFiniteSampleCountsAsSilenceInAnEdgeColumnsMeanSquare() {
        float[][] audio = new float[1][128];
        audio[0][0] = 1.0f;
        for (int frame = 1; frame < 64; frame++) {
            audio[0][frame] = Float.NaN;
        }

        PeakWindow window = settledCache().window(audio, 0, 100).orElseThrow();

        assertThat(window.read(0, 100, 100).orElseThrow().meanSquare()).isCloseTo(0.01, within(1e-9));
    }

    /** Summaries and drains run at once: every edge detail is ready on the first read. */
    private static PeakCache settledCache() {
        return new PeakCache(Runnable::run, Runnable::run);
    }

    private static float scannedRms(float[][] audio, int from, int to) {
        double squares = 0.0;
        for (float[] channel : audio) {
            for (int frame = from; frame < to; frame++) {
                squares += (double) channel[frame] * channel[frame];
            }
        }
        return (float) Math.sqrt(squares / (audio.length * (double) (to - from)));
    }

    private static float[][] quietNoise() {
        Random random = new Random(11L);
        float[][] audio = new float[2][FRAMES];
        for (float[] channel : audio) {
            for (int frame = 0; frame < FRAMES; frame++) {
                channel[frame] = (random.nextFloat() * 2.0f - 1.0f) * 0.05f;
            }
        }
        return audio;
    }
}
