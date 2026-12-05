package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.AudioImportController.AudioFileSelection;
import com.benesquivelmusic.daw.app.ui.marshal.FxDispatcher;
import com.benesquivelmusic.daw.app.ui.status.ProjectOperationProgress;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.export.AdmBwfExporter;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.spatial.objectbased.AudioObject;
import com.benesquivelmusic.daw.core.spatial.objectbased.BedChannel;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.sdk.export.AudioMetadata;
import com.benesquivelmusic.daw.sdk.spatial.ObjectMetadata;
import com.benesquivelmusic.daw.sdk.spatial.SpeakerLabel;
import com.benesquivelmusic.daw.sdk.spatial.SpeakerLayout;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.benesquivelmusic.daw.app.ui.HeldImportWorker.onFx;
import static com.benesquivelmusic.daw.app.ui.HeldImportWorker.runOnFx;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * An audio import decodes on a background worker and lands each file on the
 * FX thread: every file of a drop lands, a failed file is reported while the
 * others land, nothing lands in a project other than the one dropped on or
 * while the edit gate is closed, and the strip's import operation is gone
 * when the batch ends.
 */
@Tag("slow")
@ExtendWith(JavaFxToolkitExtension.class)
class AudioImportQueueTest {

    private static final AudioFormat FORMAT = new AudioFormat(48_000, 2, 16, 256);

    @TempDir
    Path workspace;

    @Test
    void aHeldDecodeLeavesTheWindowFreeAndTheFilesLandOnRelease() throws Exception {
        Path first = wav("kick.wav");
        Path second = wav("snare.wav");
        try (Rig rig = new Rig(new HeldImportWorker())) {
            assertThat(rig.drop(List.of(first, second), null, 4.0)).isTrue();

            assertThat(rig.worker.ranOnFx).as("no decode has started").isEmpty();
            runOnFx(() -> { });
            assertThat(rig.tracks()).as("nothing has landed").isEmpty();
            assertThat(rig.operationNames()).containsExactly("Importing audio — 0 of 2");

            rig.worker.release();
            rig.worker.awaitLanded();

            assertThat(rig.worker.ranOnFx).as("the decode ran off the FX thread").containsExactly(false);
            assertThat(rig.trackNames()).containsExactly("kick", "snare");
            assertThat(rig.clipStarts()).containsExactly(4.0, 4.0);
            assertThat(rig.operationNames()).as("the operation is gone").isEmpty();
            assertThat(onFx(() -> rig.strips.trackListPanel.getChildren().size())).isEqualTo(2);
        }
    }

    @Test
    void threeDroppedFilesAllLandAtTheBeatTheFirstOnTheLane() throws Exception {
        List<Path> files = List.of(wav("a.wav"), wav("b.wav"), wav("c.wav"));
        try (Rig rig = new Rig(HeldImportWorker.released())) {
            Track lane = onFx(() -> rig.project.get().createAudioTrack("Lane"));

            assertThat(rig.drop(files, lane, 8.0)).isTrue();
            rig.worker.awaitLanded();

            assertThat(rig.trackNames()).containsExactly("Lane", "b", "c");
            assertThat(lane.getClips()).extracting(AudioClip::getName).containsExactly("a");
            assertThat(rig.clipStarts()).containsExactly(8.0, 8.0, 8.0);
            assertThat(rig.undoSize()).as("one undo step per file").isEqualTo(3);
            assertThat(rig.levels()).containsOnly(NotificationLevel.SUCCESS);
        }
    }

    @Test
    void anUnreadableFileIsReportedAndTheOthersLand() throws Exception {
        Path broken = workspace.resolve("broken.wav");
        Files.writeString(broken, "not a wave file");
        try (Rig rig = new Rig(HeldImportWorker.released())) {
            assertThat(rig.drop(List.of(wav("a.wav"), broken, wav("c.wav")), null, 0.0)).isTrue();
            rig.worker.awaitLanded();

            assertThat(rig.trackNames()).containsExactly("a", "c");
            assertThat(rig.notices).filteredOn(notice -> notice.level() == NotificationLevel.ERROR)
                    .singleElement().satisfies(notice -> assertThat(notice.message()).contains("broken.wav"));
            assertThat(rig.operationNames()).isEmpty();
        }
    }

