package com.benesquivelmusic.daw.app.ui;

import com.benesquivelmusic.daw.app.ui.vm.UndoHistoryDirtyBinder;
import com.benesquivelmusic.daw.core.audio.AudioClip;
import com.benesquivelmusic.daw.core.audio.AudioFormat;
import com.benesquivelmusic.daw.core.mixer.InsertSlot;
import com.benesquivelmusic.daw.core.plugin.PluginFault;
import com.benesquivelmusic.daw.core.plugin.PluginInvocationSupervisor;
import com.benesquivelmusic.daw.core.project.DawProject;
import com.benesquivelmusic.daw.core.track.Track;
import com.benesquivelmusic.daw.core.track.TrackFreezeService;
import com.benesquivelmusic.daw.core.track.TrackType;
import com.benesquivelmusic.daw.core.undo.UndoManager;
import com.benesquivelmusic.daw.core.undo.UndoableAction;
import com.benesquivelmusic.daw.sdk.audio.AudioProcessor;
import com.benesquivelmusic.daw.sdk.plugin.DawPlugin;
import com.benesquivelmusic.daw.sdk.plugin.PluginContext;
import com.benesquivelmusic.daw.sdk.plugin.PluginDescriptor;
import com.benesquivelmusic.daw.sdk.plugin.PluginParameter;
import com.benesquivelmusic.daw.sdk.plugin.PluginType;

import javafx.application.Platform;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.stage.Stage;
import javafx.stage.Window;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link TrackFreezeController}: the snowflake tooltip and
 * cache-state helpers, and the generation the freeze workflow runs against.
 * The controller reads the project and undo manager from live suppliers,
 * once per gesture; the tests swap what the suppliers return the way an
 * Open, New or snapshot restore does, without loading {@code MainController}.
 */
@ExtendWith(JavaFxToolkitExtension.class)
class TrackFreezeControllerTest {

    private static final long STATUS_TIMEOUT_SECONDS = 15;

    @Test
    void tooltipForUnfrozenTrackIsEmpty() {
        DawProject project = new DawProject("p", AudioFormat.STUDIO_QUALITY);
        UndoManager undoManager = new UndoManager();
        Track track = new Track("t", TrackType.AUDIO);
        TrackFreezeController c = new TrackFreezeController(
                () -> project, () -> undoManager, null, t -> {}, () -> {}, (m, i) -> {});

        assertThat(c.tooltipFor(track)).isEmpty();
    }

    @Test
    void tooltipForFrozenTrackWithoutRecordIsGeneric() {
        DawProject project = new DawProject("p", AudioFormat.STUDIO_QUALITY);
        UndoManager undoManager = new UndoManager();
        Track track = freezeFixtureTrack(project);
        TrackFreezeController c = new TrackFreezeController(
                () -> project, () -> undoManager, null, t -> {}, () -> {}, (m, i) -> {});

        assertThat(c.tooltipFor(track))
                .isEqualTo("Frozen — pre-rendered audio is in use");
    }

    @Test
    void cacheStateIsEmptyBeforeAnyFreeze() {
        DawProject project = new DawProject("p", AudioFormat.STUDIO_QUALITY);
        UndoManager undoManager = new UndoManager();
        Track track = new Track("t", TrackType.AUDIO);
        TrackFreezeController c = new TrackFreezeController(
                () -> project, () -> undoManager, null, t -> {}, () -> {}, (m, i) -> {});

        assertThat(c.cacheState(track)).isEmpty();
        assertThat(c.cacheState(null)).isEmpty();
    }

    @Test
    void freezeIsNoOpForNullOrAlreadyFrozenTrack() {
        DawProject project = new DawProject("p", AudioFormat.STUDIO_QUALITY);
        UndoManager undoManager = new UndoManager();
        Track track = freezeFixtureTrack(project);
        AtomicReference<String> lastStatus = new AtomicReference<>();
        TrackFreezeController c = new TrackFreezeController(
                () -> project, () -> undoManager, null, t -> {}, () -> {},
                (m, i) -> lastStatus.set(m));

        c.freezeTrack(null);
        assertThat(lastStatus.get()).isEqualTo("No track selected to freeze");

        c.freezeTrack(track);
        assertThat(lastStatus.get()).startsWith("Track is already frozen");
    }

