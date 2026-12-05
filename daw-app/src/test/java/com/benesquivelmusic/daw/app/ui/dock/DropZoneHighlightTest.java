package com.benesquivelmusic.daw.app.ui.dock;

import com.benesquivelmusic.daw.app.ui.JavaFxToolkitExtension;
import com.benesquivelmusic.daw.app.ui.theme.ThemeManager;

import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * A dock drag over a zone whose content is opaque: the highlight is an
 * overlay above that content, over the zone's bounds, painted from the
 * stylesheet, and it takes no pointer events; it is gone once the drag
 * leaves.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class DropZoneHighlightTest {

    @Test
    void theHighlightIsAnOverlayAboveTheZonesOpaqueContent() throws Exception {
        Map<String, Object> seen = onFx(() -> {
            BorderPane root = new BorderPane();
            root.getStyleClass().add("root-pane");
            Region content = new Region();
            content.setStyle("-fx-background-color: -surface-1;");
            VBox zone = new VBox(content);
            VBox.setVgrow(content, javafx.scene.layout.Priority.ALWAYS);
            root.setTop(new Region());
            root.setCenter(zone);
            Scene scene = new Scene(root, 400, 300);
            ThemeManager.getDefault().applyTo(scene);
            root.applyCss();
            root.layout();

            DockDropZones zones = new DockDropZones(root);
            zones.applyHighlight(zone, true);
            zones.applyHighlight(zone, true);
            List<Node> overlays = overlaysIn(root);
            Region overlay = (Region) overlays.getFirst();
            root.applyCss();
            Paint fill = overlay.getBackground() == null ? null : overlay.getBackground().getFills().getFirst().getFill();
            Bounds zoneBounds = zone.localToScene(zone.getLayoutBounds());
            Bounds overlayBounds = overlay.localToScene(overlay.getLayoutBounds());
            int overlayIndex = root.getChildren().indexOf(overlay);
            int zoneIndex = root.getChildren().indexOf(zone);

            zones.applyHighlight(zone, false);
            return Map.of("count", overlays.size(), "above", overlayIndex > zoneIndex,
                    "zone", zoneBounds, "overlay", overlayBounds, "transparent", overlay.isMouseTransparent(),
                    "fill", fill == null ? Color.TRANSPARENT : fill, "after", overlaysIn(root).size());
        });

        assertThat(seen.get("count")).as("one overlay, however often the drag moves").isEqualTo(1);
        assertThat(seen.get("above")).as("drawn above the zone's content").isEqualTo(true);
        Bounds zone = (Bounds) seen.get("zone");
        Bounds overlay = (Bounds) seen.get("overlay");
        assertThat(zone.getWidth()).as("premise: the zone has a size").isPositive();
        assertThat(overlay.getMinX()).isCloseTo(zone.getMinX(), within(0.5));
        assertThat(overlay.getMinY()).isCloseTo(zone.getMinY(), within(0.5));
        assertThat(overlay.getWidth()).isCloseTo(zone.getWidth(), within(0.5));
        assertThat(overlay.getHeight()).isCloseTo(zone.getHeight(), within(0.5));
        assertThat(seen.get("transparent")).as("the zone under it keeps the drag events").isEqualTo(true);
        assertThat(seen.get("fill")).isInstanceOf(Color.class);
        assertThat(((Color) seen.get("fill")).getOpacity()).as("the stylesheet paints it").isPositive();
        assertThat(seen.get("after")).as("gone once the drag leaves").isEqualTo(0);
    }

    private static List<Node> overlaysIn(BorderPane root) {
        return root.getChildren().stream()
                .filter(node -> node.getStyleClass().contains(DockDropZones.OVERLAY_STYLE_CLASS)).toList();
    }

    private static <T> T onFx(Callable<T> body) throws Exception {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(body.call());
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(5, TimeUnit.SECONDS)).as("the FX thread ran the step").isTrue();
        if (failure.get() != null) {
            throw new AssertionError("failed on the FX thread", failure.get());
        }
        return result.get();
    }
}
