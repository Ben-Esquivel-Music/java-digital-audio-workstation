package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.AudioImportController.AudioFileSelection;
import com.benesquivelmusic.daw.app.ui.drag.DragSourceKind;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualAdvisor;
import com.benesquivelmusic.daw.app.ui.drag.DragVisualState;
import com.benesquivelmusic.daw.app.ui.drag.DropTargetKind;
import com.benesquivelmusic.daw.core.track.Track;

import javafx.scene.input.DragEvent;
import javafx.scene.input.Dragboard;
import javafx.scene.input.TransferMode;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The arrangement as a drop target for audio files, from the browser or from
 * the operating system's file manager: while the drag is over the canvas it
 * shows a chip at the snapped beat, the snap line and the audio lane the
 * first file goes on; the drop imports every supported file there.
 *
 * <p>The {@link DragEvent} handlers are thin adapters: a {@link Dragboard}
 * cannot be built in a headless test, so {@link #dragOver}, {@link #dragExited}
 * and {@link #drop} take the values the handlers read.</p>
 *
 * <p>Advisor ownership: a browser drag began on the shared advisor in
 * {@code BrowserPanel}, which also ends it; this target only updates it. A
 * drag from the operating system has no source in the application, so this
 * target begins it and ends it itself.</p>
 */
final class ArrangementFileDropTarget {

    static final double CHIP_WIDTH = 180;
    static final double CHIP_HEIGHT = 24;

    /** Queues a drop's supported files: {@link AudioImportController#importAudioFiles}. */
    @FunctionalInterface
    interface Importer {
        boolean importAudioFiles(AudioFileSelection selection, Track laneTrack, double placementBeat);
    }

    /**
     * The files a drag carries.
     *
     * @param files      the files, in drag order
     * @param namesKnown whether the drag names them yet (some platforms
     *                   expose the list only at the drop)
     */
    record DraggedFiles(List<Path> files, boolean namesKnown) {
        DraggedFiles {
            files = List.copyOf(files);
        }
    }

    private final ArrangementCanvas canvas;
    private final ArrangementDragLayer layer;
    private final DragVisualAdvisor advisor;
    private final Supplier<List<Track>> tracks;
    private final Supplier<DragSnap> snap;
    private final Importer importer;
    private boolean ownsAdvisorDrag;

    /**
     * @param advisor the shared advisor, or {@code null}: the drop then works
     *                without feedback
     */
    ArrangementFileDropTarget(ArrangementCanvas canvas, ArrangementDragLayer layer, DragVisualAdvisor advisor,
                              Supplier<List<Track>> tracks, Supplier<DragSnap> snap, Importer importer) {
        this.canvas = Objects.requireNonNull(canvas, "canvas must not be null");
        this.layer = Objects.requireNonNull(layer, "layer must not be null");
        this.advisor = advisor;
        this.tracks = Objects.requireNonNull(tracks, "tracks must not be null");
        this.snap = Objects.requireNonNull(snap, "snap must not be null");
        this.importer = Objects.requireNonNull(importer, "importer must not be null");
    }

    /** Installs the drag handlers on the canvas. */
    void install() {
        canvas.setOnDragOver(event -> {
            Optional<DraggedFiles> files = draggedFiles(event.getDragboard(), false);
            if (files.isEmpty()) {
                // Not a file drag (a dock panel, say): leave it to the handlers above.
                return;
            }
            // COPY only: a completed MOVE from the file manager can delete the source file (ruling C2).
            if (dragOver(files.get(), event.getX(), event.getY(), event.getScreenX(), event.getScreenY())) {
                event.acceptTransferModes(TransferMode.COPY);
            }
            event.consume();
        });
        canvas.setOnDragExited(_ -> dragExited());
        canvas.setOnDragDropped(event -> {
            // The Dragboard is read here, inside the handler: it is not readable once the drop returns.
            Optional<DraggedFiles> files = draggedFiles(event.getDragboard(), true);
            if (files.isEmpty()) {
                // Not a file drag: the dock zone that accepted its drag-over takes the drop.
                return;
            }
            event.setDropCompleted(drop(files.get().files(), event.getX(), event.getY()));
            event.consume();
        });
    }

    /**
     * The pointer at canvas {@code (x, y)} over the canvas with {@code files}:
     * shows where they would land.
     *
     * @return whether the drag can drop here: it holds a supported file, or
     *         does not name its files yet
     */
    boolean dragOver(DraggedFiles files, double x, double y, double screenX, double screenY) {
        layer.finishSlide();
        AudioFileSelection selection = AudioFileSelection.of(files.files());
        if (files.namesKnown() && selection.supported().isEmpty()) {
            layer.clear();
            return false;
        }
        FileDropDestination destination = destinationAt(selection.supported(), files.namesKnown(), x, y);
        show(destination, y, screenX, screenY);
        return true;
    }

    /** The drag left the canvas: the feedback goes, and a drag this target began ends. */
    void dragExited() {
        layer.clear();
        if (ownsAdvisorDrag && advisor.state() == DragVisualAdvisor.State.DRAGGING) {
            advisor.cancel();
            advisor.revertCompleted();
        }
        ownsAdvisorDrag = false;
    }

    /**
     * The drop of {@code files} at canvas {@code (x, y)}: every supported file
     * is queued for import at the beat and lane the chip showed.
     *
     * @return whether a batch was queued
     */
    boolean drop(List<Path> files, double x, double y) {
        layer.clear();
        AudioFileSelection selection = AudioFileSelection.of(files);
        FileDropDestination destination = destinationAt(selection.supported(), true, x, y);
        // The drop beat travels as a parameter: the transport is never touched (story 315).
        boolean queued = importer.importAudioFiles(selection, destination.laneTrack(), destination.beat());
        if (ownsAdvisorDrag && advisor.state() == DragVisualAdvisor.State.DRAGGING) {
            if (queued) {
                advisor.commit();
            } else {
                advisor.cancel();
                advisor.revertCompleted();
            }
        }
        ownsAdvisorDrag = false;
        return queued;
    }

    private FileDropDestination destinationAt(List<Path> supported, boolean namesKnown, double x, double y) {
        double pointerBeat = x / canvas.getPixelsPerBeat() + canvas.getScrollXBeats();
        return FileDropDestination.compute(supported, namesKnown, pointerBeat, canvas.trackIndexAtY(y),
                tracks.get(), snap.get());
    }

    private void show(FileDropDestination destination, double pointerY, double screenX, double screenY) {
        if (advisor == null) {
            return;
        }
        if (advisor.state() == DragVisualAdvisor.State.IDLE) {
            advisor.beginDrag(DragSourceKind.SAMPLE, destination.chipText(), screenX, screenY,
                    CHIP_WIDTH, CHIP_HEIGHT);
            ownsAdvisorDrag = true;
        }
        if (advisor.state() != DragVisualAdvisor.State.DRAGGING
                || advisor.currentSourceKind().orElse(null) != DragSourceKind.SAMPLE) {
            return;
        }
        double snappedX = layer.xAtBeat(destination.beat());
        // Every pointer position over the canvas can take the files (a new track below the lanes).
        advisor.update(DropTargetKind.TRACK_LANE, snappedX, snap.get().label(), Set.of());
        DragVisualState state = advisor.currentVisualState().orElse(null);
        if (state == null) {
            return;
        }
        ArrangementDragLayer.Ghost chip = new ArrangementDragLayer.Ghost(new ArrangementDragLayer.Box(
                snappedX, pointerY - CHIP_HEIGHT / 2, CHIP_WIDTH, CHIP_HEIGHT), destination.chipText(), true);
        ArrangementDragLayer.Box lane = state.highlight().valid() && destination.laneIndex() >= 0
                ? layer.mainLane(destination.laneIndex()) : null;
        double lineX = state.snap().visible() ? state.snap().snappedXPx() : Double.NaN;
        layer.render(new ArrangementDragLayer.Frame(List.of(chip), state.ghost().opacity(), lane, lineX,
                state.snap().snapValueLabel()));
    }

    /**
     * The files on {@code board}: its file list, else its string when that
     * is a path (the browser's drags). Empty when the drag carries neither.
     *
     * @param existingOnly keep a string path only when it names a regular file
     */
    private static Optional<DraggedFiles> draggedFiles(Dragboard board, boolean existingOnly) {
        if (board == null) {
            return Optional.empty();
        }
        if (board.hasFiles()) {
            List<Path> files = new ArrayList<>();
            for (File file : board.getFiles()) {
                files.add(file.toPath());
            }
            return Optional.of(new DraggedFiles(files, !files.isEmpty()));
        }
        if (board.hasString()) {
            try {
                Path path = Path.of(board.getString());
                if (existingOnly && !Files.isRegularFile(path)) {
                    return Optional.of(new DraggedFiles(List.of(), true));
                }
                return Optional.of(new DraggedFiles(List.of(path), true));
            } catch (InvalidPathException notAPath) {
                return Optional.of(new DraggedFiles(List.of(), true));
            }
        }
        return Optional.empty();
    }
}