    @Test
    void unfreezeIsNoOpForNullOrUnfrozenTrack() {
        DawProject project = new DawProject("p", AudioFormat.STUDIO_QUALITY);
        UndoManager undoManager = new UndoManager();
        Track track = new Track("t", TrackType.AUDIO);
        AtomicReference<String> lastStatus = new AtomicReference<>();
        TrackFreezeController c = new TrackFreezeController(
                () -> project, () -> undoManager, null, t -> {}, () -> {},
                (m, i) -> lastStatus.set(m));

        c.unfreezeTrack(null);
        assertThat(lastStatus.get()).isEqualTo("No track selected to unfreeze");

        c.unfreezeTrack(track);
        assertThat(lastStatus.get()).startsWith("Track is not frozen");
    }

    // ── The generation a gesture runs against ───────────────────────────────

    @Test
    void aFreezeAfterAnotherProjectIsOpenedRunsOnTheNewProjectAndItsUndoManager() throws Exception {
        Session session = new Session();
        UndoManager oldManager = session.undoManager.get();
        DawProject newProject = new DawProject("new", AudioFormat.STUDIO_QUALITY);
        UndoManager newManager = new UndoManager();
        Track vox = audioTrack(newProject, "Vox");
        newProject.markClean();
        UndoHistoryDirtyBinder binder = new UndoHistoryDirtyBinder(newManager, newProject);
        try {
            session.open(newProject, newManager);

            onFx(() -> session.controller.freezeTrack(vox));

            assertThat(session.awaitStatus()).isEqualTo("Frozen: Vox");
            assertThat(vox.isFrozen()).isTrue();
            assertThat(newManager.canUndo()).as("the freeze is an entry on the new manager").isTrue();
            assertThat(newProject.isDirty())
                    .as("the new generation's binder marks the new project dirty")
                    .isTrue();
            assertThat(oldManager.canUndo()).as("the old manager is unchanged").isFalse();
            assertThat(session.trackRefreshes.get()).isEqualTo(1);
        } finally {
            binder.dispose();
        }
    }

    @Test
    void aCancelledBatchRollsBackOnTheManagerItStartedOnEvenAfterAnotherProjectIsOpened() throws Exception {
        Session session = new Session();
        DawProject oldProject = session.project.get();
        UndoManager oldManager = session.undoManager.get();
        Track drums = audioTrack(oldProject, "Drums");
        Track bass = audioTrack(oldProject, "Bass");
        DawProject newProject = new DawProject("new", AudioFormat.STUDIO_QUALITY);
        UndoManager newManager = new UndoManager();
        RecordingAction newEdit = new RecordingAction();
        newManager.execute(newEdit);
        AtomicBoolean hookRan = new AtomicBoolean();

        onFx(() -> {
            session.controller.freezeTracks(List.of(drums, bass));
            Stage indicator = showingStageTitled("Freezing 2 tracks…");
            Label detail = labelShowing(indicator, "Preparing…");
            Button cancel = cancelButton(indicator);
            // One-shot hook inside the batch step, on the FX thread that runs
            // it: once the first track is frozen, the user cancels and another
            // project (whose manager holds one entry) is opened, before the
            // worker rolls the partial batch back.
            ChangeListener<String> hook = new ChangeListener<>() {
                @Override
                public void changed(javafx.beans.value.ObservableValue<? extends String> observable,
                                    String oldText, String newText) {
                    if (newText != null && newText.startsWith("Frozen (1/2)")) {
                        detail.textProperty().removeListener(this);
                        cancel.fire();
                        session.open(newProject, newManager);
                        hookRan.set(true);
                    }
                }
            };
            detail.textProperty().addListener(hook);
        });

        assertThat(session.awaitStatus()).isEqualTo("Freeze discarded — project closed");
        assertThat(hookRan).as("guard: the hook cancelled after the first track").isTrue();
        assertThat(drums.isFrozen()).as("the partial batch is rolled back").isFalse();
        assertThat(bass.isFrozen()).isFalse();
        assertThat(oldManager.canUndo()).as("the old manager's batch was undone").isFalse();
        assertThat(oldManager.canRedo()).as("and its redo entry cleared").isFalse();
        assertThat(newEdit.undoCount).as("the new project's last edit is untouched").isZero();
        assertThat(newManager.canUndo()).as("and still undoable").isTrue();
        assertThat(session.batchRefreshes.get()).isZero();
    }

