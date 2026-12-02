package com.benesquivelmusic.daw.app.ui;

import javafx.scene.Node;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Rectangle;

/** The strip viewport uses the canvas's row positions, including partially visible rows. */
public final class ArrangementTrackRows extends VBox {
    private final Rectangle clip = new Rectangle();
    private ArrangementNavigator navigator;

    public ArrangementTrackRows() {
        setClip(clip);
        setMinHeight(0);
        setPrefHeight(0);
    }

    void setNavigator(ArrangementNavigator navigator) {
        this.navigator = navigator;
        navigator.addChangeListener(this::requestLayout);
        requestLayout();
    }

    @Override protected void layoutChildren() {
        if (navigator == null) return;
        clip.setWidth(getWidth());
        clip.setHeight(Math.min(getHeight(), navigator.getViewportHeight()));
        int count = Math.min(getChildren().size(), navigator.getMinimapModel().getTrackCount());
        for (int i = 0; i < count; i++) {
            Node strip = getChildren().get(i);
            strip.resizeRelocate(0, navigator.rowTop(i), getWidth(), navigator.mainLaneHeight(i));
        }
    }
}
