package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.icons.DawIcon;
import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audioimport.SupportedAudioFormat;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Stage;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Handles audio file import via file chooser and, through
 * {@link ArrangementFileDropTarget}, arrangement canvas drag-and-drop.
 *
 * <p>Extracted from {@code MainController} to separate audio import logic
 * from the main coordinator. The decode runs on a background worker
 * ({@link AudioImportQueue}); each file lands on the FX thread as it
 * finishes.</p>
 */
final class AudioImportController {

    private static final int UNSUPPORTED_NAMES_SHOWN = 3;

    /**
     * Story 294 — direct functional deps replace the callback-up {@code Host}
     * (Control Synchronization Design Book §4.2/§9). The swappable project /
     * undo manager / collaborators / stage are live {@link Supplier}s; the
     * canvas-repaint / undo-menu / dirty / status / notification hooks are
     * {@link Runnable}/{@link BiConsumer} sinks. The old
     * {@code updateArrangementPlaceholder} hook is gone (the placeholder binds
     * {@code ProjectVM.tracks} now, story 293), but {@code refreshArrangementCanvas}
     * is kept: an import adds a clip to an existing track, which does not change
     * the track LIST, so the canvas needs an explicit repaint the reactive
     * {@code ProjectVM.tracks} binding does not cover.
     * {@code projectActionsAllowed} is the window's edit gate: while it says
     * no, an import is refused, silently — before the file chooser opens, and
     * when a batch is queued — and a file decoded while it closed does not
     * land (PR #989 review 5711460812). {@code progress} shows a running
     * import in the status strip; {@code dispatcher} carries each decoded file
     * to the FX thread.
     */
    record Deps(
            Supplier<DawProject> project,
            Supplier<UndoManager> undoManager,
            Supplier<TrackStripController> trackStripController,
            Supplier<TrackCreationController> trackCreationController,
            Supplier<MixerView> mixerView,
            Supplier<VBox> trackListPanel,
            Supplier<Stage> primaryStage,
            Runnable refreshArrangementCanvas,
            Runnable updateUndoRedoState,
            Runnable markProjectDirty,
            BiConsumer<String, DawIcon> updateStatusBar,
            BiConsumer<NotificationLevel, String> showNotification,
            BooleanSupplier projectActionsAllowed,
            ProjectOperationProgress progress,
            FxDispatcher dispatcher) {
        Deps {
            Objects.requireNonNull(projectActionsAllowed, "projectActionsAllowed must not be null");
            Objects.requireNonNull(progress, "progress must not be null");
            Objects.requireNonNull(dispatcher, "dispatcher must not be null");
        }
    }

    /**
     * Dropped or chosen files split by whether they are a supported audio
     * format, each list in the given order.
     *
     * @param supported   the files an import decodes
     * @param unsupported the files it does not
     */
    record AudioFileSelection(List<Path> supported, List<Path> unsupported) {
        AudioFileSelection {
            supported = List.copyOf(supported);
            unsupported = List.copyOf(unsupported);
        }

        /** Splits {@code files} by {@link SupportedAudioFormat#isSupported(Path)}. */
        static AudioFileSelection of(Collection<Path> files) {
            List<Path> supported = new ArrayList<>();
            List<Path> unsupported = new ArrayList<>();
            for (Path file : files) {
                (SupportedAudioFormat.isSupported(file) ? supported : unsupported).add(file);
            }
            return new AudioFileSelection(supported, unsupported);
        }
    }

    private final Deps deps;
    private final AudioImportQueue queue;

    AudioImportController(Deps deps) {
        this.deps = deps;
        this.queue = new AudioImportQueue(deps);
    }

    /** Test seam: the executor the imports decode on. */
    void setDecodeWorker(Executor worker) {
        queue.setWorker(worker);
    }

