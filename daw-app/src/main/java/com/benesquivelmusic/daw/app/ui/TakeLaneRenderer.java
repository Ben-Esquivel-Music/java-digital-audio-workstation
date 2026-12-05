package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.comping.CompRegion;
import com.benesquivelmusic.daw.core.comping.TakeComping;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.track.Track;

import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;

import java.util.List;

/**
 * Draws the take lanes of a track whose comping is active (story 328, book
 * §5.6) under its main lane, one strip of
 * {@link ArrangementCanvas#TAKE_LANE_HEIGHT} per {@link TakeLane} in lane
 * order: the lane's name, its clips as muted outlined bodies carrying the
 * waveform of their own source window (342-R6), and the comp-selected ranges
 * in the one accent the clip selection already uses. The compiled comp
 * itself is drawn with the main-lane clips; nothing here is interactive.
 */
final class TakeLaneRenderer {

    /** Inset of a take-lane clip body and its name label from the lane edge. */
    private static final double TAKE_LANE_INSET = 4.0;

    private TakeLaneRenderer() {
    }

    /** One paint's horizontal transform and canvas size. */
    record Viewport(double pixelsPerBeat, double scrollXBeats, double canvasWidth, double canvasHeight) {
    }

    static void draw(GraphicsContext gc, Track track, Color trackColor, double lanesTop,
                     Viewport viewport, ClipAudioPaint paint) {
        TakeComping comping = track.getTakeComping();
        if (!comping.isActive()) {
            return;
        }
        double laneHeight = ArrangementCanvas.TAKE_LANE_HEIGHT;
        List<TakeLane> lanes = comping.getTakeLanes();
        for (int laneIndex = 0; laneIndex < lanes.size(); laneIndex++) {
            double laneTop = lanesTop + laneIndex * laneHeight;
            if (laneTop + laneHeight < 0 || laneTop > viewport.canvasHeight()) {
                continue;
            }
            TakeLane lane = lanes.get(laneIndex);
            drawLaneBackground(gc, laneIndex, laneTop, viewport.canvasWidth());
            double bodyTop = laneTop + TAKE_LANE_INSET;
            double bodyHeight = laneHeight - 2 * TAKE_LANE_INSET;
            for (AudioClip clip : lane.getClips()) {
                drawTakeClip(gc, clip, lane.isMuted(), trackColor, bodyTop, bodyHeight, viewport, paint);
            }
            drawCompRegions(gc, comping, laneIndex, bodyTop, bodyHeight, viewport);
            gc.setFill(ClipOverlayRenderer.CLIP_LABEL_COLOR);
            gc.fillText(lane.isSoloed() ? lane.getName() + " (solo)" : lane.getName(),
                    TAKE_LANE_INSET, laneTop + laneHeight / 2 + TAKE_LANE_INSET);
        }
    }

    private static void drawLaneBackground(GraphicsContext gc, int laneIndex, double laneTop, double canvasWidth) {
        double laneHeight = ArrangementCanvas.TAKE_LANE_HEIGHT;
        gc.setFill(laneIndex % 2 == 0 ? TrackLaneRenderer.LANE_COLOR_ODD : TrackLaneRenderer.LANE_COLOR_EVEN);
        gc.fillRect(0, laneTop, canvasWidth, laneHeight);
        gc.setStroke(TrackLaneRenderer.LANE_SEPARATOR_COLOR);
        gc.setLineWidth(1.0);
        gc.strokeLine(0, laneTop + laneHeight, canvasWidth, laneTop + laneHeight);
    }

    private static void drawTakeClip(GraphicsContext gc, AudioClip clip, boolean laneMuted, Color trackColor,
                                     double bodyTop, double bodyHeight, Viewport viewport, ClipAudioPaint paint) {
        double clipX = (clip.getStartBeat() - viewport.scrollXBeats()) * viewport.pixelsPerBeat();
        double clipWidth = clip.getDurationBeats() * viewport.pixelsPerBeat();
        if (clipX + clipWidth < 0 || clipX > viewport.canvasWidth()) {
            return;
        }
        // Muted body: the lane does not play; the comp above does.
        gc.setFill(trackColor.deriveColor(0, 1.0, 1.0, laneMuted ? 0.12 : 0.25));
        gc.fillRoundRect(clipX, bodyTop, clipWidth, bodyHeight,
                ClipOverlayRenderer.CLIP_CORNER_RADIUS, ClipOverlayRenderer.CLIP_CORNER_RADIUS);
        gc.setStroke(ClipOverlayRenderer.CLIP_BORDER_COLOR);
        gc.setLineWidth(1.0);
        gc.strokeRoundRect(clipX, bodyTop, clipWidth, bodyHeight,
                ClipOverlayRenderer.CLIP_CORNER_RADIUS, ClipOverlayRenderer.CLIP_CORNER_RADIUS);
        ClipOverlayRenderer.drawWaveformWindow(gc, clip, paint, clipX, bodyTop, clipWidth, bodyHeight,
                viewport.pixelsPerBeat(), viewport.canvasWidth());
    }

    /** One pass over the unmodifiable view, filtered by lane: no per-lane list copy on every redraw. */
    private static void drawCompRegions(GraphicsContext gc, TakeComping comping, int laneIndex,
                                        double bodyTop, double bodyHeight, Viewport viewport) {
        for (CompRegion region : comping.getCompRegions()) {
            if (region.takeIndex() != laneIndex) {
                continue;
            }
            double regionX = (region.startBeat() - viewport.scrollXBeats()) * viewport.pixelsPerBeat();
            double regionWidth = region.durationBeats() * viewport.pixelsPerBeat();
            if (regionX + regionWidth < 0 || regionX > viewport.canvasWidth()) {
                continue;
            }
            gc.setFill(ClipOverlayRenderer.CLIP_SELECTED_OVERLAY_COLOR);
            gc.fillRect(regionX, bodyTop, regionWidth, bodyHeight);
            gc.setStroke(ClipOverlayRenderer.CLIP_SELECTED_BORDER_COLOR);
            gc.strokeRect(regionX, bodyTop, regionWidth, bodyHeight);
        }
    }
}