    @Test
    void replacingTheProjectStopsItsImportsAtOnceAndNothingLandsLater() throws Exception {
        try (Rig rig = new Rig(new HeldImportWorker())) {
            DawProject dropped = rig.project.get();
            assertThat(rig.drop(List.of(wav("a.wav"), wav("b.wav")), null, 0.0)).isTrue();
            DawProject replacement = new DawProject("Other", FORMAT);
            runOnFx(() -> {
                rig.project.set(replacement);
                rig.controller.abandonImportsOfReplacedProject();
            });

            assertThat(rig.operationNames()).as("the strip line goes with the project").isEmpty();
            assertThat(rig.notices).as("the warning comes at once").singleElement().satisfies(notice -> {
                assertThat(notice.level()).isEqualTo(NotificationLevel.WARNING);
                assertThat(notice.message()).contains("the project changed");
            });

            rig.worker.release();
            rig.worker.awaitLanded();

            assertThat(dropped.getTracks()).as("nothing in the project dropped on").isEmpty();
            assertThat(replacement.getTracks()).as("nothing in the new project").isEmpty();
            assertThat(rig.undoSize()).isZero();
            assertThat(rig.notices).as("nothing more is said").hasSize(1);
            assertThat(rig.operationNames()).isEmpty();
        }
    }

    @Test
    void nothingLandsWhileTheEditGateIsClosed() throws Exception {
        try (Rig rig = new Rig(new HeldImportWorker())) {
            assertThat(rig.drop(List.of(wav("a.wav")), null, 0.0)).isTrue();
            rig.allowed.set(false);

            rig.worker.release();
            rig.worker.awaitLanded();

            assertThat(rig.tracks()).isEmpty();
            assertThat(rig.undoSize()).isZero();
            assertThat(rig.dirty).hasValue(0);
            assertThat(rig.operationNames()).isEmpty();
            assertThat(rig.notices).filteredOn(notice -> notice.level() == NotificationLevel.WARNING)
                    .singleElement()
                    .satisfies(notice -> assertThat(notice.message()).contains("the project could not be edited"));
        }
    }

    @Test
    void aFileThatHoldsNoAudioIsReportedAndLeavesNothingBehind() throws Exception {
        Path empty = headerOnlyWav("empty.wav");
        try (Rig rig = new Rig(HeldImportWorker.released())) {
            assertThat(rig.drop(List.of(empty, wav("good.wav")), null, 0.0)).isTrue();
            rig.worker.awaitLanded();

            assertThat(rig.trackNames()).as("only the good file has a track").containsExactly("good");
            assertThat(onFx(() -> rig.strips.trackListPanel.getChildren().size())).isEqualTo(1);
            assertThat(rig.notices).filteredOn(notice -> notice.level() == NotificationLevel.ERROR)
                    .singleElement().satisfies(notice -> assertThat(notice.message())
                            .contains("empty.wav").contains("the file holds no audio"));
            assertThat(rig.operationNames()).isEmpty();
        }
    }

    @Test
    void aFileWhoseLaneWasRemovedLandsOnANewTrack() throws Exception {
        try (Rig rig = new Rig(new HeldImportWorker())) {
            Track lane = onFx(() -> rig.project.get().createAudioTrack("Lane"));
            assertThat(rig.drop(List.of(wav("a.wav")), lane, 2.0)).isTrue();
            runOnFx(() -> rig.project.get().removeTrack(lane));

            rig.worker.release();
            rig.worker.awaitLanded();

            assertThat(lane.getClips()).isEmpty();
            assertThat(rig.trackNames()).containsExactly("a");
            assertThat(rig.clipStarts()).containsExactly(2.0);
        }
    }

    @Test
    void undoingAnAdmImportRemovesEveryTrackItCreated() throws Exception {
        Path adm = workspace.resolve("scene.wav");
        AdmBwfExporter.export(
                List.of(new BedChannel("bed-L", SpeakerLabel.L), new BedChannel("bed-R", SpeakerLabel.R)),
                List.of(filled(4_800, 0.5f), filled(4_800, 0.3f)),
                List.of(new AudioObject("obj-1", new ObjectMetadata(0.5, 0.0, 0.2, 0.1, 0.9))),
                List.of(filled(4_800, 0.1f)),
                SpeakerLayout.LAYOUT_STEREO, 48_000, 24, AudioMetadata.EMPTY, adm);
        try (Rig rig = new Rig(HeldImportWorker.released())) {
            assertThat(rig.drop(List.of(adm), null, 0.0)).isTrue();
            rig.worker.awaitLanded();
            assertThat(rig.tracks()).as("the bed track and the object track").hasSize(2);

            runOnFx(() -> rig.strips.undoManager.undo());
            assertThat(rig.tracks()).as("undo leaves none of the created tracks").isEmpty();
            assertThat(onFx(() -> rig.strips.trackListPanel.getChildren().size())).isZero();

            runOnFx(() -> rig.strips.undoManager.redo());
            assertThat(rig.tracks()).hasSize(2);
            assertThat(onFx(() -> rig.strips.trackListPanel.getChildren().size())).isEqualTo(2);
        }
    }

