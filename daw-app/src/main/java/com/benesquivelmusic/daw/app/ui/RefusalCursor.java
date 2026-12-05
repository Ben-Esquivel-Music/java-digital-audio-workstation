package com.benesquivelmusic.daw.app.ui;

import javafx.geometry.Dimension2D;
import javafx.scene.Cursor;
import javafx.scene.ImageCursor;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;

/**
 * The cursor a drag shows over a place it cannot drop: a black circle with
 * one diagonal slash, edged in white so it reads on a light and on a dark
 * theme. It is drawn here because the toolkit's {@link Cursor#DISAPPEAR} is
 * the ordinary arrow on Windows, which would make a refused drop look
 * allowed. Built once, on the FX thread, at the size the platform asks for.
 */
final class RefusalCursor {

    private static final double DESIGN_SIZE = 32;
    private static final double STROKE_HALF_WIDTH = 1.1;
    private static final double EDGE_WIDTH = 1.5;
    private static final double SQRT_2 = Math.sqrt(2);

    private static Cursor cursor;

    private RefusalCursor() {
    }

    /** The refusal cursor; {@link Cursor#DISAPPEAR} on a platform without image cursors. FX thread only. */
    static Cursor get() {
        if (cursor == null) {
            cursor = build();
        }
        return cursor;
    }

    private static Cursor build() {
        Dimension2D best = ImageCursor.getBestSize(DESIGN_SIZE, DESIGN_SIZE);
        int size = (int) Math.min(best.getWidth(), best.getHeight());
        if (size < 1) {
            return Cursor.DISAPPEAR;
        }
        return new ImageCursor(drawn(size), size / 2.0, size / 2.0);
    }

    /** The circle and slash drawn into a {@code size}-pixel square on a transparent background. */
    static WritableImage drawn(int size) {
        double scale = size / DESIGN_SIZE;
        double halfStroke = STROKE_HALF_WIDTH * scale;
        double edge = EDGE_WIDTH * scale;
        double centre = size / 2.0;
        double radius = centre - edge - halfStroke - 0.5;
        WritableImage image = new WritableImage(size, size);
        PixelWriter writer = image.getPixelWriter();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                double dx = x + 0.5 - centre;
                double dy = y + 0.5 - centre;
                double fromRing = Math.abs(Math.hypot(dx, dy) - radius);
                double alongSlash = Math.abs(dx + dy) / SQRT_2;
                double fromSlash = alongSlash <= radius ? Math.abs(dx - dy) / SQRT_2 : Double.MAX_VALUE;
                writer.setArgb(x, y, argb(Math.min(fromRing, fromSlash), halfStroke, edge));
            }
        }
        return image;
    }

    /** A pixel {@code distance} from the nearest stroke centre line: black on the stroke, white on its edge. */
    private static int argb(double distance, double halfStroke, double edge) {
        double opacity = clamp(halfStroke + edge + 0.5 - distance);
        double blackness = clamp(halfStroke + 0.5 - distance);
        int alpha = (int) Math.round(opacity * 255);
        int grey = (int) Math.round((1 - blackness) * 255);
        return alpha << 24 | grey << 16 | grey << 8 | grey;
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }
}
