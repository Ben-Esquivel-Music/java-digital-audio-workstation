package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.track.Track;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.Pane;
import javafx.scene.shape.Rectangle;

import java.util.List;

/** Full-session clip overview with a draggable frame showing the visible beats. */
public final class ArrangementMinimap extends Pane {
    private final Canvas clips = new Canvas();
    private final Rectangle frame = new Rectangle();
    private ArrangementNavigator navigator;
    private List<Track> tracks = List.of();
    private double previousX;
    private boolean pendingFrameClick;
    private double paintedDuration;

    public ArrangementMinimap() {
        getStyleClass().add("arrangement-minimap");
        frame.getStyleClass().add("arrangement-minimap-frame");
        frame.setMouseTransparent(true);
        frame.setManaged(false);
        clips.setMouseTransparent(true);
        clips.setManaged(false);
        getChildren().addAll(clips, frame);
        setOnMousePressed(event -> {
            if (navigator == null || getWidth() <= 0 || event.getButton() != MouseButton.PRIMARY) return;
            previousX = event.getX();
            double fraction = previousX / getWidth();
            MinimapModel model = navigator.getMinimapModel();
            pendingFrameClick = fraction >= model.getViewportStartFraction() && fraction <= model.getViewportEndFraction();
            if (!pendingFrameClick) {
                navigator.userNavigation(() -> navigator.navigateToMinimapPosition(fraction));
            }
            event.consume();
        });
        setOnMouseDragged(event -> {
            if (navigator == null || getWidth() <= 0 || !event.isPrimaryButtonDown()) return;
            double delta = (event.getX() - previousX) / getWidth();
            if (delta != 0) pendingFrameClick = false;
            navigator.userNavigation(() -> navigator.applyMinimapDrag(delta));
            previousX = event.getX();
            event.consume();
        });
        setOnMouseReleased(event -> {
            if (pendingFrameClick && event.getButton() == MouseButton.PRIMARY && getWidth() > 0) {
                double fraction = event.getX() / getWidth();
                navigator.userNavigation(() -> navigator.navigateToMinimapPosition(fraction));
                event.consume();
            }
            pendingFrameClick = false;
        });
    }

    void setNavigator(ArrangementNavigator navigator) {
        this.navigator = navigator;
        navigator.addChangeListener(() -> {
            if (paintedDuration != navigator.getMinimapModel().getTotalDurationBeats()) drawClips();
            layoutFrame();
        });
        requestLayout();
    }

    void setTracks(List<Track> tracks) {
        this.tracks = tracks;
        drawClips();
    }

    @Override protected void layoutChildren() {
        clips.setWidth(getWidth());
        clips.setHeight(getHeight());
        drawClips();
        layoutFrame();
    }

    private void layoutFrame() {
        if (navigator == null) return;
        MinimapModel model = navigator.getMinimapModel();
        frame.setX(model.getViewportStartFraction() * getWidth());
        frame.setWidth(model.getViewportWidthFraction() * getWidth());
        frame.setHeight(getHeight());
    }

    private void drawClips() {
        GraphicsContext graphics = clips.getGraphicsContext2D();
        graphics.clearRect(0, 0, clips.getWidth(), clips.getHeight());
        if (navigator == null) return;
        paintedDuration = navigator.getMinimapModel().getTotalDurationBeats();
        if (tracks.isEmpty()) return;
        double scale = clips.getWidth() / paintedDuration;
        double height = clips.getHeight() / tracks.size();
        for (int index = 0; index < tracks.size(); index++) {
            Track track = tracks.get(index);
            double y = index * height;
            graphics.setFill(ArrangementCanvas.parseTrackColor(track));
            ArrangementOverview.visit(track, (start, end) ->
                    graphics.fillRect(start * scale, y, Math.max(1, (end - start) * scale), Math.max(1, height)));
        }
    }
}