    private Path wav(String name) throws Exception {
        return OpenProjectFixture.wav(workspace.resolve(name), 44_100, 0.25, 440.0);
    }

    /** A 44-byte WAV: a valid 48 kHz stereo 16-bit header and a data chunk of size 0. */
    private Path headerOnlyWav(String name) throws Exception {
        ByteBuffer header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        header.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36)
                .put("WAVE".getBytes(StandardCharsets.US_ASCII))
                .put("fmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16)
                .putShort((short) 1).putShort((short) 2).putInt(48_000).putInt(48_000 * 4)
                .putShort((short) 4).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(0);
        return Files.write(workspace.resolve(name), header.array());
    }

    private static float[] filled(int length, float value) {
        float[] samples = new float[length];
        Arrays.fill(samples, value);
        return samples;
    }

    record Notice(NotificationLevel level, String message) {
    }

    /** A controller over the arrangement-strip rig, its decodes on {@code worker}. */
    private static final class Rig implements AutoCloseable {
        final HeldImportWorker worker;
        final ArrangementStripFixture strips;
        final AtomicReference<DawProject> project;
        final AtomicBoolean allowed = new AtomicBoolean(true);
        final AtomicInteger dirty = new AtomicInteger();
        final List<Notice> notices = new CopyOnWriteArrayList<>();
        final ProjectOperationProgress progress = new ProjectOperationProgress(new FxDispatcher());
        final AudioImportController controller;

        Rig(HeldImportWorker worker) throws Exception {
            this.worker = worker;
            strips = ArrangementStripFixture.onFx(() -> new ArrangementStripFixture(new DawProject("Import", FORMAT),
                    false));
            project = new AtomicReference<>(strips.project);
            TrackCreationController creation = new TrackCreationController(new TrackCreationController.Deps(
                    project::get, () -> strips.undoManager, () -> strips.controller, () -> strips.mixerView,
                    () -> strips.trackListPanel, () -> { }, () -> { }, (text, icon) -> { }, (level, text) -> { },
                    strips.sessionInputSelection, allowed::get), null);
            controller = new AudioImportController(new AudioImportController.Deps(
                    project::get, () -> strips.undoManager, () -> strips.controller, () -> creation,
                    () -> strips.mixerView, () -> strips.trackListPanel, () -> null, () -> { }, () -> { },
                    dirty::incrementAndGet, (text, icon) -> { },
                    (level, message) -> notices.add(new Notice(level, message)), allowed::get,
                    progress, new FxDispatcher()));
            controller.setDecodeWorker(worker);
        }

        boolean drop(List<Path> files, Track lane, double beat) throws Exception {
            return onFx(() -> controller.importAudioFiles(AudioFileSelection.of(files), lane, beat));
        }

        List<Track> tracks() throws Exception {
            return onFx(() -> List.copyOf(project.get().getTracks()));
        }

        List<String> trackNames() throws Exception {
            List<String> names = new ArrayList<>();
            for (Track track : tracks()) {
                names.add(track.getName());
            }
            return names;
        }

        List<Double> clipStarts() throws Exception {
            List<Double> starts = new ArrayList<>();
            for (Track track : tracks()) {
                for (AudioClip clip : track.getClips()) {
                    starts.add(clip.getStartBeat());
                }
            }
            return starts;
        }

        int undoSize() throws Exception {
            return onFx(strips.undoManager::undoSize);
        }

        List<NotificationLevel> levels() {
            List<NotificationLevel> levels = new ArrayList<>();
            for (Notice notice : notices) {
                levels.add(notice.level());
            }
            return levels;
        }

        List<String> operationNames() throws Exception {
            runOnFx(() -> { });
            return onFx(() -> {
                List<String> names = new ArrayList<>();
                for (ProjectOperationProgress.NamedOperation operation : progress.getOperations()) {
                    names.add(operation.name());
                }
                return names;
            });
        }

        @Override
        public void close() throws Exception {
            try {
                worker.close();
            } finally {
                ArrangementStripFixture.onFx(strips::close);
            }
        }
    }
}
