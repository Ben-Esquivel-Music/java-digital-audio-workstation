package com.benesquivelmusic.daw.app.ui;

import javafx.scene.canvas.Canvas;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;

@ExtendWith(JavaFxToolkitExtension.class)
class TrackLaneRendererTest {

    @Test
    void shouldRenderEmptyTrackList() throws Exception {
        render(0, 0);
    }

    @Test
    void shouldRenderAlternatingLanes() throws Exception {
        render(3, 0);
    }

    @Test
    void shouldSkipLanesFullyAboveViewport() throws Exception {
        render(8, 200);
    }

    @Test
    void shouldFillEmptyAreaBelowLastTrack() throws Exception {
        render(1, 0);
    }

    private static void render(int tracks, double scrollY) throws Exception {
        onFx(() -> {
            Canvas canvas = new Canvas(400, 400);
            ArrangementNavigator navigator = new ArrangementNavigator();
            navigator.setViewportSize(canvas.getWidth(), canvas.getHeight());
            navigator.setTrackCount(tracks);
            navigator.setScrollYPixels(scrollY);
            TrackLaneRenderer.draw(canvas.getGraphicsContext2D(), navigator, tracks,
                    canvas.getWidth(), canvas.getHeight());
        });
    }
}
