package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.app.ui.motion.MotionManager;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.sdk.edit.RippleMode;

import javafx.application.Platform;
import javafx.event.EventType;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.PixelReader;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.prefs.AbstractPreferences;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * A pointer clip drag drawn on the arrangement's drag layer: the ghost and
 * the snap line follow the pointer, the release lands the clips where their
 * ghosts were, a drop on a track that cannot take the clip changes nothing,
 * and Esc slides the ghost back. Driven with real mouse events on a real
 * {@link ClipInteractionController}, advisor and layer.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class ClipDragFeedbackTest {

    private static final double CANVAS_WIDTH = 800;
    private static final double CANVAS_HEIGHT = 400;
    private static final double PX = 0.5;

    private final List<Track> tracks = new ArrayList<>();
    private final UndoManager undoManager = new UndoManager();
    private final SelectionModel selection = new SelectionModel();
    private final DragVisualAdvisor advisor = new DragVisualAdvisor();
    private final DawProject project = new DawProject("Drag", AudioFormat.STUDIO_QUALITY);
    private final MotionManager motion = new MotionManager(new MemoryPreferences(), Optional::empty);
    private String status = "";
    private EditTool tool = EditTool.POINTER;
    private ArrangementCanvas canvas;
    private ArrangementDragLayer layer;

    @BeforeEach
    void allowMotion() {
        motion.setReduceMotion(false);
        MotionManager.setDefaultForTest(motion);
    }

    @AfterEach
    void stopTheLayer() throws Exception {
        if (layer != null) {
            onFx(() -> {
                layer.clear();
                return null;
            });
        }
        MotionManager.setDefaultForTest(null);
    }

    @Test
    void theGhostAndTheSnapLineFollowThePointerAndGoAtTheRelease() throws Exception {
        AudioClip vocal = clipOn(audioTrack("Vocals"), "Vocal", 2.0);
        build();

        Map<String, Object> during = onFx(() -> {
            press(3.0, 0);
            drag(5.3, 0);
            return Map.of("ghosts", ghostTexts(), "snap", snapLabel(), "lane", laneShown(),
                    "ghostX", ghosts().getFirst().getLayoutX());
        });
        Map<String, Object> after = onFx(() -> {
            release(5.3, 0);
            return Map.of("children", canvas.getChildren().size(), "advisor", advisor.state());
        });

        assertThat(during.get("ghosts")).as("the ghost names the clip").isEqualTo(List.of("Vocal"));
        assertThat(during.get("snap")).as("the snap line carries the grid").isEqualTo("1/4");
        assertThat(during.get("lane")).as("the lane under the pointer is highlighted").isEqualTo(true);
        assertThat((double) during.get("ghostX")).as("the ghost sits at the snapped beat 4")
                .isCloseTo(onFx(() -> layer.xAtBeat(4.0)), within(PX));
        assertThat(vocal.getStartBeat()).as("the clip landed where the ghost was").isEqualTo(4.0);
        assertThat(after.get("children")).as("the release leaves only the canvas").isEqualTo(1);
        assertThat(after.get("advisor")).isEqualTo(DragVisualAdvisor.State.IDLE);
    }

    @Test
    void aClipDraggedToAnotherAudioTrackLandsOnTheLaneItsGhostShowed() throws Exception {
        Track first = audioTrack("Guitar");
        Track second = audioTrack("Guitar 2");
        AudioClip riff = clipOn(first, "Riff", 2.0);
        build();

        double[] ghost = onFx(() -> {
            press(3.0, 0);
            drag(6.0, 1);
            Label shown = ghosts().getFirst();
            double[] box = {shown.getLayoutX(), shown.getLayoutY()};
            release(6.0, 1);
            return box;
        });

        assertThat(second.getClips()).containsExactly(riff);
        assertThat(first.getClips()).doesNotContain(riff);
        assertGhostWasAt(ghost, riff, 1);
    }

    @Test
    void aGroupLandsWhereEachOfItsGhostsWas() throws Exception {
        Track top = audioTrack("Top");
        Track middle = audioTrack("Middle");
        Track bottom = audioTrack("Bottom");
        AudioClip grabbed = clipOn(top, "Lead", 2.0);
        AudioClip other = clipOn(middle, "Pad", 1.0);
        selection.selectClip(top, grabbed);
        selection.toggleClipSelection(middle, other);
        build();

        Map<AudioClip, double[]> ghostBoxes = onFx(() -> {
            press(3.0, 0);
            // Beat 1.2 asks the grabbed clip for beat 0: the group clamp keeps "Pad" at 0, moving both by -1.
            drag(1.2, 1);
            Map<AudioClip, double[]> boxes = new HashMap<>();
            for (Label ghost : ghosts()) {
                boxes.put(ghost.getText().equals("Lead") ? grabbed : other,
                        new double[] {ghost.getLayoutX(), ghost.getLayoutY()});
            }
            release(1.2, 1);
            return boxes;
        });

        assertThat(ghostBoxes).as("one ghost per selected clip").hasSize(2);
        assertThat(middle.getClips()).contains(grabbed);
        assertThat(bottom.getClips()).contains(other);
        assertGhostWasAt(ghostBoxes.get(grabbed), grabbed, 1);
        assertGhostWasAt(ghostBoxes.get(other), other, 2);
        assertThat(grabbed.getStartBeat()).isEqualTo(1.0);
        assertThat(other.getStartBeat()).isEqualTo(0.0);
    }

    @Test
    void releasingOverAMidiLaneLeavesTheClipWhereItWasAndSaysWhy() throws Exception {
        motion.setReduceMotion(true);
        Track audio = audioTrack("Drums");
        Track midi = new Track("Keys", TrackType.MIDI);
        tracks.add(midi);
        AudioClip loop = clipOn(audio, "Loop", 2.0);
        build();

        Map<String, Object> seen = onFx(() -> {
            press(3.0, 0);
            drag(6.0, 1);
            Map<String, Object> during = Map.of("cursor", canvas.getCursor(), "lane", laneShown());
            release(6.0, 1);
            return Map.of("during", during, "cursorAfter", String.valueOf(canvas.getCursor()),
                    "showing", layer.isShowing(), "advisor", advisor.state());
        });

        assertThat(audio.getClips()).containsExactly(loop);
        assertThat(midi.getClips()).isEmpty();
        assertThat(loop.getStartBeat()).isEqualTo(2.0);
        assertThat(undoManager.canUndo()).as("no undo step: the model was not touched").isFalse();
        assertThat(status).isEqualTo(ClipDragDestination.WRONG_TRACK_TYPE);
        @SuppressWarnings("unchecked")
        Map<String, Object> during = (Map<String, Object>) seen.get("during");
        assertThat(during.get("cursor")).as("the refusal cursor over the MIDI lane").isEqualTo(refusalCursor());
        assertThat(during.get("lane")).as("no lane is highlighted").isEqualTo(false);
        assertThat(seen.get("cursorAfter")).isNotEqualTo(String.valueOf(refusalCursor()));
        assertThat(seen.get("showing")).isEqualTo(false);
        assertThat(seen.get("advisor")).isEqualTo(DragVisualAdvisor.State.IDLE);
    }

    @Test
    void escSlidesTheGhostBackAndThenItGoes() throws Exception {
        AudioClip vocal = clipOn(audioTrack("Vocals"), "Vocal", 2.0);
        build();

        Map<String, Object> reverting = onFx(() -> {
            press(3.0, 0);
            drag(5.3, 0);
            canvas.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                    false, false, false, false));
            return Map.of("ghosts", ghostTexts(), "lane", laneShown(), "snap", snapLabel(),
                    "advisor", advisor.state());
        });
        boolean gone = awaitOnFx(() -> !layer.isShowing());

        assertThat(reverting.get("ghosts")).as("the ghost is there while it slides back")
                .isEqualTo(List.of("Vocal"));
        assertThat(reverting.get("lane")).as("the highlight clears at once").isEqualTo(false);
        assertThat(reverting.get("snap")).as("the snap line clears at once").isEqualTo("");
        assertThat(reverting.get("advisor")).isEqualTo(DragVisualAdvisor.State.REVERTING);
        assertThat(gone).as("the ghost goes when the slide ends").isTrue();
        assertThat(onFx(advisor::state)).isEqualTo(DragVisualAdvisor.State.IDLE);
        assertThat(vocal.getStartBeat()).isEqualTo(2.0);
        assertThat(undoManager.canUndo()).isFalse();
    }

    @Test
    void underReduceMotionEscRemovesTheGhostAtOnce() throws Exception {
        motion.setReduceMotion(true);
        AudioClip vocal = clipOn(audioTrack("Vocals"), "Vocal", 2.0);
        build();

        Map<String, Object> after = onFx(() -> {
            press(3.0, 0);
            drag(5.3, 0);
            canvas.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                    false, false, false, false));
            return Map.of("showing", layer.isShowing(), "advisor", advisor.state());
        });

        assertThat(after.get("showing")).isEqualTo(false);
        assertThat(after.get("advisor")).isEqualTo(DragVisualAdvisor.State.IDLE);
        assertThat(vocal.getStartBeat()).isEqualTo(2.0);
    }

    @Test
    void aToolChangeInTheMiddleOfADragEndsItsFeedbackAndTheGestureMovesNothing() throws Exception {
        motion.setReduceMotion(true);
        Track audio = audioTrack("Drums");
        tracks.add(new Track("Keys", TrackType.MIDI));
        AudioClip loop = clipOn(audio, "Loop", 2.0);
        build();

        Map<String, Object> seen = onFx(() -> {
            press(3.0, 0);
            drag(6.0, 1);
            Map<String, Object> premise = Map.of("ghosts", ghostTexts(), "cursor", canvas.getCursor());
            tool = EditTool.ERASER;
            drag(6.5, 1);
            Map<String, Object> afterChange = Map.of("showing", layer.isShowing(), "advisor", advisor.state());
            release(6.5, 1);
            return Map.of("premise", premise, "afterChange", afterChange, "cursorAfter", canvas.getCursor());
        });

        @SuppressWarnings("unchecked")
        Map<String, Object> premise = (Map<String, Object>) seen.get("premise");
        @SuppressWarnings("unchecked")
        Map<String, Object> afterChange = (Map<String, Object>) seen.get("afterChange");
        assertThat(premise.get("ghosts")).as("premise: the ghost was shown").isEqualTo(List.of("Loop"));
        assertThat(premise.get("cursor")).as("premise: the refusal cursor").isEqualTo(refusalCursor());
        assertThat(afterChange.get("showing")).as("the feedback ends at the next pointer move").isEqualTo(false);
        assertThat(afterChange.get("advisor")).isNotEqualTo(DragVisualAdvisor.State.DRAGGING);
        assertThat(audio.getClips()).containsExactly(loop);
        assertThat(loop.getStartBeat()).isEqualTo(2.0);
        assertThat(undoManager.canUndo()).isFalse();
        assertThat(seen.get("cursorAfter")).as("the Eraser's cursor, not the one the press found")
                .isEqualTo(Cursor.HAND);
    }

    @Test
    void theRefusalCursorIsADarkRingEdgedInWhiteOnATransparentBackground() throws Exception {
        int size = 32;
        int[] seen = onFx(() -> {
            PixelReader pixels = RefusalCursor.drawn(size).getPixelReader();
            int firstWhite = -1;
            int firstDark = -1;
            for (int y = 0; y < size / 4 && firstDark < 0; y++) {
                int argb = pixels.getArgb(size / 2, y);
                boolean opaque = argb >>> 24 == 0xFF;
                int grey = argb & 0xFF;
                if (opaque && grey < 0x40) {
                    firstDark = y;
                } else if (opaque && grey > 0xC0 && firstWhite < 0) {
                    firstWhite = y;
                }
            }
            return new int[] {firstWhite, firstDark, pixels.getArgb(0, 0) >>> 24};
        });

        assertThat(seen[1]).as("the ring's stroke crosses the top of the middle column, opaque and dark")
                .isNotNegative();
        assertThat(seen[0]).as("a white edge lies outside the dark stroke").isBetween(0, seen[1] - 1);
        assertThat(seen[2]).as("the corner is fully transparent").isZero();
    }

    @Test
    void losingTheWindowDuringAClipDragEndsItAsEscDoesAndTheRestOfTheGestureMovesNothing() throws Exception {
        motion.setReduceMotion(true);
        AudioClip vocal = clipOn(audioTrack("Vocals"), "Vocal", 2.0);
        build();
        Stage stage = onFx(() -> {
            Stage shown = new Stage();
            shown.setScene(canvas.getScene());
            shown.show();
            shown.requestFocus();
            return shown;
        });
        try {
            Map<String, Object> seen = onFx(() -> {
                Map<String, Object> premise = Map.of("focused", stage.isFocused());
                press(3.0, 0);
                drag(5.3, 0);
                Map<String, Object> during = Map.of("ghosts", ghostTexts());
                // The headless platform sends no focus-lost on hide; leaving the window is the other way focus goes.
                stage.setScene(new Scene(new Pane()));
                Map<String, Object> after = Map.of("showing", layer.isShowing(), "advisor", advisor.state(),
                        "cursor", canvas.getCursor());
                drag(6.0, 0);
                release(6.0, 0);
                return Map.of("premise", premise, "during", during, "after", after);
            });

            @SuppressWarnings("unchecked")
            Map<String, Object> premise = (Map<String, Object>) seen.get("premise");
            @SuppressWarnings("unchecked")
            Map<String, Object> during = (Map<String, Object>) seen.get("during");
            @SuppressWarnings("unchecked")
            Map<String, Object> after = (Map<String, Object>) seen.get("after");
            assertThat(premise.get("focused")).as("premise: the window had the focus").isEqualTo(true);
            assertThat(during.get("ghosts")).as("premise: the ghost was shown").isEqualTo(List.of("Vocal"));
            assertThat(after.get("showing")).as("the ghost and highlights are gone").isEqualTo(false);
            assertThat(after.get("advisor")).isEqualTo(DragVisualAdvisor.State.IDLE);
            assertThat(after.get("cursor")).as("the Pointer's cursor").isEqualTo(Cursor.DEFAULT);
            assertThat(vocal.getStartBeat()).as("the drag and release that follow move nothing").isEqualTo(2.0);
            assertThat(undoManager.canUndo()).isFalse();
            assertThat(project.isDirty()).isFalse();
        } finally {
            onFx(() -> {
                stage.hide();
                return null;
            });
        }
    }

    @Test
    void aClickOnAnOffGridClipLeavesItWhereItIs() throws Exception {
        AudioClip take = clipOn(audioTrack("Vocals"), "Take", 1.37);
        build();

        onFx(() -> {
            press(2.0, 0);
            release(2.0, 0);
            return null;
        });

        assertClickChangedNothing(take, 1.37);
    }

    @Test
    void aOnePixelMoveBeforeTheReleaseIsStillAClick() throws Exception {
        AudioClip take = clipOn(audioTrack("Vocals"), "Take", 1.37);
        build();

        onFx(() -> {
            press(2.0, 0);
            canvas.fireEvent(mouse(MouseEvent.MOUSE_DRAGGED, 2.0, 0, true, 1.0));
            canvas.fireEvent(mouse(MouseEvent.MOUSE_RELEASED, 2.0, 0, false, 1.0));
            return null;
        });

        assertClickChangedNothing(take, 1.37);
    }

    @Test
    void aClickOnAGroupLeavesEveryClipWhereItIs() throws Exception {
        Track top = audioTrack("Top");
        Track middle = audioTrack("Middle");
        AudioClip lead = clipOn(top, "Lead", 1.37);
        AudioClip pad = clipOn(middle, "Pad", 2.61);
        selection.selectClip(top, lead);
        selection.toggleClipSelection(middle, pad);
        build();

        onFx(() -> {
            press(2.0, 0);
            release(2.0, 0);
            return null;
        });

        assertClickChangedNothing(lead, 1.37);
        assertThat(top.getClips()).containsExactly(lead);
        assertThat(middle.getClips()).containsExactly(pad);
        assertThat(pad.getStartBeat()).isEqualTo(2.61);
    }

    private void assertClickChangedNothing(AudioClip clip, double startBeat) {
        assertThat(clip.getStartBeat()).as("a click never snaps the clip").isEqualTo(startBeat);
        assertThat(undoManager.canUndo()).as("no undo step").isFalse();
        assertThat(project.isDirty()).as("the project is not marked dirty").isFalse();
    }

    // ── Fixture ─────────────────────────────────────────────────────────────

    private Track audioTrack(String name) {
        Track track = new Track(name, TrackType.AUDIO);
        tracks.add(track);
        return track;
    }

    private static AudioClip clipOn(Track track, String name, double startBeat) {
        AudioClip clip = new AudioClip(name, startBeat, 4.0, null);
        track.addClip(clip);
        return clip;
    }

    private void build() throws Exception {
        onFx(() -> {
            canvas = new ArrangementCanvas();
            new Scene(canvas, CANVAS_WIDTH, CANVAS_HEIGHT);
            canvas.resize(CANVAS_WIDTH, CANVAS_HEIGHT);
            canvas.setTracks(tracks);
            ClipInteractionController controller = new ClipInteractionController(canvas, deps());
            controller.setDragVisualAdvisor(advisor);
            layer = new ArrangementDragLayer(canvas);
            controller.setDragLayer(layer);
            controller.install();
            return null;
        });
    }

    private ClipInteractionController.Deps deps() {
        return new ClipInteractionController.Deps(
                () -> tracks,
                () -> tool,
                () -> undoManager,
                canvas::getPixelsPerBeat,
                canvas::getScrollXBeats,
                () -> true,
                () -> GridResolution.QUARTER,
                () -> 4,
                () -> { },
                beat -> { },
                () -> selection,
                text -> status = text,
                () -> RippleMode.OFF,
                (level, message) -> { },
                () -> 120.0,
                () -> { },
                () -> { },
                () -> true,
                () -> 48_000.0,
                project::markDirty);
    }

    private void assertGhostWasAt(double[] ghost, AudioClip clip, int trackIndex) throws Exception {
        double expectedX = onFx(() -> layer.xAtBeat(clip.getStartBeat()));
        double expectedY = onFx(() -> layer.mainLane(trackIndex).y());
        assertThat(ghost[0]).as("the clip's start is the ghost's").isCloseTo(expectedX, within(PX));
        assertThat(ghost[1]).as("the clip's lane is the ghost's").isCloseTo(expectedY, within(PX));
    }

    private void press(double beat, int trackIndex) {
        canvas.fireEvent(mouse(MouseEvent.MOUSE_PRESSED, beat, trackIndex, true));
    }

    private void drag(double beat, int trackIndex) {
        canvas.fireEvent(mouse(MouseEvent.MOUSE_DRAGGED, beat, trackIndex, true));
    }

    private void release(double beat, int trackIndex) {
        canvas.fireEvent(mouse(MouseEvent.MOUSE_RELEASED, beat, trackIndex, false));
    }

    private MouseEvent mouse(EventType<MouseEvent> type, double beat, int trackIndex, boolean buttonDown) {
        return mouse(type, beat, trackIndex, buttonDown, 0.0);
    }

    private MouseEvent mouse(EventType<MouseEvent> type, double beat, int trackIndex, boolean buttonDown,
                             double offsetPx) {
        double x = layer.xAtBeat(beat) + offsetPx;
        double y = canvas.computeLaneY(trackIndex) + canvas.mainLaneHeight(trackIndex) / 2;
        return new MouseEvent(type, x, y, x, y, MouseButton.PRIMARY, 1,
                false, false, false, false,
                buttonDown, false, false, false, false, false, null);
    }

    private List<Label> ghosts() {
        List<Label> ghosts = new ArrayList<>();
        for (Node node : layer.pane().getChildren()) {
            if (node.getStyleClass().contains(ArrangementDragLayer.GHOST_CLASS) && node instanceof Label label) {
                ghosts.add(label);
            }
        }
        return ghosts;
    }

    private List<String> ghostTexts() {
        return ghosts().stream().map(Label::getText).toList();
    }

    private boolean laneShown() {
        return layer.isShowing() && layer.pane().getChildren().stream()
                .anyMatch(node -> node.getStyleClass().contains(ArrangementDragLayer.LANE_CLASS));
    }

    private String snapLabel() {
        return layer.pane().getChildren().stream()
                .filter(node -> node.getStyleClass().contains(ArrangementDragLayer.SNAP_LABEL_CLASS))
                .map(node -> ((Label) node).getText()).findFirst().orElse("");
    }

    private static Cursor refusalCursor() throws Exception {
        return onFx(RefusalCursor::get);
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

    private static boolean awaitOnFx(Callable<Boolean> condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (onFx(condition)) {
                return true;
            }
            Thread.sleep(20);
        }
        return onFx(condition);
    }

    /** Preferences held in memory, so the test's Reduce Motion setting is written nowhere. */
    private static final class MemoryPreferences extends AbstractPreferences {
        private final Map<String, String> values = new HashMap<>();
        private final Map<String, MemoryPreferences> children = new HashMap<>();

        MemoryPreferences() {
            this(null, "");
        }

        private MemoryPreferences(MemoryPreferences parent, String name) {
            super(parent, name);
        }

        @Override
        protected void putSpi(String key, String value) {
            values.put(key, value);
        }

        @Override
        protected String getSpi(String key) {
            return values.get(key);
        }

        @Override
        protected void removeSpi(String key) {
            values.remove(key);
        }

        @Override
        protected void removeNodeSpi() {
            values.clear();
        }

        @Override
        protected String[] keysSpi() {
            return values.keySet().toArray(String[]::new);
        }

        @Override
        protected String[] childrenNamesSpi() {
            return children.keySet().toArray(String[]::new);
        }

        @Override
        protected AbstractPreferences childSpi(String name) {
            return children.computeIfAbsent(name, child -> new MemoryPreferences(this, child));
        }

        @Override
        protected void syncSpi() {
        }

        @Override
        protected void flushSpi() {
        }
    }
}
