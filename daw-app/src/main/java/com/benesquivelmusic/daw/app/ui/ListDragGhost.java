package com.benesquivelmusic.daw.app.ui;

import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.SnapshotParameters;
import javafx.scene.control.IndexedCell;
import javafx.scene.image.Image;
import javafx.scene.input.Dragboard;
import javafx.scene.input.MouseEvent;
import javafx.scene.paint.Color;

/**
 * The ghost of a system drag that starts on a list row (a browser file or
 * sample, an insert in the rack): a picture of the row itself, which follows
 * the pointer. The row is an in-scene node, so the picture carries the
 * theme's colours.
 */
final class ListDragGhost {

    private ListDragGhost() {
    }

    /**
     * Gives the drag on {@code board} a picture of {@code row} as its drag
     * view, held at the point where {@code event} grabbed it.
     */
    static void attach(Dragboard board, Node row, MouseEvent event) {
        Image image = imageOf(row);
        Point2D grab = row.sceneToLocal(event.getSceneX(), event.getSceneY());
        board.setDragView(image, grab.getX() - row.getLayoutBounds().getMinX(),
                grab.getY() - row.getLayoutBounds().getMinY());
    }

    /** The list row under {@code event}'s pointer: its cell, or the event's source when no cell is hit. */
    static Node rowUnder(MouseEvent event) {
        Node node = event.getPickResult() == null ? null : event.getPickResult().getIntersectedNode();
        while (node != null && !(node instanceof IndexedCell<?>)) {
            node = node.getParent();
        }
        return node != null ? node : (Node) event.getSource();
    }

    /** A picture of {@code row} on a transparent background. */
    static Image imageOf(Node row) {
        SnapshotParameters parameters = new SnapshotParameters();
        parameters.setFill(Color.TRANSPARENT);
        return row.snapshot(parameters, null);
    }
}