    @Test
    void aFreezeThatCompletesAfterAnotherProjectIsOpenedIsDiscarded() throws Exception {
        Session session = new Session();
        DawProject oldProject = session.project.get();
        UndoManager oldManager = session.undoManager.get();
        Track vox = audioTrack(oldProject, "Vox");
        DawProject newProject = new DawProject("new", AudioFormat.STUDIO_QUALITY);
        UndoManager newManager = new UndoManager();
        newProject.markClean();
        UndoHistoryDirtyBinder binder = new UndoHistoryDirtyBinder(newManager, newProject);
        try {
            onFx(() -> {
                session.controller.freezeTrack(vox);
                // The worker needs this thread to execute, so it cannot have
                // finished yet: the user opens another project mid-render.
                session.open(newProject, newManager);
            });

            assertThat(session.awaitStatus()).isEqualTo("Freeze discarded — project closed");
            assertThat(session.trackRefreshes.get()).as("no refresh for the closed project").isZero();
            assertThat(newProject.isDirty()).as("nothing marks the new project dirty").isFalse();
            assertThat(newManager.canUndo()).isFalse();
            assertThat(session.controller.cacheState(vox)).as("no cache record kept").isEmpty();
            assertThat(vox.isFrozen()).as("the freeze finished against the project it started on").isTrue();
            assertThat(oldManager.canUndo()).isTrue();
        } finally {
            binder.dispose();
        }
    }

