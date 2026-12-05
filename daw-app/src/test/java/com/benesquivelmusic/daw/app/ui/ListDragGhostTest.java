package com.benesquivelmusic.daw.app.ui;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.layout.StackPane;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** A list row dragged out of the browser or the rack carries a picture of itself. */
@ExtendWith(JavaFxToolkitExtension.class)
class ListDragGhostTest {

    @Test
    void aRowGivesItsDragAPictureOfItself() throws Exception {
        AtomicReference<Image> image = new AtomicReference<>();
        AtomicReference<Double> rowWidth = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Label row = new Label("Compressor");
                StackPane root = new StackPane(row);
                root.getStyleClass().add("root-pane");
                new Scene(root, 200, 40);
                root.applyCss();
                root.layout();
                rowWidth.set(row.getWidth());
                image.set(ListDragGhost.imageOf(row));
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(rowWidth.get()).as("premise: the row has a size").isPositive();
        assertThat(image.get()).isNotNull();
        assertThat(image.get().getWidth()).isPositive();
        assertThat(image.get().getHeight()).isPositive();
    }
}
