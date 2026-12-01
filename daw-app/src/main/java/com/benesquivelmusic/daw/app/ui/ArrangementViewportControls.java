package com.benesquivelmusic.daw.app.ui;

import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.ScrollBar;
import javafx.scene.input.GestureEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.ZoomEvent;

import java.util.function.BiConsumer;

/** Adapts arrangement gestures and scrollbar values to the shared viewport's units. */
final class ArrangementViewportControls {
    private final ArrangementNavigator navigator;
    private final ArrangementCanvas canvas;
    private final ScrollBar horizontal;
    private final ScrollBar vertical;
    private final BiConsumer<Integer, Double> zoomAtPointer;
    private final Runnable zoomStatusChanged;
    private boolean updatingBars;

    ArrangementViewportControls(ArrangementNavigator navigator, ArrangementCanvas canvas, TimelineRuler ruler,
                                ArrangementTrackRows rows, ArrangementMinimap minimap, ScrollBar horizontal,
                                ScrollBar vertical, BiConsumer<Integer, Double> zoomAtPointer) {
        this(navigator, canvas, ruler, rows, minimap, horizontal, vertical, zoomAtPointer, () -> {});
    }

    ArrangementViewportControls(ArrangementNavigator navigator, ArrangementCanvas canvas, TimelineRuler ruler,
                                ArrangementTrackRows rows, ArrangementMinimap minimap, ScrollBar horizontal,
                                ScrollBar vertical, BiConsumer<Integer, Double> zoomAtPointer, Runnable zoomStatusChanged) {
        this.navigator = navigator;
        this.canvas = canvas;
        this.horizontal = horizontal;
        this.vertical = vertical;
        this.zoomAtPointer = zoomAtPointer;
        this.zoomStatusChanged = zoomStatusChanged;
        rows.setNavigator(navigator);
        minimap.setNavigator(navigator);
        installGestures(canvas);
        installGestures(ruler);
        installGestures(rows);

        horizontal.setOrientation(Orientation.HORIZONTAL);
        vertical.setOrientation(Orientation.VERTICAL);
        // A refused change moves no view, so no change listener resets the thumb: put it back here.
        horizontal.valueProperty().addListener((_, _, value) -> {
            if (!updatingBars && !navigator.userNavigation(() -> canvas.setScrollXBeats(value.doubleValue()))) {
                syncScrollbars();
            }
        });
        vertical.valueProperty().addListener((_, _, value) -> {
            if (!updatingBars && !navigator.userNavigation(() -> canvas.setScrollYPixels(value.doubleValue()))) {
                syncScrollbars();
            }
        });
        navigator.addChangeListener(this::syncScrollbars);
        syncScrollbars();
    }

    private void installGestures(Node surface) {
        surface.addEventFilter(ScrollEvent.SCROLL, event -> {
            double delta = event.getDeltaY() != 0 ? event.getDeltaY() : event.getDeltaX();
            if (delta == 0) {
                return;
            }
            if (event.isControlDown()) {
                zoomAtPointer.accept(delta > 0 ? 1 : -1, anchorX(event, surface));
            } else if (event.isAltDown()) {
                navigator.userNavigation(() -> navigator.zoomVertical(delta > 0 ? 1 : -1));
            } else if (event.isShiftDown() || event.getDeltaY() == 0) {
                double horizontalDelta = event.getDeltaX() != 0 ? event.getDeltaX() : delta;
                navigator.userNavigation(() -> canvas.setScrollXBeats(
                        navigator.getScrollXBeats() - horizontalDelta / navigator.currentPixelsPerBeat()));
            } else {
                navigator.userNavigation(() -> canvas.setScrollYPixels(navigator.getScrollYPixels() - delta));
            }
            event.consume();
        });
        surface.addEventFilter(ZoomEvent.ZOOM, event -> {
            boolean zoomed = navigator.userNavigation(
                    () -> navigator.zoomHorizontalBy(event.getZoomFactor(), anchorX(event, surface)));
            if (zoomed) {
                zoomStatusChanged.run();
            }
            event.consume();
        });
    }

    private double anchorX(GestureEvent event, Node surface) {
        if (surface instanceof ArrangementTrackRows) {
            return canvas.getWidth() / 2;
        }
        double x = canvas.sceneToLocal(event.getSceneX(), event.getSceneY()).getX();
        return Math.clamp(x, 0, canvas.getWidth());
    }

    private void syncScrollbars() {
        updatingBars = true;
        try {
            ScrollPosition scroll = navigator.getScrollPosition();
            syncBar(horizontal, scroll.getMaxHorizontalBeats(), navigator.getVisibleBeats(),
                    navigator.getScrollXBeats(), 1);
            syncBar(vertical, scroll.getMaxVerticalPixels(), navigator.getViewportHeight(),
                    navigator.getScrollYPixels(), navigator.getTrackHeight());
        } finally {
            updatingBars = false;
        }
    }

    private static void syncBar(ScrollBar bar, double maxOffset, double visible, double offset, double unit) {
        boolean overflow = maxOffset > 0 && visible > 0;
        bar.setVisible(overflow);
        bar.setManaged(overflow);
        bar.setMax(maxOffset);
        // ScrollBarSkin sizes its thumb by visibleAmount / (max - min). Here max is the last legal offset.
        bar.setVisibleAmount(overflow ? maxOffset * (visible / (visible + maxOffset)) : 0);
        bar.setUnitIncrement(unit);
        bar.setBlockIncrement(visible);
        bar.setValue(offset);
    }
}