    /**
     * Story 340, ruling R5: an insert whose plugin throws partway through a
     * freeze fails that freeze. The status names the insert, what it threw
     * and the track; the track is not frozen and holds no rendered audio; the
     * live insert is not bypassed and no fault is reported.
     */
    @Test
    void aFreezeWhoseInsertThrowsMidRenderFailsAndLeavesTheLiveInsertAlone(@TempDir Path home) throws Exception {
        Session session = new Session();
        DawProject project = session.project.get();
        Track vox = audioTrack(project, "Vox");
        PluginInvocationSupervisor supervisor = new PluginInvocationSupervisor(home.resolve("plugin-faults.log"));
        BlockingQueue<PluginFault> faults = new LinkedBlockingQueue<>();
        supervisor.publisher().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            @Override public void onNext(PluginFault fault) { faults.add(fault); }
            @Override public void onError(Throwable failure) { }
            @Override public void onComplete() { }
        });
        project.getMixer().setPluginSupervisor(supervisor);
        InsertSlot crusher = new InsertSlot("Crusher", new ThrowsOnItsSecondBlock());
        project.getMixerChannelForTrack(vox).addInsert(crusher);
        try {
            onFx(() -> session.controller.freezeTrack(vox));

            assertThat(session.awaitStatus()).isEqualTo(
                    "Freeze failed: Crusher (Vox / Insert 1) had an error (crushed mid-render). Vox was not frozen.");
            assertThat(vox.isFrozen()).isFalse();
            assertThat(vox.getFrozenAudioData()).as("no frozen audio").isNull();
            assertThat(crusher.isBypassed()).as("the live insert still plays").isFalse();
            assertThat(crusher.isFaulted()).isFalse();
            // The supervisor drains one queue in order: a marker reported now arrives after any earlier fault.
            supervisor.reportUiFault("marker", null, new IllegalStateException("marker"));
            PluginFault first = faults.poll(STATUS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(first.source()).as("no fault was reported for the freeze").isEqualTo(PluginFault.Source.EDITOR);
        } finally {
            supervisor.close();
        }
    }

    /** Processes its first block, and throws on the next. */
    private static final class ThrowsOnItsSecondBlock implements AudioProcessor {
        private final AtomicInteger blocks = new AtomicInteger();

        @Override public void process(float[][] input, float[][] output, int frames) {
            if (blocks.incrementAndGet() > 1) {
                throw new IllegalStateException("crushed mid-render");
            }
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }
        @Override public void reset() { }
        @Override public int getInputChannelCount() { return 2; }
        @Override public int getOutputChannelCount() { return 2; }
    }

    /**
     * Story 340, ruling R5: a knob move the second insert's plugin refuses
     * when the freeze applies it fails that freeze before any audio is
     * rendered. The status names that insert; the track is not frozen and
     * nothing is cached. The live insert is not bypassed, faulted or
     * reported, the next live block still runs through it, and a second knob
     * moved in the same instant still reaches it.
     */
    @Test
    void aFreezeWhoseInsertRefusesAPendingKnobMoveFailsAndLeavesTheLiveInsertAlone(@TempDir Path home)
            throws Exception {
        Session session = new Session();
        DawProject project = session.project.get();
        Track vox = audioTrack(project, "Vox");
        PluginInvocationSupervisor supervisor = new PluginInvocationSupervisor(home.resolve("plugin-faults.log"));
        BlockingQueue<PluginFault> faults = new LinkedBlockingQueue<>();
        supervisor.publisher().subscribe(new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            @Override public void onNext(PluginFault fault) { faults.add(fault); }
            @Override public void onError(Throwable failure) { }
            @Override public void onComplete() { }
        });
        project.getMixer().setPluginSupervisor(supervisor);
        InsertSlot clean = new InsertSlot("Clean", new PassesThrough());
        RefusesItsDrive drivePlugin = new RefusesItsDrive();
        InsertSlot drive = new InsertSlot("Drive", drivePlugin, null, drivePlugin);
        project.getMixerChannelForTrack(vox).addInsert(clean);
        project.getMixerChannelForTrack(vox).addInsert(drive);
        drive.getParameterStore().writeFromUiById(RefusesItsDrive.DRIVE_ID, 0.8);
        drive.getParameterStore().writeFromUiById(RefusesItsDrive.TONE_ID, 0.3);
        try {
            onFx(() -> session.controller.freezeTrack(vox));

            assertThat(session.awaitStatus()).isEqualTo(
                    "Freeze failed: Drive (Vox / Insert 2) had an error (drive refused). Vox was not frozen.");
            assertThat(drivePlugin.driveSetterCalls).as("the freeze applied the pending knob move").hasValue(1);
            assertThat(drivePlugin.processCalls).as("it failed before the first rendered block").hasValue(0);
            assertThat(vox.isFrozen()).isFalse();
            assertThat(vox.getFrozenAudioData()).as("no frozen audio").isNull();
            assertThat(session.controller.cacheState(vox)).as("nothing cached for the render").isEmpty();
            assertThat(drive.isBypassed()).as("the live insert still plays").isFalse();
            assertThat(drive.isFaulted()).isFalse();
            assertThat(clean.isBypassed()).isFalse();

            renderOneLiveBlock(project);

            assertThat(drivePlugin.processCalls).as("the next live block runs through the insert").hasValue(1);
            assertThat(drivePlugin.toneValues).as("the knob moved with the refused one is not lost")
                    .containsExactly(0.3);
            assertThat(drive.isFaulted()).isFalse();
            // The supervisor drains one queue in order: a marker reported now arrives after any earlier fault.
            supervisor.reportUiFault("marker", null, new IllegalStateException("marker"));
            PluginFault first = faults.poll(STATUS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(first).isNotNull();
            assertThat(first.source()).as("no fault was reported for the freeze").isEqualTo(PluginFault.Source.EDITOR);
        } finally {
            supervisor.close();
        }
    }

    private static final class PassesThrough implements AudioProcessor {
        @Override public void process(float[][] input, float[][] output, int frames) {
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }
        @Override public void reset() { }
        @Override public int getInputChannelCount() { return 2; }
        @Override public int getOutputChannelCount() { return 2; }
    }

    /** One block the way the engine renders it: the parameter drain, then the mix. */
    private static void renderOneLiveBlock(DawProject project) {
        int frames = 16;
        int audioChannels = project.getFormat().channels();
        project.getMixer().prepareForPlayback(audioChannels, frames);
        float[][][] channelBuffers = new float[project.getMixer().getChannelCount()][audioChannels][frames];
        project.getMixer().drainInsertParameters();
        project.getMixer().mixDown(channelBuffers, new float[audioChannels][frames], frames);
    }

    /** A plugin whose Drive setter throws; its Tone setter and its process never do. */
    private static final class RefusesItsDrive implements DawPlugin, AudioProcessor {
        static final int DRIVE_ID = 0;
        static final int TONE_ID = 1;
        final AtomicInteger driveSetterCalls = new AtomicInteger();
        final List<Double> toneValues = new CopyOnWriteArrayList<>();
        final AtomicInteger processCalls = new AtomicInteger();

        @Override public void setAutomatableParameter(int parameterId, double value) {
            if (parameterId == DRIVE_ID) {
                driveSetterCalls.incrementAndGet();
                throw new IllegalStateException("drive refused");
            }
            toneValues.add(value);
        }
        @Override public void process(float[][] input, float[][] output, int frames) {
            processCalls.incrementAndGet();
            for (int lane = 0; lane < output.length; lane++) {
                System.arraycopy(input[lane], 0, output[lane], 0, frames);
            }
        }
        @Override public void reset() { }
        @Override public int getInputChannelCount() { return 2; }
        @Override public int getOutputChannelCount() { return 2; }
        @Override public PluginDescriptor getDescriptor() {
            return new PluginDescriptor("test.drive", "Drive", "1", "Test", PluginType.EFFECT);
        }
        @Override public void initialize(PluginContext context) { }
        @Override public void activate() { }
        @Override public void deactivate() { }
        @Override public void dispose() { }
        @Override public List<PluginParameter> getParameters() {
            return List.of(new PluginParameter(DRIVE_ID, "Drive", 0, 1, 0.5),
                    new PluginParameter(TONE_ID, "Tone", 0, 1, 0.5));
        }
    }

    @Test
    void anUnfreezeAfterAnotherProjectIsOpenedRunsOnTheNewProjectAndItsUndoManager() throws Exception {
        Session session = new Session();
        UndoManager oldManager = session.undoManager.get();
        DawProject newProject = new DawProject("new", AudioFormat.STUDIO_QUALITY);
        UndoManager newManager = new UndoManager();
        Track single = freezeFixtureTrack(newProject);
        Track first = freezeFixtureTrack(newProject);
        Track second = freezeFixtureTrack(newProject);
        session.open(newProject, newManager);

        onFx(() -> session.controller.unfreezeTrack(single));
        assertThat(session.awaitStatus()).isEqualTo("Unfrozen: t");
        assertThat(single.isFrozen()).isFalse();
        assertThat(newManager.undoSize()).isEqualTo(1);

        onFx(() -> session.controller.unfreezeTracks(List.of(first, second)));
        assertThat(session.awaitStatus()).isEqualTo("Unfrozen 2 track(s)");
        assertThat(first.isFrozen()).isFalse();
        assertThat(second.isFrozen()).isFalse();
        assertThat(newManager.undoSize()).isEqualTo(2);
        assertThat(oldManager.canUndo()).as("the old manager is unchanged").isFalse();
    }

    // ── Fixtures ────────────────────────────────────────────────────────────

    /**
     * One controller over swappable project / undo-manager holders, as
     * {@code MainController} builds it: {@link #open} swaps what the
     * suppliers return, the way an Open or snapshot restore does.
     */
    private static final class Session {

        final AtomicReference<DawProject> project =
                new AtomicReference<>(new DawProject("old", AudioFormat.STUDIO_QUALITY));
        final AtomicReference<UndoManager> undoManager = new AtomicReference<>(new UndoManager());
        final BlockingQueue<String> statuses = new LinkedBlockingQueue<>();
        final AtomicInteger trackRefreshes = new AtomicInteger();
        final AtomicInteger batchRefreshes = new AtomicInteger();
        final TrackFreezeController controller = new TrackFreezeController(
                project::get, undoManager::get, null,
                _ -> trackRefreshes.incrementAndGet(),
                batchRefreshes::incrementAndGet,
                (message, _) -> statuses.add(message));

        void open(DawProject next, UndoManager nextManager) {
            project.set(next);
            undoManager.set(nextManager);
        }

        /**
         * The next status, once the FX runnable that reported it has also
         * finished (so a refresh it ran, or skipped, is visible).
         */
        String awaitStatus() throws Exception {
            String status = statuses.poll(STATUS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertThat(status).as("a status was reported within %d s", STATUS_TIMEOUT_SECONDS).isNotNull();
            onFx(() -> { });
            return status;
        }
    }

    /** An undoable edit that counts its undos. */
    private static final class RecordingAction implements UndoableAction {

        volatile int undoCount;

        @Override public String description() { return "New project edit"; }
        @Override public void execute() { }
        @Override public void undo() { undoCount++; }
    }

    /** An unfrozen audio track with half a second of audio, added to {@code project}. */
    private static Track audioTrack(DawProject project, String name) {
        Track track = new Track(name, TrackType.AUDIO);
        AudioClip clip = new AudioClip("c", 0.0, 1.0, null);
        int frames = (int) Math.round(60.0 / 120.0 * project.getFormat().sampleRate());
        clip.setAudioData(new float[project.getFormat().channels()][frames]);
        track.addClip(clip);
        project.addTrack(track);
        return track;
    }

    /**
     * Builds a fully-set-up audio track and freezes it via the core
     * service so the {@link Track#isFrozen()} flag is genuine without
     * needing access to the package-private mutators.
     */
    private static Track freezeFixtureTrack(DawProject project) {
        Track track = audioTrack(project, "t");
        TrackFreezeService.freeze(
                track, project.getMixerChannelForTrack(track),
                (int) project.getFormat().sampleRate(), 120.0,
                project.getFormat().channels());
        return track;
    }

    private static Stage showingStageTitled(String title) {
        return Window.getWindows().stream()
                .filter(Stage.class::isInstance)
                .map(Stage.class::cast)
                .filter(stage -> title.equals(stage.getTitle()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no progress window titled " + title));
    }

    private static Label labelShowing(Stage stage, String text) {
        for (Node node : stage.getScene().getRoot().lookupAll(".label")) {
            if (node instanceof Label label && text.equals(label.getText())) {
                return label;
            }
        }
        throw new AssertionError("no label showing " + text);
    }

    private static Button cancelButton(Stage stage) {
        for (Node node : stage.getScene().getRoot().lookupAll(".button")) {
            if (node instanceof Button button && "Cancel".equals(button.getText())) {
                return button;
            }
        }
        throw new AssertionError("no Cancel button");
    }

    private static void onFx(Runnable action) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertThat(latch.await(5, TimeUnit.SECONDS)).as("the FX action completed").isTrue();
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }
}
