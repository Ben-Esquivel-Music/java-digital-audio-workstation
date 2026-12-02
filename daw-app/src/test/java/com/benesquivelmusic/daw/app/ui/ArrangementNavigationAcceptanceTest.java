package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.core.persistence.ProjectDeserializer;
import com.benesquivelmusic.daw.core.persistence.ProjectSerializer;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.project.ViewportState;
import javafx.event.EventType;
import javafx.geometry.Point2D;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.PickResult;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.ZoomEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.Rectangle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.text.NumberFormat;
import java.text.ParseException;
import java.util.List;

import static com.benesquivelmusic.daw.app.ui.ArrangementStripFixture.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@Tag("slow")
@ExtendWith(JavaFxToolkitExtension.class)
class ArrangementNavigationAcceptanceTest {
    private static final double END = 800;
    private static final double EPSILON = 0.00001;

    @Test
    void wheelAndPinchKeepThePointerBeatAndAllTimeSurfacesInAgreement() throws Exception {
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(ArrangementNavigationFixture.largeSession())) {
                view.horizontal.setValue(100);
                double x = view.canvas.getWidth() * 0.2;
                double anchoredBeat = beatAt(view.canvas, x);
                scroll(view.canvas, x, 40, false, true, false);
                assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(50);
                assertThat(beatAt(view.canvas, x)).isCloseTo(anchoredBeat, within(EPSILON));
                assertTimeSurfacesAgree(view);
                assertZoomStatus(view);

                Point2D point = view.canvas.localToScene(x, 10);
                view.canvas.fireEvent(new ZoomEvent(ZoomEvent.ZOOM, point.getX(), point.getY(),
                        point.getX(), point.getY(), false, false, false, false, true, false, 1.2, 1.2,
                        new PickResult(view.canvas, point.getX(), point.getY())));
                assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(60, within(EPSILON));
                assertThat(beatAt(view.canvas, x)).isCloseTo(anchoredBeat, within(EPSILON));
                assertTimeSurfacesAgree(view);
                assertZoomStatus(view);

                scroll(view.canvas, x, -120, true, false, false);
                assertThat(beatAt(view.canvas, x)).isGreaterThan(anchoredBeat);
                assertTimeSurfacesAgree(view);
            }
            return null;
        });
    }

    @Test
    void everyTrackAndBarCanBeReachedAndTheHitTrackMatchesItsStrip() throws Exception {
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(ArrangementNavigationFixture.largeSession())) {
                assertThat(view.horizontal.isVisible()).isTrue();
                assertThat(view.vertical.isVisible()).isTrue();
                assertThat(view.horizontal.getMax()).isCloseTo(END - view.canvas.getWidth() / 40, within(EPSILON));
                assertThat(view.vertical.getMax()).isCloseTo(40 * 80 - view.canvas.getHeight(), within(EPSILON));
                scroll(view.canvas, 100, -37, false, false, false);
                assertThat(view.vertical.getValue()).isCloseTo(37, within(EPSILON));
                for (int track = 0; track < 40; track++) {
                    view.vertical.setValue(Math.min(track * 80.0 + 37, view.vertical.getMax()));
                    assertAligned(view, track);
                }
                assertThat(view.canvas.trackIndexAtY(view.canvas.getHeight() - 1)).isEqualTo(39);
                scroll(view.canvas, 100, 40, false, false, true);
                assertThat(view.canvas.getTrackHeight()).isGreaterThan(80);
                view.vertical.setValue(view.vertical.getMax());
                assertAligned(view, 39);
                scroll(view.canvas, 100, -100000, true, false, false);
                assertThat(beatAt(view.canvas, view.canvas.getWidth())).isCloseTo(END, within(EPSILON));

                mouse(view.minimap, MouseEvent.MOUSE_PRESSED, view.minimap.getWidth() * 0.5);
                assertThat(beatAt(view.canvas, view.canvas.getWidth() / 2)).isCloseTo(400, within(0.001));
                assertTimeSurfacesAgree(view);
                Rectangle frame = (Rectangle) view.minimap.lookup(".arrangement-minimap-frame");
                double grab = frame.getX() + frame.getWidth() * 0.2;
                double original = view.horizontal.getValue();
                mouse(view.minimap, MouseEvent.MOUSE_RELEASED, grab);
                mouse(view.minimap, MouseEvent.MOUSE_PRESSED, grab);
                assertThat(view.horizontal.getValue()).isCloseTo(original, within(EPSILON));
                mouse(view.minimap, MouseEvent.MOUSE_DRAGGED, grab + view.minimap.getWidth() * 0.25);
                assertThat(view.horizontal.getValue()).isCloseTo(original + 200, within(0.001));
                assertTimeSurfacesAgree(view);
            }
            return null;
        });
    }

    @Test
    void keyboardWindowAndStripZoomShareTheCentreAnchorAndFitTheLastMidiNote() throws Exception {
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(ArrangementNavigationFixture.largeSession())) {
                view.horizontal.setValue(100);
                double centre = view.canvas.getWidth() / 2;
                double beat = beatAt(view.canvas, centre);
                for (Runnable zoom : List.<Runnable>of(
                        () -> key(view.canvas, KeyCode.EQUALS, true, false),
                        () -> menuItem(view.window.getItems(), "Zoom Out").fire(),
                        () -> menuItem(view.context.getItems(), "Zoom In").fire(),
                        () -> key(view.canvas, KeyCode.MINUS, false, false))) {
                    double previous = view.canvas.getPixelsPerBeat();
                    zoom.run();
                    assertThat(view.canvas.getPixelsPerBeat()).isNotEqualTo(previous);
                    assertThat(beatAt(view.canvas, centre)).isCloseTo(beat, within(EPSILON));
                    assertTimeSurfacesAgree(view);
                    assertZoomStatus(view);
                }

                for (Runnable fit : List.<Runnable>of(
                        () -> key(view.canvas, KeyCode.HOME, false, false),
                        () -> key(view.canvas, KeyCode.DIGIT0, false, true),
                        () -> menuItem(view.window.getItems(), "Zoom to Fit").fire())) {
                    menuItem(view.window.getItems(), "Zoom In").fire();
                    fit.run();
                    view.settle();
                    assertThat(view.canvas.getScrollXBeats()).isZero();
                    assertThat(beatAt(view.canvas, view.canvas.getWidth())).isCloseTo(END, within(EPSILON));
                    assertThat(view.horizontal.isVisible()).isFalse();
                    assertThat(view.horizontal.isManaged()).isFalse();
                    assertTimeSurfacesAgree(view);
                    assertZoomStatus(view);
                }

                double fitScale = view.canvas.getPixelsPerBeat();
                double width = view.root.getWidth();
                double canvasWidth = view.canvas.getWidth();
                view.root.resize(width + 600, view.root.getHeight());
                view.settle();
                assertThat(view.canvas.getWidth()).isGreaterThan(canvasWidth);
                assertThat(view.canvas.getPixelsPerBeat()).isGreaterThan(fitScale);
                assertZoomStatus(view);
                view.status.setText("Track armed");
                String editStatus = view.status.getText();
                view.root.resize(width, view.root.getHeight());
                view.settle();
                assertThat(view.status.getText()).isEqualTo(editStatus);

                TextField editor = new TextField("Track 1");
                view.root.setBottom(editor);
                double previous = view.canvas.getPixelsPerBeat();
                key(editor, KeyCode.EQUALS, true, false);
                assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(previous);
                view.keys.setBinding(DawAction.TOGGLE_LOOP, new KeyCodeCombination(KeyCode.MINUS));
                key(view.canvas, KeyCode.MINUS, false, false);
                assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(previous);
            }
            return null;
        });
    }

    @Test
    void workshopZoomAndPlaybackFollowUseTheSameArrangement() throws Exception {
        onFx(() -> {
            DawProject project = ArrangementNavigationFixture.largeSession();
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project, DawView.WORKSHOP)) {
                menuItem(view.context.getItems(), "Zoom In").fire();
                assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(50);
                key(view.canvas, KeyCode.MINUS, false, false);
                assertThat(view.ruler.getPixelsPerBeat()).isEqualTo(40);
                project.markClean();
                project.getTransport().play();
                project.getTransport().setPositionInBeats(900);
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).isGreaterThan(END);
                assertThat(beatAt(view.canvas, view.canvas.getWidth())).isGreaterThan(900);
                assertThat(view.ruler.getScrollOffsetBeats()).isEqualTo(view.canvas.getScrollXBeats());
                assertThat(project.isDirty()).as("following the transport").isFalse();
                project.getTransport().stop();
                view.tickPlayhead();
                assertThat(view.horizontal.getMax()).isCloseTo(END - view.canvas.getWidth() / 40, within(EPSILON));
            }
            return null;
        });
    }

    /**
     * While a close holds the window input-inert, the window's edit gate refuses every user navigation of
     * the arrangement, including an assistive technology's INCREMENT on the scrollbar, which bypasses the
     * input fence: the view, the saved viewport and the status bar stay as they were and nothing is marked
     * dirty. Transport follow still moves the view.
     */
    @Test
    void aClosedEditGateRefusesUserNavigationButNotTransportFollow() throws Exception {
        onFx(() -> {
            DawProject project = ArrangementNavigationFixture.largeSession();
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                ArrangementNavigator navigator = view.navigation.arrangementNavigator();
                ExitCoordinator closing = mock(ExitCoordinator.class);
                when(closing.isWindowInert()).thenReturn(true);
                view.install("exitCoordinator", closing);
                project.markClean();
                view.status.setText("Closing");
                String status = view.status.getText();
                double scale = view.canvas.getPixelsPerBeat();
                double offset = view.canvas.getScrollXBeats();
                ViewportState saved = project.getViewportState();

                view.horizontal.increment();
                assertThat(view.canvas.getScrollXBeats()).isEqualTo(offset);
                assertThat(view.horizontal.getValue()).isEqualTo(navigator.getScrollXBeats());
                for (Runnable zoom : List.<Runnable>of(
                        () -> menuItem(view.context.getItems(), "Zoom In").fire(),
                        view.navigation::onZoomIn,
                        view.navigation::fitArrangement)) {
                    zoom.run();
                    assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(scale);
                    assertThat(view.status.getText()).isEqualTo(status);
                }
                assertThat(project.getViewportState()).isEqualTo(saved);
                assertThat(project.isDirty()).isFalse();

                view.install("exitCoordinator", null);
                view.horizontal.increment();
                assertThat(view.canvas.getScrollXBeats()).isGreaterThan(offset);
                assertThat(project.getViewportState().getScrollXBeats()).isEqualTo(view.canvas.getScrollXBeats());
                assertThat(project.isDirty()).isTrue();

                view.install("exitCoordinator", closing);
                project.markClean();
                project.getTransport().play();
                project.getTransport().setPositionInBeats(900);
                view.tickPlayhead();
                assertThat(beatAt(view.canvas, view.canvas.getWidth())).isGreaterThan(900);
                assertThat(view.horizontal.getValue()).isEqualTo(view.canvas.getScrollXBeats());
                assertThat(project.getViewportState().getScrollXBeats()).isEqualTo(view.canvas.getScrollXBeats());
                assertThat(project.isDirty()).as("following the transport").isFalse();
                project.getTransport().stop();
            }
            return null;
        });
    }

    @Test
    void reopenedProjectRestoresBarNinetyAndIdlePlayheadLeavesItThere() throws Exception {
        DawProject project = ArrangementNavigationFixture.largeSession();
        project.markClean();
        ViewportState saved = onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                assertThat(project.isDirty()).as("opening and sizing an arrangement").isFalse();
                scroll(view.canvas, 80, 120, false, false, false);
                assertThat(project.isDirty()).as("scrolling up when already at the top").isFalse();
                scroll(view.canvas, 120, 40, false, true, false);
                assertThat(project.isDirty()).as("a viewport edit enables saving").isTrue();
                scroll(view.canvas, 120, 40, false, false, true);
                view.horizontal.setValue(356);
                view.vertical.setValue(330);
                return project.getViewportState();
            }
        });
        assertThat(saved.getScrollXBeats()).isEqualTo(356);
        assertThat(saved.getScrollYPixels()).isEqualTo(330);
        DawProject reopened = new ProjectDeserializer().deserialize(new ProjectSerializer().serialize(project));
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(reopened)) {
                view.tickPlayhead();
                view.tickPlayhead();
                assertThat(view.horizontal.getValue()).isEqualTo(356);
                assertThat(view.vertical.getValue()).isEqualTo(330);
                assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(50, within(EPSILON));
                assertThat(view.canvas.getTrackHeight()).isEqualTo(saved.getTrackHeight());
                assertThat(reopened.isDirty()).as("restoring the viewport and ticking an idle transport").isFalse();
                assertTimeSurfacesAgree(view);
            }
            return null;
        });
    }

    @Test
    void restoredPanSurvivesIntermediateDockSizesAndANewPanSupersedesIt() throws Exception {
        onFx(() -> {
            DawProject project = ArrangementNavigationFixture.largeSession();
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(project)) {
                view.root.resize(1400, 760);
                view.settle();
                ViewportState saved = new ViewportState(1, 80,
                        view.horizontal.getMax(), view.vertical.getMax());
                view.root.resize(2000, 1000);
                view.settle();
                project.markClean();
                view.navigation.arrangementNavigator().restoreState(saved);
                assertThat(view.horizontal.getValue()).isLessThan(saved.getScrollXBeats());
                assertThat(view.vertical.getValue()).isLessThan(saved.getScrollYPixels());
                assertThat(new ProjectDeserializer().deserialize(new ProjectSerializer().serialize(project))
                        .getViewportState()).isEqualTo(saved);

                view.root.resize(1400, 760);
                view.settle();
                assertThat(view.horizontal.getValue()).isEqualTo(saved.getScrollXBeats());
                assertThat(view.vertical.getValue()).isEqualTo(saved.getScrollYPixels());
                assertTimeSurfacesAgree(view);
                assertThat(project.isDirty()).isFalse();

                view.root.resize(2000, 1000);
                view.settle();
                view.horizontal.setValue(100);
                view.vertical.setValue(120);
                view.root.resize(1400, 760);
                view.settle();
                assertThat(view.horizontal.getValue()).isEqualTo(100);
                assertThat(view.vertical.getValue()).isEqualTo(120);
                assertThat(project.getViewportState()).isEqualTo(new ViewportState(1, 80, 100, 120));
                assertThat(project.isDirty()).isTrue();
            }
            return null;
        });
    }

    @Test
    void detachedArrangementOwnsItsZoomWhileThePrimaryWindowShowsTheMixer() throws Exception {
        onFx(() -> {
            try (ArrangementNavigationFixture view = new ArrangementNavigationFixture(
                    ArrangementNavigationFixture.largeSession(), DawView.MIXER)) {
                Node arrangement = view.root.getCenter();
                TransportController transport = mock(TransportController.class);
                view.install("transportController", transport);
                key(view.root, KeyCode.HOME, false, false);
                verify(transport).skipBack();
                for (int detach = 0; detach < 2; detach++) {
                    view.root.setCenter(new StackPane());
                    Scene floating = view.main.createFloatingDockScene(DefaultWorkspaces.PANEL_ARRANGEMENT, arrangement);
                    StackPane window = (StackPane) floating.getRoot();
                    window.resize(1200, 600);
                    window.applyCss();
                    window.layout();
                    double initial = view.canvas.getPixelsPerBeat();
                    key(view.canvas, KeyCode.ADD, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(initial * 1.25, within(EPSILON));
                    key(view.canvas, KeyCode.SUBTRACT, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(initial, within(EPSILON));
                    key(view.canvas, KeyCode.HOME, false, false);
                    window.layout();
                    assertThat(beatAt(view.canvas, view.canvas.getWidth())).isCloseTo(END, within(EPSILON));

                    double fitted = view.canvas.getPixelsPerBeat();
                    TextField rename = new TextField();
                    window.getChildren().add(rename);
                    key(rename, KeyCode.ADD, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(fitted);
                    window.getChildren().remove(rename);
                    view.keys.setBinding(DawAction.ZOOM_IN, new KeyCodeCombination(KeyCode.F8));
                    key(view.canvas, KeyCode.ADD, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(fitted);
                    key(view.canvas, KeyCode.F8, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(fitted * 1.25, within(EPSILON));
                    view.keys.resetToDefaults();
                    window.getChildren().remove(arrangement);
                    view.root.setCenter(arrangement);
                    view.settle();
                    double redocked = view.canvas.getPixelsPerBeat();
                    key(view.canvas, KeyCode.ADD, false, false);
                    assertThat(view.canvas.getPixelsPerBeat()).isEqualTo(redocked);
                }
                view.navigation.switchView(DawView.ARRANGEMENT);
                view.root.setCenter(arrangement);
                view.settle();
                double initial = view.canvas.getPixelsPerBeat();
                key(view.canvas, KeyCode.ADD, false, false);
                assertThat(view.canvas.getPixelsPerBeat()).isCloseTo(initial * 1.25, within(EPSILON));
                verify(transport).skipBack();
            }
            return null;
        });
    }

    private static void assertAligned(ArrangementNavigationFixture view, int track) {
        view.settle();
        Node strip = view.rows.getChildren().get(track);
        double top = view.canvas.computeLaneY(track);
        assertThat(strip.localToScene(0, 0).getY()).isCloseTo(view.canvas.localToScene(0, top).getY(), within(0.01));
        assertThat(strip.getLayoutBounds().getHeight()).isCloseTo(view.canvas.getTrackHeight(), within(0.01));
        double visibleY = Math.max(0, top) + 0.5;
        assertThat(view.canvas.trackIndexAtY(visibleY)).isEqualTo(track);
    }

    private static double beatAt(ArrangementCanvas canvas, double x) {
        return canvas.getScrollXBeats() + x / canvas.getPixelsPerBeat();
    }

    private static void assertTimeSurfacesAgree(ArrangementNavigationFixture view) {
        assertThat(view.ruler.getPixelsPerBeat()).isEqualTo(view.canvas.getPixelsPerBeat());
        assertThat(view.ruler.getScrollOffsetBeats()).isEqualTo(view.canvas.getScrollXBeats());
        assertThat(view.horizontal.getValue()).isEqualTo(view.canvas.getScrollXBeats());
        Rectangle frame = (Rectangle) view.minimap.lookup(".arrangement-minimap-frame");
        assertThat(frame.getX() / view.minimap.getWidth()).isCloseTo(view.canvas.getScrollXBeats() / END, within(EPSILON));
        double visible = view.canvas.getWidth() / view.canvas.getPixelsPerBeat();
        assertThat(frame.getWidth() / view.minimap.getWidth()).isCloseTo(Math.min(1, visible / END), within(EPSILON));
    }

    private static void assertZoomStatus(ArrangementNavigationFixture view) throws ParseException {
        String status = view.status.getText();
        double displayed = NumberFormat.getPercentInstance().parse(status.substring(status.lastIndexOf(':') + 1).strip())
                .doubleValue();
        double actual = view.canvas.getPixelsPerBeat() / 40;
        assertThat(displayed).as(status).isPositive().isCloseTo(actual, within(actual < 0.01 ? actual * 0.01 : 0.005));
    }

    private static MenuItem menuItem(List<MenuItem> items, String name) {
        return items.stream().filter(item -> name.equals(item.getText())).findFirst().orElseThrow();
    }

    private static void scroll(Node target, double x, double delta, boolean shift, boolean ctrl, boolean alt) {
        Point2D point = target.localToScene(x, 10);
        target.fireEvent(new ScrollEvent(ScrollEvent.SCROLL, point.getX(), point.getY(), point.getX(), point.getY(),
                shift, ctrl, alt, false, false, false, 0, delta, 0, delta, ScrollEvent.HorizontalTextScrollUnits.NONE,
                0, ScrollEvent.VerticalTextScrollUnits.NONE, 0, 0, new PickResult(target, point.getX(), point.getY())));
    }

    private static void key(Node target, KeyCode key, boolean shift, boolean shortcut) {
        KeyEvent event = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, shift, shortcut, false, false);
        if (shortcut && !event.isShortcutDown()) {
            event = new KeyEvent(KeyEvent.KEY_PRESSED, "", "", key, shift, false, false, true);
        }
        target.fireEvent(event);
    }

    private static void mouse(Node target, EventType<MouseEvent> type, double x) {
        Point2D point = target.localToScene(x, 4);
        target.fireEvent(new MouseEvent(type, point.getX(), point.getY(), point.getX(), point.getY(),
                MouseButton.PRIMARY, 1, false, false, false, false, type != MouseEvent.MOUSE_RELEASED, false, false,
                false, false, false, new PickResult(target, point.getX(), point.getY())));
    }
}
