package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.peaks.PeakCache;
import com.benesquivelmusic.daw.app.ui.peaks.PeakWindow;

import javafx.scene.SnapshotParameters;
import javafx.scene.canvas.Canvas;
import javafx.scene.image.PixelReader;
import javafx.scene.paint.Color;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.benesquivelmusic.daw.app.ui.OpenProjectFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ClipWaveformRenderer} draws a clip's window from its peaks: only
 * where the window overlaps the source, and never outside the clip body.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class ClipWaveformRendererTest {

    private static final int CANVAS_WIDTH = 400;
    private static final int CANVAS_HEIGHT = 100;
    private static final double BODY_TOP = 20.0;
    private static final double BODY_HEIGHT = 60.0;
    private static final int BLACK = 0xFF000000;

    @Test
    void theWindowIsDrawnOnlyWhereItOverlapsTheSource() throws Exception {
        // 64 frames per pixel over 4096 frames: the source covers pixels 0-63
        // from frame 0; started 20 pixels before frame 0 it covers 20-83.
        float[][] audio = alternating(4_096, 0.9f);

        PixelReader fromTheStart = onFx(() -> render(audio, 0.0));
        assertThat(drawnInColumn(fromTheStart, 30)).as("inside the source").isTrue();
        assertThat(drawnInColumn(fromTheStart, 100)).as("past the end of the source: no line at all").isFalse();

        PixelReader beforeTheStart = onFx(() -> render(audio, -20 * 64.0));
        assertThat(drawnInColumn(beforeTheStart, 10)).as("before frame 0: nothing").isFalse();
        assertThat(drawnInColumn(beforeTheStart, 50)).isTrue();
    }

    @Test
    void overRangeSamplesStayInsideTheClipBody() throws Exception {
        float[][] audio = alternating(4_096, 4.0f);

        PixelReader pixels = onFx(() -> render(audio, 0.0));

        assertThat(drawnInColumn(pixels, 30)).isTrue();
        for (int y = 0; y < CANVAS_HEIGHT; y++) {
            boolean insideBody = y >= BODY_TOP && y < BODY_TOP + BODY_HEIGHT;
            if (!insideBody) {
                assertThat(pixels.getArgb(30, y)).as("row %d, outside the body", y).isEqualTo(BLACK);
            }
        }
    }

    @Test
    void anEmptyBufferDrawsNothing() throws Exception {
        PixelReader pixels = onFx(() -> render(new float[0][], 0.0));

        assertThat(drawnInColumn(pixels, 30)).isFalse();
    }

    /** Draws a 200 px clip body at x 0 from {@code firstFrame}, 64 frames per pixel, and snapshots it. FX thread. */
    private static PixelReader render(float[][] audio, double firstFrame) {
        PeakWindow peaks = new PeakCache(Runnable::run, Runnable::run)
                .window(audio, firstFrame, firstFrame + 200 * 64.0).orElseThrow();
        Canvas canvas = new Canvas(CANVAS_WIDTH, CANVAS_HEIGHT);
        ClipWaveformRenderer.draw(canvas.getGraphicsContext2D(), peaks, firstFrame, 64.0,
                0.0, BODY_TOP, 200.0, BODY_HEIGHT, CANVAS_WIDTH);
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.BLACK);
        return canvas.snapshot(parameters, null).getPixelReader();
    }

    private static boolean drawnInColumn(PixelReader pixels, int x) {
        for (int y = 0; y < CANVAS_HEIGHT; y++) {
            if (pixels.getArgb(x, y) != BLACK) {
                return true;
            }
        }
        return false;
    }

    private static float[][] alternating(int frames, float amplitude) {
        float[] channel = new float[frames];
        for (int frame = 0; frame < frames; frame++) {
            channel[frame] = frame % 2 == 0 ? amplitude : -amplitude;
        }
        return new float[][]{channel};
    }
}
