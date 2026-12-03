package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.peaks.PeakPyramid;
import com.benesquivelmusic.daw.app.ui.peaks.PeakWindow;

import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import com.benesquivelmusic.daw.app.ui.theme.HardcodedColorAllowed;

import java.util.Optional;

/**
 * Renders the min/max overview of a clip's source window inside the
 * bounds of an audio clip on the arrangement canvas, from a
 * {@link PeakWindow}: painting never reads a raw sample, and no frame
 * outside the window reaches a column.
 *
 * <p>The renderer is stateless — all drawing state is passed in as
 * arguments — so it can be reused across clips without retained state.</p>
 */
@HardcodedColorAllowed("story 277 follow-up: migrate Canvas/inline paints to resolved -token CSS")
final class ClipWaveformRenderer {

    static final Color WAVEFORM_COLOR = Color.web("#ffffff", 0.5);

    private static final int WAVEFORM_MIN_WIDTH = 4;

    private ClipWaveformRenderer() {
    }

    /**
     * Draws the peaks of the source frames from {@code firstFrame}, one
     * column of {@code framesPerPixel} frames per pixel, inside the
     * rectangle {@code (clipX, clipY, clipWidth, clipHeight)}. Only the
     * pixels on the canvas are drawn, and nothing where the window lies
     * before frame 0 or past the end of the source (342-R4). The clip's last
     * whole pixel column reads through the window's end, so the frames under
     * its fractional last pixel are drawn too (342-R34).
     *
     * @param gc             the graphics context to draw on
     * @param peaks          the peaks of the clip's source window
     * @param firstFrame     the source frame at the clip's left edge
     * @param framesPerPixel the source frames one pixel covers
     * @param clipX          clip left edge in canvas pixels
     * @param clipY          clip top edge in canvas pixels
     * @param clipWidth      clip width in pixels
     * @param clipHeight     clip height in pixels
     * @param canvasWidth    total canvas width (used for visible clamping)
     */
    static void draw(GraphicsContext gc, PeakWindow peaks,
                     double firstFrame, double framesPerPixel,
                     double clipX, double clipY,
                     double clipWidth, double clipHeight,
                     double canvasWidth) {
        if (peaks.isEmpty() || !(framesPerPixel > 0.0) || !Double.isFinite(firstFrame)) {
            return;
        }
        long totalPixelWidth = (long) Math.floor(clipWidth);
        long lastColumn = totalPixelWidth - 1L;
        if (totalPixelWidth < WAVEFORM_MIN_WIDTH) {
            return;
        }
        long visibleStart = Math.max(0L, (long) Math.floor(-clipX));
        long visibleEnd = Math.min(totalPixelWidth, (long) Math.floor(canvasWidth - clipX));
        if (visibleStart >= visibleEnd) {
            return;
        }

        double centerY = clipY + clipHeight / 2.0;
        double halfHeight = (clipHeight - 8.0) / 2.0;

        // Over-range samples (a float import beyond ±1) stay inside the body.
        gc.save();
        gc.beginPath();
        gc.rect(clipX, clipY, clipWidth, clipHeight);
        gc.clip();
        gc.setStroke(WAVEFORM_COLOR);
        gc.setLineWidth(1.0);
        for (long px = visibleStart; px < visibleEnd; px++) {
            double from = firstFrame + px * framesPerPixel;
            if (from >= peaks.end()) {
                break;
            }
            double to = px == lastColumn ? Math.max(from + framesPerPixel, peaks.end()) : from + framesPerPixel;
            Optional<PeakPyramid.Peak> peak = peaks.read(from, to, framesPerPixel);
            if (peak.isEmpty()) {
                continue;
            }
            double x = clipX + px;
            double y1 = centerY - peak.get().max() * halfHeight;
            double y2 = centerY - peak.get().min() * halfHeight;
            gc.strokeLine(x, y1, x, y2);
        }
        gc.restore();
    }
}
