package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audioimport.AudioFileImporter;
import com.benesquivelmusic.daw.core.audioimport.AudioPlacement;
import com.benesquivelmusic.daw.core.audioimport.DecodedAudioFile;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoableAction;

import javafx.scene.layout.HBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The background half of an audio import: one worker decodes the files of
 * each queued batch, one file at a time and batches first in, first out; each
 * decoded file is handed to the FX thread, which places it in the project,
 * pushes its undo step and updates the window.
 *
 * <p>Everything the worker needs is captured on the FX thread when the batch
 * is queued — the files, the project, its sample rate, the start beat and the
 * lane track — and the worker returns only decoded audio: no project, track,
 * clip or JavaFX object is touched off the FX thread.</p>
 *
 * <p>When the project is replaced, every batch queued in the replaced one is
 * abandoned at once ({@link #abandonBatchesOfReplacedProjects()}): its strip
 * operation goes and one warning says how many files were not imported. A
 * landing checks again that the project is still the one the batch was
 * queued in and that the window's edit gate is open; when either has changed,
 * the rest of the batch is abandoned and the warning comes at the batch's
 * end. The strip's "Importing audio — N of M" operation is otherwise removed
 * by the batch's end, which the worker posts from a {@code finally}, so no
 * path leaves it behind.</p>
 */
final class AudioImportQueue {

    private static final Logger LOG = Logger.getLogger(AudioImportQueue.class.getName());
    private static final String UNDO_DESCRIPTION = "Import Audio File";
    private static final String NO_REASON = "the file could not be read";
    private static final long IDLE_WORKER_SECONDS = 30;

    private final AudioImportController.Deps deps;
    /** The batches queued or running, whose end has not been reported yet; FX thread only. */
    private final Set<Batch> live = new LinkedHashSet<>();
    private Executor worker;

    AudioImportQueue(AudioImportController.Deps deps) {
        this.deps = Objects.requireNonNull(deps, "deps must not be null");
        this.worker = defaultWorker();
    }

    /**
     * One daemon platform thread below normal priority, so decoding never
     * keeps the JVM alive, never makes exit wait, and yields to the window and
     * the audio threads. It ends after a while idle and is made again on demand.
     */
    private static Executor defaultWorker() {
        ThreadFactory threads = Thread.ofPlatform()
                .daemon(true)
                .priority(Thread.NORM_PRIORITY - 1)
                .name("daw-audio-import-", 0)
                .factory();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, IDLE_WORKER_SECONDS, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), threads);
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    /** Test seam: the executor the batches' decodes run on. */
    void setWorker(Executor worker) {
        this.worker = Objects.requireNonNull(worker, "worker must not be null");
    }

    /**
     * Queues {@code files} for import into the current project. FX thread;
     * the caller has read the edit gate.
     *
     * @param files         the files, in landing order; not empty
     * @param laneTrack     the track the first file goes on, or {@code null}
     *                      for a new track per file
     * @param placementBeat the beat every clip starts at
     * @return {@code true} if the batch was queued
     */
    boolean enqueue(List<Path> files, Track laneTrack, double placementBeat) {
        DawProject project = deps.project().get();
        Batch batch = new Batch(files, project, (int) project.getFormat().sampleRate(), placementBeat, laneTrack);
        deps.progress().addOperation(batch.operation);
        live.add(batch);
        try {
            worker.execute(() -> decode(batch));
            return true;
        } catch (RuntimeException refused) {
            live.remove(batch);
            deps.progress().removeOperation(batch.operation);
            LOG.log(Level.WARNING, "The audio import could not be started", refused);
            for (Path file : batch.files) {
                deps.showNotification().accept(NotificationLevel.ERROR, failureText(file, refused));
            }
            return false;
        }
    }

    // ── the worker ───────────────────────────────────────────────────────────

    private void decode(Batch batch) {
        Failed fatal = null;
        try {
            for (int index = 0; index < batch.files.size(); index++) {
                if (batch.abandoned) {
                    break;
                }
                Path file = batch.files.get(index);
                Arrival arrival;
                try {
                    arrival = new Decoded(index, AudioFileImporter.decode(file, batch.sampleRate));
                } catch (Exception failure) {
                    LOG.log(Level.WARNING, "Failed to import audio file: " + file, failure);
                    arrival = new Failed(file, failure);
                } catch (Error error) {
                    LOG.log(Level.SEVERE, "Decoding " + file + " failed; the rest of its import batch stops", error);
                    fatal = new Failed(file, error);
                    break;
                }
                Arrival handedOver = arrival;
                deps.dispatcher().onFx(() -> arrive(batch, handedOver));
            }
        } finally {
            Failed ending = fatal;
            deps.dispatcher().onFx(() -> end(batch, ending));
        }
    }

    // ── the FX thread ────────────────────────────────────────────────────────

    /**
     * Abandons, now, every batch queued in a project that is no longer the
     * current one: its strip operation goes, its one warning is posted, its
     * queued files are never decoded, and the file being decoded is
     * discarded when it arrives. FX thread; called where the project is
     * replaced.
     */
    void abandonBatchesOfReplacedProjects() {
        DawProject current = deps.project().get();
        for (Batch batch : List.copyOf(live)) {
            if (batch.project != current) {
                // Even a batch the closed gate stopped first ends with its project now.
                batch.projectReplaced = true;
                batch.abandoned = true;
                report(batch);
            }
        }
    }

    private void arrive(Batch batch, Arrival arrival) {
        if (batch.abandoned) {
            return;
        }
        if (deps.project().get() != batch.project) {
            abandonForReplacedProject(batch);
            return;
        }
        if (!deps.projectActionsAllowed().getAsBoolean()) {
            batch.abandoned = true;
            return;
        }
        switch (arrival) {
            case Decoded decoded -> land(batch, decoded);
            case Failed failed -> deps.showNotification().accept(NotificationLevel.ERROR,
                    failureText(failed.file(), failed.cause()));
        }
        if (batch.abandoned) {
            return;
        }
        batch.finished++;
        ProjectOperationProgress.NamedOperation next = operation(batch.finished, batch.files.size());
        deps.progress().replaceOperation(batch.operation, next);
        batch.operation = next;
    }

    private void land(Batch batch, Decoded arrival) {
        if (!deps.projectActionsAllowed().getAsBoolean()) {
            batch.abandoned = true;
            return;
        }
        DawProject project = batch.project;
        Track target = arrival.index() == 0 ? batch.laneTrack : null;
        if (target != null && !project.getTracks().contains(target)) {
            target = null;
        }
        Path file = arrival.audio().file();
        AudioPlacement placement;
        try {
            placement = new AudioFileImporter(project).place(arrival.audio(), batch.placementBeat, target);
        } catch (RuntimeException failure) {
            reportLandingFailure(file, failure);
            return;
        }
        List<HBox> trackItems = new ArrayList<>(placement.createdTracks().size());
        boolean counted = false;
        try {
            for (Track created : placement.createdTracks()) {
                trackItems.add(deps.trackStripController().get().addTrackToUI(created));
            }
            adjustAudioTrackCounter(trackItems.size());
            counted = true;
            deps.undoManager().get().execute(new ImportStep(project, placement, trackItems));
        } catch (RuntimeException failure) {
            withdraw(project, placement, trackItems, counted);
            reportLandingFailure(file, failure);
            return;
        }
        deps.refreshArrangementCanvas().run();
        deps.updateUndoRedoState().run();
        deps.mixerView().get().refresh();
        deps.markProjectDirty().run();
        batch.landed++;

        String fileName = file.getFileName().toString();
        if (batch.files.size() == 1) {
            deps.showNotification().accept(NotificationLevel.SUCCESS, successText(arrival.audio()));
        }
        deps.updateStatusBar().accept("Imported audio file: " + fileName, DawIcon.WAVEFORM);
        LOG.fine(() -> "Imported audio file: " + file);
    }

    /** Takes back what a landing that failed half-way put in the project and the window. */
    private void withdraw(DawProject project, AudioPlacement placement, List<HBox> trackItems, boolean counted) {
        for (AudioPlacement.Placed placed : placement.clips()) {
            placed.track().removeClip(placed.clip());
        }
        for (Track created : placement.createdTracks()) {
            project.removeTrack(created);
        }
        for (HBox item : trackItems) {
            deps.trackListPanel().get().getChildren().remove(item);
        }
        if (counted) {
            adjustAudioTrackCounter(-trackItems.size());
        }
    }

    private void reportLandingFailure(Path file, RuntimeException failure) {
        LOG.log(Level.WARNING, "Failed to place imported audio file: " + file, failure);
        deps.showNotification().accept(NotificationLevel.ERROR, failureText(file, failure));
    }

    private void end(Batch batch, Failed fatal) {
        if (!live.remove(batch)) {
            // Its end was reported when its project was replaced.
            return;
        }
        deps.progress().removeOperation(batch.operation);
        int total = batch.files.size();
        if (batch.abandoned) {
            deps.showNotification().accept(NotificationLevel.WARNING,
                    abandonedText(batch.projectReplaced, total - batch.finished));
            return;
        }
        if (fatal != null) {
            deps.showNotification().accept(NotificationLevel.ERROR, failureText(fatal.file(), fatal.cause()));
        }
        if (total > 1 && batch.landed == total) {
            deps.showNotification().accept(NotificationLevel.SUCCESS, "Imported " + total + " audio files");
        } else if (total > 1 && batch.landed > 0) {
            deps.showNotification().accept(NotificationLevel.WARNING,
                    "Imported " + batch.landed + " of " + total + " audio files");
        }
    }

    private static void abandonForReplacedProject(Batch batch) {
        if (!batch.abandoned) {
            batch.projectReplaced = true;
            batch.abandoned = true;
        }
    }

    /** The end of an abandoned batch, reported now rather than when its worker gets to it. */
    private void report(Batch batch) {
        live.remove(batch);
        deps.progress().removeOperation(batch.operation);
        deps.showNotification().accept(NotificationLevel.WARNING,
                abandonedText(batch.projectReplaced, batch.files.size() - batch.finished));
    }

    private void adjustAudioTrackCounter(int delta) {
        if (delta == 0) {
            return;
        }
        TrackCreationController creation = deps.trackCreationController().get();
        creation.setAudioTrackCounter(creation.getAudioTrackCounter() + delta);
    }

    // ── texts ────────────────────────────────────────────────────────────────

    private static ProjectOperationProgress.NamedOperation operation(int finished, int total) {
        return new ProjectOperationProgress.NamedOperation(
                "Importing audio — " + finished + " of " + total, (double) finished / total);
    }

    static String failureText(Path file, Throwable cause) {
        String reason = cause.getMessage();
        if (reason == null || reason.isBlank()) {
            reason = NO_REASON;
        }
        return "Import failed: " + file.getFileName() + " — " + reason;
    }

    private static String successText(DecodedAudioFile audio) {
        String conversionNote = audio.converted() ? ", sample rate converted" : "";
        return "Imported: " + audio.file().getFileName() + " (" + audio.format().name() + ", "
                + String.format("%.1fs", audio.durationSeconds()) + conversionNote + ")";
    }

    private static String abandonedText(boolean projectReplaced, int notImported) {
        String files = notImported == 1 ? "1 file was" : notImported + " files were";
        String why = projectReplaced ? "the project changed" : "the project could not be edited";
        return "Import stopped: " + why + ". " + files + " not imported.";
    }

    // ── state ────────────────────────────────────────────────────────────────

    /** What reaches the FX thread for one file. */
    private sealed interface Arrival permits Decoded, Failed {
    }

    private record Decoded(int index, DecodedAudioFile audio) implements Arrival {
    }

    private record Failed(Path file, Throwable cause) implements Arrival {
    }

    /**
     * One queued batch. The inputs are captured on the FX thread when it is
     * queued; {@link #abandoned} is written on the FX thread and read by the
     * worker; why it was abandoned, the counts and the shown operation are FX
     * thread only.
     */
    private static final class Batch {
        final List<Path> files;
        final DawProject project;
        final int sampleRate;
        final double placementBeat;
        final Track laneTrack;
        volatile boolean abandoned;
        /** Abandoned because the project was replaced; otherwise because the edit gate closed. */
        boolean projectReplaced;
        ProjectOperationProgress.NamedOperation operation;
        int finished;
        int landed;

        Batch(List<Path> files, DawProject project, int sampleRate, double placementBeat, Track laneTrack) {
            this.files = List.copyOf(files);
            if (this.files.isEmpty()) {
                throw new IllegalArgumentException("files must not be empty");
            }
            this.project = Objects.requireNonNull(project, "project must not be null");
            this.sampleRate = sampleRate;
            this.placementBeat = placementBeat;
            this.laneTrack = laneTrack;
            this.operation = operation(0, this.files.size());
        }
    }

    /**
     * The history entry of one landed file: undo removes every clip the
     * landing added and every track it created, with their strips; redo puts
     * them back.
     */
    private final class ImportStep implements UndoableAction {
        private final DawProject project;
        private final AudioPlacement placement;
        private final List<HBox> trackItems;
        private boolean applied = true;

        ImportStep(DawProject project, AudioPlacement placement, List<HBox> trackItems) {
            this.project = project;
            this.placement = placement;
            this.trackItems = List.copyOf(trackItems);
        }

        @Override
        public String description() {
            return UNDO_DESCRIPTION;
        }

        @Override
        public void execute() {
            if (applied) {
                return;
            }
            List<Track> created = placement.createdTracks();
            for (int i = 0; i < created.size(); i++) {
                project.addTrack(created.get(i));
                deps.trackListPanel().get().getChildren().add(trackItems.get(i));
            }
            adjustAudioTrackCounter(created.size());
            for (AudioPlacement.Placed placed : placement.clips()) {
                placed.track().addClip(placed.clip());
            }
            applied = true;
            deps.mixerView().get().refresh();
        }

        @Override
        public void undo() {
            for (AudioPlacement.Placed placed : placement.clips()) {
                placed.track().removeClip(placed.clip());
            }
            List<Track> created = placement.createdTracks();
            for (int i = 0; i < created.size(); i++) {
                project.removeTrack(created.get(i));
                deps.trackListPanel().get().getChildren().remove(trackItems.get(i));
            }
            adjustAudioTrackCounter(-created.size());
            applied = false;
            deps.mixerView().get().refresh();
        }
    }
}