    void onImportAudioFile() {
        if (!deps.projectActionsAllowed().getAsBoolean()) {
            return;
        }
        Stage stage = deps.primaryStage().get();
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Import Audio File");
        chooser.getExtensionFilters().addAll(
                new FileChooser.ExtensionFilter("Audio Files",
                        "*.wav", "*.flac", "*.aiff", "*.aif", "*.ogg", "*.mp3"),
                new FileChooser.ExtensionFilter("WAV Files", "*.wav"),
                new FileChooser.ExtensionFilter("FLAC Files", "*.flac"),
                new FileChooser.ExtensionFilter("AIFF Files", "*.aiff", "*.aif"),
                new FileChooser.ExtensionFilter("OGG Files", "*.ogg"),
                new FileChooser.ExtensionFilter("MP3 Files", "*.mp3"),
                new FileChooser.ExtensionFilter("All Files", "*.*")
        );
        java.io.File selectedFile = chooser.showOpenDialog(stage);
        if (selectedFile == null) {
            return;
        }
        // "Import at playhead": the committed transport position when the chooser
        // returns is the placement (a seek queued while rolling has not landed yet,
        // so the committed read IS the playhead the user sees); it is not read again
        // when the decoded file lands.
        importAudioFile(selectedFile.toPath(), null,
                deps.project().get().getTransport().getPositionInBeats());
    }

    /**
     * Queues {@code file} for import onto {@code targetTrack} (or a new audio
     * track when {@code null}), placing the clip at {@code placementBeat}.
     * The file is decoded in the background and lands when it is decoded; a
     * failure is notified then.
     *
     * <p>The placement beat is an explicit parameter — never round-tripped
     * through {@link com.benesquivelmusic.daw.core.transport.Transport}. Story
     * 315 made {@code setPositionInBeats} deferred while the transport is
     * rolling (applied at the next audio-block boundary), so a
     * seek-then-read-back would return the stale pre-seek position and place
     * the clip at the playhead instead of the requested beat.</p>
     *
     * @param file          the audio file to import
     * @param targetTrack   the track to place the clip on, or {@code null} to
     *                      create a new audio track
     * @param placementBeat the beat position where the clip should start
     * @return {@code true} if the import was queued, {@code false} if the
     *         window's edit gate refused it, silently, changing nothing
     *         (PR #989 review 5711460812)
     */
    boolean importAudioFile(Path file, Track targetTrack, double placementBeat) {
        if (!deps.projectActionsAllowed().getAsBoolean()) {
            return false;
        }
        return queue.enqueue(List.of(file), targetTrack, placementBeat);
    }

    /**
     * Queues the supported files of {@code selection} as one batch, in their
     * order: every clip starts at {@code placementBeat}; the first file goes on
     * {@code laneTrack} when one is given and every other file on a new audio
     * track of its own. When the selection also holds unsupported files, one
     * warning names them.
     *
     * @param selection     the dropped files, split by support
     * @param laneTrack     the AUDIO track under the drop, or {@code null}
     * @param placementBeat the beat every clip starts at
     * @return {@code true} if a batch was queued; {@code false} when the
     *         selection holds no supported file or the edit gate refused
     *         the drop, silently
     */
    boolean importAudioFiles(AudioFileSelection selection, Track laneTrack, double placementBeat) {
        if (!deps.projectActionsAllowed().getAsBoolean()) {
            return false;
        }
        if (selection.supported().isEmpty()) {
            return false;
        }
        if (!selection.unsupported().isEmpty()) {
            deps.showNotification().accept(NotificationLevel.WARNING, unsupportedText(selection.unsupported()));
        }
        return queue.enqueue(selection.supported(), laneTrack, placementBeat);
    }

    /**
     * The project was replaced: every import queued in another project stops
     * now, its strip line goes and one warning says how many files were not
     * imported. FX thread.
     */
    void abandonImportsOfReplacedProject() {
        queue.abandonBatchesOfReplacedProjects();
    }

    private static String unsupportedText(List<Path> unsupported) {
        int count = unsupported.size();
        StringBuilder text = new StringBuilder("Not imported: ")
                .append(count == 1 ? "1 file is" : count + " files are")
                .append(" not a supported audio format: ");
        int shown = Math.min(count, UNSUPPORTED_NAMES_SHOWN);
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                text.append(", ");
            }
            text.append(unsupported.get(i).getFileName());
        }
        if (count > shown) {
            text.append(" and ").append(count - shown).append(" more");
        }
        return text.toString();
    }
}
