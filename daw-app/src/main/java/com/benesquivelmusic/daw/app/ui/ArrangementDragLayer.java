package com.benesquivelmusic.daw.app.ui;

import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.Timeline;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Region;
import javafx.scene.shape.Rectangle;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The arrangement's drag layer (Interaction Completeness book §4.1): the
 * ghosts, the target-lane highlight and the snap line of a drag over the
 * arrangement, as styled scene-graph nodes above the canvas.
 *
 * <p>The layer's pane is a second child of the {@link ArrangementCanvas}
 * only while a drag has something to show; {@link #clear()} removes it, so
 * the idle canvas has its one child. The pane is unmanaged, so the canvas's
 * layout does not size it, and mouse-transparent, so the pointer events of
 * the drag still reach the canvas's handlers. It is laid out when a
 * presenter renders a pointer event, not when the canvas scrolls.</p>
 */
final class ArrangementDragLayer {

    static final String LAYER_CLASS = "arrangement-drag-layer";
    static final String GHOST_CLASS = "arrangement-drag-ghost";
    static final String CHIP_CLASS = "arrangement-drag-chip";
    static final String LANE_CLASS = "arrangement-drag-lane";
    static final String SNAP_LINE_CLASS = "arrangement-drag-snap-line";
    static final String SNAP_LABEL_CLASS = "arrangement-drag-snap-label";

    private static final double SNAP_LINE_WIDTH = 2.0;
    private static final double SNAP_LABEL_INSET = 3.0;

    /** A rectangle in the canvas's coordinates. */
    record Box(double x, double y, double width, double height) {
    }

    /**
     * One ghost.
     *
     * @param box   where it is drawn
     * @param label the text in it
     * @param chip  whether it is a file chip rather than a clip's outline
     */
    record Ghost(Box box, String label, boolean chip) {
    }

    /**
     * Everything a drag shows at one pointer position.
     *
     * @param ghosts       the ghosts, in the order a revert slides them back
     * @param ghostOpacity the ghosts' opacity
     * @param lane         the highlighted lane, or {@code null} for none
     * @param snapX        the snap line's x, or {@code NaN} for no line
     * @param snapLabel    the snap line's label; empty for a line without one
     */
    record Frame(List<Ghost> ghosts, double ghostOpacity, Box lane, double snapX, String snapLabel) {
        Frame {
            ghosts = List.copyOf(ghosts);
            Objects.requireNonNull(snapLabel, "snapLabel must not be null");
        }
    }

    private final ArrangementCanvas canvas;
    private final Pane pane = new Pane();
    private final Region lane = new Region();
    private final Region snapLine = new Region();
    private final Label snapLabel = new Label();
    private final List<Label> ghosts = new ArrayList<>();
    private Timeline slide;
    private Runnable slideFinished;

    ArrangementDragLayer(ArrangementCanvas canvas) {
        this.canvas = Objects.requireNonNull(canvas, "canvas must not be null");
        pane.getStyleClass().add(LAYER_CLASS);
        pane.setManaged(false);
        pane.setMouseTransparent(true);
        Rectangle bounds = new Rectangle();
        bounds.widthProperty().bind(pane.widthProperty());
        bounds.heightProperty().bind(pane.heightProperty());
        pane.setClip(bounds);
        lane.getStyleClass().add(LANE_CLASS);
        snapLine.getStyleClass().add(SNAP_LINE_CLASS);
        snapLabel.getStyleClass().add(SNAP_LABEL_CLASS);
        for (javafx.scene.Node part : List.of(lane, snapLine, snapLabel)) {
            part.setManaged(false);
        }
    }

    /** The canvas x of {@code beat} at the current zoom and scroll. */
    double xAtBeat(double beat) {
        return (beat - canvas.getScrollXBeats()) * canvas.getPixelsPerBeat();
    }

    /** The main (clip) lane of track {@code trackIndex}. */
    Box mainLane(int trackIndex) {
        return new Box(0, canvas.computeLaneY(trackIndex), canvas.getWidth(), canvas.mainLaneHeight(trackIndex));
    }

    /** Shows {@code frame}, replacing whatever the layer showed; a revert still sliding is finished first. */
    void render(Frame frame) {
        finishSlide();
        if (!canvas.getChildren().contains(pane)) {
            canvas.getChildren().add(pane);
        }
        pane.resizeRelocate(0, 0, canvas.getWidth(), canvas.getHeight());
        List<javafx.scene.Node> children = new ArrayList<>();
        if (frame.lane() != null) {
            place(lane, frame.lane());
            children.add(lane);
        }
        while (ghosts.size() < frame.ghosts().size()) {
            Label ghost = new Label();
            ghost.setManaged(false);
            ghost.setAlignment(Pos.CENTER_LEFT);
            ghosts.add(ghost);
        }
        for (int i = 0; i < frame.ghosts().size(); i++) {
            Ghost spec = frame.ghosts().get(i);
            Label ghost = ghosts.get(i);
            ghost.getStyleClass().setAll(spec.chip() ? List.of("label", CHIP_CLASS) : List.of("label", GHOST_CLASS));
            ghost.setText(spec.label());
            ghost.setOpacity(frame.ghostOpacity());
            place(ghost, spec.box());
            children.add(ghost);
        }
        if (!Double.isNaN(frame.snapX())) {
            place(snapLine, new Box(frame.snapX() - SNAP_LINE_WIDTH / 2, 0, SNAP_LINE_WIDTH, canvas.getHeight()));
            children.add(snapLine);
            if (!frame.snapLabel().isEmpty()) {
                snapLabel.setText(frame.snapLabel());
                snapLabel.autosize();
                snapLabel.relocate(frame.snapX() + SNAP_LABEL_INSET, SNAP_LABEL_INSET);
                children.add(snapLabel);
            }
        }
        pane.getChildren().setAll(children);
    }

    /** Removes everything the layer shows, and the layer itself from the canvas. */
    void clear() {
        if (slide != null) {
            slide.stop();
            slide = null;
            slideFinished = null;
        }
        pane.getChildren().clear();
        canvas.getChildren().remove(pane);
    }

    /** Whether the layer is on the canvas. */
    boolean isShowing() {
        return canvas.getChildren().contains(pane);
    }

    /**
     * Clears the lane highlight and the snap line at once and slides the
     * ghosts to {@code targets} (one per ghost, in the order they were
     * rendered) over {@code duration}; then clears the layer and runs
     * {@code onFinished}.
     */
    void slideGhostsTo(List<Box> targets, Duration duration, Runnable onFinished) {
        finishSlide();
        List<Label> shown = pane.getChildren().stream()
                .filter(Label.class::isInstance).map(Label.class::cast)
                .filter(ghosts::contains).toList();
        pane.getChildren().setAll(shown);
        List<KeyValue> ends = new ArrayList<>();
        for (int i = 0; i < shown.size() && i < targets.size(); i++) {
            Label ghost = shown.get(i);
            ends.add(new KeyValue(ghost.layoutXProperty(), targets.get(i).x(), Interpolator.EASE_OUT));
            ends.add(new KeyValue(ghost.layoutYProperty(), targets.get(i).y(), Interpolator.EASE_OUT));
        }
        slideFinished = onFinished;
        slide = new Timeline(new KeyFrame(javafx.util.Duration.millis(duration.toMillis()),
                ends.toArray(KeyValue[]::new)));
        slide.setOnFinished(_ -> finishSlide());
        slide.play();
    }

    /** Whether a revert is sliding. */
    boolean isSliding() {
        return slide != null;
    }

    /** Ends a running slide at once: the layer is cleared and the slide's completion runs. No-op otherwise. */
    void finishSlide() {
        if (slide == null) {
            return;
        }
        Runnable finished = slideFinished;
        clear();
        finished.run();
    }

    /** The layer's pane, for tests. */
    Pane pane() {
        return pane;
    }

    private static void place(Region node, Box box) {
        node.resizeRelocate(box.x(), box.y(), Math.max(0, box.width()), Math.max(0, box.height()));
    }
}
