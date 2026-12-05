package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.comping.TakeLane;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@Tag("slow")
@ExtendWith(JavaFxToolkitExtension.class)
class ArrangementTrackExpansionTest {
    @Test
    void stripCommandsResizeClipsAndSublanesTogetherAtTheCurrentScrollAndZoom() throws Exception {
        DawProject project = new DawProject("Vocal takes", AudioFormat.CD_QUALITY);
        Track vocal = project.createAudioTrack("Vocal");
        AudioClip comp = new AudioClip("Comp", 0, 4, null);
        vocal.addClip(comp);
        vocal.getTakeComping().addTakeLane(new TakeLane("Take 1"));
        vocal.getTakeComping().addTakeLane(new TakeLane("Take 2"));
        for (int i = 0; i < 8; i++) {
            project.createAudioTrack("Backing " + i);
        }
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                ArrangementCanvas canvas = view.canvas;
                canvas.toggleAutomationLane(vocal);
                view.vertical.setValue(20);
                double originalContentHeight = view.vertical.getMax() + canvas.getHeight();
                project.markClean();
                fireStripCommand(view, "Expand Track");

                assertThat(vocal.getFoldState().headerHeightOverride()).isEqualTo(120);
                assertThat(project.isDirty()).isTrue();
                assertThat(view.vertical.getMax() + canvas.getHeight())
                        .as("the scroll range and visible area cover the expanded content")
                        .isEqualTo(originalContentHeight + 40);
                assertStripMatchesLane(view, 0, 120);
                double top = canvas.computeLaneY(0);
                assertThat(top).isEqualTo(-20);
                assertThat(canvas.trackIndexAtY(top + 110)).isZero();
                double rightEdge = 4 * canvas.getPixelsPerBeat();
                mouse(canvas, MouseEvent.MOUSE_MOVED, rightEdge, top + 110);
                assertThat(canvas.getCursor()).as("trim the clip in the expanded band").isEqualTo(Cursor.H_RESIZE);
                mouse(canvas, MouseEvent.MOUSE_PRESSED, rightEdge + 20, top + 110);
                mouse(canvas, MouseEvent.MOUSE_DRAGGED, rightEdge - 20, top + 100);
                mouse(canvas, MouseEvent.MOUSE_RELEASED, rightEdge - 20, top + 100);
                assertThat(view.main.getSelectionModel().isClipSelected(comp)).as("marquee in the expanded band").isTrue();
                assertThat(canvas.takeLaneIndexAtY(0, top + 120)).isZero();
                assertThat(canvas.takeLaneIndexAtY(0, top + 160)).isOne();
                assertThat(canvas.automationLaneY(0)).isEqualTo(top + 200);
                assertThat(canvas.isYInAutomationLane(top + 201)).isTrue();
                assertThat(canvas.trackIndexAtY(canvas.computeLaneY(1))).isOne();
                assertStripMatchesLane(view, 1, 80);

                canvas.setTrackHeight(100);
                view.settle();
                assertStripMatchesLane(view, 0, 120);
                assertStripMatchesLane(view, 1, 100);
                fireStripCommand(view, "Collapse Track");
                assertThat(vocal.getFoldState().headerHeightOverride()).isZero();
                assertStripMatchesLane(view, 0, 100);
                assertThat(canvas.takeLaneIndexAtY(0, top + 100)).isZero();
                assertThat(canvas.automationLaneY(0)).isEqualTo(top + 180);
                assertStripMatchesLane(view, 1, 100);

                canvas.toggleAutomationFold(vocal);
                view.settle();
                assertThat(canvas.computeLaneY(1)).as("row 1 starts under the 3 px folded strip").isEqualTo(top + 183);
                assertStripMatchesLane(view, 1, 100);
            }
            return null;
        });
    }

    private static void fireStripCommand(ArrangementNavigationFixture view, String name) {
        view.context.getItems().stream().filter(item -> name.equals(item.getText())).findFirst().orElseThrow().fire();
        view.settle();
    }

    private static void assertStripMatchesLane(ArrangementNavigationFixture view, int index, double height) {
        Node strip = view.rows.getChildren().get(index);
        assertThat(strip.getLayoutBounds().getHeight()).isEqualTo(height);
        assertThat(view.canvas.mainLaneHeight(index)).isEqualTo(height);
        assertThat(strip.localToScene(0, 0).getY())
                .isCloseTo(view.canvas.localToScene(0, view.canvas.computeLaneY(index)).getY(), within(0.01));
    }

    private static void mouse(ArrangementCanvas canvas, EventType<MouseEvent> type, double x, double y) {
        Point2D point = canvas.localToScene(x, y);
        boolean pressed = type == MouseEvent.MOUSE_PRESSED || type == MouseEvent.MOUSE_DRAGGED;
        MouseButton button = type == MouseEvent.MOUSE_MOVED ? MouseButton.NONE : MouseButton.PRIMARY;
        canvas.fireEvent(new MouseEvent(type, point.getX(), point.getY(),
                point.getX(), point.getY(), button, 1, false, false, false, false, pressed,
                false, false, false, false, false, new PickResult(canvas, point.getX(), point.getY())));
    }
}
