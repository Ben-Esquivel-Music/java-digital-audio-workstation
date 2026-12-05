package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.AudioImportController.AudioFileSelection;
import com.benesquivelmusic.daw.app.ui.drag.DragSourceKind;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackType;

import javafx.application.Platform;
import javafx.event.EventType;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.StackPane;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Audio files dragged over the arrangement: the chip, the snap line and the
 * audio lane show where they will land, and the drop queues them there.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class ArrangementFileDropTargetTest {

    private static final DragSnap QUARTER_SNAP = new DragSnap(true, GridResolution.QUARTER, 4);
    private static final Path KICK = Path.of("kick.wav");
    private static final Path SNARE = Path.of("snare.wav");
    private static final Path HATS = Path.of("hats.wav");

    private final Track audio = new Track("Drums", TrackType.AUDIO);
    private final Track midi = new Track("Keys", TrackType.MIDI);
    private final List<Track> tracks = List.of(audio, midi);

    @Test
    void theDestinationSnapsTheBeatAndTakesOnlyAnAudioLane() {
        FileDropDestination overAudio = FileDropDestination.compute(List.of(KICK), true, 5.3, 0, tracks, QUARTER_SNAP);
        FileDropDestination overMidi = FileDropDestination.compute(List.of(KICK), true, 5.3, 1, tracks, QUARTER_SNAP);
        FileDropDestination belowLanes = FileDropDestination.compute(List.of(KICK), true, 5.3, -1, tracks,
                QUARTER_SNAP);

        assertThat(overAudio.beat()).isEqualTo(5.0);
        assertThat(overAudio.laneTrack()).isSameAs(audio);
        assertThat(overMidi.laneTrack()).as("a MIDI lane takes no audio file").isNull();
        assertThat(belowLanes.laneTrack()).isNull();
    }

    @Test
    void theChipSaysWhereTheFilesGo() {
        List<Path> three = List.of(KICK, SNARE, HATS);

        assertThat(FileDropDestination.compute(List.of(KICK), true, 0, 0, tracks, QUARTER_SNAP).chipText())
                .isEqualTo("kick.wav");
        assertThat(FileDropDestination.compute(three, true, 0, 0, tracks, QUARTER_SNAP).chipText())
                .isEqualTo("kick.wav + 2 on new tracks");
        assertThat(FileDropDestination.compute(List.of(KICK), true, 0, 1, tracks, QUARTER_SNAP).chipText())
                .isEqualTo("kick.wav — new track");
        assertThat(FileDropDestination.compute(three, true, 0, 1, tracks, QUARTER_SNAP).chipText())
                .isEqualTo("3 files — new tracks");
        assertThat(FileDropDestination.compute(List.of(), false, 0, 0, tracks, QUARTER_SNAP).chipText())
                .as("a drag that does not name its files yet").isEqualTo(FileDropDestination.UNNAMED_FILES);
    }

    @Test
    void draggingFilesOverAnAudioLaneShowsTheChipTheLaneAndTheSnapLineAndTheDropLandsThere() throws Exception {
        DragVisualAdvisor advisor = new DragVisualAdvisor();
        List<Object[]> imports = new ArrayList<>();
        Map<String, Object> seen = onFx(() -> {
            ArrangementCanvas canvas = new ArrangementCanvas();
            new Scene(canvas, 800, 400);
            canvas.resize(800, 400);
            canvas.setTracks(tracks);
            ArrangementDragLayer layer = new ArrangementDragLayer(canvas);
            ArrangementFileDropTarget target = new ArrangementFileDropTarget(canvas, layer, advisor,
                    () -> tracks, () -> QUARTER_SNAP, (selection, lane, beat) -> {
                        imports.add(new Object[] {selection, lane, beat});
                        return true;
                    });
            double x = layer.xAtBeat(5.3);
            double y = canvas.computeLaneY(0) + canvas.mainLaneHeight(0) / 2;
            boolean accepted = target.dragOver(new ArrangementFileDropTarget.DraggedFiles(
                    List.of(KICK, SNARE, Path.of("notes.txt")), true), x, y, 0, 0);
            Map<String, Object> during = Map.of(
                    "accepted", accepted,
                    "chip", textOf(layer, ArrangementDragLayer.CHIP_CLASS),
                    "snap", textOf(layer, ArrangementDragLayer.SNAP_LABEL_CLASS),
                    "lane", has(layer, ArrangementDragLayer.LANE_CLASS),
                    "advisor", advisor.currentSourceKind().orElseThrow());
            boolean queued = target.drop(List.of(KICK, SNARE, Path.of("notes.txt")), x, y);
            return Map.of("during", during, "queued", queued, "showing", layer.isShowing(),
                    "advisorAfter", advisor.state());
        });

        @SuppressWarnings("unchecked")
        Map<String, Object> during = (Map<String, Object>) seen.get("during");
        assertThat(during.get("accepted")).isEqualTo(true);
        assertThat(during.get("chip")).isEqualTo("kick.wav + 1 on new tracks");
        assertThat(during.get("snap")).isEqualTo("1/4");
        assertThat(during.get("lane")).as("the audio lane takes the first file").isEqualTo(true);
        assertThat(during.get("advisor")).isEqualTo(DragSourceKind.SAMPLE);

        assertThat(seen.get("queued")).isEqualTo(true);
        assertThat(imports).hasSize(1);
        AudioFileSelection selection = (AudioFileSelection) imports.getFirst()[0];
        assertThat(selection.supported()).containsExactly(KICK, SNARE);
        assertThat(selection.unsupported()).as("handed on for the not-imported warning")
                .containsExactly(Path.of("notes.txt"));
        assertThat(imports.getFirst()[1]).isSameAs(audio);
        assertThat(imports.getFirst()[2]).as("the beat the chip showed").isEqualTo(5.0);
        assertThat(seen.get("showing")).isEqualTo(false);
        assertThat(seen.get("advisorAfter")).isEqualTo(DragVisualAdvisor.State.IDLE);
    }

    @Test
    void overAMidiLaneNoLaneIsHighlightedAndADragWithoutAudioIsNotAccepted() throws Exception {
        Map<String, Object> seen = onFx(() -> {
            ArrangementCanvas canvas = new ArrangementCanvas();
            new Scene(canvas, 800, 400);
            canvas.resize(800, 400);
            canvas.setTracks(tracks);
            ArrangementDragLayer layer = new ArrangementDragLayer(canvas);
            DragVisualAdvisor advisor = new DragVisualAdvisor();
            ArrangementFileDropTarget target = new ArrangementFileDropTarget(canvas, layer, advisor,
                    () -> tracks, () -> QUARTER_SNAP, (selection, lane, beat) -> true);
            double y = canvas.computeLaneY(1) + canvas.mainLaneHeight(1) / 2;
            target.dragOver(new ArrangementFileDropTarget.DraggedFiles(List.of(KICK), true), 100, y, 0, 0);
            Map<String, Object> overMidi = Map.of("chip", textOf(layer, ArrangementDragLayer.CHIP_CLASS),
                    "lane", has(layer, ArrangementDragLayer.LANE_CLASS));
            target.dragExited();
            boolean acceptsText = target.dragOver(new ArrangementFileDropTarget.DraggedFiles(
                    List.of(Path.of("notes.txt")), true), 100, y, 0, 0);
            return Map.of("overMidi", overMidi, "acceptsText", acceptsText, "showing", layer.isShowing(),
                    "advisor", advisor.state());
        });

        @SuppressWarnings("unchecked")
        Map<String, Object> overMidi = (Map<String, Object>) seen.get("overMidi");
        assertThat(overMidi.get("chip")).isEqualTo("kick.wav — new track");
        assertThat(overMidi.get("lane")).isEqualTo(false);
        assertThat(seen.get("acceptsText")).isEqualTo(false);
        assertThat(seen.get("showing")).as("no chip for a drag without audio").isEqualTo(false);
        assertThat(seen.get("advisor")).as("the drag left: the advisor is idle again")
                .isEqualTo(DragVisualAdvisor.State.IDLE);
    }

    @Test
    void aDragThatCarriesNoFilesPassesThroughToTheNodesAboveTheCanvas() throws Exception {
        List<Object> imports = new ArrayList<>();
        Map<String, Object> seen = onFx(() -> {
            ArrangementCanvas canvas = new ArrangementCanvas();
            StackPane zone = new StackPane(canvas);
            new Scene(zone, 800, 400);
            canvas.setTracks(tracks);
            new ArrangementFileDropTarget(canvas, new ArrangementDragLayer(canvas), new DragVisualAdvisor(),
                    () -> tracks, () -> QUARTER_SNAP, (selection, lane, beat) -> {
                        imports.add(selection);
                        return true;
                    }).install();
            List<String> reachedUnconsumed = new ArrayList<>();
            zone.addEventHandler(DragEvent.ANY, event -> {
                if (!event.isConsumed()) {
                    reachedUnconsumed.add(event.getEventType().getName());
                }
            });
            canvas.fireEvent(dragEvent(DragEvent.DRAG_OVER, canvas));
            canvas.fireEvent(dragEvent(DragEvent.DRAG_DROPPED, canvas));
            return Map.of("reached", reachedUnconsumed);
        });

        assertThat(seen.get("reached")).as("the dock zone above gets the drag-over and the drop")
                .isEqualTo(List.of(DragEvent.DRAG_OVER.getName(), DragEvent.DRAG_DROPPED.getName()));
        assertThat(imports).as("nothing is imported").isEmpty();
    }

    private static DragEvent dragEvent(EventType<DragEvent> type, Node target) {
        return new DragEvent(type, null, 100, 40, 100, 40, TransferMode.MOVE, null, target, null);
    }

    private static String textOf(ArrangementDragLayer layer, String styleClass) {
        for (Node node : layer.pane().getChildren()) {
            if (node.getStyleClass().contains(styleClass) && node instanceof Label label) {
                return label.getText();
            }
        }
        return "";
    }

    private static boolean has(ArrangementDragLayer layer, String styleClass) {
        return layer.isShowing()
                && layer.pane().getChildren().stream().anyMatch(node -> node.getStyleClass().contains(styleClass));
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
