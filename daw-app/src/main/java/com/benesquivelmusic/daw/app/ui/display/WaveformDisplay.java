package com.benesquivelmusic.daw.app.ui.display;

import com.benesquivelmusic.daw.fx.GpuCanvas;
import com.benesquivelmusic.daw.fx.GpuRenderContext;
import com.benesquivelmusic.daw.sdk.visualization.WaveformData;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import com.benesquivelmusic.daw.app.ui.theme.HardcodedColorAllowed;

/**
 * GPU-accelerated waveform visualization component with smooth animations.
 *
 * <p>Renders audio waveform overviews using min/max peak envelopes and
 * RMS fills, with configurable colors and an animated playback cursor.
 * Supports the waveform visualization requirements from the mastering
 * research (§2 — Critical Listening) and open-source DAW design patterns.</p>
 *
 * <p>This display composes a {@link GpuCanvas} from the {@code daw-fx}
 * module: the GpuCanvas owns the size binding, the per-frame
 * {@link javafx.animation.AnimationTimer}, scene-attachment gating, and
 * the background clear, so the display itself only contributes the
 * per-frame draw routine. Property setters call
 * {@link GpuCanvas#requestRender()} to trigger a redraw.
 * {@code requestRender()} renders synchronously on the FX thread (with
 * {@code deltaSeconds == 0}); callers that need frame-rate-independent
 * cursor advance should use {@link #setAnimated(boolean)} instead.</p>
 *
 * <p>While a cursor is being animated (e.g. during browser sample preview
 * playback) call {@link #setAnimated(boolean) setAnimated(true)} to drive
 * the cursor advance off the GpuCanvas timer; the cursor velocity is
 * integrated against {@link GpuRenderContext#deltaSeconds()} so the cursor
 * speed is correct regardless of frame rate.</p>
 */
@HardcodedColorAllowed("story 277 follow-up: migrate Canvas/inline paints to resolved -token CSS")
public final class WaveformDisplay extends GpuCanvasView {

    private static final Color DEFAULT_PEAK_COLOR = Color.web("#00e5ff");
    private static final Color DEFAULT_RMS_COLOR = Color.web("#00e5ff", 0.4);
    private static final Color DEFAULT_CURSOR_COLOR = Color.web("#ff1744");
    private static final Color DEFAULT_BACKGROUND = Color.web("#1a1a2e");
    private static final Color DEFAULT_CENTER_LINE = Color.web("#ffffff", 0.15);

    /**
     * Whether the cursor is drawn. {@code AT_POSITION} is the original rule (drawn while its
     * position is above 0); {@code SHOWN} draws it at 0 too, {@code HIDDEN} never draws it.
     */
    private enum CursorState { AT_POSITION, SHOWN, HIDDEN }

    private WaveformData data;
    private double cursorPosition; // 0.0 to 1.0
    private double cursorVelocity; // normalized units per second; integrated when animated
    private CursorState cursorState = CursorState.AT_POSITION;

    private Color peakColor = DEFAULT_PEAK_COLOR;
    private Color rmsColor = DEFAULT_RMS_COLOR;
    private Color cursorColor = DEFAULT_CURSOR_COLOR;

    /**
     * Creates a new waveform display.
     */
    public WaveformDisplay() {
        super(DEFAULT_BACKGROUND, false);
        setRenderer(this::renderFrame);
    }

    /**
     * Updates the waveform data and requests a re-render.
     *
     * @param data the waveform data to display
     */
    public void setWaveformData(WaveformData data) {
        this.data = data;
        if (data == null) cursorPosition = cursorVelocity = 0;
        gpuCanvas().requestRender();
    }

    /**
     * Returns the data drawn, or {@code null} when the display shows none.
     *
     * @return the waveform data
     */
    public WaveformData getWaveformData() {
        return data;
    }

    /**
     * Sets the playback cursor position (0.0 to 1.0) and requests a re-render.
     *
     * <p>{@link GpuCanvas#requestRender()} renders synchronously on the FX
     * thread, so each call triggers one renderer invocation. For
     * frame-rate-independent cursor advance, prefer
     * {@link #setAnimated(boolean)} with {@link #setCursorVelocity(double)}.</p>
     *
     * @param position normalized cursor position
     */
    public void setCursorPosition(double position) {
        this.cursorPosition = clampPosition(position);
        this.cursorState = CursorState.AT_POSITION;
        gpuCanvas().requestRender();
    }

    /**
     * Draws the cursor at {@code position} (0.0 to 1.0), at 0 as well, until
     * {@link #hideCursor()} or {@link #setCursorPosition(double)}. Renders only
     * when the drawn cursor changes.
     *
     * @param position normalized cursor position
     */
    public void showCursorAt(double position) {
        double clamped = clampPosition(position);
        if (cursorState == CursorState.SHOWN && clamped == cursorPosition) {
            return;
        }
        cursorPosition = clamped;
        cursorState = CursorState.SHOWN;
        gpuCanvas().requestRender();
    }

    /**
     * Hides the cursor until {@link #showCursorAt(double)} or
     * {@link #setCursorPosition(double)}; a clamp would otherwise pin a
     * position outside the data to an edge. Renders only when the cursor was drawn.
     */
    public void hideCursor() {
        if (cursorState == CursorState.HIDDEN) {
            return;
        }
        cursorState = CursorState.HIDDEN;
        gpuCanvas().requestRender();
    }

