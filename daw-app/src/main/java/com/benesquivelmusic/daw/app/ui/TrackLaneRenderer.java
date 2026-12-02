package com.benesquivelmusic.daw.app.ui;

import javafx.scene.canvas.GraphicsContext;
import javafx.scene.paint.Color;
import com.benesquivelmusic.daw.app.ui.theme.HardcodedColorAllowed;

/**
 * Renders the alternating track lane backgrounds and separator lines on
 * the arrangement canvas, plus the empty-area fill below the last track.
 *
 * Row positions come from the same navigator used by strips and hit-testing.
 */
@HardcodedColorAllowed("story 277 follow-up: migrate Canvas/inline paints to resolved -token CSS")
final class TrackLaneRenderer {

    static final Color LANE_COLOR_EVEN = Color.web("#1c1c2e");
    static final Color LANE_COLOR_ODD = Color.web("#22223a");
    static final Color LANE_SEPARATOR_COLOR = Color.web("#333355", 0.5);

    private TrackLaneRenderer() {
    }

    /**
     * Draws track lane backgrounds, separators, and the fill below the
     * last track.
     */
    static void draw(GraphicsContext gc, ArrangementNavigator navigator, int trackCount,
                     double canvasWidth, double canvasHeight) {
        double contentBottomY = navigator.getContentHeight() - navigator.getScrollYPixels();
        for (int i = 0; i < trackCount; i++) {
            double y = navigator.rowTop(i);
            double effectiveHeight = navigator.rowHeight(i);
            if (y + effectiveHeight < 0) {
                continue;
            }
            if (y > canvasHeight) {
                break;
            }
            gc.setFill(i % 2 == 0 ? LANE_COLOR_EVEN : LANE_COLOR_ODD);
            double trackHeight = navigator.mainLaneHeight(i);
            gc.fillRect(0, y, canvasWidth, trackHeight);

            gc.setStroke(LANE_SEPARATOR_COLOR);
            gc.setLineWidth(1.0);
            gc.strokeLine(0, y + trackHeight, canvasWidth, y + trackHeight);
        }

        if (contentBottomY < canvasHeight) {
            gc.setFill(LANE_COLOR_EVEN);
            gc.fillRect(0, contentBottomY, canvasWidth, canvasHeight - contentBottomY);
        }
    }
}