    /**
     * Returns whether the cursor is drawn over the data.
     *
     * @return {@code true} when a cursor line is drawn
     */
    public boolean isCursorVisible() {
        return data != null && switch (cursorState) {
            case AT_POSITION -> cursorPosition > 0;
            case SHOWN -> true;
            case HIDDEN -> false;
        };
    }

    /**
     * Returns the current normalized cursor position (0.0 to 1.0).
     */
    public double getCursorPosition() {
        return cursorPosition;
    }

    /**
     * Sets the cursor advance velocity in normalized units per second.
     * When the GpuCanvas is animated ({@link #setAnimated(boolean)}), the
     * cursor position is advanced by {@code velocity * deltaSeconds} every
     * frame and clamped to {@code [0, 1]}. A velocity of {@code 0} (the
     * default) freezes the cursor at its current position.
     *
     * @param velocity normalized units per second
     */
    public void setCursorVelocity(double velocity) {
        this.cursorVelocity = velocity;
    }

    /**
     * Returns the current cursor velocity in normalized units per second.
     */
    public double getCursorVelocity() {
        return cursorVelocity;
    }

    /**
     * Enables or disables the GpuCanvas animation timer. While animated
     * the cursor is advanced off the FX pulse using the configured
     * {@linkplain #setCursorVelocity(double) cursor velocity}; one-off
     * renders triggered by setters do not advance the cursor.
     *
     * @param animated {@code true} to drive cursor animation off the FX
     *                 timer, {@code false} to render only on demand
     */
    public void setAnimated(boolean animated) {
        gpuCanvas().setAnimated(animated);
    }

    /**
     * Returns whether the GpuCanvas animation timer is currently running.
     */
    public boolean isAnimated() {
        return gpuCanvas().isAnimated();
    }

    /**
     * Sets the peak envelope color.
     */
    public void setPeakColor(Color color) {
        this.peakColor = color;
        gpuCanvas().requestRender();
    }

    /**
     * Sets the RMS fill color.
     */
    public void setRmsColor(Color color) {
        this.rmsColor = color;
        gpuCanvas().requestRender();
    }

    /**
     * Sets the cursor color.
     */
    public void setCursorColor(Color color) {
        this.cursorColor = color;
        gpuCanvas().requestRender();
    }

    /**
     * Sets the background color. The clear is performed by
     * {@link GpuCanvas#setClearColor(Color)} so the renderer no longer
     * issues a per-frame background fill; the GpuCanvas already requests
     * a redraw when the clear color changes.
     */
    public void setBackgroundColor(Color color) {
        gpuCanvas().setClearColor(color);
    }

    /**
     * Forces a re-render of the waveform display.
     *
     * <p>Call this after an editing operation (trim, fade) has modified the
     * underlying audio data so the visual representation is updated.</p>
     */
    public void refresh() {
        gpuCanvas().requestRender();
    }

    /**
     * Returns the embedded {@link GpuCanvas}. Visible for tests.
     */
    GpuCanvas getGpuCanvas() {
        return gpuCanvas();
    }

    // ── Rendering ───────────────────────────────────────────────────────

    private void renderFrame(GpuRenderContext ctx) {
        // Advance the cursor only when the timer drives this frame
        // (deltaSeconds > 0). One-off requestRender() calls always supply
        // deltaSeconds == 0 per the GpuCanvas contract, so coalesced
        // setter-driven renders do not double-integrate the cursor.
        if (ctx.deltaSeconds() > 0.0 && cursorVelocity != 0.0) {
            cursorPosition = clampPosition(cursorPosition + cursorVelocity * ctx.deltaSeconds());
        }
        renderInto(ctx.gc(), ctx.width(), ctx.height());
    }

    /**
     * Renders the waveform into the supplied graphics context. Background
     * fill is provided by {@link GpuCanvas#setClearColor(Color)} so this
     * method must not paint the background itself.
     */
    private void renderInto(GraphicsContext gc, double w, double h) {
        if (w <= 0 || h <= 0) return;

        // Center line
        gc.setStroke(DEFAULT_CENTER_LINE);
        gc.setLineWidth(1.0);
        gc.strokeLine(0, h / 2, w, h / 2);

        if (data == null) return;

        double centerY = h / 2.0;
        int columns = data.columns();
        double colWidth = w / columns;

        // Draw RMS fill
        gc.setFill(rmsColor);
        for (int i = 0; i < columns; i++) {
            double x = i * colWidth;
            double rmsHeight = data.rmsValues()[i] * centerY;
            gc.fillRect(x, centerY - rmsHeight, Math.max(colWidth, 1), rmsHeight * 2);
        }

        // Draw peak envelope
        gc.setStroke(peakColor);
        gc.setLineWidth(1.0);
        gc.beginPath();
        for (int i = 0; i < columns; i++) {
            double x = i * colWidth + colWidth / 2;
            double y = centerY - data.maxValues()[i] * centerY;
            if (i == 0) gc.moveTo(x, y);
            else gc.lineTo(x, y);
        }
        gc.stroke();

        gc.beginPath();
        for (int i = 0; i < columns; i++) {
            double x = i * colWidth + colWidth / 2;
            double y = centerY - data.minValues()[i] * centerY;
            if (i == 0) gc.moveTo(x, y);
            else gc.lineTo(x, y);
        }
        gc.stroke();

        // Draw playback cursor
        if (isCursorVisible()) {
            double cursorX = cursorPosition * w;
            gc.setStroke(cursorColor);
            gc.setLineWidth(2.0);
            gc.strokeLine(cursorX, 0, cursorX, h);
        }
    }

    private static double clampPosition(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

}
